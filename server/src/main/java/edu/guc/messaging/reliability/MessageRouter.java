package edu.guc.messaging.reliability;

import edu.guc.messaging.auth.AuthService;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import edu.guc.messaging.server.ClientSession;
import edu.guc.messaging.server.ConnectionManager;
import edu.guc.messaging.storage.MessageRepository;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Decides what to do with every decoded message. OWNER: Member B.
 *
 * Persistence and de-duplication are DB-backed (B1-B6). When an
 * {@link AuthService} is supplied, HELLO must carry a valid token and
 * CHAT/SYNC take their identity from the authenticated session instead
 * of the client-supplied {@code from} field.
 */
public final class MessageRouter {

    private final MessageRepository repository;
    private final ConnectionManager connections;
    private final MetricsRegistry metrics;
    /** Null means "no authentication" (only used by tests and benchmark tools). */
    private final AuthService authService;

    public MessageRouter(
        ConnectionManager connections,
        MetricsRegistry metrics,
        MessageRepository repository,
        AuthService authService
    ) {
        this.connections = connections;
        this.metrics = metrics;
        this.repository = repository;
        this.authService = authService;
    }

    public void handle(ClientSession session, Message msg) {
        switch (msg.type()) {
            case PING -> session.send(
                // heartbeat: echo it back. Not counted in metrics.
                Message.of(MessageType.PING, msg.from(), "")
            );
            case HELLO -> {
                if (authService != null) {
                    Optional<String> username = authService.usernameForToken(
                        msg.body()
                    );
                    if (username.isEmpty()) {
                        reply(
                            session,
                            Message.of(
                                MessageType.ERROR,
                                "",
                                "invalid token"
                            )
                        );
                        return;
                    }
                    session.setUsername(username.get());
                } else {
                    session.setUsername(msg.from());
                }
                reply(
                    session,
                    Message.of(
                        MessageType.ACK,
                        session.username(),
                        msg.msgId()
                    )
                );
                // No replay here; the client sends SYNC right after.
            }
            case CHAT -> {
                String from;
                if (authService != null) {
                    from = session.username();
                    if (isBlank(from)) {
                        reply(
                            session,
                            Message.of(
                                MessageType.ERROR,
                                "",
                                "HELLO first"
                            )
                        );
                        return;
                    }
                    if (!isBlank(msg.from()) && !from.equals(msg.from())) {
                        reply(
                            session,
                            Message.of(
                                MessageType.ERROR,
                                from,
                                "from does not match authenticated user"
                            )
                        );
                        return;
                    }
                } else {
                    from = msg.from();
                }

                // B2: validate first. A blank msgId would make unrelated messages look like duplicates.
                if (
                    isBlank(msg.msgId()) ||
                    isBlank(from) ||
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
                    hasPipe(from) ||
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
                // Note: nextSeq() runs before save(), so a duplicate resend consumes a seq
                // number and leaves a gap. That is acceptable: msg_id uniqueness is the
                // dedup key, and SYNC/replay only compares seq with ">".
                Message stored = new Message(
                    msg.msgId(),
                    MessageType.CHAT,
                    from,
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
                        Message.of(MessageType.ACK, from, msg.msgId())
                    );
                    return;
                }

                reply(
                    session,
                    Message.of(MessageType.ACK, from, msg.msgId())
                );

                Set<ClientSession> targets = new LinkedHashSet<>();
                targets.addAll(connections.findAllByUsername(msg.to()));
                targets.addAll(connections.findAllByUsername(from));
                targets.remove(session);
                targets.forEach(target -> reply(target, stored)); // send the STORED copy, it has the seq
            }
            case SYNC -> {
                // Auth mode: never trust the client-supplied from (history theft).
                String user = authService != null
                    ? session.username()
                    : msg.from();
                if (isBlank(user)) {
                    reply(
                        session,
                        Message.of(
                            MessageType.ERROR,
                            "",
                            authService != null
                                ? "HELLO first"
                                : "SYNC needs from"
                        )
                    );
                    return;
                }
                // B5: body = highest seq the client already has ("" or "0" = send everything).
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
                // Delivery reliability is driven by the server ACK to the sender;
                // clients do not need to send ACK frames back to the server.
            }
            case ERROR -> {
                /* clients should not send these; ignore */
            }
        }
    }

    private void reply(ClientSession target, Message message) {
        int chars = target.send(message);
        if (chars > 0) {
            metrics.messageSent(chars);
        }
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
