# Team Plan (internal)

This is our working plan. The graded README is `../README.md`; the graded PDF is built from `DESIGN.md`. Grading rubric: 34 points (14 demo/oral, 6 extra features, 9 PDF, 5 presentation/repo).

## 0. Run it

```bash
cd server
mvn test                  # compile + run tests
mvn compile exec:java     # start the server on port 8080 (Ctrl+C to stop)
mvn package               # build target/messaging-system.jar (use for the demo)
java -jar target/messaging-system.jar 8080
```

Phone: `http://<laptop-LAN-IP>:8080/` on the same Wi-Fi/hotspot. Stats: `/stats`.
The template was **not compiled** by its author. If something doesn't compile (e.g. the idle-timeout line in `ChatServer`), fixing it is task A2.

## 1. What the template does vs. Our Tasks

| Already works                                                                    | Missing (your tasks)                                       |
| -------------------------------------------------------------------------------- | ---------------------------------------------------------- |
| Server starts, serves `client/`, many WebSocket clients                          | Nothing is saved: a message to an offline phone is lost    |
| `/ws/json` + `/ws/compact`, both codecs, tests incl. special characters          | Web page only speaks JSON; no compact                      |
| `PING` echo, 10 s idle timeout, frame logging, delivery to all devices of a user | No dedup, no resend, no reconnect, no login, no encryption |
| Textarea (multi-line), `pre-wrap` display, UTF-8-safe base64 helpers             | One shared log, no per-user chats                          |
| `/stats` JSON counters                                                           | No stats page, no benchmarks, no PDF                       |

Terms: **ACK** = "I got message X". **Dedup** = ignore an ID you already handled. **seq** = global counter the server stamps on every message ("give me everything after #41"). **Heartbeat** = a PING every 3 s so both sides notice a dead connection.

## 2. How one message must flow

1. Phone A makes a message with a random `msgId` and sends it **(C)**.
2. Server decodes it with the right codec **(works)**.
3. Router: seen this `msgId`? **(B)** -> next `seq` **(B)** -> **save to SQLite (B)** -> ACK to A **(B)**.
4. Forward to every online device of the recipient (works); if offline it waits in the DB **(B)**.
5. A keeps the message in `pending` until the ACK arrives, and **resends** after a reconnect **(C)**.
6. A reconnecting phone sends `SYNC lastSeq`; the server replays everything newer **(B + C)**.

## 3. Rules

- Edit only your own files. Merge to `main` small commits, everyone commits daily (commits are graded per person).
- `main` must always build. Review PRs within a few hours.

## 4. Tasks per person (top to bottom)

### Member A - Server, accounts, metrics (files: `server/.../server/`, `metrics/`, `auth/`, `UserRepository`, `Main`, `client/stats.html`)

| #   | Task                                                                                                                                                                                    | Done when                                                                      |
| --- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------ |
| A1  | Network: LAN IP, firewall/hotspot, connect all phones + a laptop browser                                                                                                                | `/stats` shows all of them in `activeConnections`                              |
| A2  | Make it compile and robust: wrap `ClientSession.send` in try/catch (sending to a dead phone must not throw); verify the 10 s idle timeout                                               | Airplane mode on one phone: its count drops within ~10 s, others keep chatting |
| A3  | In `Main`: create `Database`, `UserRepository`, `MessageRepository`, `AuthService`; pass `MessageRepository` and `AuthService` into `MessageRouter` (agree constructor with B on Day 1) | Server starts, `messaging.db` appears                                          |
| A4  | `UserRepository`: `create`, `findPasswordHash`, `saveToken`, `findUsernameByToken` (example below)                                                                                      | Unit test passes; duplicate username fails                                     |
| A5  | `AuthService`: PBKDF2 (`javax.crypto.SecretKeyFactory`) with random salt, store `salt:hash`; `login` returns a random token saved in the DB; `usernameForToken`                         | Wrong password rejected; tokens still valid after a server restart             |
| A6  | `POST /api/register`, `POST /api/login` in `ChatServer`; `MessageRouter` HELLO rejects an invalid token (with B)                                                                        | `curl` register + login works; bad token gets ERROR                            |
| A7  | `/stats`: add messages/second (last 10 s) and per-protocol counts; add `client/stats.html` refreshing every second with `fetch`                                                         | Numbers change live while chatting, no reload                                  |
| A8  | Scalability benchmark in `benchmark/LoadClient` (N simulated clients via `java.net.http.WebSocket`; CSV of avg/p95 latency) for N = 2, 5, 10, 25; 10+ samples each                      | CSV + table                                                                    |
| A9  | PDF sections: network, server, accounts (what it does / how it works + main design decision / known limits); run steps for `../README.md`                                               | Sections in `DESIGN.md`                                                        |

**Example (A4 - `create`):**

```java
public void create(String username, String passwordHash) {
    String sql = "INSERT INTO users(username, password_hash, created_at) VALUES (?,?,?)";
    synchronized (db.connection()) {
        try (PreparedStatement ps = db.connection().prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();            // fails if username already exists (PRIMARY KEY)
        } catch (SQLException e) {
            throw new IllegalStateException("Username taken or DB error", e);
        }
    }
}
```

