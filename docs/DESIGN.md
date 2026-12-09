# Design Document (source of the PDF)

**PDF rules (each missed rule costs 0.25):** max **3 pages**, **single-spaced**, **11-12 pt** font, PDF file, clear section headings, bullets instead of long paragraphs. Commit the PDF to the repo.

## 1. Overview (A)
- **Goal:** provide a local real_time messaging server with account authentication, SQLite persistence, live '/stats' monitoring, and client-scalability benchmarking.
- **architecture diagram, technology choices and why:** Built with java and javalin over HTTP/WebSockets, SQLite ('messaging.db') for local storage, dual JSON and compact protocols, and a browser client plus '/stats' view.

## 2. Network and transport (A)
- **Connectivity & firewall:** Devices connect over the same Wi-Fi network or phone hotspot using the host machine's LAN IP, allowing only the required server port/Java rule on the active network profile without exposing everything publicly.
- **Keepalive & disconnects:** WebSocket connections over TCP use periodic heartbeats plus a 10-second idle timeout so dead or airplane-mode clients drop cleanly, while ClientSession.send(...) catches send errors so one disconnected client never disrupts others.

## 3. Application-layer protocols (B) - 3 pts
- **Protocol A (JSON):** message types, format, meaning of each field, rules, example frame
- **Protocol B (Compact):** message types, format, meaning of each field, rules, example frame
- **How they differ:** format, type codes, escaping, strictness, measured size/latency

## 4. Reliability (B)
- `msgId` dedup, ACK, global `seq`, save-before-ACK, replay on reconnect, client resend

## 5. Additional feature 1 - registration and persistent storage (A)
- **What it does:** Registers new user accounts, authenticates logins with session tokens, verifies `HELLO` tokens before allowing session traffic, and persists users, sessions, and messages in SQLite.
- **How it works + main design decision:** Passwords are hashed using JDK PBKDF2 (`PBKDF2WithHmacSHA256`, 16-byte random salt, 65,536 iterations) and stored as `salt:hash`; `/api/register` and `/api/login` use `AuthService` and `UserRepository`, and session tokens are stored in SQLite (`sessions` table) so logins remain valid across server restarts.
- **Known limits:** Built for local course/demo testing rather than production security hardening (no token expiration/rotation or TLS termination inside the application).
-*

## 6. Additional feature 2 - symmetric end-to-end encryption (C)
- **What it does**
- **How it works + main design decision** (algorithm and library, how the key reaches both phones without the server seeing it)
- **Known limits** (e.g. shared passphrase, metadata like sender/recipient/time is visible to the server)

## 7. Performance evaluation (A, B, C) - 3 metrics
For EACH metric: setup (message size, number of clients, protocol, distance), 10+ samples, results table or chart, short explanation.
- Latency (C), throughput/scalability vs number of clients (A), protocol A vs B (B)
- Optional: encrypted vs unencrypted
- **Throughput / scalability vs. number of clients (A):**
  - **Setup:** Run `LoadClient` against the server across `N = 2, 5, 10, 25` clients with 10+ samples per run on the local network/hotspot, recording message size, protocol, and distance.
  - **Results:** [Paste your measured table/values from `LoadClient` / `scalability.csv` and a brief explanation of how throughput/latency behaves as `N` increases.]
## 8. Team contributions
- **Member A:** Network/session setup and 10s idle timeout handling, `Main` wiring, `UserRepository`, `AuthService`, `/api/register` & `/api/login` & `HELLO` token checks, `/stats` & `stats.html`, `LoadClient` scalability benchmark, and `DESIGN.md` / `README.md` documentation.
-
