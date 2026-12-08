package com.example.studybuddy.dto;

import java.util.List;

import com.example.studybuddy.conversation.ConversationMessage;

/**
 * JSON returned by GET /api/chat/conversation/history.
 * Example: {"conversationId":"s1","messageCount":2,"messages":[{"role":"user","content":"..."}, ...]}
 * Records keep their field order, so the JSON is always printed in this readable order.
 */
public record ConversationHistoryResponse(
        String conversationId,
        int messageCount,
        List<ConversationMessage> messages
) {
}
