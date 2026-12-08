package com.aryan.dakiya.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApiKeyServiceTest {

    private final ApiKeyService service = new ApiKeyService();

    @Test
    void twoKeysDiffer() {
        assertThat(service.generate()).isNotEqualTo(service.generate());
    }

    @Test
    void keyHasPrefixAndEnoughRandomness() {
        String key = service.generate();
        assertThat(key).startsWith("dak_");
        assertThat(key.length()).isEqualTo(4 + 43); // 32 bytes in base64url without padding
    }

    @Test
    void hashIsStableAnd64Hex() {
        String key = service.generate();
        assertThat(service.hash(key)).isEqualTo(service.hash(key)).matches("[0-9a-f]{64}");
    }

    @Test
    void hashMatchesKnownSha256() {
        assertThat(service.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
