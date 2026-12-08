package com.example.studybuddy.controller;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.studybuddy.service.ChatStreamService;

// Streaming endpoints. The browser's EventSource connects here.
@RestController
@RequestMapping("/api/chat")
public class ChatStreamController {

    private final ChatStreamService chatStreamService;

    // Constructor injection.
    public ChatStreamController(ChatStreamService chatStreamService) {
        this.chatStreamService = chatStreamService;
    }

    // GET /api/chat/stream?question=...  (EventSource can only send GET requests)
    // produces = text/event-stream tells the browser "this is an SSE stream".
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam(name = "question", required = false) String question) {
        // Returning the emitter keeps the HTTP connection open; events are sent later.
        return chatStreamService.stream(question);
    }
}
