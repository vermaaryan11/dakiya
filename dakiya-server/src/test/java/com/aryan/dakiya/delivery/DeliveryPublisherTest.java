package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import com.aryan.dakiya.config.DakiyaProperties;
import com.aryan.dakiya.config.KafkaConfig;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;

/** The publisher, run by hand (no scheduler in the API-only context). */
class DeliveryPublisherTest extends ApiOnlyTestBase {

    @Autowired
    PublishClaimService claims;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    DakiyaProperties properties;

    @Value("${spring.kafka.bootstrap-servers}")
    String bootstrap;

    TestData data;
    UUID app;
    UUID endpoint;

    @BeforeEach
    void setUp() {
        data = new TestData(jdbc);
        app = data.app();
        endpoint = data.endpoint(app, "http://receiver-sim:9090/hook", "x");
        jdbc.sql("UPDATE deliveries SET status = 'DEAD' WHERE status IN ('PENDING','QUEUED','SENDING')").update();
    }

    @Test
    void theKafkaMessageArrivesAfterTheDatabaseShowsQueued() {
        UUID id = data.pendingDelivery(app, endpoint);
        AtomicReference<String> statusWhenReceived = new AtomicReference<>();

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class))) {
            consumer.subscribe(List.of(KafkaConfig.DELIVERIES_TOPIC));

            assertThat(new DeliveryPublisher(claims, kafka, properties).publishOnce()).isEqualTo(1);

            long deadline = System.currentTimeMillis() + 30_000;
            while (statusWhenReceived.get() == null && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (record.value().equals(id.toString())) {
                        assertThat(record.key()).isEqualTo(id.toString());
                        statusWhenReceived.set(deliveryStatus(id));
                    }
                }
            }
        }
        assertThat(statusWhenReceived.get()).isEqualTo("QUEUED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void ifSendingToKafkaFailsTheRowReturnsToPending() {
        UUID id = data.pendingDelivery(app, endpoint);
        KafkaTemplate<String, String> broken = mock(KafkaTemplate.class);
        when(broken.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        int published = new DeliveryPublisher(claims, broken, properties).publishOnce();

        assertThat(published).isZero();
        assertThat(deliveryStatus(id)).isEqualTo("PENDING");
        double dueIn = jdbc.sql("SELECT extract(epoch FROM next_attempt_at - now()) FROM deliveries WHERE id = ?")
                .param(id).query(Double.class).single();
        assertThat(dueIn).isBetween(3.0, 5.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anErrorThrownWhileSendingIsCaughtAndTheRowReturnsToPending() {
        UUID id = data.pendingDelivery(app, endpoint);
        KafkaTemplate<String, String> broken = mock(KafkaTemplate.class);
        when(broken.send(anyString(), anyString(), anyString())).thenThrow(new RuntimeException("metadata timeout"));

        new DeliveryPublisher(claims, broken, properties).publishOnce();

        assertThat(deliveryStatus(id)).isEqualTo("PENDING");
    }
}
