package com.aryan.dakiya.receiversim;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * What the fake receiver has seen, and how it should behave now.
 *
 * <p>Many requests arrive at once, so everything is thread-safe: a ConcurrentHashMap of
 * hits per webhook-id and atomic counters. An ID counts as received only when the receiver
 * ACCEPTED it (a 503 in DOWN mode does not count).
 */
@Component
public class ReceiverState {

    /** The settings that /control changes. secret null = do not check signatures. */
    public record Control(Mode mode, long delayMs, String secret) {

        @Override
        public String toString() {
            return "Control[mode=" + mode + ", delayMs=" + delayMs + ", secret=" + (secret == null ? "none" : "set") + "]";
        }
    }

    /** rejected = messages refused because the signature or timestamp was wrong. */
    public record Stats(long totalHits, long uniqueIds, long repeats, long rejected) {
    }

    private final AtomicReference<Control> control = new AtomicReference<>(new Control(Mode.HEALTHY, 0, null));
    private final Map<String, AtomicLong> hitsById = new ConcurrentHashMap<>();
    private final AtomicLong totalHits = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();

    public Control control() {
        return control.get();
    }

    public void setControl(Control newControl) {
        control.set(newControl);
    }

    /** Records an accepted message. Returns how many times this ID has now been accepted. */
    public long recordAccepted(String webhookId) {
        totalHits.incrementAndGet();
        return hitsById.computeIfAbsent(webhookId, id -> new AtomicLong()).incrementAndGet();
    }

    public boolean seen(String webhookId) {
        return hitsById.containsKey(webhookId);
    }

    public Stats stats() {
        long total = totalHits.get();
        long unique = hitsById.size();
        return new Stats(total, unique, total - unique, rejected.get());
    }

    public List<String> receivedIds() {
        return List.copyOf(hitsById.keySet());
    }

    /** How many times each ID was accepted. */
    public Map<String, Long> hits() {
        Map<String, Long> copy = new java.util.HashMap<>();
        hitsById.forEach((id, n) -> copy.put(id, n.get()));
        return copy;
    }

    public void recordRejected() {
        rejected.incrementAndGet();
    }

    public void reset() {
        hitsById.clear();
        totalHits.set(0);
        rejected.set(0);
        control.set(new Control(Mode.HEALTHY, 0, null));
    }
}
