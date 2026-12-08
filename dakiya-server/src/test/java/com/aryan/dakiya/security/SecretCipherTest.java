package com.aryan.dakiya.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

    private final SecretCipher cipher = new SecretCipher(new byte[32]);

    @Test
    void encryptThenDecryptGivesOriginal() {
        String secret = "whsec_c2VjcmV0LXNlY3JldC1zZWNyZXQ=";
        assertThat(cipher.decrypt(cipher.encrypt(secret))).isEqualTo(secret);
    }

    @Test
    void sameTextEncryptsDifferentlyEachTime() {
        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"));
    }

    @Test
    void changedDataFailsToDecrypt() {
        byte[] stored = Base64.getDecoder().decode(cipher.encrypt("hello"));
        stored[stored.length - 1] ^= 1;
        String tampered = Base64.getEncoder().encodeToString(stored);
        assertThatThrownBy(() -> cipher.decrypt(tampered)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anotherKeyCannotDecrypt() {
        byte[] otherKey = new byte[32];
        otherKey[0] = 1;
        String stored = cipher.encrypt("hello");
        assertThatThrownBy(() -> new SecretCipher(otherKey).decrypt(stored)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongKeyLengthIsRefused() {
        assertThatThrownBy(() -> new SecretCipher(new byte[16])).isInstanceOf(IllegalArgumentException.class);
    }
}
