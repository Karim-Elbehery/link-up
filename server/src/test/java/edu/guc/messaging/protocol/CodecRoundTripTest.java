package edu.guc.messaging.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class CodecRoundTripTest {

    private final Message sample = new Message(
        "id-1",
        MessageType.CHAT,
        "ali",
        "sara",
        7,
        1760000000000L,
        "hello | world \u00e9\u00e8"
    );

    @Test
    void jsonRoundTrip() throws Exception {
        JsonCodec codec = new JsonCodec();
        assertEquals(sample, codec.decode(codec.encode(sample)));
    }

    @Test
    void compactRoundTrip() throws Exception {
        CompactCodec codec = new CompactCodec();
        assertEquals(sample, codec.decode(codec.encode(sample)));
    }

    /** The grader's special-character test: Arabic, quotes, braces, pipe, backslash, literal \n and \t, real newline. */
    @Test
    void specialCharactersSurviveBothProtocols() throws Exception {
        String body =
            "\u0645\u0631\u062d\u0628\u0627 \"quoted\" {braces} a|b \\ backslash " +
            "literal \\n and \\t typed\nsecond line\tafter a real tab";
        Message m = new Message(
            "id-2",
            MessageType.CHAT,
            "ali",
            "sara",
            1,
            1L,
            body
        );
        for (ProtocolCodec codec : List.of(
            new JsonCodec(),
            new CompactCodec()
        )) {
            assertEquals(m, codec.decode(codec.encode(m)), codec.name());
        }
    }

    @Test
    void compactRejectsWrongFieldCount() {
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("C|only|three")
        );
    }

    @Test
    void compactRejectsUnknownTypeCode() {
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("Z|a|b|c|1|1|")
        );
    }

    @Test
    void jsonRejectsGarbage() {
        assertThrows(ProtocolException.class, () ->
            new JsonCodec().decode("not json")
        );
    }
}
