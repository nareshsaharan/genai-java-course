package com.example.studybuddy.conversation;

import java.util.List;

/**
 * Where conversations are kept. A "port" is just an interface: the service talks to it,
 * so today's in-memory store could later be swapped for Redis or a database.
 */
public interface ConversationStorePort {

    /** A read-only snapshot of the messages so far (an empty list for a new conversation). */
    List<ConversationMessage> history(String conversationId);

    /** Saves the user question AND the assistant answer together, as one step. */
    void appendExchange(String conversationId, ConversationMessage user, ConversationMessage assistant);

    /** Forgets ONE conversation completely. Returns how many messages were removed. */
    int clear(String conversationId);
}
