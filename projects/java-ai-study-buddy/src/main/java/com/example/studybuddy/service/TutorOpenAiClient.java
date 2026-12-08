package com.example.studybuddy.service;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.example.studybuddy.config.AiProperties;
import com.example.studybuddy.conversation.ConversationMessage;
import com.example.studybuddy.exception.AiException;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.http.StreamResponse;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import com.openai.errors.RateLimitException;
import com.openai.errors.UnauthorizedException;
import com.openai.models.ResponsesModel;
import com.openai.models.responses.EasyInputMessage;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseStreamEvent;

import jakarta.annotation.PreDestroy;

/**
 * The ONE place that talks to OpenAI. Both the normal endpoint and the streaming
 * endpoint use it, so they share the same client, model, instructions and limits.
 */
@Component
public class TutorOpenAiClient {

    private static final Logger log = LoggerFactory.getLogger(TutorOpenAiClient.class);

    // The "system prompt": tells the model HOW to behave for every question.
    public static final String TUTOR_INSTRUCTIONS =
            "You are a friendly Java tutor. Explain concepts in simple English "
            + "with one small example. Keep answers short.";

    private final AiProperties aiProperties;

    // Stays null in mock mode, so no real client is ever created there.
    private final OpenAIClient client;

    // Constructor injection of our settings.
    public TutorOpenAiClient(AiProperties aiProperties) {
        this.aiProperties = aiProperties;

        if (aiProperties.mockMode()) {
            this.client = null;
            log.info("AI mode: MOCK (no OpenAI calls will be made)");
            return;
        }
        // Live mode needs a key. Fail early with a clear message if it is missing.
        if (!aiProperties.hasApiKey()) {
            throw new IllegalStateException("ai.mock-mode is false but OPENAI_API_KEY is not set.");
        }
        this.client = OpenAIOkHttpClient.builder()
                .apiKey(aiProperties.apiKey())                // read from the environment only
                .baseUrl(aiProperties.baseUrl())              // normally https://api.openai.com/v1
                .maxRetries(aiProperties.maxRetries())        // bounded SDK retries
                .timeout(Duration.ofSeconds(aiProperties.requestTimeoutSeconds()))
                .build();
        log.info("AI mode: LIVE (model={}, maxRetries={}, timeout={}s)",
                aiProperties.model(), aiProperties.maxRetries(), aiProperties.requestTimeoutSeconds());
    }

    /** Normal (non-streaming) call: waits for the full answer. */
    public Response create(String question) {
        return requireClient().responses().create(buildParams(question));
    }

    /**
     * Streaming call: returns as soon as OpenAI starts answering.
     * The caller MUST close the returned StreamResponse (try-with-resources).
     */
    public StreamResponse<ResponseStreamEvent> createStreaming(String question) {
        return requireClient().responses().createStreaming(buildParams(question));
    }

    /**
     * Streaming call WITH memory: sends earlier messages plus the new question.
     * The caller MUST close the returned StreamResponse (try-with-resources).
     */
    public StreamResponse<ResponseStreamEvent> createConversationStreaming(List<ConversationMessage> messages) {
        // Convert OUR records into SDK input items: one item per message, in order.
        List<ResponseInputItem> inputItems = new ArrayList<>();
        for (ConversationMessage message : messages) {
            EasyInputMessage.Role role = ConversationMessage.ASSISTANT.equals(message.role())
                    ? EasyInputMessage.Role.ASSISTANT
                    : EasyInputMessage.Role.USER;
            inputItems.add(ResponseInputItem.ofEasyInputMessage(EasyInputMessage.builder()
                    .role(role)
                    .content(message.content())
                    .build()));
        }
        ResponseCreateParams params = ResponseCreateParams.builder()
                .model(aiProperties.model())
                .instructions(TUTOR_INSTRUCTIONS)   // system instructions: separate, never stored
                .inputOfResponse(inputItems)        // the conversation: user/assistant messages
                .maxOutputTokens((long) aiProperties.maxOutputTokens())
                .build();
        return requireClient().responses().createStreaming(params);
    }

    /** Same request for both endpoints: instructions + question + model + length limit. */
    private ResponseCreateParams buildParams(String question) {
        return ResponseCreateParams.builder()
                .model(aiProperties.model())
                .instructions(TUTOR_INSTRUCTIONS)
                .input(question)
                .maxOutputTokens((long) aiProperties.maxOutputTokens())
                .build();
    }

    private OpenAIClient requireClient() {
        if (client == null) {
            // Programming mistake guard: callers must check mock mode first.
            throw new IllegalStateException("OpenAI client is not available in mock mode.");
        }
        return client;
    }

    /**
     * Converts an SDK exception into a safe, friendly AiException.
     * We log only the status code, never the key or the full provider message.
     */
    public static AiException toSafeError(RuntimeException e) {
        if (e instanceof UnauthorizedException) {
            log.warn("OpenAI rejected the API key (401).");
            return new AiException(HttpStatus.BAD_GATEWAY,
                    "The AI service rejected our API key. Check OPENAI_API_KEY.");
        }
        if (e instanceof RateLimitException rateLimit) {
            // code() tells us WHY: "insufficient_quota" means no credit left.
            boolean noQuota = rateLimit.code().map("insufficient_quota"::equals).orElse(false);
            log.warn("OpenAI returned 429 ({}).", noQuota ? "insufficient_quota" : "rate limit");
            return new AiException(HttpStatus.TOO_MANY_REQUESTS, noQuota
                    ? "The OpenAI account has no credit left (quota exceeded). Check billing."
                    : "Too many requests to the AI service. Wait a moment and try again.");
        }
        if (e instanceof OpenAIServiceException service) {
            log.warn("OpenAI returned HTTP {} (code={}).", service.statusCode(), service.code().orElse("none"));
            return new AiException(HttpStatus.BAD_GATEWAY,
                    "The AI service returned an error (HTTP " + service.statusCode()
                    + "). Check the model name in OPENAI_MODEL.");
        }
        if (e instanceof OpenAIIoException) {
            // InterruptedIOException covers socket and call timeouts.
            boolean timedOut = e.getCause() instanceof InterruptedIOException;
            log.warn("OpenAI network problem: {}", timedOut ? "timeout" : e.getClass().getSimpleName());
            return new AiException(HttpStatus.SERVICE_UNAVAILABLE, timedOut
                    ? "The AI service took too long to respond (timeout). Try again."
                    : "Could not reach the AI service. Check your internet connection.");
        }
        log.error("Unexpected error while calling OpenAI", e);
        return new AiException(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong calling the AI service.");
    }

    /** ResponsesModel can hold the model name in one of three forms; return it as text. */
    public static String modelName(ResponsesModel model) {
        if (model.isString()) {
            return model.asString();
        }
        if (model.isChat()) {
            return model.asChat().asString();
        }
        if (model.isOnly()) {
            return model.asOnly().asString();
        }
        return null;
    }

    // Spring calls this on shutdown: release the client's connections and threads.
    @PreDestroy
    public void close() {
        if (client != null) {
            client.close();
        }
    }
}
