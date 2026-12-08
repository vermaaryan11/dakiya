package com.aryan.dakiya.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Signs webhooks the Standard Webhooks way (standardwebhooks.com), so a receiver can prove a
 * message really came from Dakiya and was not changed.
 *
 * <pre>
 *   key       = base64-decode(secret without "whsec_")
 *   text      = "{webhook-id}.{webhook-timestamp}.{body}"
 *   signature = "v1," + base64(HMAC-SHA256(key, text))
 * </pre>
 * HMAC is a "keyed hash": only someone with the secret can make a matching signature. The
 * timestamp is inside the signed text, so an attacker cannot replay an old message with a new
 * timestamp. We sign exactly the bytes that are sent.
 */
@Component
public class SignatureService {

    private static final String PREFIX = "whsec_";

    public String sign(String secret, String webhookId, long timestampSeconds, String body) {
        String base64Key = secret.startsWith(PREFIX) ? secret.substring(PREFIX.length()) : secret;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getDecoder().decode(base64Key), "HmacSHA256"));
            String text = webhookId + "." + timestampSeconds + "." + body;
            return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is always available in Java", e);
        }
    }
}
