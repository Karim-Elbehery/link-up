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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scalability benchmark. OWNER: Member A.
 *
 * Each scenario creates N sender/receiver pairs (2N WebSocket clients), then
 * measures the real end-to-end CHAT delivery time: the sender stamps
 * {@code System.nanoTime()} before sending, and only the receiver's CHAT frame
 * counts. ACK and PING frames are ignored.
 *
 * The server runs with WebSocket authentication enabled ({@code Main}), so each
 * simulated user is registered/logged in through the HTTP API first and the
 * login token is sent in HELLO. Against a no-auth test server the token is
 * simply empty and HELLO still works.
 */
public final class LoadClient {

    /** N is the number of pairs; total clients = 2N. */
    private static final List<Integer> PAIR_COUNTS = List.of(2, 5, 10, 25);
    private static final int SAMPLES_PER_SENDER = 12; // >= 10 samples each
    private static final String BENCH_PASSWORD = "bench-pass";

    public static void main(String[] args) throws Exception {
        String wsUrl =
            args.length > 0 ? args[0] : "ws://localhost:8080/ws/json";
        Path csvPath =
            args.length > 1
                ? Path.of(args[1])
                : Path.of("benchmark/scalability.csv");

        if (csvPath.getParent() != null) {
            Files.createDirectories(csvPath.getParent());
        }

        HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
        URI uri = URI.create(wsUrl);
        String httpBase = httpBase(uri);

        List<BenchmarkRow> rows = new ArrayList<>();

        for (int pairs : PAIR_COUNTS) {
            BenchmarkRow row = runScenario(
                client,
                httpBase,
                uri,
                pairs,
                SAMPLES_PER_SENDER
            );
            rows.add(row);
        }

        writeCsv(csvPath, rows);
        printTable(rows);
        System.out.println("\nCSV written to: " + csvPath.toAbsolutePath());
    }

