package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.DakiyaProperties;
import org.springframework.stereotype.Component;

/** Builds a DeliveryWorker from the beans it needs. Used by the worker process and by tests. */
@Component
public class DeliveryWorkerFactory {

    private final DeliveryClaimService claims;
    private final DeliveryTargetLoader targets;
    private final WebhookSender sender;
    private final DeliveryResultService results;
    private final DakiyaProperties properties;

    public DeliveryWorkerFactory(DeliveryClaimService claims, DeliveryTargetLoader targets, WebhookSender sender,
            DeliveryResultService results, DakiyaProperties properties) {
        this.claims = claims;
        this.targets = targets;
        this.sender = sender;
        this.results = results;
        this.properties = properties;
    }

    public DeliveryWorker create() {
        return new DeliveryWorker(claims, targets, sender, results, properties);
    }
}
