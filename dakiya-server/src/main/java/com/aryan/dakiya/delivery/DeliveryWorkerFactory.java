package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.security.SecretCipher;
import com.aryan.dakiya.security.SignatureService;
import org.springframework.stereotype.Component;

/** Builds a DeliveryWorker from the beans it needs. Used by the worker process and by tests. */
@Component
public class DeliveryWorkerFactory {

    private final DeliveryClaimService claims;
    private final DeliveryTargetLoader targets;
    private final WebhookSender sender;
    private final DeliveryResultService results;
    private final SecretCipher cipher;
    private final SignatureService signatures;
    private final DakiyaProperties properties;

    public DeliveryWorkerFactory(DeliveryClaimService claims, DeliveryTargetLoader targets, WebhookSender sender,
            DeliveryResultService results, SecretCipher cipher, SignatureService signatures,
            DakiyaProperties properties) {
        this.claims = claims;
        this.targets = targets;
        this.sender = sender;
        this.results = results;
        this.cipher = cipher;
        this.signatures = signatures;
        this.properties = properties;
    }

    public DeliveryWorker create() {
        return new DeliveryWorker(claims, targets, sender, results, cipher, signatures, properties);
    }
}