### Member B - Protocols & reliability (files: `protocol/`, `reliability/`, `MessageRepository`, `client/compact.js`, `docs/PROTOCOLS.md`)

| #   | Task                                                                                                                                                                                                        | Done when                                                                  |
| --- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------- |
| B1  | In `MessageRouter` CHAT: in-memory dedup (example below)                                                                                                                                                    | Same `msgId` twice delivers once                                           |
| B2  | Validate frames (CHAT needs non-empty `from` and `to`, else ERROR); extend `CodecRoundTripTest`                                                                                                             | `mvn test` passes                                                          |
| B3  | `MessageRepository`: `save` (INSERT; `false` if `msg_id` exists), `nextSeq()` (`AtomicLong` initialised from `SELECT MAX(seq)`), `findForUserAfter(user, seq)` (sender OR recipient = user, ordered by seq) | Unit test with a temp DB file                                              |
| B4  | CHAT flow **in this order**: duplicate? -> ACK and stop; assign `seq`; `save`; ACK sender; deliver                                                                                                          | Message to an offline user survives in the DB                              |
| B5  | `SYNC` (and HELLO): `body` = client's last seq; send each message from `findForUserAfter` as its **own** frame                                                                                              | Offline phone gets every missed message exactly once                       |
| B6  | Dedup from the DB (`save` returning false = duplicate)                                                                                                                                                      | Restart server: duplicates still ignored; `seq` continues, no restart to 1 |
| B7  | Protocol B end to end: write `encodeCompact` / `decodeCompact` in `client/compact.js`; test JSON phone <-> compact phone **including the airplane-mode reconnect on compact**                               | Both directions + sync work on both protocols                              |
| B8  | Protocol comparison benchmark: frame size, latency, throughput for A vs B; 10+ samples                                                                                                                      | CSV + table                                                                |
| B9  | `docs/PROTOCOLS.md` (every message type, every field, rules, error cases, how A and B differ) + the PDF protocol section                                                                                    | Matches the code                                                           |

**How A and B must differ (worth 1 pt + PDF pt):** JSON = named keys, JSON escaping, full type names. Compact = positional fields, one-letter type codes, Base64 body, strict 7 fields. Explain these in PROTOCOLS.md and show the measured frame-size difference.

**Example (B1):**

```java
private final Set<String> seen = ConcurrentHashMap.newKeySet();

case CHAT -> {
    if (!seen.add(msg.msgId())) {                       // add() returns false if already present
        reply(session, Message.of(MessageType.ACK, msg.from(), msg.msgId()));
        return;                                         // duplicate: ACK again, do nothing else
    }
    // ... assign seq, save, ACK, deliver ...
}
```

### Member C - Web client, encryption, docs (files: `client/` except `compact.js`/`stats.html`, `docs/DESIGN.md`, `../README.md`)

| #   | Task                                                                                                                                                                                                    | Done when                                                    |
| --- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------ |
| C1  | Per-user chat logs (example below): conversation list + one log per peer + a way to start a chat by typing a username                                                                                   | Messages from different people never mix                     |
| C2  | `pending` map: store each sent CHAT by `msgId`, delete on ACK, show "sending..." until then                                                                                                             | Unsent messages stay marked                                  |
| C3  | Reconnect + heartbeat (example below): backoff 1/2/4/10 s, resend `pending`, then `SYNC` with the highest `seq` seen (in `localStorage`)                                                                | Airplane mode on/off: the chat recovers by itself in seconds |
| C4  | Dedup what is shown: keep a `Set` of shown `msgId`s. Chat peer = `from === me ? to : from` (so replayed history and your own messages from another device land in the right chat)                       | Reconnect and second-device login show every message once    |
| C5  | Register/login screen -> `/api/register`, `/api/login`; token in the HELLO `body`                                                                                                                       | Wrong password shows an error                                |
| C6  | Protocol dropdown: "Compact" connects to `/ws/compact` and uses `encodeCompact`/`decodeCompact` from B                                                                                                  | Compact phone chats with JSON phone                          |
| C7  | Encryption with TweetNaCl (download `nacl.min.js` into `client/`, no CDN): same passphrase typed on every phone -> key; encrypt `body` before sending, decrypt on receive (example below)               | Server log (`RX [...]` lines) shows unreadable bodies        |
| C8  | Measure end-to-end latency (10+ messages) and, if time allows, encryption overhead                                                                                                                      | Numbers in a table                                           |
| C9  | `docs/DESIGN.md` -> PDF (**max 3 pages, single-spaced, 11-12 pt**, bullets); encryption section (what / how + key sharing decision / known limits); final `../README.md`; **commit the PDF and README** | PDF + README in the repo                                     |

Check (C): Arabic, quotes, braces, `|`, `\`, literal `\n` and `\t`, and multi-line text arrive exactly as typed, in both protocols.

**Example (C1):**

```js
const chats = {}; // { "sara": [ {text, mine:true}, ... ], "omar": [...] }
let currentPeer = null;

