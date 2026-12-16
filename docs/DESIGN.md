# Design Document

## 1. Overview

- **Goal:** provide a local real-time messaging server with account authentication, SQLite persistence, live `/stats` monitoring, and client-scalability benchmarking.
- **Architecture (draw this in the PDF):** browser client -> Javalin HTTP/WebSocket -> `MessageRouter` -> SQLite; `/stats` reads `MetricsRegistry`. Built with Java and Javalin, SQLite (`messaging.db`) for local storage, dual JSON and compact protocols, and a browser client plus `/stats` view.

## 2. Network and transport

- **Connectivity & firewall:** Devices connect over the same Wi-Fi network or phone hotspot using the host machine's LAN IP, allowing only the required server port/Java rule on the active network profile without exposing everything publicly.
- **Keepalive & disconnects:** WebSocket connections use a 10-second idle timeout so dead or airplane-mode clients are removed cleanly; the server echoes `PING`, and the intended client sends one every ~3 s. The web and desktop clients send a PING every 3 s, treat 6 s of silence as a dead link and reconnect with backoff 1/2/4/8/10 s. `ClientSession.send(...)` catches send errors so one disconnected client never disrupts others.

## 3. Application-layer protocols

- **Protocol A (JSON):** one JSON object per frame with named keys (`msgId`, `type`, `from`, `to`, `seq`, `timestamp`, `body`), full type names, JSON string escaping, and an example frame. Details and validation rules are in [`PROTOCOLS.md`](PROTOCOLS.md).
- **Protocol B (Compact):** positional text `T|msgId|from|to|seq|timestamp|base64(body)`, one-letter type codes (`H C A S P E`), exactly 7 fields, Base64 UTF-8 body, and no `|` in `msgId`/`from`/`to`. Details and an example are in [`PROTOCOLS.md`](PROTOCOLS.md).
- **How they differ:** format, type codes, escaping, strictness; measured frame size (JSON 137 B vs compact 73 B for a representative `hello` CHAT; see [`PROTOCOLS.md`](PROTOCOLS.md)). A/B latency is not measured yet.

## 4. Reliability

- Server: `msgId` dedup, ACK (body = acknowledged `msgId`), global `seq`, save-before-ACK, duplicate ACK, SYNC replay (sender or recipient).
- Client: keeps every sent CHAT in `pending` until its ACK, resends it with the same `msgId` after a reconnect, then sends SYNC with the highest `seq` it has seen; a set of shown `msgId`s hides duplicates.

## 5. Additional feature 1 - registration and persistent storage

- **What it does:** Registers new user accounts, authenticates logins with session tokens, can verify `HELLO` tokens before allowing session traffic, and persists users, sessions, and messages in SQLite.
- **How it works + main design decision:** Passwords are hashed using JDK PBKDF2 (`PBKDF2WithHmacSHA256`, 16-byte random salt, 65,536 iterations) and stored as `salt:hash`; `/api/register` and `/api/login` use `AuthService` and `UserRepository`, and session tokens are stored in SQLite (`sessions` table) so logins remain valid across server restarts.
- **Current wiring:** the login screen (C5) sends the token in `HELLO`, so `Main` now enforces WebSocket auth; a bad token gets `ERROR invalid token` and the client goes back to login.
- **Known limits:** Built for local course/demo testing rather than production security hardening (no token expiration/rotation or TLS termination inside the application).

## 6. Additional feature 2 - symmetric end-to-end encryption
- **What it does**
  - Message text is encrypted on the sending phone and decrypted on the receiving phone
  - The server only stores and forwards ciphertext (server log `RX [...]` lines show unreadable bodies)
  - Optional: leaving the passphrase empty turns encryption off
- **How it works**
  - Library: TweetNaCl (`client/nacl.min.js`, loaded locally, no CDN), `secretbox` = XSalsa20 + Poly1305
  - Key = first 32 bytes of SHA-512(passphrase); every member types the same passphrase at login
  - Each message gets a new random 24-byte nonce; `body = base64(nonce + tag + ciphertext)`
  - Only `body` is encrypted; `msgId`, `from`, `to`, `seq`, `timestamp` stay readable so the server can route, dedup and sync
  - A wrong passphrase or a changed message fails the Poly1305 check and shows `[cannot decrypt]`
- **Main design decision: key sharing**
  - The passphrase is shared face to face, never sent over the network, so the server can't learn the key
  - Why not WebCrypto: browsers only allow `crypto.subtle` on HTTPS/localhost, our phones use `http://<LAN-IP>`
  - The JavaFX desktop client does the same with BouncyCastle (`XSalsa20Engine` + `Poly1305`), so desktop and phones can read each other
- **Known limits**
  - One shared passphrase for the whole team: anyone who knows it can read every chat
  - No forward secrecy: if the passphrase leaks, old messages from the DB can be decrypted
  - Metadata (who talks to whom, when, message length) is still visible to the server
  - A weak passphrase can be guessed offline (no slow key derivation like PBKDF2/scrypt)

