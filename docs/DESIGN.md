# Design Document

## 1. Overview

- **Goal:** a local real-time messaging server with account authentication, SQLite persistence, two application-layer protocols, live `/stats` monitoring, and client-scalability benchmarking.
- **Architecture:** browser or JavaFX desktop client -> Javalin HTTP + WebSocket (`/ws/json`, `/ws/compact`) -> `MessageRouter` -> SQLite (`messaging.db`); `/api/register` and `/api/login` use `AuthService` + `UserRepository`; `/stats` reads `MetricsRegistry`. Built with Java 21 and Javalin, with a plain HTML/CSS/JS web client and a JavaFX desktop client.

## 2. Network and transport

- **Connectivity and firewall:** devices connect over the same Wi-Fi network or phone hotspot using the host machine's LAN IP; only the required server port (8080) / Java rule is allowed on the active network profile, without exposing everything publicly.
- **Keepalive and disconnects:** WebSocket connections use a 10-second idle timeout so dead or airplane-mode clients are removed cleanly. The server echoes `PING`; clients send a `PING` every 3 s, treat 6 s of silence as a dead link, and reconnect with backoff 1/2/4/5 s (5 s cap, plus a 5 s connect watchdog). `ClientSession.send(...)` catches send and encoding errors so one disconnected client never disrupts others.

## 3. Application-layer protocols

Both protocols run over WebSocket and carry the same logical message with seven fields: `msgId, type, from, to, seq, timestamp, body`.

**Message types (both protocols):**

| Type  | Direction                             | Meaning                       | `body`                                      |
| ----- | ------------------------------------- | ----------------------------- | ------------------------------------------- |
| HELLO | client -> server                      | identifies the connection     | login token from `/api/login` (checked)     |
| CHAT  | client -> server, server -> recipient | chat message                  | text, or Base64 ciphertext when encrypted   |
| ACK   | server -> client                      | "received/saved this `msgId`" | acknowledged `msgId`                        |
| SYNC  | client -> server                      | replay everything after seq N | last seq seen in decimal (`0`/empty = all)  |
| PING  | both                                  | heartbeat                     | empty; echoed back, not counted in `/stats` |
| ERROR | server -> client                      | frame or operation rejected   | reason text                                 |

An ACK's `body` is the acknowledged `msgId`; the ACK frame itself has a new `msgId`. Every received frame except `PING` is counted in `/stats`.

**Field meanings and rules:**

| Field       | Set by                                         | Rules                                                                                                                                                                     |
| ----------- | ---------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `msgId`     | sender (client or server)                      | unique per logical message, non-empty and pipe-free for CHAT; primary dedup key; replies get a fresh UUID                                                                 |
| `type`      | sender                                         | one of the six names above; compact uses `H C A S P E`                                                                                                                    |
| `from`      | client for HELLO/CHAT/SYNC; server for replies | username; with WebSocket auth, CHAT/SYNC use the authenticated session and a mismatching `from` is rejected; non-empty and pipe-free for CHAT; server frames use `server` |
| `to`        | client for CHAT; server for replies            | recipient username, non-empty and pipe-free for CHAT; empty for HELLO/SYNC; ACK/PING echo address the sender                                                              |
| `seq`       | server for CHAT; clients send `0`              | global increasing number assigned before saving; replies use `0`; SYNC's `body` is the last seq the client has                                                            |
| `timestamp` | client for HELLO/CHAT; server for replies      | epoch milliseconds; not used for ordering (`seq` is)                                                                                                                      |
| `body`      | sender                                         | per-type value above; JSON escapes it, compact Base64-encodes its UTF-8 bytes                                                                                             |

**Protocol A - JSON (`/ws/json`):**

- One JSON object per WebSocket text frame with the seven named keys; `type` uses full names; `seq` and `timestamp` are JSON numbers; strings are JSON-escaped, so `body` may contain `|`, newlines, quotes, Arabic, etc.
- Example: `{"msgId":"123e4567-e89b-42d3-a456-426614174000","type":"CHAT","from":"ali","to":"sara","seq":42,"timestamp":1760000000000,"body":"hi"}`
- Rules/errors: Jackson strict mapping rejects unknown fields; missing string fields become `""`; `type` is required. CHAT requires non-empty pipe-free `msgId`, `from`, `to`, and with auth `from` must match the session user. Invalid JSON, missing/unknown `type`, wrong field types, blank identity fields, or a pipe in the identity fields produce `ERROR`.

**Protocol B - Compact (`/ws/compact`):**

