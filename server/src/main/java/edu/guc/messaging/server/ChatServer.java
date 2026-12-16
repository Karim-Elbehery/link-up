package edu.guc.messaging.server;

import edu.guc.messaging.auth.AuthService;
import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.protocol.CompactCodec;
import edu.guc.messaging.protocol.JsonCodec;
import edu.guc.messaging.protocol.Message;
import edu.guc.messaging.protocol.MessageType;
import edu.guc.messaging.protocol.ProtocolCodec;
import edu.guc.messaging.protocol.ProtocolException;
import edu.guc.messaging.reliability.MessageRouter;
import edu.guc.messaging.storage.DuplicateUserException;
import edu.guc.messaging.storage.MessageRepository;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.staticfiles.Location;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HTTP + WebSocket server. OWNER: Member A.
 *
 *   GET /            -> the web client (../client, packaged under /public)
 *   GET /stats       -> live metrics as JSON
 *   WS  /ws/json     -> Protocol A (JSON)
 *   WS  /ws/compact  -> Protocol B (compact)
 *
 * Key rule: an exception on ONE client must never affect the others,
 * so every handler catches its own errors.
 */
public final class ChatServer {

    private static final Logger log = LoggerFactory.getLogger(ChatServer.class);

    /** A phone in airplane mode never sends a close. Silent for this long = dead connection. */
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(10);

    private final ServerConfig config;
    private final MetricsRegistry metrics;
    private final ConnectionManager connections = new ConnectionManager();
    private final MessageRouter router;
    private final AuthService authService;
    private final MessageRepository repository;
    private Javalin app; // set in start(), needed by stop()

    /** Production constructor: auth service is used for HTTP auth and for WebSocket identity. */
    public ChatServer(
        ServerConfig config,
        MetricsRegistry metrics,
        AuthService authService,
        MessageRepository repository
    ) {
        this(config, metrics, authService, repository, authService != null);
    }

    /**
     * Explicit switch for tests and benchmark tools: registration/login still
     * work through {@code authService}, while WebSocket identity can be left in
     * no-auth mode when {@code enforceWebSocketAuth} is false. Production
     * ({@code Main}) always enables WebSocket auth.
     */
    public ChatServer(
        ServerConfig config,
        MetricsRegistry metrics,
        AuthService authService,
        MessageRepository repository,
        boolean enforceWebSocketAuth
    ) {
        this.config = config;
        this.metrics = metrics;
        this.authService = authService;
        this.repository = repository;
        this.router = new MessageRouter(
            connections,
            metrics,
            repository,
            enforceWebSocketAuth ? authService : null
        );
    }

    /** Test/legacy overload: no auth service, WebSocket auth disabled. */
    public ChatServer(
        ServerConfig config,
        MetricsRegistry metrics,
        MessageRepository repository
    ) {
        this(config, metrics, null, repository, false);
    }

