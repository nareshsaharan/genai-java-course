package com.example.studybuddy.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.example.studybuddy.config.AiProperties;

/**
 * A small in-memory cache of finished answers, owned by OUR application.
 * - Bounded: holds at most ai.cache-max-entries answers (oldest-used are removed first).
 * - Expiring: an answer is forgotten after ai.cache-ttl-minutes.
 * It is lost when the app restarts. This is NOT OpenAI's prompt caching.
 */
@Component
public class AnswerCache {

    /** Everything that can change the answer. If any part differs, it is a different entry. */
    public record Key(String question, String model, String instructions, String mode) {
    }

    // The stored answer plus the moment it stops being valid.
    private record CachedAnswer(String answer, Instant expiresAt) {
    }

    private final int maxEntries;
    private final Duration timeToLive;

    // LinkedHashMap in "access order" remembers which entries were used least recently.
    private final LinkedHashMap<Key, CachedAnswer> entries;

    public AnswerCache(AiProperties aiProperties) {
        this.maxEntries = aiProperties.cacheMaxEntries();
        this.timeToLive = Duration.ofMinutes(aiProperties.cacheTtlMinutes());
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            // Called after every put: returning true removes the least recently used entry.
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, CachedAnswer> eldest) {
                return size() > maxEntries;
            }
        };
    }

    /** Returns the cached answer, or empty if missing or expired. */
    // synchronized: many browser requests may use the cache at the same time.
    public synchronized Optional<String> get(Key key) {
        CachedAnswer entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (Instant.now().isAfter(entry.expiresAt())) {
            // Too old: forget it.
            entries.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.answer());
    }

    /** Stores a COMPLETED answer. Never call this for failed or cancelled answers. */
    public synchronized void put(Key key, String answer) {
        entries.put(key, new CachedAnswer(answer, Instant.now().plus(timeToLive)));
    }
}
