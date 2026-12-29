package com.reposteria.backend.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class DniLookupRateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int LIMIT = 10;

    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    public void checkAndRecord(String clientIp, String dni) {
        String ip = clientIp == null || clientIp.isBlank() ? "unknown" : clientIp.trim();
        String key = ip + "|" + dni;
        Instant now = Instant.now();
        Deque<Instant> timestamps = attempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(now.minus(WINDOW))) {
                timestamps.removeFirst();
            }
            if (timestamps.size() >= LIMIT) {
                throw new IdentityException(
                        org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                        "DNI_LOOKUP_RATE_LIMITED",
                        "Demasiadas consultas de DNI. Intente nuevamente dentro de 15 minutos.");
            }
            timestamps.addLast(now);
        }
        if (attempts.size() > 10_000) {
            attempts.entrySet().removeIf(entry -> {
                Deque<Instant> value = entry.getValue();
                synchronized (value) {
                    return value.isEmpty() || value.peekLast().isBefore(now.minus(WINDOW));
                }
            });
        }
    }

    public void clear() {
        attempts.clear();
    }
}
