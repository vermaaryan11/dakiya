package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.config.KafkaConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Moves due deliveries from PostgreSQL (the outbox) to Kafka.
 *
 * <p>Each run: (a) claim due rows and mark them QUEUED, (b) COMMIT, (c) send the IDs to
 * Kafka and wait for confirmations, (d) give back any that Kafka did not confirm.
 *
 * <p>Why commit BEFORE sending (rule R3): if we sent first, a fast worker could read the ID
 * before our commit, still see PENDING, and skip the delivery.
 *
 * <p>Crash safety: if we crash after (b) but before (c), rows stay QUEUED until their lease
 * runs out; the sweeper then makes them PENDING again. Nothing is lost.
 */
public class DeliveryPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeliveryPublisher.class);
    static final Duration RETRY_AFTER_KAFKA_FAILURE = Duration.ofSeconds(5);

    private final PublishClaimService claims;
    private final KafkaTemplate<String, String> kafka;
    private final DakiyaProperties properties;

    public DeliveryPublisher(PublishClaimService claims, KafkaTemplate<String, String> kafka,
            DakiyaProperties properties) {
        this.claims = claims;
        this.kafka = kafka;
        this.properties = properties;
    }

    /** One run. Never throws: an error is logged and the next run tries again. */
    public int publishOnce() {
        try {
            List<UUID> ids = claims.claimDue(properties.publisher().batchSize(),
                    properties.publisher().perEndpointWindow(), properties.lease().queued());
            if (ids.isEmpty()) {
                return 0;
            }
            List<UUID> failed = sendAll(ids);
            if (!failed.isEmpty()) {
                log.warn("Kafka did not confirm {} of {} deliveries; returning them to PENDING", failed.size(), ids.size());
                claims.returnToPending(failed, RETRY_AFTER_KAFKA_FAILURE);
            }
            return ids.size() - failed.size();
        } catch (Exception e) {
            log.error("Publisher run failed; the next run will try again", e);
            return 0;
        }
    }

    /** Sends every ID, then waits for every confirmation. Returns the IDs that failed. */
    private List<UUID> sendAll(List<UUID> ids) {
        Map<UUID, CompletableFuture<?>> pending = new LinkedHashMap<>();
        List<UUID> failed = new ArrayList<>();
        for (UUID id : ids) {
            try {
                pending.put(id, kafka.send(KafkaConfig.DELIVERIES_TOPIC, id.toString(), id.toString()));
            } catch (Exception e) {
                failed.add(id);
            }
        }
        for (Map.Entry<UUID, CompletableFuture<?>> entry : pending.entrySet()) {
            try {
                entry.getValue().get(15, TimeUnit.SECONDS);
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                failed.add(entry.getKey());
            }
        }
        return failed;
    }
}
