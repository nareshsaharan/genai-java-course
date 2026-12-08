package com.example.studybuddy.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * Starts the real app on a random port in MOCK mode (no OpenAI calls, no API key needed)
 * and talks to it over HTTP, like curl would.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"ai.mock-mode=true", "ai.mock-stream-delay-ms=100"})
class ConversationEndpointsTest {

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void clearIsRejectedWhileStreamingThenWorksAfterwards() throws Exception {
        // Start a slow mock stream for conv-x (it takes about 2 seconds).
        CompletableFuture<HttpResponse<String>> stream = http.sendAsync(
                get("/api/chat/conversation/stream?conversationId=conv-x&question=My%20name%20is%20Ravi."),
                HttpResponse.BodyHandlers.ofString());
        Thread.sleep(500);

        // While it streams, clearing must be refused with 409.
        HttpResponse<String> busy = send(delete("/api/chat/conversation?conversationId=conv-x"));
        assertThat(busy.statusCode()).isEqualTo(409);
        assertThat(busy.body()).contains("still answering");

        // The stream still finishes normally and its exchange is saved.
        assertThat(stream.get(10, TimeUnit.SECONDS).body()).contains("event:done");
        assertThat(send(get("/api/chat/conversation/history?conversationId=conv-x")).body())
                .contains("\"messageCount\":2");

        // Now clearing works, and the history is empty afterwards.
        HttpResponse<String> cleared = send(delete("/api/chat/conversation?conversationId=conv-x"));
        assertThat(cleared.statusCode()).isEqualTo(200);
        assertThat(cleared.body()).isEqualTo(
                "{\"conversationId\":\"conv-x\",\"status\":\"cleared\",\"removedMessages\":2}");
        assertThat(send(get("/api/chat/conversation/history?conversationId=conv-x")).body())
                .isEqualTo("{\"conversationId\":\"conv-x\",\"messageCount\":0,\"messages\":[]}");
    }

    @Test
    void clearingOneConversationKeepsTheOther() throws Exception {
        send(get("/api/chat/conversation/stream?conversationId=keep-A&question=My%20name%20is%20Ravi."));
        send(get("/api/chat/conversation/stream?conversationId=keep-B&question=My%20name%20is%20Priya."));

        send(delete("/api/chat/conversation?conversationId=keep-A"));

        assertThat(send(get("/api/chat/conversation/history?conversationId=keep-A")).body())
                .contains("\"messageCount\":0");
        String historyB = send(get("/api/chat/conversation/history?conversationId=keep-B")).body();
        assertThat(historyB).contains("\"messageCount\":2").contains("My name is Priya.").doesNotContain("Ravi");
    }

    @Test
    void invalidConversationIdIsRejected() throws Exception {
        assertThat(send(get("/api/chat/conversation/history?conversationId=bad%20id")).statusCode()).isEqualTo(400);
        assertThat(send(delete("/api/chat/conversation?conversationId=")).statusCode()).isEqualTo(400);
    }

    private HttpRequest get(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
    }

    private HttpRequest delete(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).DELETE().build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
