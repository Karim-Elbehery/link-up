package edu.guc.messaging.protocol;

/**
 * One application-layer protocol = one codec. It defines the rules/format for
 * turning a Message into text that travels over the wire, and back again.
 * The rest of the server only ever sees Message objects.
 */
public interface ProtocolCodec {
    /** Short name used in docs and the /stats page, e.g. "json". */
    String name();

    /** Message -> wire text. */
    String encode(Message message);

    /** Wire text -> Message. @throws ProtocolException if the frame is malformed */
    Message decode(String raw) throws ProtocolException;
}