## 6b. Clients
- **Web client** (`client/`): plain HTML/CSS/JS, opens in any phone browser
  - One chat log per person + conversation list; start a chat by typing a username
  - Sent messages stay in `pending` (shown as "sending...") until the server ACKs the `msgId`
  - Reconnect with backoff 1/2/4/8/10 s; PING every 3 s, 6 s of silence = dead connection
  - On connect: HELLO (token), resend pending (same `msgId`, server ignores duplicates), SYNC with the highest `seq` seen
  - Dedup on screen with a set of shown `msgId`s; chat peer = `from == me ? to : from`
  - Chats, pending and last `seq` are kept in `localStorage`, so a page reload loses nothing
- **Desktop client** (`desktop-client/`): JavaFX app that speaks Protocol B (compact), using the Java-WebSocket library
  - Same reliability rules as the web client, so a JSON phone and a compact desktop chat normally

## 7. Performance evaluation

For EACH metric: setup (message size, number of clients, protocol, distance), 10+ samples, results table or chart, short explanation.

- **Throughput / scalability vs. number of clients (A):**
  - **Setup:** `LoadClient` against `localhost:8080`, JSON protocol, `N` sender/receiver pairs (2N clients), 12 samples per sender, bodies `ping-0` ... `ping-11`, distance = loopback (not Wi-Fi/hotspot).
  - **Results:** one local run (full CSV in [`server/benchmark/scalability.csv`](../server/benchmark/scalability.csv)):

    | Pairs (N) | Clients (2N) | Samples | Avg latency (ms) | p95 latency (ms) |
    | --------- | ------------ | ------- | ---------------- | ---------------- |
    | 2         | 4            | 24      | 172.83           | 295.64           |
    | 5         | 10           | 60      | 512.93           | 959.43           |
    | 10        | 20           | 120     | 868.55           | 1791.51          |
    | 25        | 50           | 300     | 2390.57          | 4430.63          |

  - **Explanation:** latency is the receiver-side `CHAT` delivery time (not server ACK). It rises with client count in this single loopback run; rerun on the target Wi-Fi/hotspot before quoting final numbers.
- **Latency (C):** see 7.1.
- **Protocol A vs B (B):** frame size is measured (JSON 137 B vs compact 73 B for a representative `hello` CHAT, 46.7% smaller); A/B latency/throughput benchmark is not measured yet.
- **Encryption overhead:** about 1-2 ms per message (see 7.1).

### 7.1 Latency (C)
- **Setup:** two browser tabs on the same laptop (same clock) logged in as `ali` and `sara`, 20 messages of 30 characters each, one every 250 ms, server on the same laptop
- **How:** `send -> ACK` = time from `ws.send` until the server ACK (includes saving to SQLite); `send -> received` = receiver clock minus the sender `timestamp`. Tap the status line to see the numbers
- **Results:**

| Case | Samples | Avg send -> ACK (ms) | Avg send -> received (ms) |
| ---- | ------- | -------------------- | ------------------------- |
| JSON, no encryption | 20 | 8.3 | 8.9 |
| JSON, encrypted | 20 | 10.1 | 10.9 |
| Compact, no encryption | 20 | 9.1 | 9.6 |
| Compact, encrypted | 20 | 9.8 | 10.6 |
| Phone near the AP | 16 | 94.3 | 44.3 |
| Phone far from the AP | 20 | 127.0 | 41.3 |

- **Explanation:** on one laptop the network is almost free, so most of the time is the server saving to SQLite before it ACKs. Encryption adds about 1-2 ms (secretbox on both sides plus a longer base64 body). JSON and compact are within 1 ms of each other here because the frames are small; the difference should show more on Wi-Fi. At first, messages replayed by SYNC right after login were counted as latency, which made the average jump to 3 s, so the client now only counts messages sent after it connected.

## 8. Team contributions

- **Member A (Salma):** Network/session setup and 10s idle timeout handling, `Main` wiring, `UserRepository`, `AuthService`, `/api/register` & `/api/login` & `HELLO` token checks, `/stats` & `stats.html`, `LoadClient` scalability benchmark, and `DESIGN.md` / `README.md` documentation.
- **Member B (Karim):** JSON and compact codecs, message routing/reliability (dedup, ACK, global seq, SYNC replay), SQLite message storage, unit tests, and `PROTOCOLS.md`. A/B latency benchmark (B8) still pending.
- **Member C (Adam):** web client (`index.html`, `app.js`, `style.css`): per-peer chat logs, pending/ACK/resend, reconnect + heartbeat + SYNC, dedup, login screen, protocol selection, TweetNaCl encryption, latency measurement; JavaFX desktop client (`desktop-client/`); encryption, clients and latency sections of this document.
