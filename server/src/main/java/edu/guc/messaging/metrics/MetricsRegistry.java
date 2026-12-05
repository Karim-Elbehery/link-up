package edu.guc.messaging.metrics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe counters behind the /stats endpoint. OWNER: Member A.
 * TODO (A): add a sliding-window messages/second, per-protocol counts, average latency.
 */
public final class MetricsRegistry {

    private final long startedAt = System.currentTimeMillis();
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final LongAdder totalConnections = new LongAdder();
    private final LongAdder messagesReceived = new LongAdder();
    private final LongAdder messagesSent = new LongAdder();
    private final LongAdder charsReceived = new LongAdder();
    private final LongAdder charsSent = new LongAdder();
    private final LongAdder protocolErrors = new LongAdder();

    public void connectionOpened() {
        activeConnections.incrementAndGet();
        totalConnections.increment();
    }

    public void connectionClosed() {
        activeConnections.decrementAndGet();
    }

    public void messageReceived(int chars) {
        messagesReceived.increment();
        charsReceived.add(chars);
    }

    public void messageSent(int chars) {
        messagesSent.increment();
        charsSent.add(chars);
    }

    public void protocolError() {
        protocolErrors.increment();
    }

    public Map<String, Object> snapshot() {
        double uptimeSec = Math.max(
            1,
            (System.currentTimeMillis() - startedAt) / 1000.0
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
        return m;
    }
}
