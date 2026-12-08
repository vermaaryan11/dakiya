package com.aryan.dakiya.event;

import com.aryan.dakiya.delivery.SendResult;
import com.aryan.dakiya.delivery.WebhookSender;
import com.aryan.dakiya.endpoint.Endpoint;
import com.aryan.dakiya.endpoint.EndpointRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Calls every subscribed endpoint, one after another, WHILE THE SENDER WAITS.
 *
 * <p>Deliberately simple. Replaced in Phase 4.
 *
 * <p>Why it is bad: a slow receiver makes the sender slow; a receiver that is down makes the
 * message disappear (no retry); and every waiting request holds a server thread.
 */
@Profile("api")
@Service
public class DirectDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(DirectDeliveryService.class);

    private final EndpointRepository endpoints;
    private final WebhookSender sender;

    public DirectDeliveryService(EndpointRepository endpoints, WebhookSender sender) {
        this.endpoints = endpoints;
        this.sender = sender;
    }

    /** Throws DirectDeliveryFailedException (502) if any endpoint did not accept the message. */
    public void deliver(UUID applicationId, UUID eventId, String eventType, String body) {
        List<Endpoint> subscribed = endpoints.findSubscribed(applicationId, eventType);
        int failures = 0;
        for (Endpoint endpoint : subscribed) {
            SendResult result = sender.send(endpoint.getUrl(), body, Map.of("webhook-id", eventId.toString()));
            if (!result.success()) {
                failures++;
                log.info("Direct delivery of event {} to endpoint {} failed: {}", eventId, endpoint.getId(), result.error());
            }
        }
        if (failures > 0) {
            throw new DirectDeliveryFailedException(failures + " of " + subscribed.size() + " deliveries failed");
        }
    }
}