    public void start() {
        app = Javalin.create(cfg -> {
            cfg.staticFiles.add("/public", Location.CLASSPATH);
            // Clients send a PING every ~3 s, so a healthy connection is never idle for 10 s.
            cfg.jetty.modifyWebSocketServletFactory(factory ->
                factory.setIdleTimeout(IDLE_TIMEOUT)
            );
        });

        app.get("/stats", ctx -> ctx.json(metrics.snapshot()));
        app.get("/health", ctx -> ctx.result("ok"));

        app.post("/api/register", ctx -> {
            if (authService == null) {
                ctx.status(503).json(
                    Map.of("error", "authentication disabled")
                );
                return;
            }
            Map<String, Object> body = readBody(ctx);
            if (body == null) {
                ctx.status(400).json(Map.of("error", "JSON body required"));
                return;
            }
            String username = text(body.get("username")).trim();
            String password = text(body.get("password"));
            if (username.isEmpty() || password.isEmpty()) {
                ctx.status(400).json(
                    Map.of("error", "username and password required")
                );
                return;
            }
            try {
                authService.register(username, password);
                ctx.status(201).json(Map.of("username", username));
            } catch (DuplicateUserException e) {
                ctx.status(409).json(Map.of("error", message(e)));
            } catch (IllegalArgumentException e) {
                ctx.status(400).json(Map.of("error", message(e)));
            } catch (IllegalStateException e) {
                log.error("register failed", e);
                ctx.status(500).json(Map.of("error", message(e)));
            }
        });

        app.post("/api/login", ctx -> {
            if (authService == null) {
                ctx.status(503).json(
                    Map.of("error", "authentication disabled")
                );
                return;
            }
            Map<String, Object> body = readBody(ctx);
            if (body == null) {
                ctx.status(400).json(Map.of("error", "JSON body required"));
                return;
            }
            String username = text(body.get("username")).trim();
            String password = text(body.get("password"));
            if (username.isEmpty() || password.isEmpty()) {
                ctx.status(400).json(
                    Map.of("error", "username and password required")
                );
                return;
            }
            try {
                Optional<String> token = authService.login(username, password);
                if (token.isEmpty()) {
                    ctx.status(401).json(
                        Map.of("error", "invalid credentials")
                    );
                    return;
                }
                ctx.status(200).json(
                    Map.of("username", username, "token", token.get())
                );
            } catch (IllegalArgumentException e) {
                ctx.status(400).json(Map.of("error", message(e)));
            } catch (IllegalStateException e) {
                log.error("login failed", e);
                ctx.status(500).json(Map.of("error", message(e)));
            }
        });

        registerWebSocket(app, "/ws/json", new JsonCodec());
        registerWebSocket(app, "/ws/compact", new CompactCodec());

        app.start(config.host(), config.port());
        log.info(
            "Server listening on port {}. Open http://<laptop-LAN-IP>:{}/ on your phone.",
            config.port(),
            config.port()
        );
    }

    private void registerWebSocket(
        Javalin app,
        String path,
        ProtocolCodec codec
    ) {
        app.ws(path, ws -> {
            ws.onConnect(ctx -> {
                connections.add(new ClientSession(ctx, codec));
                metrics.connectionOpened();
            });

            ws.onMessage(ctx -> {
                ClientSession session = connections.get(ctx.sessionId());
                if (session == null) return;
                String raw = ctx.message();
                try {
                    Message msg = codec.decode(raw);
                    if (msg.type() != MessageType.PING) {
                        metrics.messageReceived(codec.name(), raw.length());
                        // The TA inspects this log in the encryption check: bodies must be ciphertext.
                        log.info("RX [{}] {}", codec.name(), raw);
                    }
                    router.handle(session, msg);
                } catch (ProtocolException e) {
                    metrics.messageReceived(codec.name(), raw.length());
                    metrics.protocolError();
                    log.warn("Bad frame [{}] {}", codec.name(), raw);
                    session.send(
                        Message.of(
                            MessageType.ERROR,
                            session.username(),
                            e.getMessage()
                        )
                    );
                } catch (RuntimeException e) {
                    log.error("Unexpected error handling a message", e);
                }
            });

            ws.onClose(ctx -> {
                // Graceful close (or idle timeout): remove just this session; everyone else keeps working.
                if (
                    connections.remove(ctx.sessionId()) != null
                ) metrics.connectionClosed();
            });

            ws.onError(ctx -> {
                log.warn(
                    "WebSocket error on session {}: {}",
                    ctx.sessionId(),
                    ctx.error()
                );
                if (
                    connections.remove(ctx.sessionId()) != null
                ) metrics.connectionClosed();
            });
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readBody(Context ctx) {
        try {
            Object parsed = ctx.bodyAsClass(Map.class);
            return parsed instanceof Map ? (Map<String, Object>) parsed : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private static String message(Exception e) {
        return e.getMessage() == null
            ? e.getClass().getSimpleName()
            : e.getMessage();
    }

    /** For tests / debugging. */
    public Map<String, Object> stats() {
        return metrics.snapshot();
    }

    /** Stops the HTTP/WebSocket server. Used by tests (and could be used by a shutdown hook). */
    public void stop() {
        if (this.app != null) {
            app.stop();
        }
    }
}
