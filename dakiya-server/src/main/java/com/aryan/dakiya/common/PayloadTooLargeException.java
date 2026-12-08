package com.aryan.dakiya.common;

import java.io.IOException;

/** The request body is larger than we accept. Becomes 413. */
public class PayloadTooLargeException extends IOException {

    public PayloadTooLargeException(String message) {
        super(message);
    }
}
