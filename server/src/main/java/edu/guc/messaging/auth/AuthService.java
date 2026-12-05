package edu.guc.messaging.auth;

import edu.guc.messaging.storage.UserRepository;
import java.util.Optional;

/**
 * Registration and login. OWNER: Member A.
 * TODO (A): hash passwords (PBKDF2 from the JDK, random salt, store "salt:hash" - never plain text);
 *           login returns a random token that is stored in the DB (UserRepository.saveToken);
 *           expose via POST /api/register and POST /api/login;
 *           the router must reject HELLO when usernameForToken() returns empty.
 */
public final class AuthService {

    @SuppressWarnings("unused")
    private final UserRepository users;

    public AuthService(UserRepository users) {
        this.users = users;
    }

    public void register(String username, String password) {
        throw new UnsupportedOperationException("TODO Member A");
    }

    /** @return a new login token if username/password are correct, otherwise empty */
    public Optional<String> login(String username, String password) {
        throw new UnsupportedOperationException("TODO Member A");
    }

    /** @return the username that owns this token, if the token is valid */
    public Optional<String> usernameForToken(String token) {
        throw new UnsupportedOperationException("TODO Member A");
    }
}