- Grammar: `frame = type "|" msgId "|" from "|" to "|" seq "|" timestamp "|" base64(body)`; `type = "H" | "C" | "A" | "S" | "P" | "E"`.
- Exactly 7 fields (empty fields preserved); `seq` and `timestamp` are decimal signed 64-bit integers; `body` is Base64 of the UTF-8 bytes; `msgId`, `from`, `to` are unescaped and must not contain `|`.
- Example (body `hello`): `C|123e4567-e89b-42d3-a456-426614174000|ali|sara|42|1760000000000|aGVsbG8=`
- Rules/errors: field count not 7, unknown type code, non-numeric `seq`/`timestamp`, invalid Base64, or a pipe in an identity field produces `ERROR`; `CompactCodec.encode` and `compact.js` throw instead of emitting shifted fields. The server rejects pipes in identity fields for both protocols, so a JSON sender cannot break a compact recipient.

**How they differ:** named keys vs. positional fields; full type names vs. one-letter codes; JSON escaping vs. Base64 body; tolerant Jackson mapping vs. strict 7-field count. Measured frame size for the same representative CHAT (UUID `msgId`, `ali` -> `sara`, seq 42, timestamp 1760000000000): body `hello` is JSON **137 B** vs. compact **73 B** (46.7% smaller); body `مرحبا` is JSON **142 B** vs. compact **81 B** (43.0% smaller). A/B latency and throughput are measured in section 8.

## 4. Reliability

- **Server:** `msgId` dedup (duplicate is ACKed again, not stored twice), ACK with body = `msgId`, global `seq`, save-before-ACK (failed save -> `ERROR` and no ACK), SYNC replay in seq order for messages where the user is sender or recipient.
- **Client:** keeps every sent CHAT in `pending` until its ACK, resends it with the same `msgId` after reconnect, then sends SYNC with the highest `seq` seen; a set of shown `msgId`s hides duplicates. Duplicates can consume a `seq` and leave gaps, so clients compare `seq > lastSeq`, not contiguity.

## 5. Additional feature 1 - registration and persistent storage

- **What it does:** registers new accounts, authenticates logins with session tokens, verifies `HELLO` tokens before allowing session traffic, and persists users, sessions, and messages in SQLite.
- **How it works + main design decision:** passwords are hashed with JDK PBKDF2 (`PBKDF2WithHmacSHA256`, 16-byte random salt, 65,536 iterations) and stored as `salt:hash`. `/api/register` and `/api/login` use `AuthService` + `UserRepository`; random 24-byte tokens are stored in SQLite (`sessions` table), so logins survive server restarts. `Main` enforces WebSocket auth: a bad token gets `ERROR invalid token` and the client returns to login. The server rejects `|` in usernames so both protocols can frame every username.
- **Known limits:** built for local course/demo testing rather than production hardening (no token expiration/rotation or TLS termination inside the application).

## 6. Additional feature 2 - symmetric end-to-end encryption

- **What it does:** message text is encrypted on the sending phone and decrypted on the receiving phone; the server only stores and forwards ciphertext (server `RX [...]` log lines show unreadable bodies). Leaving the passphrase empty turns encryption off.
- **How it works:** TweetNaCl (`client/nacl.min.js`, loaded locally, no CDN) `secretbox` = XSalsa20 + Poly1305. Key = first 32 bytes of SHA-512(passphrase); every member types the same passphrase at login. Each message gets a new random 24-byte nonce; `body = base64(nonce + tag + ciphertext)`. Only `body` is encrypted; `msgId`, `from`, `to`, `seq`, `timestamp` stay readable so the server can route, dedup and sync. A wrong passphrase or changed message fails the Poly1305 check and shows `[cannot decrypt]`.
- **Main design decision (key sharing):** the passphrase is shared face to face and never sent over the network, so the server cannot learn the key. WebCrypto was not used because browsers only allow `crypto.subtle` on HTTPS/localhost while phones use `http://<LAN-IP>`. The JavaFX desktop client does the same with BouncyCastle (`XSalsa20Engine` + `Poly1305`), so desktop and phones can read each other.
- **Known limits:** one shared passphrase for the whole team; no forward secrecy (a leaked passphrase decrypts old DB messages); metadata (who/when/length) is visible to the server; a weak passphrase can be guessed offline (no slow KDF for the key).

## 7. Clients

- **Web client (`client/`):** plain HTML/CSS/JS usable in any phone browser; one chat log per person plus a conversation list; sent messages stay in `pending` ("sending...") until ACK. Reconnects with backoff 1/2/4/5 s, PING every 3 s, 6 s silence = dead link; on connect sends HELLO (token), resends pending (same `msgId`, server ignores duplicates), and sends SYNC with the highest `seq` seen. Dedup on screen with a set of shown `msgId`s; chat peer = `from == me ? to : from`; chats, pending and last `seq` persist in `localStorage`.
- **Desktop client (`desktop-client/`):** JavaFX app that speaks Protocol B (compact) using Java-WebSocket, with the same reliability rules, so a JSON phone and a compact desktop chat normally.

## 8. Performance evaluation

Each metric gives setup, 10+ samples, results, and an explanation. Runs are on one laptop with loopback networking unless stated.

