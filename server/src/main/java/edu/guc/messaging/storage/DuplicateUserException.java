package edu.guc.messaging.storage;

/** Raised when a username is already registered; the HTTP layer maps it to 409. */
public final class DuplicateUserException extends RuntimeException {

    public DuplicateUserException(String message, Throwable cause) {
        super(message, cause);
    }
}
