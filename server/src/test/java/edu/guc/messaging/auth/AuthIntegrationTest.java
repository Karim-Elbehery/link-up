package edu.guc.messaging.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.server.ChatServer;
import edu.guc.messaging.storage.Database;
import edu.guc.messaging.storage.MessageRepository;
import edu.guc.messaging.storage.UserRepository;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end auth coverage (P2-1 ... P2-7): HTTP register/login status codes,
 * token-gated HELLO, identity binding for CHAT/SYNC, and token persistence.
 */
class AuthIntegrationTest {

    private static final ObjectMapper M = new ObjectMapper();

    @TempDir
    Path tmp;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Phone> phones = new ArrayList<>();

    private int port;
    private String dbPath;
    private ChatServer server;
    private Database db;

    @BeforeEach
    void setUp() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        dbPath = tmp.resolve("auth.db").toString();
        startServer();
    }

    @AfterEach
    void tearDown() {
        phones.forEach(Phone::close);
        if (server != null) server.stop();
        if (db != null) db.close();
    }

    private void startServer() throws SQLException, IOException {
        db = new Database(dbPath);
        server = new ChatServer(
            ServerConfig.fromArgs(new String[] { String.valueOf(port) }),
            new MetricsRegistry(),
            new AuthService(new UserRepository(db)),
            new MessageRepository(db)
        );
        server.start();
    }

    // ---------- tests ----------

    @Test
    void registerLoginAndDuplicateReturnCorrectStatusCodes() throws Exception {
        HttpResponse<String> created = postJson(
            "/api/register",
            credentials("ali", "pw")
        );
        assertEquals(201, created.statusCode(), created.body());

        HttpResponse<String> duplicate = postJson(
            "/api/register",
            credentials("ali", "pw")
        );
        assertEquals(409, duplicate.statusCode(), duplicate.body());

        HttpResponse<String> blank = postJson("/api/register", "{}");
        assertEquals(400, blank.statusCode(), blank.body());

        HttpResponse<String> wrong = postJson(
            "/api/login",
            credentials("ali", "wrong")
        );
        assertEquals(401, wrong.statusCode(), wrong.body());

        HttpResponse<String> ok = postJson(
            "/api/login",
            credentials("ali", "pw")
        );
        assertEquals(200, ok.statusCode(), ok.body());
        assertFalse(
            M.readTree(ok.body()).path("token").asText().isBlank(),
            "login returns a token"
        );
    }

    @Test
    void validTokenIsAckedAndBlankOrBadTokenIsRejected() throws Exception {
        String token = registerAndLogin("ali", "pw");

        Phone good = connect();
        good.send("HELLO", "ali", "", token, newId());
        assertEquals("ACK", good.next().path("type").asText());

        Phone blank = connect();
        blank.send("HELLO", "ali", "", "", newId());
        assertEquals("ERROR", blank.next().path("type").asText());
        blank.send("CHAT", "ali", "bob", "not allowed", newId());
        assertEquals(
            "ERROR",
            blank.next().path("type").asText(),
            "CHAT before authentication is rejected"
        );

        Phone bad = connect();
        bad.send("HELLO", "ali", "", "not-a-real-token", newId());
        assertEquals("ERROR", bad.next().path("type").asText());
    }

    @Test
    void chatCannotSpoofSenderInAuthMode() throws Exception {
        String aliToken = registerAndLogin("ali", "pw");
        String saraToken = registerAndLogin("sara", "pw");

        Phone sara = login("sara", saraToken);
        Phone ali = login("ali", aliToken);

        ali.send("CHAT", "sara", "sara", "spoofed", newId());
        assertEquals("ERROR", ali.next().path("type").asText());
        assertTrue(
            sara.drain(400).isEmpty(),
            "a spoofed CHAT is not stored or delivered"
        );
    }

    @Test
    void syncCannotReadAnotherUsersHistory() throws Exception {
        String aliToken = registerAndLogin("ali", "pw");
        String victimToken = registerAndLogin("victim", "pw");

        Phone victim = login("victim", victimToken);
        victim.send("CHAT", "victim", "bob", "victim secret", newId());
        assertEquals("ACK", victim.next().path("type").asText());

        Phone ali = login("ali", aliToken);

        ali.send("SYNC", "ali", "", "0", newId());
        assertNoBody(ali.drain(600), "victim secret");

        // Trying to claim the victim's identity must not help.
        ali.send("SYNC", "victim", "", "0", newId());
        assertNoBody(ali.drain(600), "victim secret");
    }

    @Test
    void tokenStillWorksAfterServerRestart() throws Exception {
        String token = registerAndLogin("ali", "pw");

        server.stop();
        db.close();
        startServer(); // same DB file: sessions table survives

        login("ali", token); // login() asserts the HELLO ACK
    }

    @Test
    @SuppressWarnings("unchecked")
    void statsReportPerProtocolCountsAndNoFakeLatency() throws Exception {
        String token = registerAndLogin("ali", "pw");
        login("ali", token); // one JSON HELLO goes through ChatServer

        Map<String, Object> stats = server.stats();
        assertTrue(stats.containsKey("messagePerSecond"));
        assertFalse(
            stats.containsKey("avgLatencyMs"),
            "no hard-coded latency is reported"
        );

        Map<String, Long> counts = (Map<String, Long>) stats.get(
            "perProtocolCounts"
        );
        assertNotNull(counts);
        assertEquals(1L, counts.get("json"));
    }

    // ---------- helpers ----------

    private HttpResponse<String> postJson(String path, String json)
        throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
            URI.create("http://localhost:" + port + path)
        )
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String credentials(String username, String password) {
        ObjectNode body = M.createObjectNode();
        body.put("username", username);
        body.put("password", password);
        return body.toString();
    }

    private String registerAndLogin(String username, String password)
        throws Exception {
        HttpResponse<String> created = postJson(
            "/api/register",
            credentials(username, password)
        );
        assertEquals(201, created.statusCode(), created.body());

        HttpResponse<String> login = postJson(
            "/api/login",
            credentials(username, password)
        );
        assertEquals(200, login.statusCode(), login.body());

        String token = M.readTree(login.body()).path("token").asText();
        assertFalse(token.isBlank(), "login must return a token");
        return token;
    }

    private Phone connect() throws Exception {
        Phone phone = Phone.open(port, "/ws/json");
        phones.add(phone);
        return phone;
    }

    private Phone login(String user, String token) throws Exception {
        Phone phone = connect();
        phone.send("HELLO", user, "", token, newId());
        assertEquals(
            "ACK",
            phone.next().path("type").asText(),
            "HELLO with a valid token must be ACKed"
        );
        return phone;
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private static void assertNoBody(List<JsonNode> frames, String body) {
        assertTrue(
            frames.stream().noneMatch(f -> body.equals(f.path("body").asText())),
            "frame body must not leak: " + body
        );
    }

    /** A fake phone: collects every received frame except PING. */
    static final class Phone implements WebSocket.Listener {

        private final BlockingQueue<JsonNode> inbox =
            new LinkedBlockingQueue<>();
        private final StringBuilder buf = new StringBuilder();
        private WebSocket ws;

        static Phone open(int port, String path) throws Exception {
            Phone phone = new Phone();
            phone.ws = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + path), phone)
                .get(5, TimeUnit.SECONDS);
            return phone;
        }

        void send(
            String type,
            String from,
            String to,
            String body,
            String msgId
        ) throws Exception {
            ObjectNode n = M.createObjectNode();
            n.put("msgId", msgId);
            n.put("type", type);
            n.put("from", from);
            n.put("to", to);
            n.put("seq", 0);
            n.put("timestamp", System.currentTimeMillis());
            n.put("body", body);
            ws.sendText(M.writeValueAsString(n), true).get(5, TimeUnit.SECONDS);
        }

        /** Next frame, or fails the test after 3 s. */
        JsonNode next() throws Exception {
            JsonNode m = inbox.poll(3, TimeUnit.SECONDS);
            assertNotNull(m, "expected a frame but none arrived within 3 s");
            return m;
        }

        /** Collects frames until none arrives for quietMs. */
        List<JsonNode> drain(long quietMs) throws Exception {
            List<JsonNode> out = new ArrayList<>();
            JsonNode m;
            while ((m = inbox.poll(quietMs, TimeUnit.MILLISECONDS)) != null) {
                out.add(m);
            }
            return out;
        }

        void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
            } catch (Exception ignored) {}
        }

        @Override
        public void onOpen(WebSocket w) {
            w.request(1);
        }

        @Override
        public CompletionStage<?> onText(
            WebSocket w,
            CharSequence data,
            boolean last
        ) {
            buf.append(data);
            if (last) {
                try {
                    JsonNode m = M.readTree(buf.toString());
                    if (!"PING".equals(m.path("type").asText())) inbox.add(m);
                } catch (Exception e) {
                    throw new IllegalStateException(
                        "server sent non-JSON: " + buf,
                        e
                    );
                } finally {
                    buf.setLength(0);
                }
            }
            w.request(1);
            return null;
        }
    }
}
