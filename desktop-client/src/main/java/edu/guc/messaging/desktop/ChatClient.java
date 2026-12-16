package edu.guc.messaging.desktop;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;

// Network part of the desktop app. Same rules as app.js:
// pending until ACK, resend + SYNC on reconnect, dedup by msgId, PING every 3 s.
public class ChatClient {

    public interface Listener {
        void onStatus(String text);

        void onChat(String peer, String msgId, String text, boolean mine);

        void onAck(String msgId);

        void onError(String reason);
    }

    private final String host;
    private final int port;
    private final Listener listener;

    private String me;
    private String token = "";
    private byte[] key = null; // null = no encryption

    private WebSocketClient ws = null;
    private final Map<String, Msg> pending = new LinkedHashMap<>();
    private final Set<String> shown = new HashSet<>();
    private long lastSeq = 0;
    private long lastRx = 0;
    private int retry = 1000;
    private boolean stopped = false;
    private final Timer timer = new Timer(true);

    private final Map<String, Long> sentAt = new HashMap<>();
    private final List<Long> ackTimes = new ArrayList<>();

    public ChatClient(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    // login

    public void register(String username, String password) throws IOException {
        String[] r = post("/api/register", username, password);
        if (!r[0].startsWith("2")) {
            throw new IOException(errorText(r[1], "register failed (" + r[0] + ")"));
        }
    }

    public void login(String username, String password) throws IOException {
        String[] r = post("/api/login", username, password);
        if (!r[0].startsWith("2")) {
            throw new IOException(errorText(r[1], "wrong username or password"));
        }
        token = jsonField(r[1], "token"); // answer is {"username":"...","token":"..."}
        me = username;
    }

    // returns {status code, body}
    private String[] post(String path, String username, String password) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL("http://" + host + ":" + port + path).openConnection();
        con.setRequestMethod("POST");
        con.setConnectTimeout(5000);
        con.setReadTimeout(5000);
        con.setDoOutput(true);
        con.setRequestProperty("Content-Type", "application/json");
        String json = "{\"username\":\"" + escape(username) + "\",\"password\":\"" + escape(password) + "\"}";
        OutputStream os = con.getOutputStream();
        os.write(json.getBytes(StandardCharsets.UTF_8));
        os.close();

        int code = con.getResponseCode();
        InputStream is = code < 400 ? con.getInputStream() : con.getErrorStream();
        String body = "";
        if (is != null) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[1024];
            int n;
            while ((n = is.read(chunk)) != -1) buf.write(chunk, 0, n);
            is.close();
            body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
        con.disconnect();
        return new String[] {String.valueOf(code), body};
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String jsonField(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static String errorText(String body, String fallback) {
        String e = jsonField(body, "error"); // server errors look like {"error":"..."}
        return e.isEmpty() ? fallback : e;
    }

    // connection

    public void start(String passphrase) {
        if (passphrase != null && !passphrase.isEmpty()) {
            key = SecretBox.keyFromPassphrase(passphrase);
        }
        connect();
        timer.scheduleAtFixedRate(new TimerTask() {
            public void run() {
                heartbeat();
            }
        }, 3000, 3000);
    }

    public synchronized void stop() {
        stopped = true;
        timer.cancel();
        if (ws != null) ws.close();
        ws = null;
    }

    private synchronized void connect() {
        if (stopped) return;
        listener.onStatus("connecting to " + host + ":" + port + " ...");
        URI uri = URI.create("ws://" + host + ":" + port + "/ws/compact");
        ws = new WebSocketClient(uri, new Draft_6455(), null, 5000) {
            public void onOpen(ServerHandshake handshake) {
                opened(this);
            }

            public void onMessage(String text) {
                handleFrame(text);
            }

            public void onClose(int code, String reason, boolean remote) {
                closed(this);
            }

            public void onError(Exception e) {
                System.out.println("websocket error: " + e.getMessage());
            }
        };
        ws.connect();
    }

    private synchronized void opened(WebSocketClient socket) {
        if (socket != ws) return;
        retry = 1000;
        lastRx = System.currentTimeMillis();
        listener.onStatus("online as " + me + " (compact" + (key != null ? ", encrypted" : "") + ")");
        send(Msg.create("HELLO", me, "", token));
        for (Msg m : pending.values()) {
            send(m); // same msgId so the server ignores it if it already saved it
        }
        send(Msg.create("SYNC", me, "", String.valueOf(lastSeq)));
    }

    private synchronized void closed(WebSocketClient socket) {
        if (socket != ws) return; // an old socket we already gave up on
        ws = null;
        listener.onStatus("offline, reconnecting in " + retry / 1000 + " s ...");
        scheduleReconnect();
    }

    private synchronized void scheduleReconnect() {
        if (stopped) return;
        timer.schedule(new TimerTask() {
            public void run() {
                connect();
            }
        }, retry);
        retry = Math.min(retry * 2, 10000);
    }

    private synchronized void heartbeat() {
        if (ws == null || !ws.isOpen()) return;
        if (System.currentTimeMillis() - lastRx > 6000) {
            // nothing for 6 s, the connection is dead (wifi off never sends a close)
            WebSocketClient old = ws;
            ws = null;
            old.close();
            listener.onStatus("connection lost, reconnecting...");
            scheduleReconnect();
            return;
        }
        send(Msg.create("PING", me, "", ""));
    }

    private boolean send(Msg m) {
        if (ws == null || !ws.isOpen()) return false;
        try {
            ws.send(m.toCompact());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // chat

    public synchronized String sendChat(String to, String text) {
        String body = key != null ? SecretBox.encryptText(text, key) : text;
        Msg m = Msg.create("CHAT", me, to, body);
        pending.put(m.msgId, m);
        shown.add(m.msgId);
        sentAt.put(m.msgId, System.currentTimeMillis());
        send(m);
        return m.msgId;
    }

    private synchronized void handleFrame(String raw) {
        lastRx = System.currentTimeMillis();
        Msg m;
        try {
            m = Msg.fromCompact(raw);
        } catch (IllegalArgumentException e) {
            System.out.println("bad frame: " + raw);
            return;
        }

        if (m.type.equals("ACK")) {
            ack(m.body);
        } else if (m.type.equals("CHAT")) {
            ack(m.msgId); // our own message came back, so the server has it
            if (m.seq > lastSeq) lastSeq = m.seq;
            if (!shown.add(m.msgId)) return; // already shown
            boolean mine = m.from.equals(me);
            String peer = mine ? m.to : m.from;
            String text = key != null ? SecretBox.decryptText(m.body, key) : m.body;
            listener.onChat(peer, m.msgId, text, mine);
        } else if (m.type.equals("ERROR")) {
            listener.onError(m.body);
        }
    }

    private void ack(String msgId) {
        if (pending.remove(msgId) == null) return;
        Long t = sentAt.remove(msgId);
        if (t != null) ackTimes.add(System.currentTimeMillis() - t);
        listener.onAck(msgId);
    }

    public synchronized String latencyReport() {
        if (ackTimes.isEmpty()) return "no samples yet";
        long sum = 0;
        for (long t : ackTimes) sum += t;
        return "send to ACK: " + ackTimes.size() + " samples, avg " + (sum / ackTimes.size()) + " ms\n"
                + "encryption " + (key != null ? "on" : "off") + "\nall: " + ackTimes;
    }
}
