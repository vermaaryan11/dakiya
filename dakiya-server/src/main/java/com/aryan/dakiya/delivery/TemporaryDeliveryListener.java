package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.KafkaConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Temporary (Phase 4): only logs delivery IDs, to show they reach Kafka. Replaced in Phase 5. */
@Profile("worker")
@Component
public class TemporaryDeliveryListener {

    private static final Logger log = LoggerFactory.getLogger(TemporaryDeliveryListener.class);

    @KafkaListener(topics = KafkaConfig.DELIVERIES_TOPIC, groupId = "dakiya-workers")
    public void onDeliveryId(String deliveryId) {
        log.info("Received delivery ID {} from Kafka", deliveryId);
    }
}
