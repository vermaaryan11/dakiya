package com.aryan.dakiya.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SignatureServiceTest {

    private final SignatureService signatures = new SignatureService();

    /**
     * The official test vector from the Standard Webhooks reference library
     * (standard-webhooks/libraries/python/tests/test_webhooks.py, test_sign_function).
     */
    @Test
    void matchesTheStandardWebhooksTestVector() {
        String signature = signatures.sign("whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw",
                "msg_p5jXN8AQM9LWM0D4loKWxJek", 1614265330L, "{\"test\": 2432232314}");
        assertThat(signature).isEqualTo("v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=");
    }

    @Test
    void changingOneCharacterOfTheBodyChangesTheSignature() {
        String a = signatures.sign("whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw", "msg_1", 1614265330L, "{\"test\": 1}");
        String b = signatures.sign("whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw", "msg_1", 1614265330L, "{\"test\": 2}");
        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void theTimestampIsPartOfTheSignature() {
        String a = signatures.sign("whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw", "msg_1", 1614265330L, "{}");
        String b = signatures.sign("whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw", "msg_1", 1614265331L, "{}");
        assertThat(a).isNotEqualTo(b);
    }
}
