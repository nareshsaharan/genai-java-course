package com.example.studybuddy.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import com.example.studybuddy.config.AiProperties;
import com.example.studybuddy.dto.AskResponse;
import com.example.studybuddy.exception.AiException;
import com.openai.errors.OpenAIException;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputMessage;
import com.openai.models.responses.ResponseUsage;

/**
 * Business logic for asking the Java tutor a question (non-streaming).
 * The controller handles HTTP; this class handles validation and the AI call.
 */
@Service
public class AiTutorService {

    // Longest question we accept, to protect cost and keep prompts small.
    private static final int MAX_QUESTION_LENGTH = 1000;

    // A fixed answer used in mock mode, clearly labelled as fake.
    private static final String MOCK_ANSWER =
            "[MOCK ANSWER - no AI was called] An interface is like a job contract: "
            + "it lists what must be done, not how. Example: interface Payable { double pay(); } "
            + "Both Employee and Freelancer can implement Payable in their own way.";

    private final AiProperties aiProperties;

    // Shared OpenAI access (same client, model and instructions as streaming).
    private final TutorOpenAiClient openAi;

    // Constructor injection: Spring passes in both beans.
    public AiTutorService(AiProperties aiProperties, TutorOpenAiClient openAi) {
        this.aiProperties = aiProperties;
        this.openAi = openAi;
    }

    /** Validates the question, then answers it in mock or live mode. */
    public AskResponse ask(String question) {
        // Step 1: reject bad input before spending any money.
        String cleanQuestion = validateQuestion(question);

        // Step 2: choose mock or live.
        if (aiProperties.mockMode()) {
            // No responseId, model or usage in mock mode, so those are null.
            return new AskResponse(MOCK_ANSWER, null, null, null, "MOCK");
        }
        return askOpenAi(cleanQuestion);
    }

    /**
     * Returns the trimmed question, or throws a 400 error with a helpful message.
     * public static so the streaming service can reuse the same rules.
     */
    public static String validateQuestion(String question) {
        if (question == null || question.isBlank()) {
            throw new AiException(HttpStatus.BAD_REQUEST, "Question must not be blank.");
        }
        // strip() removes spaces and new lines at both ends.
        String trimmed = question.strip();
        if (trimmed.length() > MAX_QUESTION_LENGTH) {
            throw new AiException(HttpStatus.BAD_REQUEST,
                    "Question is too long. Maximum is " + MAX_QUESTION_LENGTH + " characters.");
        }
        return trimmed;
    }

    /** Calls the OpenAI Responses API and converts the result into our DTO. */
    private AskResponse askOpenAi(String question) {
        Response response;
        try {
            // The real (paid) network call. The SDK retries a few times on 429/5xx.
            response = openAi.create(question);
        } catch (OpenAIException e) {
            // Turn any SDK error into a safe message (no keys, no internals).
            throw TutorOpenAiClient.toSafeError(e);
        }

        // Read the assistant's real text (NOT response.toString()).
        String answer = extractText(response);
        if (answer.isBlank()) {
            // Can happen when maxOutputTokens is used up before any text is written.
            throw new AiException(HttpStatus.BAD_GATEWAY,
                    "The AI returned no text. Try a shorter question or raise ai.max-output-tokens.");
        }

        // usage() is Optional: map it to our TokenUsage record, or null if missing.
        AskResponse.TokenUsage usage = response.usage()
                .map(this::toTokenUsage)
                .orElse(null);

        return new AskResponse(answer, response.id(),
                TutorOpenAiClient.modelName(response.model()), usage, "LIVE");
    }

    /**
     * A response contains a list of output items. We keep only "message" items,
     * then only their "output_text" parts, and join the text together.
     */
    private String extractText(Response response) {
        StringBuilder text = new StringBuilder();
        for (ResponseOutputItem item : response.output()) {
            // message() is empty for other item types (for example reasoning items).
            if (item.message().isEmpty()) {
                continue;
            }
            ResponseOutputMessage message = item.message().get();
            for (ResponseOutputMessage.Content part : message.content()) {
                // A part is either output text or a refusal.
                part.outputText().ifPresent(t -> text.append(t.text()));
                part.refusal().ifPresent(r -> text.append(r.refusal()));
            }
        }
        return text.toString().strip();
    }

    /** Copies OpenAI's usage numbers into our own small record. */
    private AskResponse.TokenUsage toTokenUsage(ResponseUsage usage) {
        return new AskResponse.TokenUsage(
                usage.inputTokens(), usage.outputTokens(), usage.totalTokens());
    }
}
