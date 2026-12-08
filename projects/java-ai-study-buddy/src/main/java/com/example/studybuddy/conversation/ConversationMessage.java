package com.example.studybuddy.conversation;

/**
 * One message in a conversation: who said it and what they said.
 * This is OUR record, not an OpenAI SDK class, so the store does not depend on the SDK.
 * A record is immutable: once created, role and content can never change.
 */
public record ConversationMessage(String role, String content) {

    public static final String USER = "user";
    public static final String ASSISTANT = "assistant";

    // Small factory methods make the calling code easy to read.
    public static ConversationMessage user(String content) {
        return new ConversationMessage(USER, content);
    }

    public static ConversationMessage assistant(String content) {
        return new ConversationMessage(ASSISTANT, content);
    }
}
