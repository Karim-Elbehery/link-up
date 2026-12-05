package edu.guc.messaging.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * PROTOCOL A - JSON over WebSocket (endpoint /ws/json).
 * Human-readable and easy to debug. Example frame:
 * {"msgId":"...","type":"CHAT","from":"ali","to":"sara","seq":0,"timestamp":1760000000000,"body":"hi"}
 */
public final class JsonCodec implements ProtocolCodec {

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String name() {
        return "json";
    }

    @Override
    public String encode(Message message) {
        try {
            return mapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot encode message", e);
        }
    }

    @Override
    public Message decode(String raw) throws ProtocolException {
        try {
            Message m = mapper.readValue(raw, Message.class);
            if (m.type() == null) throw new ProtocolException("Missing 'type'");
            return m;
        } catch (JsonProcessingException e) {
            throw new ProtocolException("Invalid JSON frame", e);
        }
    }
}
