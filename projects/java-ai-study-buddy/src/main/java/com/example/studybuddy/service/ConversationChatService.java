package com.example.studybuddy.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.studybuddy.conversation.ConversationMessage;
import com.example.studybuddy.conversation.ConversationStorePort;
import com.example.studybuddy.exception.AiException;

/**
 * Chat WITH memory. The model itself remembers nothing between calls, so on every
 * question we send the earlier messages again, then save the new question + answer.
 */
@Service
public class ConversationChatService {

    private static final Logger log = LoggerFactory.getLogger(ConversationChatService.class);

    // Letters, digits, "-" and "_", 1 to 64 characters. Keeps IDs simple and safe to log.
    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final ConversationStorePort store;
    private final ChatStreamService chatStreamService;
    private final TutorOpenAiClient openAi;

    // IDs of conversations that are answering right now (the "active-request guard").
    // A concurrent Set: add() and remove() are safe from many threads at once.
    private final Set<String> activeConversations = ConcurrentHashMap.newKeySet();

    // Constructor injection.
    public ConversationChatService(ConversationStorePort store,
                                   ChatStreamService chatStreamService,
                                   TutorOpenAiClient openAi) {
        this.store = store;
        this.chatStreamService = chatStreamService;
        this.openAi = openAi;
    }

    /** GET /api/chat/conversation/stream: answer one question inside a conversation. */
    public SseEmitter stream(String conversationId, String question) {
        // 1. Validate the conversation ID and the question.
        String cleanQuestion;
        try {
            validateConversationId(conversationId);
            cleanQuestion = AiTutorService.validateQuestion(question);
        } catch (AiException e) {
            return chatStreamService.errorStream(e.getMessage());
        }

        // Guard: only ONE question at a time per conversation.
        // add() returns false if the ID is already in the set (a request is still running).
        if (!activeConversations.add(conversationId)) {
            log.info("Rejected overlapping request for conversation {}", conversationId);
            return chatStreamService.errorStream("Conversation '" + conversationId
                    + "' is still answering the previous question. Wait for it to finish, or press Stop first.");
        }

        try {
            // 2. Read a snapshot of the history (an immutable list: safe to use while others write).
            List<ConversationMessage> history = store.history(conversationId);

            // 3. Build the request context: history + the new question, added exactly once.
            List<ConversationMessage> context = new ArrayList<>(history);
            context.add(ConversationMessage.user(cleanQuestion));

            log.info("Conversation {}: sending {} earlier messages + 1 new question [mode={}]",
                    conversationId, history.size(), chatStreamService.currentMode());

            // 4-7. Stream the answer (LIVE: OpenAI gets all context items + separate instructions).
            return chatStreamService.streamAnswer(
                    () -> openAi.createConversationStreaming(context),
                    mockAnswer(conversationId, history),
                    // 8. Only after SUCCESSFUL completion: save question and answer together.
                    fullAnswer -> {
                        store.appendExchange(conversationId,
                                ConversationMessage.user(cleanQuestion),
                                ConversationMessage.assistant(fullAnswer));
                        log.info("Conversation {}: saved 1 question + 1 answer ({} messages now)",
                                conversationId, store.history(conversationId).size());
                    },
                    // Always release the guard: success, error or cancellation.
                    () -> activeConversations.remove(conversationId));
        } catch (RuntimeException e) {
            // Something failed before streaming started: release the guard, then rethrow.
            activeConversations.remove(conversationId);
            throw e;
        }
    }

    /** Read-only view of a conversation, for teaching and debugging. */
    public List<ConversationMessage> history(String conversationId) {
        validateConversationId(conversationId);
        return store.history(conversationId);
    }

    /**
     * Forget ONE conversation. Returns how many messages were removed.
     * Refused while that conversation is streaming: otherwise the running request
     * would save its question + answer AFTER the clear and "restore" old messages.
     */
    public int clear(String conversationId) {
        validateConversationId(conversationId);

        // Take the same guard a stream uses. If a stream holds it, refuse.
        if (!activeConversations.add(conversationId)) {
            log.info("Rejected clear for conversation {}: a stream is still running", conversationId);
            throw new AiException(HttpStatus.CONFLICT, "Conversation '" + conversationId
                    + "' is still answering a question. Wait for it to finish (or press Stop), then clear.");
        }
        try {
            int removed = store.clear(conversationId);
            log.info("Conversation {}: cleared {} messages", conversationId, removed);
            return removed;
        } finally {
            // Release the guard even if clearing failed.
            activeConversations.remove(conversationId);
        }
    }

    private void validateConversationId(String conversationId) {
        if (conversationId == null || !CONVERSATION_ID.matcher(conversationId).matches()) {
            throw new AiException(HttpStatus.BAD_REQUEST,
                    "conversationId must be 1-64 letters, digits, '-' or '_' (for example: s1).");
        }
    }

    /** MOCK mode: a simulated answer that PROVES the history arrived. No OpenAI call. */
    private String mockAnswer(String conversationId, List<ConversationMessage> history) {
        if (history.isEmpty()) {
            return "[SIMULATED - no AI was called] This is the start of conversation '"
                    + conversationId + "'. I have no earlier messages yet.";
        }
        String firstUserMessage = history.stream()
                .filter(m -> ConversationMessage.USER.equals(m.role()))
                .map(ConversationMessage::content)
                .findFirst()
                .orElse("");
        return "[SIMULATED - no AI was called] I can see " + history.size()
                + " earlier messages in conversation '" + conversationId + "'.\n"
                + "Your first message was: \"" + firstUserMessage + "\"\n"
                + "In LIVE mode the real model reads this history and answers properly.";
    }
}
