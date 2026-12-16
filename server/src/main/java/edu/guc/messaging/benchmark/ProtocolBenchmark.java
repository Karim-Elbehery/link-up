package edu.guc.messaging.benchmark;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Protocol A (JSON) vs Protocol B (compact) delivery benchmark. OWNER: Member B.
 *
 * Runs the same sender/receiver workload over /ws/json and /ws/compact and
 * reports receiver-side CHAT delivery latency, p95, and average CHAT frame size.
 * Simulated clients register/log in through the HTTP API and send the token in
 * HELLO, so this works against the normal auth-enabled server.
 *
 * Usage (server running on port 8080):
 *   java -cp target/classes edu.guc.messaging.benchmark.ProtocolBenchmark
 */
public final class ProtocolBenchmark {

    private static final int PAIRS = 5; // 10 clients (5 sender/receiver pairs)
    private static final int SAMPLES_PER_SENDER = 20; // 100 samples per protocol
    private static final String BENCH_PASSWORD = "bench-pass";

    public static void main(String[] args) throws Exception {
        String wsUrl =
            args.length > 0 ? args[0] : "ws://localhost:8080/ws/json";
        Path csvPath =
            args.length > 1
                ? Path.of(args[1])
                : Path.of("benchmark/protocol_comparison.csv");

        if (csvPath.getParent() != null) {
            Files.createDirectories(csvPath.getParent());
        }

        HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
        URI baseUri = URI.create(wsUrl);
        String httpBase = httpBase(baseUri);

        List<Row> rows = new ArrayList<>();
        for (String protocol : List.of("json", "compact")) {
            URI uri = URI.create(
                "ws://" +
                    baseUri.getHost() +
                    (baseUri.getPort() > 0 ? ":" + baseUri.getPort() : "") +
                    "/ws/" +
                    protocol
            );
            rows.add(runProtocol(client, httpBase, uri, protocol));
        }

        writeCsv(csvPath, rows);
        printTable(rows);
        System.out.println("\nCSV written to: " + csvPath.toAbsolutePath());
    }

    private static Row runProtocol(
        HttpClient client,
        String httpBase,
        URI uri,
        String protocol
    ) throws Exception {
        int expectedSamples = PAIRS * SAMPLES_PER_SENDER;
        List<Double> latenciesMs = Collections.synchronizedList(
            new ArrayList<>()
        );
        ConcurrentHashMap<String, Long> sendTimesNs =
            new ConcurrentHashMap<>();
        CountDownLatch helloAcks = new CountDownLatch(PAIRS * 2);
        CountDownLatch samples = new CountDownLatch(expectedSamples);
        LongAdder chatFrameBytes = new LongAdder();

        String[] senderNames = new String[PAIRS];
        String[] receiverNames = new String[PAIRS];
        String[] senderTokens = new String[PAIRS];
        String[] receiverTokens = new String[PAIRS];
        for (int pair = 0; pair < PAIRS; pair++) {
            senderNames[pair] = "pb_s_" + pair;
            receiverNames[pair] = "pb_r_" + pair;
            senderTokens[pair] = registerOrLogin(
                client,
                httpBase,
                senderNames[pair]
            );
            receiverTokens[pair] = registerOrLogin(
                client,
                httpBase,
                receiverNames[pair]
            );
        }

        List<BenchClient> clients = new ArrayList<>(PAIRS * 2);
        try {
            for (int pair = 0; pair < PAIRS; pair++) {
                BenchClient sender = BenchClient.open(
                    client,
                    uri,
                    protocol,
                    senderNames[pair],
                    senderTokens[pair],
                    helloAcks,
                    sendTimesNs,
                    samples,
                    latenciesMs
                );
                BenchClient receiver = BenchClient.open(
                    client,
                    uri,
                    protocol,
                    receiverNames[pair],
                    receiverTokens[pair],
                    helloAcks,
                    sendTimesNs,
                    samples,
                    latenciesMs
                );
                clients.add(sender);
                clients.add(receiver);
            }

            if (!helloAcks.await(15, TimeUnit.SECONDS)) {
                System.out.println(
                    "warning: only " +
                        (PAIRS * 2 - helloAcks.getCount()) +
                        "/" +
                        (PAIRS * 2) +
                        " HELLO ACKs arrived for " +
                        protocol
                );
            }

            List<CompletableFuture<Void>> senderTasks = new ArrayList<>();
            for (int pair = 0; pair < PAIRS; pair++) {
                BenchClient sender = clients.get(pair * 2);
                String recipient = receiverNames[pair];
                final int pairIndex = pair;
                senderTasks.add(
                    CompletableFuture.runAsync(() ->
                        sendSamples(
                            sender,
                            recipient,
                            pairIndex,
                            sendTimesNs,
                            chatFrameBytes
                        )
                    )
                );
            }
            CompletableFuture
                .allOf(senderTasks.toArray(new CompletableFuture[0]))
                .join();

            if (!samples.await(30, TimeUnit.SECONDS)) {
                System.out.println(
                    "warning: only " +
                        (expectedSamples - samples.getCount()) +
                        "/" +
                        expectedSamples +
                        " CHAT samples arrived for " +
                        protocol
                );
            }
        } finally {
            for (BenchClient c : clients) {
                c.close();
            }
        }

        double[] sorted = latenciesMs
            .stream()
            .mapToDouble(Double::doubleValue)
            .toArray();
        Arrays.sort(sorted);
        double avg = sorted.length == 0
            ? 0.0
            : Arrays.stream(sorted).average().orElse(0.0);
        double avgBytes = expectedSamples == 0
            ? 0.0
            : chatFrameBytes.sum() / (double) expectedSamples;
        return new Row(
            protocol,
            PAIRS,
            PAIRS * 2,
            sorted.length,
            avg,
            percentile(sorted, 95.0),
            avgBytes
        );
    }