### 8.1 Throughput / scalability vs. number of clients

- **Setup:** `LoadClient` against `localhost:8080`, Protocol A (JSON), `N` sender/receiver pairs (2N authenticated clients), 12 samples per sender, bodies `ping-0` ... `ping-11` (constant small size), loopback.
- **Results** (100% of samples delivered; full CSV in [`server/benchmark/scalability.csv`](../server/benchmark/scalability.csv)):

| Pairs (N) | Clients (2N) | Samples | Avg latency (ms) | p95 latency (ms) |
| --------- | ------------ | ------- | ---------------- | ---------------- |
| 2         | 4            | 24      | 66.50            | 130.04           |
| 5         | 10           | 60      | 413.27           | 762.51           |
| 10        | 20           | 120     | 736.99           | 1518.16          |
| 25        | 50           | 300     | 1510.77          | 3038.92          |

- **Explanation:** latency is receiver-side `CHAT` delivery time (not server ACK). It rises with client count because every CHAT is saved synchronously to the single SQLite connection before forwarding, with per-frame server logging and the same JVM/CPU shared by 2N clients; this is a single loopback run, so rerun on the target Wi-Fi/hotspot before quoting final numbers.

### 8.2 Protocol A vs. Protocol B

- **Setup:** `ProtocolBenchmark` against `localhost:8080`, 5 sender/receiver pairs (10 authenticated clients) per protocol, 20 samples per sender = 100 samples per protocol, bodies `ping-0` ... `ping-19`, loopback. Measures receiver-side delivery latency and encoded CHAT frame size (full CSV in [`server/benchmark/protocol_comparison.csv`](../server/benchmark/protocol_comparison.csv)).
- **Results:**

| Protocol    | Clients | Samples | Avg latency (ms) | p95 latency (ms) | Avg CHAT frame (B) |
| ----------- | ------- | ------- | ---------------- | ---------------- | ------------------ |
| A (JSON)    | 10      | 100     | 368.18           | 722.52           | 128.0              |
| B (compact) | 10      | 100     | 422.19           | 832.92           | 64.5               |

- **Explanation:** compact CHAT frames are about half the size (64.5 B vs. 128.0 B, ~50% smaller), but delivery latency is not lower here (the small difference is within run-to-run noise). Both protocols share the same server path - parse, synchronous SQLite save, logging, forward - so at ~100-byte frames the wire-size saving is negligible on loopback; it should matter more on a bandwidth-constrained link.

### 8.3 Browser latency and encryption overhead

- **Setup:** two browser tabs on the same laptop (same clock) logged in as `ali` and `sara`, 20 messages of 30 characters each, one every 250 ms, server on the same laptop; four cases: JSON/compact with encryption off/on. `send -> ACK` is time from `ws.send` until the server ACK (includes SQLite save); `send -> received` is receiver clock minus sender `timestamp` (tap the status line to see numbers).
- **Results:**

| Case                   | Samples | Avg send -> ACK (ms) | Avg send -> received (ms) |
| ---------------------- | ------- | -------------------- | ------------------------- |
| JSON, no encryption    | 20      | 8.3                  | 8.9                       |
| JSON, encrypted        | 20      | 10.1                 | 10.9                      |
| Compact, no encryption | 20      | 9.1                  | 9.6                       |
| Compact, encrypted     | 20      | 9.8                  | 10.6                      |
| Phone near the AP      | 20      | 79.8                 | 51.3                      |
| Phone far from the AP  | 20      | 127.0                | 41.3                      |

- **Explanation:** on one laptop the network is almost free, so most of the time is the server saving to SQLite before it ACKs. Encryption adds about 1-2 ms (secretbox on both sides plus a longer Base64 body). JSON and compact are within 1 ms of each other because the frames are small. Early on, messages replayed by SYNC right after login were counted as latency (average jumped to 3 s), so the client now only counts messages sent after it connected.

## 9. Team contributions

- **Member A (Salma):** network/session setup and 10 s idle timeout handling, `Main` wiring, `UserRepository`, `AuthService`, `/api/register`, `/api/login`, `HELLO` token checks, `/stats` + `stats.html`, `LoadClient` scalability benchmark, and `DESIGN.md` / `README.md` documentation.
- **Member B (Karim):** JSON and compact codecs, message routing/reliability (dedup, ACK, global seq, SYNC replay), SQLite message storage, unit tests, `PROTOCOLS.md`, and the A/B `ProtocolBenchmark`.
- **Member C (Adam):** web client (`index.html`, `app.js`, `style.css`): per-peer chat logs, pending/ACK/resend, reconnect + heartbeat + SYNC, dedup, login screen, protocol selection, TweetNaCl encryption, latency measurement; JavaFX desktop client (`desktop-client/`); encryption, clients and latency sections of this document.
