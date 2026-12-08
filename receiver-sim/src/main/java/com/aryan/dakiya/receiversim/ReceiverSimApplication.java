package com.aryan.dakiya.receiversim;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * A fake webhook receiver that plays "FoodApp" in tests and demos.
 *
 * <p>Why it exists: to prove Dakiya loses nothing, we need a receiver we can make slow,
 * broken or forgetful on demand, and that counts exactly which message IDs it received.
 */
@SpringBootApplication
public class ReceiverSimApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReceiverSimApplication.class, args);
    }
}
