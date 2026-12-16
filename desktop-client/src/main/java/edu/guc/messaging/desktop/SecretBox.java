package edu.guc.messaging.desktop;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

import org.bouncycastle.crypto.engines.XSalsa20Engine;
import org.bouncycastle.crypto.macs.Poly1305;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.crypto.params.ParametersWithIV;

// Same as nacl.secretbox on the phones (XSalsa20 + Poly1305), using BouncyCastle.
// key = first 32 bytes of SHA-512(passphrase)
// body = base64(nonce 24 bytes + tag 16 bytes + ciphertext)
public class SecretBox {

    private static final SecureRandom random = new SecureRandom();

    public static byte[] keyFromPassphrase(String passphrase) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-512").digest(passphrase.getBytes(StandardCharsets.UTF_8));
            return Arrays.copyOf(hash, 32);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    public static String encryptText(String text, byte[] key) {
        byte[] nonce = new byte[24];
        random.nextBytes(nonce);
        byte[] msg = text.getBytes(StandardCharsets.UTF_8);

        XSalsa20Engine cipher = new XSalsa20Engine();
        cipher.init(true, new ParametersWithIV(new KeyParameter(key), nonce));
        byte[] polyKey = new byte[32];
        cipher.processBytes(new byte[32], 0, 32, polyKey, 0); // nacl uses the first 32 stream bytes as the mac key
        byte[] c = new byte[msg.length];
        cipher.processBytes(msg, 0, msg.length, c, 0);
        byte[] tag = mac(polyKey, c);

        byte[] all = new byte[24 + 16 + c.length];
        System.arraycopy(nonce, 0, all, 0, 24);
        System.arraycopy(tag, 0, all, 24, 16);
        System.arraycopy(c, 0, all, 40, c.length);
        return Base64.getEncoder().encodeToString(all);
    }

    public static String decryptText(String b64, byte[] key) {
        byte[] all;
        try {
            all = Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            return "[cannot decrypt]";
        }
        if (all.length < 40) return "[cannot decrypt]";
        byte[] nonce = Arrays.copyOfRange(all, 0, 24);
        byte[] tag = Arrays.copyOfRange(all, 24, 40);
        byte[] c = Arrays.copyOfRange(all, 40, all.length);

        XSalsa20Engine cipher = new XSalsa20Engine();
        cipher.init(false, new ParametersWithIV(new KeyParameter(key), nonce));
        byte[] polyKey = new byte[32];
        cipher.processBytes(new byte[32], 0, 32, polyKey, 0);
        if (!MessageDigest.isEqual(tag, mac(polyKey, c))) {
            return "[cannot decrypt]"; // wrong passphrase or the message was changed
        }
        byte[] plain = new byte[c.length];
        cipher.processBytes(c, 0, c.length, plain, 0);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static byte[] mac(byte[] polyKey, byte[] data) {
        Poly1305 poly = new Poly1305();
        poly.init(new KeyParameter(polyKey));
        poly.update(data, 0, data.length);
        byte[] tag = new byte[16];
        poly.doFinal(tag, 0);
        return tag;
    }
}
