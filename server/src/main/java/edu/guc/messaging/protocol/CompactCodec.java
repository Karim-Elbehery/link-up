package edu.guc.messaging.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * PROTOCOL B - compact positional text protocol over WebSocket (endpoint /ws/compact).
 * Seven fields separated by '|'. The type is ONE LETTER, the body is Base64 (UTF-8) so it can
 * contain any character, including '|' and newlines:
 *
 *   T|msgId|from|to|seq|timestamp|base64(body)
 *
 *   T = H(ello) C(hat) A(ck) S(ync) P(ing) E(rror)
 *
 * How it differs from Protocol A (JSON): positional fields instead of named keys, letter type codes,
 * Base64 body instead of JSON escaping, strict field count. Smaller on the wire.
 * TODO (Member B): document the grammar + error cases in docs/PROTOCOLS.md, measure frame size vs JSON.
 */
public final class CompactCodec implements ProtocolCodec {

    private static final String SEP = "|";
    private static final int FIELD_COUNT = 7;

    @Override
    public String name() {
        return "compact";
    }

    @Override
    public String encode(Message m) {
        return String.join(
            SEP,
            code(m.type()),
            nz(m.msgId()),
            nz(m.from()),
            nz(m.to()),
            Long.toString(m.seq()),
            Long.toString(m.timestamp()),
            Base64.getEncoder().encodeToString(
                nz(m.body()).getBytes(StandardCharsets.UTF_8)
            )
        );
    }

    @Override
    public Message decode(String raw) throws ProtocolException {
        String[] f = raw.split("\\|", -1);
        if (f.length != FIELD_COUNT) {
            throw new ProtocolException(
                "Expected " + FIELD_COUNT + " fields but got " + f.length
            );
        }
        MessageType type = switch (f[0]) {
            case "H" -> MessageType.HELLO;
            case "C" -> MessageType.CHAT;
            case "A" -> MessageType.ACK;
            case "S" -> MessageType.SYNC;
            case "P" -> MessageType.PING;
            case "E" -> MessageType.ERROR;
            default -> throw new ProtocolException(
                "Unknown type code: " + f[0]
            );
        };
        try {
            return new Message(
                f[1],
                type,
                f[2],
                f[3],
                Long.parseLong(f[4]),
                Long.parseLong(f[5]),
                new String(
                    Base64.getDecoder().decode(f[6]),
                    StandardCharsets.UTF_8
                )
            );
        } catch (IllegalArgumentException e) {
            // bad number or Base64
            throw new ProtocolException("Malformed compact frame", e);
        }
    }

    private static String code(MessageType t) {
        return switch (t) {
            case HELLO -> "H";
            case CHAT -> "C";
            case ACK -> "A";
            case SYNC -> "S";
            case PING -> "P";
            case ERROR -> "E";
        };
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
