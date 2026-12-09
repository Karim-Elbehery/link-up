package edu.guc.messaging.reliability;

import edu.guc.messaging.auth.AuthService;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import edu.guc.messaging.server.ClientSession;
import edu.guc.messaging.server.ConnectionManager;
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

    private final ConnectionManager connections;
    private final MetricsRegistry metrics;
    private final AuthService authService;

    public MessageRouter(
        ConnectionManager connections,
        MetricsRegistry metrics
    ) {
        this.connections = connections;
        this.metrics = metrics;
    }
    public void setAuthorService(AuthService authService){
        this.authService = authService;
    }
    public void handle(ClientSession session, Message msg) {
        switch (msg.type()) {
            case PING -> session.send( // heartbeat: echo it back. Not counted in metrics.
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
                // TODO (B): replay missed messages (same as SYNC with the client's last seq).
            }
            case CHAT -> {
                // TODO (B) 1. DEDUP: if msg.msgId() was already processed, ACK again and stop.
                // TODO (B) 2. SEQUENCE: assign the next GLOBAL seq number (repository.nextSeq()).
                // TODO (B) 3. PERSIST: save to MessageRepository BEFORE acknowledging.
                reply(
                    session,
                    Message.of(MessageType.ACK, msg.from(), msg.msgId())
                );
                // 4. DELIVER to every device of the recipient AND the sender's other devices.
                //    Offline users get it later through SYNC (needs step 3).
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
}
