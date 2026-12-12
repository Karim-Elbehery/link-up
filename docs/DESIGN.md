# Design Document

## 1. Overview

- **Goal:** provide a local real-time messaging server with account authentication, SQLite persistence, live `/stats` monitoring, and client-scalability benchmarking.
- **Architecture (draw this in the PDF):** browser client -> Javalin HTTP/WebSocket -> `MessageRouter` -> SQLite; `/stats` reads `MetricsRegistry`. Built with Java and Javalin, SQLite (`messaging.db`) for local storage, dual JSON and compact protocols, and a browser client plus `/stats` view.

## 2. Network and transport

- **Connectivity & firewall:** Devices connect over the same Wi-Fi network or phone hotspot using the host machine's LAN IP, allowing only the required server port/Java rule on the active network profile without exposing everything publicly.
- **Keepalive & disconnects:** WebSocket connections use a 10-second idle timeout so dead or airplane-mode clients are removed cleanly; the server echoes `PING`, and the intended client sends one every ~3 s. The bundled `client/app.js` does not send heartbeats or auto-reconnect yet (see Status in README). `ClientSession.send(...)` catches send errors so one disconnected client never disrupts others.

## 3. Application-layer protocols

- **Protocol A (JSON):** one JSON object per frame with named keys (`msgId`, `type`, `from`, `to`, `seq`, `timestamp`, `body`), full type names, JSON string escaping, and an example frame. Details and validation rules are in [`PROTOCOLS.md`](PROTOCOLS.md).
- **Protocol B (Compact):** positional text `T|msgId|from|to|seq|timestamp|base64(body)`, one-letter type codes (`H C A S P E`), exactly 7 fields, Base64 UTF-8 body, and no `|` in `msgId`/`from`/`to`. Details and an example are in [`PROTOCOLS.md`](PROTOCOLS.md).
- **How they differ:** format, type codes, escaping, strictness; measured frame size (JSON 137 B vs compact 73 B for a representative `hello` CHAT; see [`PROTOCOLS.md`](PROTOCOLS.md)). A/B latency is not measured yet.

## 4. Reliability

- Server: `msgId` dedup, ACK (body = acknowledged `msgId`), global `seq`, save-before-ACK, duplicate ACK, SYNC replay (sender or recipient).
- Client: ACK handling/resend and SYNC-on-reconnect are planned but not implemented in `app.js` yet, so the bundled client does not provide reliable delivery by itself.

## 5. Additional feature 1 - registration and persistent storage

- **What it does:** Registers new user accounts, authenticates logins with session tokens, can verify `HELLO` tokens before allowing session traffic, and persists users, sessions, and messages in SQLite.
- **How it works + main design decision:** Passwords are hashed using JDK PBKDF2 (`PBKDF2WithHmacSHA256`, 16-byte random salt, 65,536 iterations) and stored as `salt:hash`; `/api/register` and `/api/login` use `AuthService` and `UserRepository`, and session tokens are stored in SQLite (`sessions` table) so logins remain valid across server restarts.
- **Current wiring:** the HTTP endpoints are live, but `Main` passes `enforceWebSocketAuth=false` until the browser login screen (C5) can send a token in `HELLO`.
- **Known limits:** Built for local course/demo testing rather than production security hardening (no token expiration/rotation or TLS termination inside the application).

## 6. Additional feature 2 - symmetric end-to-end encryption

- **Status:** planned but not implemented in this build; `client/app.js` currently sends plain `body` text. Do not claim encryption in the demo or PDF.
- **Planned design:** the same passphrase typed on every phone derives a shared key; encrypt `body` before sending and decrypt on receive; the server stores and forwards only ciphertext.
- **Known limits (when implemented):** a shared passphrase is only as strong as how it is distributed, and metadata (`from`, `to`, `timestamp`, `seq`) remains visible to the server.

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
- **Latency (C):** not measured yet (client-side latency task pending).
- **Protocol A vs B (B):** frame size is measured (JSON 137 B vs compact 73 B for a representative `hello` CHAT, 46.7% smaller); A/B latency/throughput benchmark is not measured yet.
- **Encryption overhead:** not applicable yet (encryption not implemented).

## 8. Team contributions

- **Member A (Salma):** Network/session setup and 10s idle timeout handling, `Main` wiring, `UserRepository`, `AuthService`, `/api/register` & `/api/login` & `HELLO` token checks, `/stats` & `stats.html`, `LoadClient` scalability benchmark, and `DESIGN.md` / `README.md` documentation.
- **Member B (Karim):** JSON and compact codecs, message routing/reliability (dedup, ACK, global seq, SYNC replay), SQLite message storage, unit tests, and `PROTOCOLS.md`. A/B latency benchmark (B8) still pending.
- **Member C (Adam):** browser client skeleton (`index.html`, `app.js`, `style.css`); per-peer logs, ACK/resend, reconnect/heartbeat/SYNC, login screen, compact selection, and encryption are not implemented yet.
