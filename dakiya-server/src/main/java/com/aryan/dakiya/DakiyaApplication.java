package com.aryan.dakiya;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Starts Dakiya.
 *
 * <p>One jar, two roles: run it with the Spring profile "api" to accept events over HTTP,
 * or with "worker" to run the publisher, worker and sweeper. Keeping both in one jar means
 * one build and one set of tests, while the two roles can still be scaled and restarted
 * separately.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class DakiyaApplication {

    public static void main(String[] args) {
        SpringApplication.run(DakiyaApplication.class, args);
    }
}