    private static void sendSamples(
        BenchClient sender,
        String recipient,
        int pairIndex,
        ConcurrentHashMap<String, Long> sendTimesNs,
        LongAdder chatFrameBytes
    ) {
        for (int i = 0; i < SAMPLES_PER_SENDER; i++) {
            String msgId =
                "pb-" + pairIndex + "-" + i + "-" + System.nanoTime();
            String frame = sender.chatFrame(
                msgId,
                sender.username,
                recipient,
                "ping-" + i
            );
            chatFrameBytes.add(frame.getBytes(StandardCharsets.UTF_8).length);
            sendTimesNs.put(msgId, System.nanoTime());
            try {
                sender.sendRaw(frame);
            } catch (RuntimeException e) {
                sendTimesNs.remove(msgId);
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String httpBase(URI wsUri) {
        String scheme = "wss".equalsIgnoreCase(wsUri.getScheme())
            ? "https"
            : "http";
        return scheme +
        "://" +
        wsUri.getHost() +
        (wsUri.getPort() > 0 ? ":" + wsUri.getPort() : "");
    }

    private static String registerOrLogin(
        HttpClient client,
        String httpBase,
        String username
    ) throws Exception {
        String payload =
            "{\"username\":\"" +
            username +
            "\",\"password\":\"" +
            BENCH_PASSWORD +
            "\"}";
        postJson(client, httpBase + "/api/register", payload);
        HttpResponse<String> login = postJson(
            client,
            httpBase + "/api/login",
            payload
        );
        if (login.statusCode() != 200) {
            System.out.println(
                "warning: login failed for " + username + " (" + login.statusCode() + ")"
            );
            return "";
        }
        Matcher m = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(
            login.body()
        );
        return m.find() ? m.group(1) : "";
    }

    private static HttpResponse<String> postJson(
        HttpClient client,
        String url,
        String json
    ) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0.0;
        int idx = (int) Math.ceil((p / 100.0) * sorted.length) - 1;
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }

    private static void writeCsv(Path csvPath, List<Row> rows)
        throws IOException {
        try (
            PrintWriter out = new PrintWriter(new FileWriter(csvPath.toFile()))
        ) {
            out.println(
                "protocol,pairs,clients,samples,avg_latency_ms,p95_latency_ms,avg_chat_frame_bytes"
            );
            for (Row r : rows) {
                out.printf(
                    Locale.US,
                    "%s,%d,%d,%d,%.3f,%.3f,%.1f%n",
                    r.protocol,
                    r.pairs,
                    r.clients,
                    r.samples,
                    r.avgLatencyMs,
                    r.p95LatencyMs,
                    r.avgFrameBytes
                );
            }
        }
    }

    private static void printTable(List<Row> rows) {
        System.out.println(
            "| Protocol | Pairs | Clients | Samples | Avg Latency (ms) | p95 Latency (ms) | Avg CHAT frame (B) |"
        );
        System.out.println("| --- | --- | --- | --- | --- | --- | --- |");
        for (Row r : rows) {
            System.out.printf(
                Locale.US,
                "| %s | %d | %d | %d | %.2f | %.2f | %.1f |%n",
                r.protocol,
                r.pairs,
                r.clients,
                r.samples,
                r.avgLatencyMs,
                r.p95LatencyMs,
                r.avgFrameBytes
            );
        }
    }

    private record Row(
        String protocol,
        int pairs,
        int clients,
        int samples,
        double avgLatencyMs,
        double p95LatencyMs,
        double avgFrameBytes
    ) {}

    /** One WebSocket client that encodes/decodes either Protocol A or B. */
    private static final class BenchClient implements WebSocket.Listener {

        private final String protocol;
        private final String username;
        private final CountDownLatch helloAcks;
        private final ConcurrentHashMap<String, Long> sendTimesNs;
        private final CountDownLatch samples;
        private final List<Double> latenciesMs;
        private final StringBuilder buffer = new StringBuilder();
        private WebSocket ws;

        private BenchClient(
            String protocol,
            String username,
            CountDownLatch helloAcks,
            ConcurrentHashMap<String, Long> sendTimesNs,
            CountDownLatch samples,
            List<Double> latenciesMs
        ) {
            this.protocol = protocol;
            this.username = username;
            this.helloAcks = helloAcks;
            this.sendTimesNs = sendTimesNs;
            this.samples = samples;
            this.latenciesMs = latenciesMs;
        }

        static BenchClient open(
            HttpClient client,
            URI uri,
            String protocol,
            String username,
            String token,
            CountDownLatch helloAcks,
            ConcurrentHashMap<String, Long> sendTimesNs,
            CountDownLatch samples,
            List<Double> latenciesMs
        ) throws Exception {
            BenchClient c = new BenchClient(
                protocol,
                username,
                helloAcks,
                sendTimesNs,
                samples,
                latenciesMs
            );
            c.ws = client
                .newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, c)
                .get(10, TimeUnit.SECONDS);
            String helloId = "hello-" + username + "-" + System.nanoTime();
            c.sendRaw(
                c.encodeFrame(
                    "HELLO",
                    helloId,
                    username,
                    "",
                    token,
                    System.currentTimeMillis()
                )
            );
            return c;
        }

        void sendRaw(String frame) {
            ws.sendText(frame, true).join();
        }

        void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(
                    2,
                    TimeUnit.SECONDS
                );
            } catch (Exception ignored) {}
        }

