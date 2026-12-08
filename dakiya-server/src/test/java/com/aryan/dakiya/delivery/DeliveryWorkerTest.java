package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.aryan.dakiya.ApiOnlyTestBase;
import com.aryan.dakiya.TestData;
import com.aryan.dakiya.TestReceiver;
import com.aryan.dakiya.security.SecretCipher;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The worker, driven by hand: we call onMessage as Kafka would. */
class DeliveryWorkerTest extends ApiOnlyTestBase {

    @Autowired
    DeliveryWorkerFactory workers;

    @Autowired
    SecretCipher cipher;

    TestReceiver receiver;
    DeliveryWorker worker;
    TestData data;
    UUID app;
    UUID endpoint;

    @BeforeEach
    void setUp() {
        receiver = TestReceiver.start();
        worker = workers.create();
        data = new TestData(jdbc);
        app = data.app();
        endpoint = data.endpoint(app, receiver.url("/hook"), cipher.encrypt(TestData.TEST_SECRET));
    }

    @AfterEach
    void tearDown() throws Exception {
        worker.close();
        receiver.close();
    }

    UUID queuedDelivery() {
        UUID id = data.pendingDelivery(app, endpoint);
        data.lease(id, "QUEUED", 60);
        return id;
    }

    String eventIdOf(UUID deliveryId) {
        return jdbc.sql("SELECT event_id::text FROM deliveries WHERE id = ?").param(deliveryId).query(String.class).single();
    }

    @Test
    void healthyReceiverMakesTheDeliveryDeliveredWithOneAttemptRow() throws Exception {
        UUID id = queuedDelivery();

        worker.onMessage(id.toString());

        await().atMost(Duration.ofSeconds(10)).until(() -> deliveryStatus(id).equals("DELIVERED"));
        var attempt = jdbc.sql("SELECT attempt_no, http_status, error FROM delivery_attempts WHERE delivery_id = ?")
                .param(id).query().singleRow();
        assertThat(attempt.get("attempt_no")).isEqualTo(1);
        assertThat(attempt.get("http_status")).isEqualTo(200);
        assertThat(attempt.get("error")).isNull();
        assertThat(receiver.received().getFirst().header("webhook-id")).isEqualTo(eventIdOf(id));
    }

    @Test
    void theSameKafkaMessageTwiceSendsOnlyOneHttpRequest() throws Exception {
        UUID id = queuedDelivery();

        worker.onMessage(id.toString());
        worker.onMessage(id.toString());

        await().atMost(Duration.ofSeconds(10)).until(() -> deliveryStatus(id).equals("DELIVERED"));
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(2)).until(() -> worker.inFlight() == 0);
        assertThat(receiver.received()).hasSize(1);
    }

    @Test
    void aMessageThatIsNotAnIdIsSkipped() throws Exception {
        worker.onMessage("not-a-uuid");
        assertThat(worker.inFlight()).isZero();
    }

    @Test
    void permitsAreReturnedAfterEveryAttempt() throws Exception {
        receiver.status(500);
        for (int i = 0; i < 5; i++) {
            worker.onMessage(queuedDelivery().toString());
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> worker.inFlight() == 0);
        assertThat(receiver.received()).hasSize(5);
    }
}
