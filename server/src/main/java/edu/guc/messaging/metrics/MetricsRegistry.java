package edu.guc.messaging.metrics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.ConcurrentHashMap;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Thread-safe counters behind the /stats endpoint. OWNER: Member A.
 * TODO (A): add a sliding-window messages/second, per-protocol counts, average latency.
 */
public final class MetricsRegistry {
    private static final long WINDOW_MILLIS = 5_000L;

    private final long startedAt = System.currentTimeMillis();
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final LongAdder totalConnections = new LongAdder();
    private final LongAdder messagesReceived = new LongAdder();
    private final LongAdder messagesSent = new LongAdder();
    private final LongAdder charsReceived = new LongAdder();
    private final LongAdder charsSent = new LongAdder();
    private final LongAdder protocolErrors = new LongAdder();
    private final LongAdder latencyCount = new LongAdder();
    private final LongAdder latencySumMs = new LongAdder();
    private final Deque<Long> recentTimestamps = new ArrayDeque<>();
    private final ConcurrentHashMap<String, LongAdder> protocolCounts = new ConcurrentHashMap<>();

    public void connectionOpened() {
        activeConnections.incrementAndGet();
        totalConnections.increment();
    }

    public void connectionClosed() {
        activeConnections.decrementAndGet();
    }

    public void messageReceived(int chars) {
        long now = System.currentTimeMillis();
        messagesReceived.increment();
        charsReceived.add(chars);
        synchronized (recentTimestamps){
            recentTimestamps.addLast(now);
            long cutoff = new - 10_000L;
            while(!recentTimestamps.isEmpty() && recentTimestamps.peekFirst() < cutoff){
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
        double uptimeSec = Math.max(
            1.0,
            (System.currentTimeMillis() - startedAt) / 1000.0
        );
        int windowCount;
        synchronized (recentTimestamps){
            long cutoff = now - 10_000L;
            while(!recentTimestamps.isEmpty() && recentTimestamps.peekFirst() < cutoff){
                recentTimestamps.pollFirst();
            }
            windowCount = recentTimestamps.size();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        perProtocolCounts.forEach((k, v) -> protocolMap.put(k, v.sum()));
        long samples = latencyCount.sum;
        double avgLatencyMs = samples == 0 ? 0.0 : (double) latencySumMs.sum() / samples;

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
        m.put("messagePerSecond", windowCount / 10.0);
        m.put("perProtocolCounts", protocolMap);
        m.put("avgLatencyMs", avgLatencyMs);
        return m;
    }
}
