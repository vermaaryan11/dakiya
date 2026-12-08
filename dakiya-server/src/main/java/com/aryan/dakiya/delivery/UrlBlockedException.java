package com.aryan.dakiya.delivery;

import java.net.UnknownHostException;

/**
 * Thrown when a receiver's address is not allowed (for example a private network address).
 * It extends UnknownHostException so that HttpClient's DNS resolver can throw it.
 */
public class UrlBlockedException extends UnknownHostException {

    public UrlBlockedException(String message) {
        super(message);
    }
}
