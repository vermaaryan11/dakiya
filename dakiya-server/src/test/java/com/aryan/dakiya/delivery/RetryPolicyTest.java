package com.aryan.dakiya.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    static final List<Duration> DELAYS = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5),
            Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(8));

    final RetryPolicy policy = new RetryPolicy(DELAYS, 0.2, new Random(42));

    @Test
    void sixAttemptsPerCycle() {
        assertThat(policy.attemptsPerCycle()).isEqualTo(6);
    }

    @Test
    void eachDelayIsRightWithinTwentyPercent() {
        for (int run = 0; run < 1000; run++) {
            for (int attempt = 1; attempt <= 5; attempt++) {
                Duration expected = DELAYS.get(attempt - 1);
                Duration actual = policy.nextDelay(attempt, 6).orElseThrow();
                assertThat(actual.toMillis()).isBetween(Math.round(expected.toMillis() * 0.8),
                        Math.round(expected.toMillis() * 1.2));
            }
        }
    }

    @Test
    void jitterReallyVaries() {
        long first = policy.nextDelay(1, 6).orElseThrow().toMillis();
        boolean differs = false;
        for (int i = 0; i < 20 && !differs; i++) {
            differs = policy.nextDelay(1, 6).orElseThrow().toMillis() != first;
        }
        assertThat(differs).isTrue();
    }

    @Test
    void theSixthFailureGivesUp() {
        assertThat(policy.nextDelay(5, 6)).isPresent();
        assertThat(policy.nextDelay(6, 6)).isEmpty();
        assertThat(policy.nextDelay(7, 6)).isEmpty();
    }

    @Test
    void afterAReplayTheDelaysStartAgainFromTheFirst() {
        // Replay of a delivery that died after 6 attempts: max_attempts becomes 6 + 6 = 12.
        RetryPolicy exact = new RetryPolicy(DELAYS, 0.0, new Random(1));
        assertThat(exact.nextDelay(7, 12)).contains(Duration.ofMinutes(1));
        assertThat(exact.nextDelay(8, 12)).contains(Duration.ofMinutes(5));
        assertThat(exact.nextDelay(11, 12)).contains(Duration.ofHours(8));
        assertThat(exact.nextDelay(12, 12)).isEmpty();
    }

    @Test
    void zeroJitterGivesExactDelays() {
        RetryPolicy exact = new RetryPolicy(DELAYS, 0.0, new Random(1));
        assertThat(exact.nextDelay(1, 6)).contains(Duration.ofMinutes(1));
        assertThat(exact.nextDelay(5, 6)).contains(Duration.ofHours(8));
    }
}
