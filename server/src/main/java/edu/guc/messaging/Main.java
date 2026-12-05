package edu.guc.messaging;

import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.server.ChatServer;

/**
 * Entry point. Wires the components together and starts the server.
 * Run with:  mvn exec:java   (optionally: -Dexec.args="8080")
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) {
        ServerConfig config = ServerConfig.fromArgs(args);
        MetricsRegistry metrics = new MetricsRegistry();

        // TODO (Member A): create Database + repositories + AuthService here and pass them in.
        ChatServer server = new ChatServer(config, metrics);
        server.start();
    }
}
