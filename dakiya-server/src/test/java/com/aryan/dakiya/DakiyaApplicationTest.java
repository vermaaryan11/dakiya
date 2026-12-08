package com.aryan.dakiya;

import static org.assertj.core.api.Assertions.assertThat;

import com.aryan.dakiya.config.DakiyaProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class DakiyaApplicationTest extends IntegrationTestBase {

    @Autowired
    DakiyaProperties properties;

    @Test
    void applicationStartsAndReadsSettings() {
        assertThat(properties.publisher().batchSize()).isEqualTo(200);
        assertThat(properties.retry().delays()).hasSize(5);
        assertThat(properties.retry().attemptsPerCycle()).isEqualTo(6);
        assertThat(properties.lease().sending()).isEqualTo(Duration.ofSeconds(30));
    }
}
