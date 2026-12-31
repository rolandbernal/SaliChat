package com.example.chat.common;

import org.springframework.http.HttpStatus;

/**
 * Application exception carrying the HTTP status that should be returned to the client.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
