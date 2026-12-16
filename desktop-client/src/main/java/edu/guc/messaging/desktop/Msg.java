package edu.guc.messaging.desktop;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

public class Msg {

    String msgId;
    String type;
    String from;
    String to;
    long seq;
    long timestamp;
    String body;

    static Msg create(String type, String from, String to, String body) {
        Msg m = new Msg();
        m.msgId = UUID.randomUUID().toString();
        m.type = type;
        m.from = from;
        m.to = to == null ? "" : to;
        m.seq = 0;
        m.timestamp = System.currentTimeMillis();
        m.body = body == null ? "" : body;
        return m;
    }

    String toCompact() {
        String b64 = Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8));
        return code(type) + "|" + msgId + "|" + from + "|" + to + "|" + seq + "|" + timestamp + "|" + b64;
    }

    static Msg fromCompact(String raw) {
        String[] f = raw.split("\\|", -1);
        if (f.length != 7) {
            throw new IllegalArgumentException("expected 7 fields, got " + f.length);
        }
        Msg m = new Msg();
        m.type = typeOf(f[0]);
        m.msgId = f[1];
        m.from = f[2];
        m.to = f[3];
        m.seq = Long.parseLong(f[4]);
        m.timestamp = Long.parseLong(f[5]);
        m.body = new String(Base64.getDecoder().decode(f[6]), StandardCharsets.UTF_8);
        return m;
    }

    private static String code(String type) {
        switch (type) {
            case "HELLO": return "H";
            case "CHAT": return "C";
            case "ACK": return "A";
            case "SYNC": return "S";
            case "PING": return "P";
            case "ERROR": return "E";
            default: throw new IllegalArgumentException("unknown type " + type);
        }
    }

    private static String typeOf(String code) {
        switch (code) {
            case "H": return "HELLO";
            case "C": return "CHAT";
            case "A": return "ACK";
            case "S": return "SYNC";
            case "P": return "PING";
            case "E": return "ERROR";
            default: throw new IllegalArgumentException("unknown type code " + code);
        }
    }
}