    private static BenchmarkRow runScenario(
        HttpClient client,
        String httpBase,
        URI uri,
        int pairs,
        int samplesPerSender
    ) throws Exception {
        int clientCount = pairs * 2;
        int expectedSamples = pairs * samplesPerSender;

        // Every simulated client needs its own account so authenticated
        // CHAT/SYNC identity binding matches the no-spoofing server rules.
        String[] senderNames = new String[pairs];
        String[] receiverNames = new String[pairs];
        String[] senderTokens = new String[pairs];
        String[] receiverTokens = new String[pairs];
        for (int pair = 0; pair < pairs; pair++) {
            senderNames[pair] = "bench_s_" + pair;
            receiverNames[pair] = "bench_r_" + pair;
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

        List<Double> latenciesMs = Collections.synchronizedList(
            new ArrayList<>()
        );
        ConcurrentHashMap<String, Long> sendTimesNs =
            new ConcurrentHashMap<>();
        CountDownLatch helloAcks = new CountDownLatch(clientCount);
        CountDownLatch samples = new CountDownLatch(expectedSamples);

        List<BenchClient> clients = new ArrayList<>(clientCount);
        try {
            for (int pair = 0; pair < pairs; pair++) {
                BenchClient sender = BenchClient.open(
                    client,
                    uri,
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

            boolean allHello = helloAcks.await(15, TimeUnit.SECONDS);
            if (!allHello) {
                System.out.println(
                    "warning: only " +
                        (clientCount - helloAcks.getCount()) +
                        "/" +
                        clientCount +
                        " HELLO ACKs arrived; is WebSocket auth enabled?"
                );
            }

            List<CompletableFuture<Void>> senderTasks = new ArrayList<>();
            for (int pair = 0; pair < pairs; pair++) {
                BenchClient sender = clients.get(pair * 2);
                BenchClient receiver = clients.get(pair * 2 + 1);
                final int pairIndex = pair;
                senderTasks.add(
                    CompletableFuture.runAsync(() ->
                        sendSamples(
                            sender,
                            receiver.username,
                            pairIndex,
                            samplesPerSender,
                            sendTimesNs
                        )
                    )
                );
            }
            CompletableFuture
                .allOf(senderTasks.toArray(new CompletableFuture[0]))
                .join();

            boolean allSamples = samples.await(30, TimeUnit.SECONDS);
            if (!allSamples) {
                System.out.println(
                    "warning: only " +
                        (expectedSamples - samples.getCount()) +
                        "/" +
                        expectedSamples +
                        " CHAT samples arrived"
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
        double p95 = percentile(sorted, 95.0);
        return new BenchmarkRow(
            pairs,
            clientCount,
            sorted.length,
            avg,
            p95
        );
    }

    private static void sendSamples(
        BenchClient sender,
        String recipient,
        int pairIndex,
        int samples,
        ConcurrentHashMap<String, Long> sendTimesNs
    ) {
        for (int i = 0; i < samples; i++) {
            String msgId =
                "bench-" + pairIndex + "-" + i + "-" + System.nanoTime();
            sendTimesNs.put(msgId, System.nanoTime());
            try {
                sender.send(
                    chatFrame(msgId, sender.username, recipient, "ping-" + i)
                );
            } catch (RuntimeException e) {
                // One dead socket must not abort every other pair.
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

    private static String helloFrame(String user, String token) {
        return (
            "{\"msgId\":\"" +
            "hello-" +
            user +
            "-" +
            System.nanoTime() +
            "\",\"type\":\"HELLO\",\"from\":\"" +
            user +
            "\",\"to\":\"\",\"seq\":0,\"timestamp\":" +
            System.currentTimeMillis() +
            ",\"body\":\"" +
            token +
            "\"}"
        );
    }

    /** {@code ws://host:port/path} -> {@code http://host:port}. */
    private static String httpBase(URI wsUri) {
        String scheme = "wss".equalsIgnoreCase(wsUri.getScheme())
            ? "https"
            : "http";
        int port = wsUri.getPort();
        String host = wsUri.getHost();
        return scheme +
        "://" +
        host +
        (port > 0 ? ":" + port : "");
    }

    /**
     * Registers the benchmark user (409 is fine if it already exists) and logs
     * in, returning the session token. An empty token is returned when auth is
     * disabled on the server, which lets the same tool run in no-auth test mode.
     */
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
                "warning: login failed for " +
                    username +
                    " (" +
                    login.statusCode() +
                    "); continuing without a token"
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

    private static String chatFrame(
        String msgId,
        String from,
        String to,
        String body
    ) {
        return (
            "{\"msgId\":\"" +
            msgId +
            "\",\"type\":\"CHAT\",\"from\":\"" +
            from +
            "\",\"to\":\"" +
            to +
            "\",\"seq\":0,\"timestamp\":" +
            System.currentTimeMillis() +
            ",\"body\":\"" +
            body +
            "\"}"
        );
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) {
            return 0.0;
        }
        int idx = (int) Math.ceil((p / 100.0) * sorted.length) - 1;
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }

    private static void writeCsv(
        Path csvPath,
        List<BenchmarkRow> rows
    ) throws IOException {
        try (
            PrintWriter out = new PrintWriter(new FileWriter(csvPath.toFile()))
        ) {
            out.println(
                "pairs,clients,samples,avg_latency_ms,p95_latency_ms"
            );
            for (BenchmarkRow r : rows) {
                out.printf(
                    Locale.US,
                    "%d,%d,%d,%.3f,%.3f%n",
                    r.pairs,
                    r.clients,
                    r.samples,
                    r.avgLatencyMs,
                    r.p95LatencyMs
                );
            }
        }
    }

    private static void printTable(List<BenchmarkRow> rows) {
        System.out.println(
            "| Pairs (N) | Clients (2N) | Samples | Avg Latency (ms) | p95 Latency (ms) |"
        );
        System.out.println("| --- | --- | --- | --- | --- |");
        for (BenchmarkRow r : rows) {
            System.out.printf(
                Locale.US,
                "| %d | %d | %d | %.2f | %.2f |%n",
                r.pairs,
                r.clients,
                r.samples,
                r.avgLatencyMs,
                r.p95LatencyMs
            );
        }
    }

    /** One WebSocket client that records HELLO ACKs and receiver-side CHAT frames. */
    private static final class BenchClient implements WebSocket.Listener {

        private final String username;
        private final CountDownLatch helloAcks;
        private final ConcurrentHashMap<String, Long> sendTimesNs;
        private final CountDownLatch samples;
        private final List<Double> latenciesMs;
        private final StringBuilder buffer = new StringBuilder();
        private WebSocket ws;

        private BenchClient(
            String username,
            CountDownLatch helloAcks,
            ConcurrentHashMap<String, Long> sendTimesNs,
            CountDownLatch samples,
            List<Double> latenciesMs
        ) {
            this.username = username;
            this.helloAcks = helloAcks;
            this.sendTimesNs = sendTimesNs;
            this.samples = samples;
            this.latenciesMs = latenciesMs;
        }

        static BenchClient open(
            HttpClient client,
            URI uri,
            String username,
            String token,
            CountDownLatch helloAcks,
            ConcurrentHashMap<String, Long> sendTimesNs,
            CountDownLatch samples,
            List<Double> latenciesMs
        ) throws Exception {
            BenchClient c = new BenchClient(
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
            c.send(helloFrame(username, token));
            return c;
        }

        void send(String frame) {
            ws.sendText(frame, true);
        }

        void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(
                    2,
                    TimeUnit.SECONDS
                );
            } catch (Exception ignored) {}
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
                String type = jsonString(payload, "type");
                if ("ACK".equals(type)) {
                    // ACK body = acknowledged msgId. Only a HELLO ACK means the
                    // connection is ready; a CHAT ACK must not satisfy this latch.
                    String acked = jsonString(payload, "body");
                    if (acked != null && acked.startsWith("hello-")) {
                        helloAcks.countDown();
                    }
                } else if ("CHAT".equals(type)) {
                    measure(payload);
                }
            }
            webSocket.request(1);
            return null;
        }

        private void measure(String payload) {
            String msgId = jsonString(payload, "msgId");
            if (msgId == null) return;
            Long sentNs = sendTimesNs.remove(msgId);
            if (sentNs == null) return; // not a benchmark CHAT (or already measured)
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

    private record BenchmarkRow(
        int pairs,
        int clients,
        int samples,
        double avgLatencyMs,
        double p95LatencyMs
    ) {}
}
