package com.aryan.dakiya.delivery;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * Decides how long to wait before the next attempt, or whether to give up.
 *
 * <p>A plain class with no Spring and no database, so it is easy to test.
 *
 * <p>Delays grow (1m, 5m, 30m, 2h, 8h by default): a receiver that is down usually needs
 * time, and hammering it does not help. JITTER moves each delay randomly by up to
 * +/- 20 percent, so thousands of deliveries that failed together do not all retry at the
 * same second (a "thundering herd").
 *
 * <p>Attempts are counted per CYCLE: a replay gives a DEAD delivery another full cycle
 * (max_attempts grows by attemptsPerCycle) without ever lowering attempt_count (rule R5).
 */
public final class RetryPolicy {

    private final List<Duration> delays;
    private final double jitter;
    private final RandomGenerator random;

    /** @param random pass a seeded generator in tests so results are predictable */
    public RetryPolicy(List<Duration> delays, double jitter, RandomGenerator random) {
        if (delays.isEmpty()) {
            throw new IllegalArgumentException("At least one retry delay is needed");
        }
        this.delays = List.copyOf(delays);
        this.jitter = jitter;
        this.random = random;
    }

    /** One first try plus one try after each delay. */
    public int attemptsPerCycle() {
        return delays.size() + 1;
    }

    /**
     * @param attemptCount attempts made so far (including the one that just failed)
     * @param maxAttempts  the delivery's current limit
     * @return the wait before the next attempt, or empty to give up (DEAD)
     */
    public Optional<Duration> nextDelay(int attemptCount, int maxAttempts) {
        if (attemptCount >= maxAttempts) {
            return Optional.empty();
        }
        int attemptInCycle = attemptCount - (maxAttempts - attemptsPerCycle());
        int index = Math.clamp(attemptInCycle - 1, 0, delays.size() - 1);
        double factor = 1 + jitter * (2 * random.nextDouble() - 1);
        return Optional.of(Duration.ofMillis(Math.round(delays.get(index).toMillis() * factor)));
    }
}
