package edu.guc.messaging.metrics;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe counters behind the /stats endpoint. OWNER: Member A.
 * Includes a sliding-window messages/second rate and per-protocol counts.
 */
public final class MetricsRegistry {

    private static final long WINDOW_MILLIS = 10_000L;

    private final long startedAt = System.currentTimeMillis();
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final LongAdder totalConnections = new LongAdder();
    private final LongAdder messagesReceived = new LongAdder();
    private final LongAdder messagesSent = new LongAdder();
    private final LongAdder charsReceived = new LongAdder();
    private final LongAdder charsSent = new LongAdder();
    private final LongAdder protocolErrors = new LongAdder();
    private final Deque<Long> recentTimestamps = new ArrayDeque<>();
    private final ConcurrentHashMap<String, LongAdder> protocolCounts =
        new ConcurrentHashMap<>();

    public void connectionOpened() {
        activeConnections.incrementAndGet();
        totalConnections.increment();
    }

    public void connectionClosed() {
        activeConnections.decrementAndGet();
    }

    /** Records an inbound message without a protocol name (kept for callers that do not know it). */
    public void messageReceived(int chars) {
        messageReceived(null, chars);
    }

    /** Records an inbound message and increments the per-protocol counter. */
    public void messageReceived(String protocol, int chars) {
        long now = System.currentTimeMillis();
        messagesReceived.increment();
        charsReceived.add(chars);
        if (protocol != null && !protocol.isBlank()) {
            protocolCounts
                .computeIfAbsent(protocol, key -> new LongAdder())
                .increment();
        }
        synchronized (recentTimestamps) {
            recentTimestamps.addLast(now);
            long cutoff = now - WINDOW_MILLIS;
            while (
                !recentTimestamps.isEmpty() &&
                recentTimestamps.peekFirst() < cutoff
            ) {
                recentTimestamps.pollFirst();
            }
        }
    }

    public void messageSent(int chars) {
        messagesSent.increment();
        charsSent.add(chars);
    }

    public void protocolError() {
        protocolErrors.increment();
    }

    public Map<String, Object> snapshot() {
        long now = System.currentTimeMillis();
        double uptimeSec = Math.max(1.0, (now - startedAt) / 1000.0);

        int windowCount;
        synchronized (recentTimestamps) {
            long cutoff = now - WINDOW_MILLIS;
            while (
                !recentTimestamps.isEmpty() &&
                recentTimestamps.peekFirst() < cutoff
            ) {
                recentTimestamps.pollFirst();
            }
            windowCount = recentTimestamps.size();
        }

        Map<String, Long> protocolMap = new LinkedHashMap<>();
        protocolCounts.forEach((protocol, count) ->
            protocolMap.put(protocol, count.sum())
        );

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uptimeSeconds", (long) uptimeSec);
        m.put("activeConnections", activeConnections.get());
        m.put("totalConnections", totalConnections.sum());
        m.put("messagesReceived", messagesReceived.sum());
        m.put("messagesSent", messagesSent.sum());
        m.put("charsReceived", charsReceived.sum());
        m.put("charsSent", charsSent.sum());
        m.put("protocolErrors", protocolErrors.sum());
        m.put("avgReceivedPerSecond", messagesReceived.sum() / uptimeSec);
        m.put("messagePerSecond", windowCount / (WINDOW_MILLIS / 1000.0));
        m.put("perProtocolCounts", protocolMap);
        return m;
    }
}
