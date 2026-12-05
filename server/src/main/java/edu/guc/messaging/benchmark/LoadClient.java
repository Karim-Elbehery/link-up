package edu.guc.messaging.benchmark;

/**
 * Command-line load generator for the performance section of the report.
 * Run with: mvn exec:java -Dexec.mainClass=edu.guc.messaging.benchmark.LoadClient -Dexec.args="..."
 *
 * Idea: open N simulated clients (java.net.http.WebSocket), have pairs send M messages each,
 * measure send->receive time, and print avg / p95 latency and throughput as CSV for the report.
 *
 * Who fills this in:
 *   Member A - scalability  (vary N)
 *   Member B - protocol comparison (json vs compact)
 *   Member C - encrypted vs unencrypted
 * TODO: agree on one shared CSV format first.
 */
public final class LoadClient {

    public static void main(String[] args) {
        System.out.println(
            "LoadClient: not implemented yet. See the class comment."
        );
    }
}
