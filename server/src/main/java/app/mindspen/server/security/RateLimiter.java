package app.mindspen.server.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import app.mindspen.server.error.ApiException;

/** Prosty limit prób w oknie czasowym (w pamięci — wystarcza dla jednej instancji serwera). */
@Component
public class RateLimiter {

    private static final int MAX_ATTEMPTS = 10;
    private static final Duration WINDOW = Duration.ofMinutes(15);

    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    public RateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Rejestruje próbę; po przekroczeniu limitu rzuca 429. */
    public void check(String key) {
        check(key, MAX_ATTEMPTS);
    }

    /** Jak wyżej, z własnym limitem prób w oknie. */
    public void check(String key, int maxAttempts) {
        Instant now = clock.instant();
        Deque<Instant> q = attempts.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(now.minus(WINDOW))) q.pollFirst();
            if (q.size() >= maxAttempts) {
                long retry = Duration.between(now, q.peekFirst().plus(WINDOW)).toSeconds() + 1;
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", "Za dużo prób, spróbuj później", retry);
            }
            q.addLast(now);
        }
        if (attempts.size() > 10_000) attempts.clear(); // ochrona pamięci
    }
}
