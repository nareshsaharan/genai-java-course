package com.example.studybuddy.controller;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import com.example.studybuddy.exception.AiException;

/**
 * Turns exceptions into simple JSON errors like {"error": "..."}.
 * Clients see a helpful message; stack traces and keys stay on the server.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    // Our own exceptions already carry a safe message and a status code.
    @ExceptionHandler(AiException.class)
    public ResponseEntity<Map<String, String>> handleAi(AiException e) {
        return ResponseEntity.status(e.getStatus()).body(Map.of("error", e.getMessage()));
    }

    // Missing or broken JSON body, for example forgetting a quote.
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleBadJson(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest()
                .body(Map.of("error", "Request body must be JSON like {\"question\": \"...\"}."));
    }

    // The browser closed a streaming connection. Nobody is listening, so send nothing.
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClientGone(AsyncRequestNotUsableException e) {
        log.debug("Client disconnected during streaming.");
    }

    // Anything unexpected: log it for us, show a generic message to the client.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleOther(Exception e) {
        // Spring's own web errors (404 wrong URL, 405 wrong method) keep their real status.
        if (e instanceof ErrorResponse springError) {
            return ResponseEntity.status(springError.getStatusCode())
                    .body(Map.of("error", "Request failed: HTTP " + springError.getStatusCode().value()));
        }
        log.error("Unexpected error", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Something went wrong. Please try again."));
    }
}
