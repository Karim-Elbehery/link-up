package edu.guc.messaging.reliability;

import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import edu.guc.messaging.server.ClientSession;
import edu.guc.messaging.server.ConnectionManager;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides what to do with every decoded message. OWNER: Member B.
 *
 * The version below is only a walking skeleton (no persistence, no dedup).
 * Replace the TODOs to reach "no loss, no duplication, sync on reconnect".
 */
public final class MessageRouter {

    // B1: IDs of CHAT messages already processed. In-memory for now; B6 moves this into the DB.
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    private final ConnectionManager connections;
    private final MetricsRegistry metrics;

    public MessageRouter(
        ConnectionManager connections,
        MetricsRegistry metrics
    ) {
        this.connections = connections;
        this.metrics = metrics;
    }

    public void handle(ClientSession session, Message msg) {
        switch (msg.type()) {
            case PING -> session.send(
                // heartbeat: echo it back. Not counted in metrics.
                Message.of(MessageType.PING, msg.from(), "")
            );
            case HELLO -> {
                session.setUsername(msg.from());
                reply(
                    session,
                    Message.of(MessageType.ACK, msg.from(), msg.msgId())
                );
                // TODO (A+B): body = login token -> reject with ERROR if AuthService says invalid.
                // TODO (B): replay missed messages (same as SYNC with the client's last seq).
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

                // B1: atomic check-and-remember. add() returns false if the ID was already there.
                if (!seen.add(msg.msgId())) {
                    reply(
                        session,
                        Message.of(MessageType.ACK, msg.from(), msg.msgId())
                    );
                    return; // duplicate: ACK again so the sender stops retrying, deliver nothing
                }

                // TODO (B) 2. SEQUENCE   3. PERSIST (before the ACK)
                reply(
                    session,
                    Message.of(MessageType.ACK, msg.from(), msg.msgId())
                );

                Set<ClientSession> targets = new LinkedHashSet<>();
                targets.addAll(connections.findAllByUsername(msg.to()));
                targets.addAll(connections.findAllByUsername(msg.from()));
                targets.remove(session);
                targets.forEach(target -> reply(target, msg));
            }
            case SYNC -> {
                // TODO (B): body = last seq the client has; send everything newer from the DB.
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
}
