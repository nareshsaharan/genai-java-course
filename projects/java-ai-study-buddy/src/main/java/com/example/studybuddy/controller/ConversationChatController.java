package com.example.studybuddy.controller;

import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.studybuddy.conversation.ConversationMessage;
import com.example.studybuddy.dto.ClearConversationResponse;
import com.example.studybuddy.dto.ConversationHistoryResponse;
import com.example.studybuddy.service.ConversationChatService;

// Chat endpoints WITH memory. Each conversation is identified by conversationId.
@RestController
@RequestMapping("/api/chat/conversation")
public class ConversationChatController {

    private final ConversationChatService conversationChatService;

    // Constructor injection.
    public ConversationChatController(ConversationChatService conversationChatService) {
        this.conversationChatService = conversationChatService;
    }

    // GET /api/chat/conversation/stream?conversationId=s1&question=...  (SSE, like /api/chat/stream)
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam(name = "conversationId", required = false) String conversationId,
                             @RequestParam(name = "question", required = false) String question) {
        return conversationChatService.stream(conversationId, question);
    }

    // GET /api/chat/conversation/history?conversationId=s1  -> what the app remembers
    // An unknown (but valid) ID simply returns an empty list.
    @GetMapping("/history")
    public ConversationHistoryResponse history(
            @RequestParam(name = "conversationId", required = false) String conversationId) {
        List<ConversationMessage> messages = conversationChatService.history(conversationId);
        return new ConversationHistoryResponse(conversationId, messages.size(), messages);
    }

    // DELETE /api/chat/conversation?conversationId=s1  -> forget ONLY this conversation
    // 400 for a bad ID, 409 while this conversation is still streaming.
    @DeleteMapping
    public ClearConversationResponse clear(
            @RequestParam(name = "conversationId", required = false) String conversationId) {
        int removed = conversationChatService.clear(conversationId);
        return new ClearConversationResponse(conversationId, "cleared", removed);
    }
}
