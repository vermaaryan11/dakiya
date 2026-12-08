package com.aryan.dakiya.delivery;

/**
 * The outcome of ONE HTTP attempt.
 *
 * @param httpStatus the receiver's status code, or null if we got no answer
 * @param error      null on success; otherwise a short name such as TIMEOUT,
 *                   CONNECTION_FAILED, HTTP_503 or URL_BLOCKED
 * @param durationMs how long the attempt took
 */
public record SendResult(Integer httpStatus, String error, long durationMs) {

    public boolean success() {
        return error == null;
    }

    static SendResult ofStatus(int status, long durationMs) {
        boolean ok = status >= 200 && status < 300;
        return new SendResult(status, ok ? null : "HTTP_" + status, durationMs);
    }

    static SendResult ofError(String error, long durationMs) {
        return new SendResult(null, error, durationMs);
    }
}
