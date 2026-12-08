package com.aryan.dakiya.receiversim;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SignatureVerifierTest {

    // The official Standard Webhooks test vector.
    static final String SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";
    static final String ID = "msg_p5jXN8AQM9LWM0D4loKWxJek";
    static final long TS = 1614265330L;
    static final String BODY = "{\"test\": 2432232314}";
    static final String SIG = "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=";

    @Test
    void officialVectorMatches() {
        assertThat(SignatureVerifier.expectedSignature(SECRET, ID, TS, BODY)).isEqualTo(SIG);
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), SIG, BODY, TS)).isTrue();
    }

    @Test
    void anyChangeBreaksTheSignature() {
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), SIG, BODY + " ", TS)).isFalse();
        assertThat(SignatureVerifier.verify(SECRET, ID + "x", String.valueOf(TS), SIG, BODY, TS)).isFalse();
        assertThat(SignatureVerifier.verify("whsec_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", ID, String.valueOf(TS), SIG, BODY, TS))
                .isFalse();
    }

    @Test
    void oldOrFutureTimestampsAreRefused() {
        long fiveMinutes = SignatureVerifier.TOLERANCE_SECONDS;
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), SIG, BODY, TS + fiveMinutes)).isTrue();
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), SIG, BODY, TS + fiveMinutes + 1)).isFalse();
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), SIG, BODY, TS - fiveMinutes - 1)).isFalse();
    }

    @Test
    void oneMatchingSignatureAmongSeveralIsEnough() {
        String header = "v1,AAAA " + SIG;
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), header, BODY, TS)).isTrue();
    }

    @Test
    void missingOrBrokenHeadersAreRefused() {
        assertThat(SignatureVerifier.verify(SECRET, ID, null, SIG, BODY, TS)).isFalse();
        assertThat(SignatureVerifier.verify(SECRET, ID, "not-a-number", SIG, BODY, TS)).isFalse();
        assertThat(SignatureVerifier.verify(SECRET, ID, String.valueOf(TS), null, BODY, TS)).isFalse();
    }
}
