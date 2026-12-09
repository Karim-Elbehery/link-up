package edu.guc.messaging.reliability;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.guc.messaging.config.ServerConfig;
import edu.guc.messaging.metrics.MetricsRegistry;
import edu.guc.messaging.server.ChatServer;
import edu.guc.messaging.storage.Database;
import edu.guc.messaging.storage.MessageRepository;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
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
 * End-to-end test of CHAT storing, dedup and SYNC replay (B1, B4, B5).
 * Starts the real server on a free port with a temp DB and talks to it
 * over real WebSockets (JSON protocol), like the phones do.
 *
 * ASSUMPTIONS (adjust if they do not match your code):
 *  - ServerConfig.fromArgs(new String[]{port}) reads the port from args[0]
 *  - ChatServer has start() and stop()  (add stop() = app.stop() if missing)
 *  - JSON keys: msgId, type, from, to, seq, timestamp, body
 */
class SyncReplayTest {

    private static final ObjectMapper M = new ObjectMapper();

    @TempDir
    Path tmp;

    private Database db; // new field, next to `server`
    private int port;
    private ChatServer server;
    private final List<Phone> phones = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        startServer();
    }

    private void startServer() throws SQLException, IOException {
        db = new Database(tmp.resolve("test.db").toString()); // was a local variable
        server = new ChatServer(
            ServerConfig.fromArgs(new String[] { String.valueOf(port) }),
            new MetricsRegistry(),
            new MessageRepository(db)
        );
        server.start();
    }

    @AfterEach
    void tearDown() {
        phones.forEach(Phone::close);
        server.stop();
        db.close(); // after the server stops, so nothing is still using the connection
    }

    // ---------- tests ----------

    @Test
    void missedMessagesAreReplayedInOrderExactlyOnce() throws Exception {
        Phone ali = login("ali");
        String id1 = chat(ali, "ali", "sara", "hello 1", newId());
        String id2 = chat(
            ali,
            "ali",
            "sara",
            "line1\nline2 | \\n \"q\" {x} \u0645\u0631\u062d\u0628\u0627",
            newId()
        );

        Phone sara = login("sara"); // sara was offline when these were sent
        sara.send("SYNC", "sara", "", "0", newId());
        List<JsonNode> got = sara.drain(600);

        assertEquals(2, got.size(), "exactly two frames, one per message");
        assertEquals("CHAT", got.get(0).get("type").asText());
        assertEquals(id1, got.get(0).get("msgId").asText());
        assertEquals(id2, got.get(1).get("msgId").asText());
        assertTrue(
            got.get(0).get("seq").asLong() < got.get(1).get("seq").asLong(),
            "seq order"
        );
        assertEquals(
            "line1\nline2 | \\n \"q\" {x} \u0645\u0631\u062d\u0628\u0627",
            got.get(1).get("body").asText(),
            "special characters survive"
        );
    }

    @Test
    void syncAfterSeqReturnsOnlyNewerMessages() throws Exception {
        Phone ali = login("ali");
        chat(ali, "ali", "sara", "one", newId());
        String id2 = chat(ali, "ali", "sara", "two", newId());

        Phone sara = login("sara");
        sara.send("SYNC", "sara", "", "0", newId());
        List<JsonNode> all = sara.drain(600);
        long firstSeq = all.get(0).get("seq").asLong();
        long lastSeq = all.get(1).get("seq").asLong();

        sara.send("SYNC", "sara", "", String.valueOf(firstSeq), newId());
        List<JsonNode> newer = sara.drain(600);
        assertEquals(1, newer.size());
        assertEquals(id2, newer.get(0).get("msgId").asText());

        sara.send("SYNC", "sara", "", String.valueOf(lastSeq), newId());
        assertTrue(
            sara.drain(600).isEmpty(),
            "nothing newer than the last seq"
        );
    }

    @Test
    void badSyncBodyGetsErrorAndConnectionSurvives() throws Exception {
        Phone sara = login("sara");
        sara.send("SYNC", "sara", "", "abc", newId());
        assertEquals("ERROR", sara.next().get("type").asText());

        sara.send("PING", "sara", "", "", newId()); // still alive
        // PING replies are filtered by Phone; the send must simply not throw
        assertTrue(sara.drain(300).isEmpty());
    }

    @Test
    void duplicateMsgIdIsAckedTwiceButStoredAndDeliveredOnce() throws Exception {
        Phone sara = login("sara"); // online: gets live delivery
        Phone ali = login("ali");

        chat(ali, "ali", "sara", "once", "dup-1");
        chat(ali, "ali", "sara", "once", "dup-1"); // chat() waits for an ACK each time

        List<JsonNode> live = sara.drain(600);
        assertEquals(1, live.size(), "live delivery happens once");

        sara.send("SYNC", "sara", "", "0", newId());
        assertEquals(1, sara.drain(600).size(), "stored once");
    }

    @Test
    void liveMessageArrivesOnceWithSeq() throws Exception {
        Phone sara = login("sara");
        Phone ali = login("ali");
        String id = chat(ali, "ali", "sara", "live", newId());

        JsonNode m = sara.next();
        assertEquals(id, m.get("msgId").asText());
        assertTrue(m.get("seq").asLong() > 0, "server stamped a seq");
        assertTrue(sara.drain(500).isEmpty(), "no second copy");
    }

    @Test
    void syncReachesOnlyTheAskingDevice() throws Exception {
        Phone ali = login("ali");
        chat(ali, "ali", "sara", "missed", newId());

        Phone sara1 = login("sara");
        Phone sara2 = login("sara");
        sara2.send("SYNC", "sara", "", "0", newId());

        assertEquals(1, sara2.drain(600).size());
        assertTrue(sara1.drain(600).isEmpty(), "other device gets nothing");
    }

    @Test
    void historyAndSeqSurviveServerRestart() throws Exception {
        Phone ali = login("ali");
        String id1 = chat(ali, "ali", "sara", "before restart", newId());

        server.stop();
        db.close();
        startServer(); // same DB file

        Phone ali2 = login("ali");
        String id2 = chat(ali2, "ali", "sara", "after restart", newId());

        Phone sara = login("sara");
        sara.send("SYNC", "sara", "", "0", newId());
        List<JsonNode> got = sara.drain(600);

        assertEquals(2, got.size());
        assertEquals(id1, got.get(0).get("msgId").asText());
        assertEquals(id2, got.get(1).get("msgId").asText());
        assertTrue(
            got.get(1).get("seq").asLong() > got.get(0).get("seq").asLong(),
            "seq continues, does not restart at 1"
        );
    }

    // ---------- helpers ----------

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    /** Connects, sends HELLO and waits for its ACK. */
    private Phone login(String user) throws Exception {
        Phone p = Phone.open(port, "/ws/json");
        phones.add(p);
        p.send("HELLO", user, "", "", newId());
        assertEquals(
            "ACK",
            p.next().get("type").asText(),
            "HELLO must be ACKed"
        );
        return p;
    }

    /** Sends a CHAT and waits for its ACK. Returns the msgId. */
    private String chat(
        Phone p,
        String from,
        String to,
        String body,
        String msgId
    ) throws Exception {
        p.send("CHAT", from, to, body, msgId);
        JsonNode ack = p.next();
        assertEquals("ACK", ack.get("type").asText());
        assertEquals(
            msgId,
            ack.get("body").asText(),
            "ACK body carries the msgId"
        );
        return msgId;
    }

    /** A fake phone: collects every received frame except PING. */
    static final class Phone implements WebSocket.Listener {

        private final BlockingQueue<JsonNode> inbox =
            new LinkedBlockingQueue<>();
        private final StringBuilder buf = new StringBuilder();
        private WebSocket ws;

        static Phone open(int port, String path) throws Exception {
            Phone p = new Phone();
            p.ws = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + path), p)
                .get(5, TimeUnit.SECONDS);
            return p;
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
            while ((m = inbox.poll(quietMs, TimeUnit.MILLISECONDS)) != null)
                out.add(m);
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

    @Test
    void syncNeverReturnsOtherUsersConversations() throws Exception {
        Phone ali = login("ali");
        chat(ali, "ali", "bob", "private", newId());
        chat(ali, "ali", "sara", "for sara", newId());

        Phone sara = login("sara");
        sara.send("SYNC", "sara", "", "0", newId());
        List<JsonNode> got = sara.drain(600);

        assertEquals(1, got.size());
        assertEquals("for sara", got.get(0).get("body").asText());
    }

    @Test
    void syncIncludesMessagesSentFromAnotherDevice() throws Exception {
        Phone sara1 = login("sara");
        String id = chat(sara1, "sara", "ali", "sent from phone 1", newId());

        Phone sara2 = login("sara"); // second device, fresh
        sara2.send("SYNC", "sara", "", "0", newId());
        List<JsonNode> got = sara2.drain(600);

        assertEquals(1, got.size());
        assertEquals(id, got.get(0).get("msgId").asText());
        assertEquals("sara", got.get(0).get("from").asText());
    }

    @Test
    void helloAloneDoesNotReplay() throws Exception {
        Phone ali = login("ali");
        chat(ali, "ali", "sara", "missed", newId());

        Phone sara = login("sara"); // HELLO only
        assertTrue(sara.drain(600).isEmpty(), "replay happens only on SYNC");
    }

    @Test
    void duplicateAfterRestartIsAckedButNotStoredOrDeliveredAgain() throws Exception {
        Phone ali = login("ali");
        chat(ali, "ali", "sara", "once", "dup-restart");

        server.stop();
        db.close();
        startServer(); // fresh process state: any in-memory set is gone

        Phone sara = login("sara");
        Phone ali2 = login("ali");
        chat(ali2, "ali", "sara", "once", "dup-restart"); // resend: must still get an ACK

        assertTrue(
            sara.drain(600).isEmpty(),
            "no live redelivery of a duplicate"
        );
        sara.send("SYNC", "sara", "", "0", newId());
        assertEquals(1, sara.drain(600).size(), "stored exactly once");
    }
}
