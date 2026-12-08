package com.aryan.dakiya.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Creates the Kafka topic that carries delivery IDs.
 *
 * <p>Automatic topic creation is OFF in the broker, so a typo in a topic name fails loudly
 * instead of silently creating a new, empty topic. Spring's KafkaAdmin creates this topic at
 * start-up if it is missing.
 */
@Configuration
public class KafkaConfig {

    /** Carries only delivery IDs (rule R2). Key = value = delivery ID. */
    public static final String DELIVERIES_TOPIC = "dakiya.deliveries";

    @Bean
    NewTopic deliveriesTopic() {
        return TopicBuilder.name(DELIVERIES_TOPIC).partitions(6).replicas(1).build();
    }
}
