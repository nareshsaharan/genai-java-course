package com.example.studybuddy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// Marks this as a Spring Boot app and scans this package for components.
@SpringBootApplication
// Finds classes annotated with @ConfigurationProperties (like AiProperties).
@ConfigurationPropertiesScan
public class StudyBuddyApplication {

    public static void main(String[] args) {
        // Starts Spring, the embedded web server, and all our beans.
        SpringApplication.run(StudyBuddyApplication.class, args);
    }
}
