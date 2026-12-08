package com.aryan.dakiya.receiversim;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Checks a Standard Webhooks signature the way a real receiver (FoodApp) should.
 *
 * <ul>
 *   <li>recompute "v1," + base64(HMAC-SHA256(key, id + "." + timestamp + "." + body))</li>
 *   <li>compare in CONSTANT TIME, so timing does not leak how many characters matched</li>
 *   <li>refuse timestamps more than 5 minutes old or in the future, so a captured message
 *       cannot be replayed later</li>
 * </ul>
 */
public final class SignatureVerifier {

    static final long TOLERANCE_SECONDS = 5 * 60;

    private SignatureVerifier() {
    }

    public static boolean verify(String secret, String webhookId, String timestampHeader, String signatureHeader,
            String body, long nowSeconds) {
        if (webhookId == null || timestampHeader == null || signatureHeader == null) {
            return false;
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader.strip());
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(nowSeconds - timestamp) > TOLERANCE_SECONDS) {
            return false;
        }
        byte[] expected = expectedSignature(secret, webhookId, timestamp, body).getBytes(StandardCharsets.US_ASCII);
        // The header may hold several space-separated signatures (during secret rotation).
        boolean match = false;
        for (String candidate : signatureHeader.strip().split(" ")) {
            match |= MessageDigest.isEqual(expected, candidate.getBytes(StandardCharsets.US_ASCII));
        }
        return match;
    }

    static String expectedSignature(String secret, String webhookId, long timestamp, String body) {
        String base64Key = secret.startsWith("whsec_") ? secret.substring("whsec_".length()) : secret;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(base64Key), "HmacSHA256"));
            byte[] sig = mac.doFinal((webhookId + "." + timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return "v1," + Base64.getEncoder().encodeToString(sig);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
