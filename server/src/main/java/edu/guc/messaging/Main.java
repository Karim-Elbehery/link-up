package edu.guc.messaging;

import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.server.ChatServer;
import edu.guc.messaging.storage.Database;
import edu.guc.messaging.storage.MessageRepository;

/**
 * Entry point. Wires the components together and starts the server.
 * Run with:  mvn exec:java   (optionally: -Dexec.args="8080")
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.fromArgs(args);
        MetricsRegistry metrics = new MetricsRegistry();

        // Minimal wiring by B so the router can persist. TODO (Member A): add UserRepository + AuthService here.
        Database db = new Database("messaging.db");
        MessageRepository messages = new MessageRepository(db);

        ChatServer server = new ChatServer(config, metrics, messages);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
    }
}
