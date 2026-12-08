package com.aryan.dakiya.config;

import com.aryan.dakiya.delivery.RetryPolicy;
import java.util.Random;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Builds the retry policy from settings. java.util.Random is safe to share between threads. */
@Configuration
public class RetryConfig {

    @Bean
    RetryPolicy retryPolicy(DakiyaProperties properties) {
        return new RetryPolicy(properties.retry().delays(), properties.retry().jitter(), new Random());
    }
}
