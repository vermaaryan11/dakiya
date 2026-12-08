package com.aryan.dakiya.delivery;

import com.aryan.dakiya.config.DakiyaProperties;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes delivery IDs from Kafka and sends the webhooks.
 *
 * <p>For each Kafka record:
 * <ol>
 *   <li>Take one permit from a Semaphore (max-in-flight). If none is free, WAIT. Waiting here
 *       slows down how fast we read Kafka: this is BACKPRESSURE, and it stops the worker from
 *       starting more HTTP calls than it can handle.</li>
 *   <li>Claim the delivery (QUEUED -> SENDING). Not claimed: give the permit back and skip.</li>
 *   <li>Start the HTTP call on a virtual thread and return at once. Kafka's offset is then
 *       committed. That is safe because PostgreSQL holds the claim, and if we crash the
 *       sweeper takes the delivery back when the lease runs out.</li>
 *   <li>On the virtual thread: load, send, save the result, and ALWAYS give the permit back.</li>
 * </ol>
 */
public class DeliveryWorker implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    static final long GRACEFUL_STOP_SECONDS = 10;

    private final DeliveryClaimService claims;
    private final DeliveryTargetLoader targets;
    private final WebhookSender sender;
    private final DeliveryResultService results;
    private final DakiyaProperties properties;
    private final Semaphore permits;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean stopping;

    public DeliveryWorker(DeliveryClaimService claims, DeliveryTargetLoader targets, WebhookSender sender,
            DeliveryResultService results, DakiyaProperties properties) {
        this.claims = claims;
        this.targets = targets;
        this.sender = sender;
        this.results = results;
        this.properties = properties;
        this.permits = new Semaphore(properties.worker().maxInFlight());
    }

    /** Called by the Kafka listener for each record. */
    public void onMessage(String value) throws InterruptedException {
        UUID deliveryId;
        try {
            deliveryId = UUID.fromString(value.strip());
        } catch (RuntimeException e) {
            log.warn("Skipping a Kafka message that is not a delivery ID");
            return;
        }
        acquirePermit();
        boolean handedOver = false;
        try {
            Optional<DeliveryClaimService.Claim> claim = claims.claim(deliveryId, properties.lease().sending());
            if (claim.isEmpty()) {
                return; // someone else has it, or an old repeat of this message
            }
            executor.execute(() -> {
                try {
                    attempt(claim.get());
                } finally {
                    permits.release();
                }
            });
            handedOver = true;
        } finally {
            if (!handedOver) {
                permits.release();
            }
        }
    }

    /** One HTTP attempt. Any error leaves the row SENDING; the sweeper recovers it later. */
    private void attempt(DeliveryClaimService.Claim claim) {
        try {
            DeliveryTargetLoader.Target target = targets.load(claim.eventId(), claim.endpointId());
            SendResult result = sender.send(target.url(), target.body(), headers(claim));
            results.save(claim.deliveryId(), claim.attemptNo(), claim.maxAttempts(), claim.claimedAt(), result);
        } catch (Exception e) {
            log.error("Attempt {} of delivery {} failed unexpectedly; the sweeper will retry it",
                    claim.attemptNo(), claim.deliveryId(), e);
        }
    }

    private Map<String, String> headers(DeliveryClaimService.Claim claim) {
        return Map.of("webhook-id", claim.eventId().toString());
    }

    /** Waits for a free permit, but gives up if the worker is stopping. */
    private void acquirePermit() throws InterruptedException {
        while (!permits.tryAcquire(1, TimeUnit.SECONDS)) {
            if (stopping) {
                throw new IllegalStateException("Worker is stopping; message left for redelivery");
            }
        }
    }

    public int inFlight() {
        return properties.worker().maxInFlight() - permits.availablePermits();
    }

    /**
     * Graceful stop: Kafka listeners are already stopped by the time Spring calls this. We let
     * running HTTP calls finish for up to 10 seconds. Anything still running stays SENDING and
     * the sweeper recovers it after its lease.
     */
    @Override
    public void close() throws InterruptedException {
        stopping = true;
        executor.shutdown();
        if (!executor.awaitTermination(GRACEFUL_STOP_SECONDS, TimeUnit.SECONDS)) {
            log.warn("{} deliveries still running at shutdown; leases will expire and the sweeper will retry them",
                    inFlight());
            executor.shutdownNow();
        }
    }
}