function addMessage(peer, text, mine) {
  (chats[peer] ||= []).push({ text, mine });
  if (peer === currentPeer) renderLog();
}
function renderLog() {
  $("log").innerHTML = "";
  for (const m of chats[currentPeer] || [])
    addLine(m.text, m.mine ? "me" : "them");
}
// on receive:  addMessage(m.from, m.body, false)   (use the peer formula from C4)
// on send:     addMessage(to, text, true)
```

**Example (C3 - heartbeat + reconnect):**

```js
let lastRx = Date.now(),
  retry = 1000;

function scheduleReconnect() {
  setTimeout(connect, retry);
  retry = Math.min(retry * 2, 10000);
}

// in connect():  ws.onopen = () => { retry = 1000; lastRx = Date.now(); /* HELLO, resend pending, SYNC */ };
//                ws.onmessage = (e) => { lastRx = Date.now(); /* ...handle... */ };
//                ws.onclose = scheduleReconnect;

setInterval(() => {
  if (!ws || ws.readyState !== WebSocket.OPEN) return;
  if (Date.now() - lastRx > 6000) {
    // nothing heard for 6 s: connection is dead
    const old = ws;
    old.onclose = null; // don't wait for a close event that may never come
    try {
      old.close();
    } catch (_) {}
    scheduleReconnect();
    return;
  }
  sendMessage("PING");
}, 3000);

window.addEventListener("online", () => {
  // network came back
  if (!ws || ws.readyState !== WebSocket.OPEN) connect();
});
```

**Example (C7 - encryption):**

```js
const key = nacl.hash(new TextEncoder().encode(passphrase)).slice(0, 32);
function encrypt(text) {
  const nonce = nacl.randomBytes(24);
  const box = nacl.secretbox(new TextEncoder().encode(text), nonce, key);
  const all = new Uint8Array(24 + box.length);
  all.set(nonce);
  all.set(box, 24);
  return btoa(String.fromCharCode(...all));
}
function decrypt(b64) {
  const all = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  const plain = nacl.secretbox.open(all.slice(24), all.slice(0, 24), key);
  return plain ? new TextDecoder().decode(plain) : "[cannot decrypt]";
}
```

Why not WebCrypto: browsers only enable `crypto.subtle` on HTTPS/localhost, so it is missing on `http://<LAN-IP>`.

## 5. Rubric -> where it is earned

| Rubric item                                            | Tasks                                                    |
| ------------------------------------------------------ | -------------------------------------------------------- |
| All clients connect / simultaneous clients             | A1, A2, A7                                               |
| Reconnect sync                                         | B5, C3, C4, gate Day 2                                   |
| Metrics (live, no reload)                              | A7                                                       |
| Encapsulation (special chars, multi-line, rapid sends) | B2, C-check, template textarea                           |
| No loss / no duplication (both scenarios)              | B1, B3-B6, C2, C4                                        |
| Bi-directional, only on intended phone                 | C1, B4                                                   |
| UI with distinct chats                                 | C1                                                       |
| 2 protocols (3 pts)                                    | B7, B9, C6, A8/B8                                        |
| Closed socket (count -1 within ~10 s)                  | A2, C3 heartbeat                                         |
| Extra: accounts + persistence (3 checks)               | A4-A6, B3, B6, C4, C5                                    |
| Extra: encryption (3 checks)                           | C7, server `RX` log, DESIGN.md key-sharing               |
| PDF protocols / extras / performance (9 pts)           | B9, A9, C9, A8, B8, C8                                   |
| PDF format + sections (1.5)                            | C9 (3 pages, 11-12 pt, single-spaced, headings, bullets) |
| README + PDF in repo, structure (4 pts)                | C9, A9, folders `server/` `client/` `docs/`              |
| Commits / oral                                         | everyone, daily                                          |

The sheet grades **three** performance metrics. Plan: latency (C8), throughput vs clients (A8), protocol comparison (B8). Each needs setup (message size, clients, protocol, distance), 10+ samples, a table or chart, and a short explanation.

## 6. Demo-day checklist

- Every phone: auto-lock set to ~10 min. Use the **same laptop, phones and hotspot** as the evaluation for a full test run beforehand.
- Hotspot client isolation blocks phone-to-laptop traffic. Test early; use a router or another hotspot if it does.
- Accounts pre-registered; the URL is printed on the server console (it must stay stable: no config edits on phones).
- Have a laptop browser ready for the "new device joins mid-chat" test.
- Demo order: connect all -> circle A->B->C->A -> two simultaneous sends -> airplane mode on B and back -> kill a tab (count drops) -> switch protocol and repeat the airplane test -> `/stats` live -> second-device login shows history -> restart server -> show `RX` log with ciphertext.
- Backups: second laptop with the repo built, jar on a USB stick.

## 7. Oral defense: everyone must answer

Why WebSocket and not raw TCP? How does dedup work? What if an ACK is lost? What does the server do when a socket closes or goes silent? How does reconnect sync work? How is the key shared and who can read messages? How do the two protocols differ? How was latency measured? Open the code for any of these within ~30 s.
