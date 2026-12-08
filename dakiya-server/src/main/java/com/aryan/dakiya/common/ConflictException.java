package com.aryan.dakiya.common;

/** The request clashes with the current state, for example replaying a delivered message. */
public class ConflictException extends RuntimeException {

    public ConflictException(String message) {
        super(message);
    }
}
