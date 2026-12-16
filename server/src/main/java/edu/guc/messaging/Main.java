package edu.guc.messaging;

import edu.guc.messaging.auth.AuthService;
import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.server.ChatServer;
import edu.guc.messaging.storage.Database;
import edu.guc.messaging.storage.MessageRepository;
import edu.guc.messaging.storage.UserRepository;

/**
 * Entry point. Wires the components together and starts the server.
 * Run with:  mvn exec:java   (optionally: -Dexec.args="8080")
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws Exception {
        ServerConfig config = ServerConfig.fromArgs(args);
        MetricsRegistry metrics = new MetricsRegistry();

        Database db = new Database(config.dbPath());
        UserRepository userRepo = new UserRepository(db);
        MessageRepository messageRepo = new MessageRepository(db);
        AuthService authService = new AuthService(userRepo);

        // The client login screen (C5) sends the token in HELLO, so WebSocket auth is on.
        ChatServer server = new ChatServer(
            config,
            metrics,
            authService,
            messageRepo,
            true
        );

        Runtime.getRuntime().addShutdownHook(
            new Thread(() -> {
                server.stop();
                db.close();
            })
        );

        server.start();
    }
}
