package com.example.studybuddy.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.studybuddy.config.AiProperties;
import com.example.studybuddy.dto.AskRequest;
import com.example.studybuddy.dto.AskResponse;
import com.example.studybuddy.service.AiTutorService;

// Handles HTTP requests for AI features. It delegates the real work to the service.
@RestController
@RequestMapping("/api/ai")
public class AiController {

    private final AiTutorService aiTutorService;
    private final AiProperties aiProperties;

    // Constructor injection: Spring gives us both beans.
    public AiController(AiTutorService aiTutorService, AiProperties aiProperties) {
        this.aiTutorService = aiTutorService;
        this.aiProperties = aiProperties;
    }

    // Handles POST /api/ai/ask. @RequestBody turns the JSON body into an AskRequest.
    @PostMapping("/ask")
    public AskResponse ask(@RequestBody AskRequest request) {
        // Pass only the question text to the service.
        return aiTutorService.ask(request.question());
    }

    // Handles GET /api/ai/mode so the web page can show a MOCK or LIVE badge.
    @GetMapping("/mode")
    public Map<String, String> mode() {
        // Ternary operator: if mockMode is true use "MOCK", otherwise "LIVE".
        return Map.of("mode", aiProperties.mockMode() ? "MOCK" : "LIVE");
    }
}
