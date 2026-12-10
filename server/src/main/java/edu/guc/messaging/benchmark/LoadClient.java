package edu.guc.messaging.benchmark;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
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

public final class LoadClient {

    private static final List<Integer> CLIENT_COUNTS = List.of(2, 5, 10, 25);
    private static final int SAMPLES_PER_CLIENT = 12; // >= 10 samples each

    public static void main(String[] args) throws Exception {
        String wsUrl =
            args.length > 0 ? args[0] : "ws://localhost:7070/ws/json";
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

        List<BenchmarkRow> rows = new ArrayList<>();

        for (int n : CLIENT_COUNTS) {
            BenchmarkRow row = runScenario(
                client,
                URI.create(wsUrl),
                n,
                SAMPLES_PER_CLIENT
            );
            rows.add(row);
        }

        writeCsv(csvPath, rows);
        printTable(rows);
        System.out.println("\nCSV written to: " + csvPath.toAbsolutePath());
    }

    private static BenchmarkRow runScenario(
        HttpClient client,
        URI uri,
        int numClients,
        int samplesPerClient
    ) throws Exception {
        List<Double> latenciesMs = Collections.synchronizedList(
            new ArrayList<>()
        );
        CountDownLatch readyLatch = new CountDownLatch(numClients);
        CountDownLatch doneLatch = new CountDownLatch(numClients);
        List<WebSocket> sockets = Collections.synchronizedList(
            new ArrayList<>()
        );

        for (int c = 0; c < numClients; c++) {
            final int clientIndex = c;
            ConcurrentHashMap<String, Long> sendTimesNs =
                new ConcurrentHashMap<>();
            CountDownLatch clientSamplesLatch = new CountDownLatch(
                samplesPerClient
            );

            CompletableFuture<WebSocket> wsFuture = client
                .newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(
                    uri,
                    new WebSocket.Listener() {
                        private final StringBuilder textBuffer =
                            new StringBuilder();

                        @Override
                        public void onOpen(WebSocket webSocket) {
                            sockets.add(webSocket);
                            readyLatch.countDown();
                            webSocket.request(1);
                        }

                        @Override
                        public CompletionStage<?> onText(
                            WebSocket webSocket,
                            CharSequence data,
                            boolean last
                        ) {
                            textBuffer.append(data);
                            if (last) {
                                String payload = textBuffer.toString();
                                textBuffer.setLength(0);
                                long nowNs = System.nanoTime();
                                sendTimesNs.forEach((id, sentNs) -> {
                                    if (payload.contains(id)) {
                                        Long prev = sendTimesNs.remove(id);
                                        if (prev != null) {
                                            latenciesMs.add(
                                                (nowNs - prev) / 1_000_000.0
                                            );
                                            clientSamplesLatch.countDown();
                                        }
                                    }
                                });
                            }
                            webSocket.request(1);
                            return null;
                        }

                        @Override
                        public void onError(
                            WebSocket webSocket,
                            Throwable error
                        ) {
                            while (clientSamplesLatch.getCount() > 0) {
                                clientSamplesLatch.countDown();
                            }
                        }
                    }
                );

            wsFuture.join();

            new Thread(() -> {
                try {
                    WebSocket ws = wsFuture.join();
                    String user = "load_user_" + clientIndex;
                    ws.sendText(
                        "{\"type\":\"HELLO\",\"from\":\"" +
                            user +
                            "\",\"to\":\"server\",\"body\":\"bench\"}",
                        true
                    );

                    for (int i = 0; i < samplesPerClient; i++) {
                        String msgId =
                            "bench-" +
                            clientIndex +
                            "-" +
                            i +
                            "-" +
                            System.nanoTime();
                        sendTimesNs.put(msgId, System.nanoTime());
                        String frame =
                            "{\"type\":\"CHAT\",\"msgId\":\"" +
                            msgId +
                            "\",\"from\":\"" +
                            user +
                            "\",\"to\":\"" +
                            user +
                            "\",\"body\":\"ping-" +
                            i +
                            "\"}";
                        ws.sendText(frame, true);
                        Thread.sleep(25);
                    }

                    clientSamplesLatch.await(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                } finally {
                    doneLatch.countDown();
                }
            }).start();
        }

        readyLatch.await(15, TimeUnit.SECONDS);
        doneLatch.await(30, TimeUnit.SECONDS);

        for (WebSocket ws : sockets) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(
                    2,
                    TimeUnit.SECONDS
                );
            } catch (Exception ignored) {}
        }

        double[] sorted = latenciesMs
            .stream()
            .mapToDouble(Double::doubleValue)
            .toArray();
        Arrays.sort(sorted);

        double avg =
            sorted.length == 0
                ? 0.0
                : Arrays.stream(sorted).average().orElse(0.0);
        double p95 = percentile(sorted, 95.0);
        return new BenchmarkRow(numClients, sorted.length, avg, p95);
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
            out.println("clients,samples,avg_latency_ms,p95_latency_ms");
            for (BenchmarkRow r : rows) {
                out.printf(
                    Locale.US,
                    "%d,%d,%.3f,%.3f%n",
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
            "| Clients (N) | Samples | Avg Latency (ms) | p95 Latency (ms) |"
        );
        System.out.println("| --- | --- | --- | --- |");
        for (BenchmarkRow r : rows) {
            System.out.printf(
                Locale.US,
                "| %d | %d | %.2f | %.2f |%n",
                r.clients,
                r.samples,
                r.avgLatencyMs,
                r.p95LatencyMs
            );
        }
    }

    private record BenchmarkRow(
        int clients,
        int samples,
        double avgLatencyMs,
        double p95LatencyMs
    ) {}
}
