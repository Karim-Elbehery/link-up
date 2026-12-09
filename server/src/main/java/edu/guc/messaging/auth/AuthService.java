package edu.guc.messaging.auth;

import edu.guc.messaging.storage.UserRepository;
import java.util.Optional;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Registration and login. OWNER: Member A.
 * TODO (A): hash passwords (PBKDF2 from the JDK, random salt, store "salt:hash" - never plain text);
 *           login returns a random token that is stored in the DB (UserRepository.saveToken);
 *           expose via POST /api/register and POST /api/login;
 *           the router must reject HELLO when usernameForToken() returns empty.
 */
public final class AuthService {
    private static final int SALT_BYTES = 16;
    private static final int TOKEN_BYTES = 24;
    private static final int ITERATIONS = 65536;
    private static final int KEY_LENGTH_BITS = 256;

    @SuppressWarnings("unused")
    private final UserRepository users;
    private final SecureRandom random;
    

    
    public AuthService(UserRepository users) {
        this.users = users;
        this.random = new SecureRandom();
    }

    public void register(String username, String password) {
        if (username == null || username.isBlank()){
            throw new UnsupportedOperationException("Invalid Username");
        }
        if(password == null || password.isEmpty()){
            throw new UnsupportedOperationException("Invalid Password");
        }

        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);

        String hashBase64 = hashPassword(password, salt);
        String saltBase64 = Base64.getEncoder().encodeToString(salt);
        String stored = saltBase64 + ":" + hashBase64 ;
        
        users.create(username, stored);
    }

    /** @return a new login token if username/password are correct, otherwise empty */
    public Optional<String> login(String username, String password) {
        if (username == null || username.isBlank() ){
             throw new UnsupportedOperationException("Invalid username");        }
        if (password == null || password.isEmpty() ){
             throw new UnsupportedOperationException("Invalid Password");
        }
        Optional<String> found = users.findPasswordHash(username);
        if (found.isEmpty()){
            return Optional.empty();
        }

        String stored = found.get();
        String [] parts = stored.split(":", 2);
        if (parts.length != 2){
            return Optional.empty();
        }

        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expectedHash = Base64.getDecoder().decode(parts[1]);

        String actualHashBase64 = hashPassword(password, salt);
        byte[] actualHash = Base64.getDecoder().decode(actualHashBase64);

        boolean matches = MessageDigest.isEqual(expectedHash, actualHash);
        if (!matches){
            return Optional.empty();
        }
        byte[] tokenBytes = new byte[TOKEN_BYTES];
        random.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);

        users.saveToken(token, username);
        return Optional.of(token);
       
    }

    /** @return the username that owns this token, if the token is valid */
    public Optional<String> usernameForToken(String token) {
        if(token == null || token.isBlank()){
        throw new UnsupportedOperationException("Invalid token");}

        return users.findUsernameByToken(token);
    }
    private String hashPassword(String password, byte [] salt){
        try{
            PBEKeySpec spec = new PBEKeySpec(
                password.toCharArray(),
                salt, 
                ITERATIONS, 
                KEY_LENGTH_BITS
            );
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] hashBytes = factory.generateSecret(spec).getEncoded();
            spec.clearPassword();
            return Base64.getEncoder().encodeToString(hashBytes);
        }
        catch (GeneralSecurityException e){
            throw new UnsupportedOperationException("Failed to hash password", e);
        }
    }
}
