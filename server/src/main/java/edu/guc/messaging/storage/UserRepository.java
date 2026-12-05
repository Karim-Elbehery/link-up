package edu.guc.messaging.storage;

import java.util.Optional;

/** Users and login-token tables. OWNER: Member A. */
public final class UserRepository {

    @SuppressWarnings("unused")
    private final Database db;

    public UserRepository(Database db) {
        this.db = db;
    }

    /** TODO (A): INSERT a new user; fail if the username already exists. */
    public void create(String username, String passwordHash) {
        throw new UnsupportedOperationException("TODO Member A");
    }

    /** TODO (A): SELECT the stored password hash for this user, if any. */
    public Optional<String> findPasswordHash(String username) {
        throw new UnsupportedOperationException("TODO Member A");
    }

    /** TODO (A): INSERT into sessions. Tokens live in SQLite so they survive a server restart. */
    public void saveToken(String token, String username) {
        throw new UnsupportedOperationException("TODO Member A");
    }

    /** TODO (A): SELECT username FROM sessions WHERE token = ? */
    public Optional<String> findUsernameByToken(String token) {
        throw new UnsupportedOperationException("TODO Member A");
    }
}
