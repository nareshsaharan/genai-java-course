package com.example.studybuddy.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// @RestController = every method returns data (JSON), not an HTML page.
@RestController
// All endpoints in this class start with /api.
@RequestMapping("/api")
public class HealthController {

    // Handles GET /api/health.
    @GetMapping("/health")
    public Map<String, String> health() {
        // Spring converts this Map to JSON: {"status":"UP"}
        return Map.of("status", "UP");
    }
}
//