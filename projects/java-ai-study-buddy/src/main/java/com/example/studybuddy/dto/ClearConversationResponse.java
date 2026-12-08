package com.example.studybuddy.dto;

/**
 * JSON returned by DELETE /api/chat/conversation.
 * Example: {"conversationId":"s1","status":"cleared","removedMessages":4}
 */
public record ClearConversationResponse(
        String conversationId,
        String status,
        int removedMessages
) {
}
