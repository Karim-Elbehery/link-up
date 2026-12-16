package edu.guc.messaging.auth;

import edu.guc.messaging.storage.UserRepository;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Registration and login. OWNER: Member A.
 *
 * Passwords are stored as PBKDF2("salt:hash"), never in plain text. A successful
 * login creates a random token stored in SQLite, so it survives a restart.
 */
public final class AuthService {

    private static final int SALT_BYTES = 16;
    private static final int TOKEN_BYTES = 24;
    private static final int ITERATIONS = 65536;
    private static final int KEY_LENGTH_BITS = 256;

    private final UserRepository users;
    private final SecureRandom random;

    public AuthService(UserRepository users) {
        this.users = users;
        this.random = new SecureRandom();
    }

    /**
     * @throws IllegalArgumentException for blank input
     * @throws edu.guc.messaging.storage.DuplicateUserException if the username exists
     */
    public void register(String username, String password) {
        if (
            username == null ||
            username.isBlank() ||
            username.indexOf('|') >= 0
        ) {
            throw new IllegalArgumentException("Invalid username");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Invalid password");
        }

        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);

        String hashBase64 = hashPassword(password, salt);
        String saltBase64 = Base64.getEncoder().encodeToString(salt);
        String stored = saltBase64 + ":" + hashBase64;

        users.create(username, stored);
    }

    /** @return a new login token if username/password are correct, otherwise empty */
    public Optional<String> login(String username, String password) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("Invalid username");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Invalid password");
        }

        Optional<String> found = users.findPasswordHash(username);
        if (found.isEmpty()) {
            return Optional.empty();
        }

        String[] parts = found.get().split(":", 2);
        if (parts.length != 2) {
            return Optional.empty();
        }

        byte[] salt;
        byte[] expectedHash;
        try {
            salt = Base64.getDecoder().decode(parts[0]);
            expectedHash = Base64.getDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) {
            // Corrupt stored hash: treat as failed login, never crash the request.
            return Optional.empty();
        }

        byte[] actualHash = Base64.getDecoder().decode(
            hashPassword(password, salt)
        );
        if (!MessageDigest.isEqual(expectedHash, actualHash)) {
            return Optional.empty();
        }

        byte[] tokenBytes = new byte[TOKEN_BYTES];
        random.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(tokenBytes);

        users.saveToken(token, username);
        return Optional.of(token);
    }

    /** @return the username that owns this token, if the token is valid */
    public Optional<String> usernameForToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return users.findUsernameByToken(token);
    }

    private String hashPassword(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(),
                salt,
                ITERATIONS,
                KEY_LENGTH_BITS
            );
            SecretKeyFactory factory = SecretKeyFactory.getInstance(
                "PBKDF2WithHmacSHA256"
            );
            byte[] hashBytes = factory.generateSecret(spec).getEncoded();
            spec.clearPassword();
            return Base64.getEncoder().encodeToString(hashBytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to hash password", e);
        }
    }
}
