package io.github.iamkhs.traceboard.web;

import org.springframework.http.HttpStatus;

/**
 * Lightweight exception scoped to Traceboard endpoints.
 */
public class TraceboardApiException extends RuntimeException {

    private final HttpStatus status;

    public TraceboardApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
