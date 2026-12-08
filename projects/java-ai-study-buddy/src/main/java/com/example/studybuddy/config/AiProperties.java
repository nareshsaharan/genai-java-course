package com.example.studybuddy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Holds the AI settings from application.yml (everything under "ai:").
 * A record is an immutable data class: Java creates the constructor and getters for us.
 */
// Spring copies each ai.* setting into the matching record field.
@ConfigurationProperties(prefix = "ai")
public record AiProperties(
        boolean mockMode,          // from ai.mock-mode
        String model,              // from ai.model
        int maxOutputTokens,       // from ai.max-output-tokens
        long mockStreamDelayMs,    // from ai.mock-stream-delay-ms (pause between mock fragments)
        String baseUrl,            // from ai.base-url (OpenAI API address)
        int maxRetries,            // from ai.max-retries (SDK retries before any text arrives)
        int requestTimeoutSeconds, // from ai.request-timeout-seconds
        int cacheMaxEntries,       // from ai.cache-max-entries (cache size limit)
        int cacheTtlMinutes        // from ai.cache-ttl-minutes (how long a cached answer lives)
) {

    /**
     * Reads the OpenAI API key from the OPENAI_API_KEY environment variable only.
     * We never store the key in files, so it cannot be committed to Git by mistake.
     */
    public String apiKey() {
        // System.getenv returns null when the variable is not set.
        return System.getenv("OPENAI_API_KEY");
    }

    /** True when a non-blank API key is available. */
    public boolean hasApiKey() {
        String key = apiKey();
        // isBlank() also treats "   " as empty.
        return key != null && !key.isBlank();
    }
}
