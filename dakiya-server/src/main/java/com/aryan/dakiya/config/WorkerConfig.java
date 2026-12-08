package com.aryan.dakiya.config;

import com.aryan.dakiya.delivery.DeliveryPublisher;
import com.aryan.dakiya.delivery.DeliveryWorker;
import com.aryan.dakiya.delivery.DeliveryWorkerFactory;
import com.aryan.dakiya.delivery.LeaseSweepService;
import com.aryan.dakiya.delivery.PublishClaimService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Everything the "worker" process runs: the publisher, the sweeper and the delivery worker.
 *
 * <p>Fixed DELAY (not fixed rate): the next run starts after the previous one ENDS, so a slow
 * run never overlaps the next. The scheduler has 2 threads (spring.task.scheduling.pool.size)
 * so the publisher and the sweeper never wait for each other.
 */
@Configuration
@Profile("worker")
public class WorkerConfig implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(WorkerConfig.class);

    private final DakiyaProperties properties;
    private final PublishClaimService publishClaims;
    private final KafkaTemplate<String, String> kafka;
    private final LeaseSweepService sweeper;

    public WorkerConfig(DakiyaProperties properties, PublishClaimService publishClaims,
            KafkaTemplate<String, String> kafka, LeaseSweepService sweeper) {
        this.properties = properties;
        this.publishClaims = publishClaims;
        this.kafka = kafka;
        this.sweeper = sweeper;
    }

    @Bean
    DeliveryPublisher deliveryPublisher() {
        return new DeliveryPublisher(publishClaims, kafka, properties);
    }

    /** close() is the graceful stop: running HTTP calls get up to 10 seconds to finish. */
    @Bean(destroyMethod = "close")
    DeliveryWorker deliveryWorker(DeliveryWorkerFactory factory) {
        return factory.create();
    }

    /**
     * If handling a Kafka record throws (for example the database is down), try it 3 more
     * times one second apart, then log and move on. Moving on is safe: the row is still QUEUED
     * in PostgreSQL and the sweeper will make it PENDING again when its lease runs out.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler() {
        return new DefaultErrorHandler(new FixedBackOff(1000, 3));
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        DeliveryPublisher publisher = deliveryPublisher();
        registrar.addFixedDelayTask(publisher::publishOnce, properties.publisher().pollInterval());
        registrar.addFixedDelayTask(this::sweepSafely, properties.sweeper().interval());
    }

    private void sweepSafely() {
        try {
            int freed = sweeper.sweepOnce();
            if (freed > 0) {
                log.info("Sweeper freed {} deliveries with expired leases", freed);
            }
        } catch (Exception e) {
            log.error("Sweeper run failed; the next run will try again", e);
        }
    }
}