        String chatFrame(String msgId, String from, String to, String body) {
            return encodeFrame(
                "CHAT",
                msgId,
                from,
                to,
                body,
                System.currentTimeMillis()
            );
        }

        private String encodeFrame(
            String type,
            String msgId,
            String from,
            String to,
            String body,
            long timestamp
        ) {
            if ("compact".equals(protocol)) {
                String base64 = Base64.getEncoder().encodeToString(
                    body.getBytes(StandardCharsets.UTF_8)
                );
                return String.join(
                    "|",
                    compactCode(type),
                    msgId,
                    from,
                    to,
                    "0",
                    Long.toString(timestamp),
                    base64
                );
            }
            return (
                "{\"msgId\":\"" +
                jsonEscape(msgId) +
                "\",\"type\":\"" +
                type +
                "\",\"from\":\"" +
                jsonEscape(from) +
                "\",\"to\":\"" +
                jsonEscape(to) +
                "\",\"seq\":0,\"timestamp\":" +
                timestamp +
                ",\"body\":\"" +
                jsonEscape(body) +
                "\"}"
            );
        }

        private static String compactCode(String type) {
            return switch (type) {
                case "HELLO" -> "H";
                case "CHAT" -> "C";
                case "ACK" -> "A";
                case "SYNC" -> "S";
                case "PING" -> "P";
                case "ERROR" -> "E";
                default -> throw new IllegalArgumentException("unknown type " + type);
            };
        }

        private static String jsonEscape(String s) {
            return s
                .replace("\\", "\\\\")
                .replace("\"", "\\\"");
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(
            WebSocket webSocket,
            CharSequence data,
            boolean last
        ) {
            buffer.append(data);
            if (last) {
                String payload = buffer.toString();
                buffer.setLength(0);
                if ("compact".equals(protocol)) {
                    handleCompact(payload);
                } else {
                    handleJson(payload);
                }
            }
            webSocket.request(1);
            return null;
        }

        private void handleJson(String payload) {
            String type = jsonString(payload, "type");
            if ("ACK".equals(type)) {
                String acked = jsonString(payload, "body");
                if (acked != null && acked.startsWith("hello-")) {
                    helloAcks.countDown();
                }
            } else if ("CHAT".equals(type)) {
                measure(jsonString(payload, "msgId"));
            }
        }

        private void handleCompact(String payload) {
            String[] f = payload.split("\\|", -1);
            if (f.length != 7) return;
            if ("A".equals(f[0])) {
                String acked = new String(
                    Base64.getDecoder().decode(f[6]),
                    StandardCharsets.UTF_8
                );
                if (acked.startsWith("hello-")) helloAcks.countDown();
            } else if ("C".equals(f[0])) {
                measure(f[1]);
            }
        }

        private void measure(String msgId) {
            if (msgId == null) return;
            Long sentNs = sendTimesNs.remove(msgId);
            if (sentNs == null) return;
            latenciesMs.add((System.nanoTime() - sentNs) / 1_000_000.0);
            samples.countDown();
        }

        /** Minimal extraction for the flat JSON frames produced by JsonCodec. */
        private static String jsonString(String json, String field) {
            String needle = "\"" + field + "\":\"";
            int start = json.indexOf(needle);
            if (start < 0) return null;
            start += needle.length();
            int end = json.indexOf('"', start);
            return end < 0 ? null : json.substring(start, end);
        }
    }
}
