package com.example.studybuddy.dto;

/**
 * The JSON we send back from POST /api/ai/ask.
 * Fields that are not available (for example in mock mode) are null.
 */
public record AskResponse(
        String answer,      // the tutor's text answer
        String responseId,  // OpenAI's id for this response (null in mock mode)
        String model,       // the model that actually answered (null in mock mode)
        TokenUsage usage,   // how many tokens were used (null in mock mode)
        String mode         // "MOCK" or "LIVE"
) {

    /** Token counts reported by OpenAI. Tokens are small pieces of text. */
    public record TokenUsage(
            long inputTokens,   // tokens we sent (instructions + question)
            long outputTokens,  // tokens the model generated
            long totalTokens    // input + output
    ) {
    }
}
