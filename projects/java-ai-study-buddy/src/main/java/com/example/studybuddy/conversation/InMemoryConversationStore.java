package com.example.studybuddy.conversation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * Keeps conversations in memory (they are lost when the app restarts).
 *
 * Thread safety: ConcurrentHashMap only protects the MAP (adding/replacing entries).
 * It does NOT protect an ArrayList stored inside it: two threads calling list.add(...)
 * at the same time could corrupt it. So we never change a stored list. We store
 * IMMUTABLE lists and replace the whole list atomically with compute(...).
 */
@Component
public class InMemoryConversationStore implements ConversationStorePort {

    // Keep only the most recent messages, so prompts (and costs) do not grow forever.
    private static final int MAX_MESSAGES_PER_CONVERSATION = 20;

    // conversationId -> immutable list of messages
    private final Map<String, List<ConversationMessage>> conversations = new ConcurrentHashMap<>();

    @Override
    public List<ConversationMessage> history(String conversationId) {
        // The stored list is immutable, so it is safe to hand out as a snapshot.
        return conversations.getOrDefault(conversationId, List.of());
    }

    @Override
    public void appendExchange(String conversationId, ConversationMessage user, ConversationMessage assistant) {
        // compute(...) runs atomically for this key: no other thread can replace the list meanwhile.
        conversations.compute(conversationId, (id, oldMessages) -> {
            List<ConversationMessage> updated = new ArrayList<>();
            if (oldMessages != null) {
                updated.addAll(oldMessages);
            }
            updated.add(user);       // the question...
            updated.add(assistant);  // ...and its answer, always together

            // Drop the oldest messages if the conversation is too long.
            int extra = updated.size() - MAX_MESSAGES_PER_CONVERSATION;
            if (extra > 0) {
                updated = updated.subList(extra, updated.size());
            }
            // List.copyOf makes an immutable copy that nobody can modify later.
            return List.copyOf(updated);
        });
    }

    @Override
    public int clear(String conversationId) {
        // remove(...) deletes only this key; every other conversation is untouched.
        List<ConversationMessage> removed = conversations.remove(conversationId);
        return removed == null ? 0 : removed.size();
    }
}
