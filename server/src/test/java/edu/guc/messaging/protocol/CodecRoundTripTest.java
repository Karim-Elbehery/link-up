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
    void compactEncodeRejectsPipeInUnescapedFields() {
        CompactCodec codec = new CompactCodec();
        assertThrows(IllegalArgumentException.class, () ->
            codec.encode(
                new Message("m1", MessageType.CHAT, "a|b", "sara", 1, 1, "hi")
            )
        );
        assertThrows(IllegalArgumentException.class, () ->
            codec.encode(
                new Message("m1", MessageType.CHAT, "ali", "s|ara", 1, 1, "hi")
            )
        );
        assertThrows(IllegalArgumentException.class, () ->
            codec.encode(
                new Message("m|1", MessageType.CHAT, "ali", "sara", 1, 1, "hi")
            )
        );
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

    @Test
    void compactRejectsTooManyFields() {
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("C|id|ali|sara|1|1||extra")
        );
    }

    @Test
    void compactRejectsEmptyFrame() {
        // "".split gives one field, so the count check catches it
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("")
        );
    }

    @Test
    void compactRejectsBadNumber() {
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("C|id|ali|sara|abc|1|")
        );
    }

    @Test
    void compactRejectsBadBase64() {
        assertThrows(ProtocolException.class, () ->
            new CompactCodec().decode("C|id|ali|sara|1|1|%%%not-base64")
        );
    }

    @Test
    void compactDecodesBlankFieldsButRouterMustReject() throws Exception {
        // The codec only checks the SHAPE of a frame, not whether fields are meaningful.
        // Blank 'to' decodes fine; rejecting it is MessageRouter's job (B2 validation).
        Message m = new CompactCodec().decode("C|id|ali||1|1|");
        assertEquals("", m.to());
    }

    @Test
    void jsonNullLiteralIsAProtocolError() {
        assertThrows(ProtocolException.class, () ->
            new JsonCodec().decode("null")
        );
    }

    @Test
    void jsonMissingFieldsBecomeEmptyStrings() throws Exception {
        Message m = new JsonCodec().decode("{\"type\":\"SYNC\"}");
        assertEquals("", m.from());
        assertEquals("", m.body());
    }

    @Test
    void sameFrameDecodesToTheSameMessageInBothProtocols() throws Exception {
        Message a = new JsonCodec().decode(
            "{\"msgId\":\"m1\",\"type\":\"CHAT\",\"from\":\"ali\",\"to\":\"sara\",\"seq\":5,\"timestamp\":99,\"body\":\"hi | \\\\n\"}"
        );
        Message b = new CompactCodec().decode(new CompactCodec().encode(a));
        assertEquals(a, b);
    }

    @Test
    void compactGoldenFrame() throws Exception {
        CompactCodec c = new CompactCodec();
        Message m = new Message(
            "m1",
            MessageType.CHAT,
            "ali",
            "sara",
            5,
            99,
            "a|b\n"
        );
        assertEquals("C|m1|ali|sara|5|99|YXxiCg==", c.encode(m));
        assertEquals(m, c.decode("C|m1|ali|sara|5|99|YXxiCg=="));
    }
}
