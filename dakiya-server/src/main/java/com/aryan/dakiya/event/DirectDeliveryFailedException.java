package com.aryan.dakiya.event;

/** A receiver did not accept the message in the direct (Phase 3) version. Becomes 502. */
public class DirectDeliveryFailedException extends RuntimeException {

    public DirectDeliveryFailedException(String message) {
        super(message);
    }
}
