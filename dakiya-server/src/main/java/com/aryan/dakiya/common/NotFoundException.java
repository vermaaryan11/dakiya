package com.aryan.dakiya.common;

/** Something does not exist, or belongs to another sender (we never say which). */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
