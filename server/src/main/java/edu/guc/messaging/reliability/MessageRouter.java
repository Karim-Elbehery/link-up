package edu.guc.messaging.reliability;

import edu.guc.messaging.auth.AuthService;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import edu.guc.messaging.server.ClientSession;
import edu.guc.messaging.server.ConnectionManager;
import edu.guc.messaging.storage.MessageRepository;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Optional;

/**
 * Decides what to do with every decoded message. OWNER: Member B.
 *
 * The version below is only a walking skeleton (no persistence, no dedup).
 * Replace the TODOs to reach "no loss, no duplication, sync on reconnect".
 */
public final class MessageRouter {

    // B1: IDs of CHAT messages already processed. In-memory for now; B6 moves this into the DB.
    private final MessageRepository repository;

    private final ConnectionManager connections;
    private final MetricsRegistry metrics;
    private final AuthService authService;

    public MessageRouter(
        ConnectionManager connections,
        MetricsRegistry metrics,
        MessageRepository repository
    ) {
        this.connections = connections;
        this.metrics = metrics;
        this.repository = repository;
    }
    public void setAuthorService(AuthService authService){
        this.authService = authService;
    }
    public void handle(ClientSession session, Message msg) {
        switch (msg.type()) {
            case PING -> session.send(
                // heartbeat: echo it back. Not counted in metrics.
                Message.of(MessageType.PING, msg.from(), "")
            );
            case HELLO -> {
                if(authService != null){
                    Optional<String> username = authService.usernameForToken(msg.body());
                    if(username.isEmpty()){
                         reply(
                            session,
                            Message.of(MessageType.ERROR, msg.from(), "Invalid Token")
                            );
                            return;
                      }
                      session.setUsername(username.get());
                } else{
                    session.setUsername(msg.from());
                }
                reply(
                    session,
                    Message.of(MessageType.ACK, msg.from(), msg.msgId())
                );
                // TODO (A+B): body = login token -> reject with ERROR if AuthService says invalid.
                // TODO (B): no replay here; the client sends SYNC right after
            }
            case CHAT -> {
                // B2: validate first. A blank msgId would make unrelated messages look like duplicates.
                if (
                    isBlank(msg.msgId()) ||
                    isBlank(msg.from()) ||
                    isBlank(msg.to())
                ) {
                    reply(
                        session,
                        Message.of(
                            MessageType.ERROR,
                            "",
                            "CHAT needs msgId, from and to"
                        )
                    );
                    return;
                } else if (
                    hasPipe(msg.from()) ||
                    hasPipe(msg.to()) ||
                    hasPipe(msg.msgId())
                ) {
                    reply(
                        session,
                        Message.of(
                            MessageType.ERROR,
                            "",
                            "msgId, from and to must not contain '|'"
                        )
                    );
                    return;
                }

                // B4/B6: stamp a global seq, then SAVE before ACK. The DB (msg_id PRIMARY KEY) is the dedup.
                Message stored = new Message(
                    msg.msgId(),
                    MessageType.CHAT,
                    msg.from(),
                    msg.to(),
                    repository.nextSeq(),
                    msg.timestamp(),
                    msg.body()
                );

                boolean isNew;
                try {
                    isNew = repository.save(stored);
                } catch (RuntimeException e) {
                    reply(
                        session,
                        Message.of(
                            MessageType.ERROR,
                            "",
                            "could not store message"
                        )
                    );
                    return; // no ACK: the phone keeps it pending and resends
                }
                if (!isNew) {
                    // duplicate (resend, lost ACK, or seen before a restart): ACK again, deliver nothing
                    reply(
                        session,
                        Message.of(MessageType.ACK, msg.from(), msg.msgId())
                    );
                    return;
                }

                reply(
                    session,
                    Message.of(MessageType.ACK, msg.from(), msg.msgId())
                );

                Set<ClientSession> targets = new LinkedHashSet<>();
                targets.addAll(connections.findAllByUsername(msg.to()));
                targets.addAll(connections.findAllByUsername(msg.from()));
                targets.remove(session);
                targets.forEach(target -> reply(target, stored)); // send the STORED copy, it has the seq
            }
            case SYNC -> {
                // B5: body = highest seq the client already has ("" or "0" = send everything).
                String user = msg.from();
                if (isBlank(user)) {
                    reply(
                        session,
                        Message.of(MessageType.ERROR, "", "SYNC needs from")
                    );
                    return;
                }
                long lastSeq;
                try {
                    lastSeq = isBlank(msg.body())
                        ? 0
                        : Long.parseLong(msg.body().trim());
                } catch (NumberFormatException e) {
                    reply(
                        session,
                        Message.of(
                            MessageType.ERROR,
                            "",
                            "SYNC body must be a number"
                        )
                    );
                    return;
                }
                replay(session, user, lastSeq);
            }
            case ACK -> {
                // TODO (B): client confirmed delivery -> mark delivered (stop retrying).
            }
            case ERROR -> {
                /* clients should not send these; ignore */
            }
        }
    }

    private void reply(ClientSession target, Message message) {
        int chars = target.send(message);
        metrics.messageSent(chars);
    }

    // Helpers
    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean hasPipe(String s) {
        return s != null && s.indexOf('|') >= 0;
    }

    /** Sends every stored message newer than lastSeq to this one session, one frame each, in seq order. */
    private void replay(ClientSession session, String user, long lastSeq) {
        try {
            for (Message m : repository.findForUserAfter(user, lastSeq)) {
                reply(session, m);
            }
        } catch (RuntimeException e) {
            reply(
                session,
                Message.of(MessageType.ERROR, "", "could not read history")
            );
        }
    }
}
