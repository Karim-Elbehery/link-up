package edu.guc.messaging.server;

import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.ProtocolCodec;
import io.javalin.websocket.WsContext;

/** One connected phone: its WebSocket, the protocol it speaks, and (after HELLO) its username. */
public final class ClientSession {

    private final WsContext ctx;
    private final ProtocolCodec codec;
    private volatile String username;

    public ClientSession(WsContext ctx, ProtocolCodec codec) {
        this.ctx = ctx;
        this.codec = codec;
    }

    public String id() {
        return ctx.sessionId();
    }

    public ProtocolCodec codec() {
        return codec;
    }

    public String username() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    /** Encodes with this session's protocol and sends. Returns the number of characters sent. */
    public int send(Message message) {
        String raw = codec.encode(message);
        // Only one thread may write to a WebSocket at a time.
        synchronized (this) {
            ctx.send(raw);
            return raw.length();
        }catch (Exception e){
            return 0;
        }
    }
}
