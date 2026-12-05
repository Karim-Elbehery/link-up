package edu.guc.messaging.protocol;

/** Thrown when a raw frame cannot be decoded into a valid Message. */
public class ProtocolException extends Exception {

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
