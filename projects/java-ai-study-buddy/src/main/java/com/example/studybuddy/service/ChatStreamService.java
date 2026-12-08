package com.example.studybuddy.service;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.studybuddy.config.AiProperties;
import com.example.studybuddy.exception.AiException;
import com.openai.core.http.StreamResponse;
import com.openai.errors.OpenAIException;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseStreamEvent;

/**
 * Streams answers to the browser piece by piece using Server-Sent Events (SSE).
 *
 * stream(question)  = the STATELESS endpoint (no memory, uses the answer cache).
 * streamAnswer(...) = the shared streaming engine, also used by ConversationChatService.
 *
 * SSE events sent to the browser (data is always JSON):
 *   delta        {"text": "...", "cached": true|false}
 *   done         {"mode": "MOCK"|"LIVE", "simulated": ..., "cached": ..., ...}
 *   stream-error {"message": "..."}
 */
@Service
public class ChatStreamService {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamService.class);

    // Our own limit: the worker stops and sends "stream-error" after 60 seconds.
    private static final long STREAM_TIMEOUT_MS = 60_000;

    // Spring's safety net, a bit longer than ours. If it fires, Spring closes the
    // connection itself (it does not allow sending a final message at that point).
    private static final long EMITTER_TIMEOUT_MS = STREAM_TIMEOUT_MS + 5_000;

    // Cached answers are replayed in pieces of this many characters, with no delay.
    private static final int REPLAY_FRAGMENT_SIZE = 40;

    // The fixed text we pretend the AI is writing. \n keeps the line breaks.
    private static final String MOCK_STREAM_ANSWER = """
            [SIMULATED STREAM - no AI was called]

            A Java interface is a contract: it lists methods a class must have, \
            but not how they work.

            Real-life example: every music app has a Play button, \
            but each app plays music its own way.

            interface Playable {
                void play();
            }

            class Song implements Playable {
                public void play() {
                    System.out.println("Playing a song");
                }
            }

            Any class that implements Playable promises to provide play().""";

    // Fragment sizes in characters. Uneven on purpose: fragments are not whole words.
    private static final int[] FRAGMENT_SIZES = {3, 7, 2, 5, 4, 6};

    private final AiProperties aiProperties;
    private final TutorOpenAiClient openAi;
    private final AnswerCache answerCache;

    // Spring Boot's own managed thread pool. Spring starts and shuts it down for us.
    private final AsyncTaskExecutor taskExecutor;

    // Constructor injection of everything this service needs.
    public ChatStreamService(AiProperties aiProperties,
                             TutorOpenAiClient openAi,
                             AnswerCache answerCache,
                             @Qualifier("applicationTaskExecutor") AsyncTaskExecutor taskExecutor) {
        this.aiProperties = aiProperties;
        this.openAi = openAi;
        this.answerCache = answerCache;
        this.taskExecutor = taskExecutor;
    }

    // ================================================================ STATELESS ENDPOINT

    /** GET /api/chat/stream: one question, no memory, with the answer cache. */
    public SseEmitter stream(String question) {
        // Same rules as POST /api/ai/ask: not blank, at most 1,000 characters.
        String cleanQuestion;
        try {
            cleanQuestion = AiTutorService.validateQuestion(question);
        } catch (AiException e) {
            return errorStream(e.getMessage());
        }

        // Look in our application cache first.
        String mode = currentMode();
        AnswerCache.Key key = new AnswerCache.Key(cleanQuestion, aiProperties.model(),
                TutorOpenAiClient.TUTOR_INSTRUCTIONS, mode);
        String cachedAnswer = answerCache.get(key).orElse(null);

        if (cachedAnswer != null) {
            log.info("Answer cache HIT  [mode={}, model={}] question=\"{}\" -> replaying, no OpenAI call",
                    mode, aiProperties.model(), preview(cleanQuestion));
            SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
            AtomicBoolean finished = new AtomicBoolean(false);
            emitter.onCompletion(() -> finished.set(true));
            emitter.onError(error -> finished.set(true));
            taskExecutor.execute(() -> replayCachedAnswer(emitter, finished, cachedAnswer, mode));
            return emitter;
        }

        log.info("Answer cache MISS [mode={}, model={}] question=\"{}\"",
                mode, aiProperties.model(), preview(cleanQuestion));
        return streamAnswer(
                () -> openAi.createStreaming(cleanQuestion),       // how to call OpenAI
                MOCK_STREAM_ANSWER,                                // what to stream in mock mode
                answer -> answerCache.put(key, answer),            // on success: cache it
                () -> { });                                        // at the end: nothing extra
    }

    // ================================================================ SHARED ENGINE

    /**
     * Streams one answer to the browser.
     *
     * @param liveCall  how to open the OpenAI stream (used in LIVE mode only)
     * @param mockText  the text to stream in MOCK mode
     * @param onSuccess called with the full answer, ONLY after successful completion
     * @param onEnd     called exactly once when the work ends: success, error or cancel
     */
    public SseEmitter streamAnswer(Supplier<StreamResponse<ResponseStreamEvent>> liveCall,
                                   String mockText,
                                   Consumer<String> onSuccess,
                                   Runnable onEnd) {
        // The emitter is our open line to the browser.
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);

        // Becomes true when the stream ends for ANY reason, so the worker stops early.
        AtomicBoolean finished = new AtomicBoolean(false);

        // Holds the open OpenAI stream (LIVE only) so the callbacks below can close it.
        AtomicReference<StreamResponse<ResponseStreamEvent>> upstream = new AtomicReference<>();

        // Normal end, or the browser closed the connection (Stop button, tab closed).
        emitter.onCompletion(() -> stopWork(finished, upstream));
        // A network error happened while writing.
        emitter.onError(error -> stopWork(finished, upstream));
        // Safety net: Spring's timeout fired. Stop the work and close the connection.
        emitter.onTimeout(() -> {
            stopWork(finished, upstream);
            emitter.complete();
        });

        // Do the slow work on another thread so the web request thread is freed.
        try {
            taskExecutor.execute(() -> {
                try {
                    if (aiProperties.mockMode()) {
                        streamMockAnswer(emitter, finished, mockText, onSuccess);
                    } else {
                        streamLiveAnswer(emitter, finished, upstream, liveCall, onSuccess);
                    }
                } finally {
                    // ALWAYS runs: after success, error or cancellation.
                    onEnd.run();
                }
            });
        } catch (RuntimeException e) {
            // The thread pool refused the job (overloaded). The worker never ran, so end here.
            onEnd.run();
            sendErrorAndClose(emitter, "The server is busy. Please try again.");
        }
        // Return immediately; the background thread sends the events.
        return emitter;
    }

    /** A stream that only sends one "stream-error" event and closes. */
    public SseEmitter errorStream(String message) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        // EventSource cannot read HTTP error bodies, so we report errors as an SSE event.
        sendErrorAndClose(emitter, message);
        return emitter;
    }

    /** "MOCK" or "LIVE". */
    public String currentMode() {
        return aiProperties.mockMode() ? "MOCK" : "LIVE";
    }

    // ================================================================ LIVE

    /**
     * Calls OpenAI with stream=true and forwards each text delta to the browser at once.
     * The SDK may retry the INITIAL request (429/5xx/network) up to ai.max-retries times.
     * Once text has started, we never retry: that would restart the answer.
     */
    private void streamLiveAnswer(SseEmitter emitter, AtomicBoolean finished,
                                  AtomicReference<StreamResponse<ResponseStreamEvent>> upstream,
                                  Supplier<StreamResponse<ResponseStreamEvent>> liveCall,
                                  Consumer<String> onSuccess) {
        long startedAt = System.currentTimeMillis();
        long deadline = startedAt + STREAM_TIMEOUT_MS;
        long firstTextAt = 0;
        StringBuilder fullAnswer = new StringBuilder();
        Response completedResponse = null;
        String failureMessage = null;

        // try-with-resources ALWAYS closes the OpenAI stream, however we leave this block.
        try (StreamResponse<ResponseStreamEvent> openAiStream = liveCall.get()) {
            upstream.set(openAiStream);
            if (finished.get()) {
                // The browser left while we were connecting. Closing happens automatically.
                log.info("Live stream cancelled before the first event.");
                return;
            }

            Iterator<ResponseStreamEvent> events = openAiStream.stream().iterator();
            // hasNext() waits (blocks) until OpenAI sends the next event. That is why we
            // run on the executor thread, not on the web request thread.
            while (events.hasNext()) {
                ResponseStreamEvent event = events.next();

                if (finished.get()) {
                    log.info("Live stream cancelled by client after {} chars (not saved).", fullAnswer.length());
                    return;
                }
                if (System.currentTimeMillis() > deadline) {
                    sendErrorAndClose(emitter, withPartialNote(fullAnswer,
                            "The answer took too long and was stopped."));
                    return;
                }

                // 1. A piece of answer text: forward it to the browser immediately.
                if (event.outputTextDelta().isPresent()) {
                    String text = event.outputTextDelta().get().delta();
                    if (firstTextAt == 0) {
                        firstTextAt = System.currentTimeMillis();
                    }
                    fullAnswer.append(text);
                    sendDelta(emitter, text, false);
                }
                // 2. The model refused; show the refusal text like normal text.
                else if (event.refusalDelta().isPresent()) {
                    String text = event.refusalDelta().get().delta();
                    fullAnswer.append(text);
                    sendDelta(emitter, text, false);
                }
                // 3. Finished successfully.
                else if (event.completed().isPresent()) {
                    completedResponse = event.completed().get().response();
                    break;
                }
                // 4. Stopped early, for example the max output tokens limit was reached.
                else if (event.incomplete().isPresent()) {
                    String reason = event.incomplete().get().response().incompleteDetails()
                            .flatMap(details -> details.reason())
                            .map(r -> r.asString())
                            .orElse("unknown");
                    log.warn("OpenAI response incomplete (reason={}).", reason);
                    failureMessage = "max_output_tokens".equals(reason)
                            ? "The answer was cut off: it reached the output token limit (ai.max-output-tokens)."
                            : "The answer was cut off early (reason: " + reason + ").";
                    break;
                }
                // 5. OpenAI reported a failure for this response.
                else if (event.failed().isPresent()) {
                    String code = event.failed().get().response().error()
                            .map(error -> error.code().asString())
                            .orElse("unknown");
                    log.warn("OpenAI response failed (code={}).", code);
                    failureMessage = "The AI service could not finish this answer. Please try again.";
                    break;
                }
                // 6. A stream-level error event.
                else if (event.error().isPresent()) {
                    log.warn("OpenAI stream error event (code={}).", event.error().get().code().orElse("none"));
                    failureMessage = "The AI service reported an error while answering. Please try again.";
                    break;
                }
                // Other event types (created, in_progress, reasoning, ...) are ignored.
            }
        } catch (IOException | IllegalStateException e) {
            // Sending to the browser failed: it disconnected. The OpenAI stream is closed above.
            log.info("Live stream ended: client disconnected (not saved).");
            return;
        } catch (OpenAIException e) {
            if (finished.get()) {
                // We closed the OpenAI stream ourselves (Stop, disconnect, timeout). Not an error.
                log.info("Live stream closed after client left (not saved).");
                return;
            }
            AiException safe = TutorOpenAiClient.toSafeError(e);
            sendErrorAndClose(emitter, withPartialNote(fullAnswer, safe.getMessage()));
            return;
        } finally {
            upstream.set(null);
        }

        if (finished.get()) {
            return;
        }
        if (failureMessage != null) {
            // Incomplete or failed: keep the partial text on screen, do NOT save it.
            sendErrorAndClose(emitter, failureMessage);
            return;
        }
        if (completedResponse == null) {
            sendErrorAndClose(emitter, withPartialNote(fullAnswer, "The AI stream ended unexpectedly."));
            return;
        }
        if (fullAnswer.toString().isBlank()) {
            sendErrorAndClose(emitter,
                    "The AI returned no text. Try a shorter question or raise ai.max-output-tokens.");
            return;
        }

        // Success: hand the complete answer to the caller (cache it / save it), then finish.
        onSuccess.accept(fullAnswer.toString());
        long now = System.currentTimeMillis();
        log.info("Live stream completed: responseId={}, firstText={} ms, total={} ms, chars={}",
                completedResponse.id(), firstTextAt == 0 ? -1 : firstTextAt - startedAt,
                now - startedAt, fullAnswer.length());

        Map<String, Object> done = new LinkedHashMap<>();
        done.put("mode", "LIVE");
        done.put("simulated", false);
        done.put("cached", false);
        done.put("responseId", completedResponse.id());
        done.put("model", TutorOpenAiClient.modelName(completedResponse.model()));
        completedResponse.usage().ifPresent(usage -> done.put("usage", Map.of(
                "inputTokens", usage.inputTokens(),
                "outputTokens", usage.outputTokens(),
                "totalTokens", usage.totalTokens())));
        try {
            sendDoneAndClose(emitter, done);
        } catch (IOException | IllegalStateException e) {
            // The answer is complete (and saved); only the final message could not be sent.
            log.debug("Could not send 'done' event: client already gone.");
        }
    }

    // ================================================================ MOCK

    /** Sends mockText in small fragments with a short pause between them. */
    private void streamMockAnswer(SseEmitter emitter, AtomicBoolean finished,
                                  String mockText, Consumer<String> onSuccess) {
        try {
            // The moment after which we give up (now + 60 seconds).
            long deadline = System.currentTimeMillis() + STREAM_TIMEOUT_MS;
            int position = 0;
            int sizeIndex = 0;
            while (position < mockText.length()) {
                // Stop immediately if the browser left or the stream timed out.
                if (finished.get()) {
                    log.debug("Mock stream stopped early (client gone or timeout).");
                    return;
                }
                // Backend timeout: tell the browser, then close the stream.
                if (System.currentTimeMillis() > deadline) {
                    sendErrorAndClose(emitter, "The stream took too long and was stopped.");
                    return;
                }
                // Pick the next fragment size and cut that many characters.
                int size = FRAGMENT_SIZES[sizeIndex % FRAGMENT_SIZES.length];
                int end = Math.min(position + size, mockText.length());
                sendDelta(emitter, mockText.substring(position, end), false);

                position = end;
                sizeIndex++;
                // Artificial delay so we can SEE the streaming happen.
                Thread.sleep(aiProperties.mockStreamDelayMs());
            }
            // Completed: hand it to the caller, then tell the browser we are finished.
            onSuccess.accept(mockText);
            sendDoneAndClose(emitter, Map.of("mode", "MOCK", "simulated", true, "cached", false));
        } catch (IOException | IllegalStateException e) {
            // The browser disconnected or the emitter was already completed. Nothing to send.
            finished.set(true);
            log.debug("Mock stream ended: client disconnected.");
        } catch (InterruptedException e) {
            // The app is shutting down. Restore the interrupt flag and finish politely.
            Thread.currentThread().interrupt();
            emitter.complete();
        }
    }

    // ================================================================ CACHE REPLAY

    /** Replays a stored answer through the same SSE events, marked as cached. */
    private void replayCachedAnswer(SseEmitter emitter, AtomicBoolean finished, String answer, String mode) {
        try {
            for (int position = 0; position < answer.length(); position += REPLAY_FRAGMENT_SIZE) {
                if (finished.get()) {
                    return;
                }
                int end = Math.min(position + REPLAY_FRAGMENT_SIZE, answer.length());
                sendDelta(emitter, answer.substring(position, end), true);
            }
            sendDoneAndClose(emitter, Map.of("mode", mode, "simulated", "MOCK".equals(mode), "cached", true));
        } catch (IOException | IllegalStateException e) {
            log.debug("Cache replay ended: client disconnected.");
        }
    }

    // ================================================================ HELPERS

    /** Marks the work as finished and closes the OpenAI stream if one is open. */
    private void stopWork(AtomicBoolean finished,
                          AtomicReference<StreamResponse<ResponseStreamEvent>> upstream) {
        finished.set(true);
        // getAndSet(null) makes sure only one thread closes it.
        StreamResponse<ResponseStreamEvent> openAiStream = upstream.getAndSet(null);
        if (openAiStream != null) {
            openAiStream.close();
            log.debug("Closed the OpenAI stream because the browser stream ended.");
        }
    }

    /** Sends one "delta" event: {"text": "...", "cached": ...}. JSON keeps spaces and \n. */
    private void sendDelta(SseEmitter emitter, String text, boolean cached) throws IOException {
        emitter.send(SseEmitter.event()
                .name("delta")
                .data(Map.of("text", text, "cached", cached), MediaType.APPLICATION_JSON));
    }

    /** Sends the "done" event and closes the stream. */
    private void sendDoneAndClose(SseEmitter emitter, Map<String, ?> data) throws IOException {
        emitter.send(SseEmitter.event().name("done").data(data, MediaType.APPLICATION_JSON));
        emitter.complete();
    }

    /** Sends one "stream-error" event and closes the stream. */
    private void sendErrorAndClose(SseEmitter emitter, String message) {
        try {
            emitter.send(SseEmitter.event().name("stream-error")
                    .data(Map.of("message", message), MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            log.debug("Could not send 'stream-error' event: client already gone.");
        }
        emitter.complete();
    }

    /** If some text was already shown, say that the answer stopped partway. */
    private String withPartialNote(StringBuilder answerSoFar, String message) {
        return answerSoFar.isEmpty() ? message : "The answer stopped partway. " + message;
    }

    /** First 60 characters of the question, for logs. */
    private String preview(String question) {
        String oneLine = question.replaceAll("\\s+", " ");
        return oneLine.length() <= 60 ? oneLine : oneLine.substring(0, 60) + "...";
    }
}
