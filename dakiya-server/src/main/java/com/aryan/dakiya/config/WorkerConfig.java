package com.aryan.dakiya.config;

import com.aryan.dakiya.delivery.DeliveryPublisher;
import com.aryan.dakiya.delivery.PublishClaimService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Background jobs of the "worker" process.
 *
 * <p>Fixed DELAY (not fixed rate): the next run starts poll-interval after the previous one
 * ENDS, so a slow run never overlaps with the next. The scheduler has 2 threads
 * (spring.task.scheduling.pool.size) so the publisher and the sweeper never wait for each other.
 */
@Configuration
@Profile("worker")
public class WorkerConfig implements SchedulingConfigurer {

    private final DakiyaProperties properties;
    private final PublishClaimService publishClaims;
    private final KafkaTemplate<String, String> kafka;

    public WorkerConfig(DakiyaProperties properties, PublishClaimService publishClaims,
            KafkaTemplate<String, String> kafka) {
        this.properties = properties;
        this.publishClaims = publishClaims;
        this.kafka = kafka;
    }

    @Bean
    DeliveryPublisher deliveryPublisher() {
        return new DeliveryPublisher(publishClaims, kafka, properties);
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        DeliveryPublisher publisher = deliveryPublisher();
        registrar.addFixedDelayTask(publisher::publishOnce, properties.publisher().pollInterval());
    }
}
