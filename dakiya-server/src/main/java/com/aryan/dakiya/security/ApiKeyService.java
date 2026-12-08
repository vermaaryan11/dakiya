package com.aryan.dakiya.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/**
 * Makes API keys and turns them into the hash we store.
 *
 * <p>A key is "dak_" + 32 secure random bytes. We store only SHA-256(key).
 *
 * <p>Why plain SHA-256 is fine here but NOT for passwords: people choose weak passwords, so
 * an attacker with the hash can try millions of guesses per second; slow hashes such as
 * bcrypt exist to stop that. Our key is 256 random bits chosen by the computer, so there is
 * nothing to guess: even trillions of tries per second would never find it. A fast hash also
 * keeps every API call quick, because we hash the key on every request.
 */
@Component
public class ApiKeyService {

    private static final String PREFIX = "dak_";
    private final SecureRandom random = new SecureRandom();

    /** A new random API key. Show it to the user once; never store it. */
    public String generate() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** SHA-256 of the key as 64 lowercase hex characters. */
    public String hash(String apiKey) {
        return sha256Hex(apiKey);
    }

    /** SHA-256 of any text as 64 lowercase hex characters. */
    public static String sha256(String text) {
        return sha256Hex(text);
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available in Java", e);
        }
    }
}
