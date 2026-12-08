package com.aryan.dakiya.common;

/** The request is invalid in a way bean validation cannot express. */
public class BadRequestException extends RuntimeException {

    public BadRequestException(String message) {
        super(message);
    }
}
