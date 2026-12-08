package com.example.studybuddy.exception;

import org.springframework.http.HttpStatus;

/**
 * Our own exception with a safe, student-friendly message and an HTTP status.
 * The message is shown to the client, so it must never contain keys or internal details.
 */
public class AiException extends RuntimeException {

    // Which HTTP status code to return (400, 502, ...).
    private final HttpStatus status;

    public AiException(HttpStatus status, String safeMessage) {
        // Pass the message to RuntimeException so getMessage() returns it.
        super(safeMessage);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
