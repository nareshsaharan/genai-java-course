package com.example.studybuddy.dto;

/**
 * The JSON body the client sends to POST /api/ai/ask.
 * Example: {"question": "Explain a Java interface with a real-life example."}
 */
// Spring (Jackson) reads the "question" field from JSON into this record.
public record AskRequest(String question) {
}
