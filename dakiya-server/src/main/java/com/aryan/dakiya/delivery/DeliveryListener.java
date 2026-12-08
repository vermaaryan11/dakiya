package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.KafkaConfig;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Reads delivery IDs from Kafka: group "dakiya-workers", 3 threads, offsets committed after
 * each record (ack-mode record, automatic commit off; see application.yml).
 */
@Profile("worker")
@Component
public class DeliveryListener {

    private final DeliveryWorker worker;

    public DeliveryListener(DeliveryWorker worker) {
        this.worker = worker;
    }

    @KafkaListener(topics = KafkaConfig.DELIVERIES_TOPIC, groupId = "dakiya-workers", concurrency = "3")
    public void onDeliveryId(String deliveryId) throws InterruptedException {
        worker.onMessage(deliveryId);
    }
}
