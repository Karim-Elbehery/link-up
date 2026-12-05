# CSEN 503 - Real-Time Client-Server Messaging System

A real-time chat application. One laptop runs the **server** (Java); each phone opens the **client** (a web page) on the same local network and chats through the server.

- **Server:** Java 21, Maven, Javalin (HTTP + WebSocket), SQLite
- **Client:** plain HTML/CSS/JavaScript (works in a phone browser, no install)
- **Team:**
  - Karim Elbehery -- 64-4140 -- T-25
  - Salma Islam -- 64-XXXX -- T-XX
  - Adam Mohamed -- 64-XXXX -- T-XX

## Features

- Many simultaneous clients; two-way chat with a separate chat log per user
- Reliable delivery: no loss, no duplicates, messages sent while a phone is offline arrive when it reconnects
- Two application-layer protocols over WebSocket: **A** (JSON) and **B** (compact positional text) - see [`docs/PROTOCOLS.md`](docs/PROTOCOLS.md)
- Live server metrics at `/stats` and `/stats.html`
- Additional features: **registration/login with persistent history** and **symmetric end-to-end encryption**
- Handles dropped connections: a closed or silent phone is removed within about 10 seconds and nobody else is affected

## Repository layout

```
client/        web client (index.html, app.js, compact.js, style.css, stats.html)
server/        Java server (Maven project)
  src/main/java/edu/guc/messaging/
    server/        WebSocket server, connections, sessions
    protocol/      Message model and the two protocol codecs
    reliability/   message routing: dedup, ACK, sequence numbers, sync
    storage/       SQLite access (users, tokens, messages)
    auth/          registration and login
    metrics/       counters shown at /stats
    benchmark/     load generator used for the performance section
  src/test/        unit tests
docs/          design document (PDF source), protocol specification, team plan
```

## Run

Requirements: JDK 21+, Maven 3.9+.

```bash
cd server
mvn test                     # run the tests
mvn compile exec:java        # start the server on port 8080
# or build and run the jar
mvn package
java -jar target/messaging-system.jar 8080
```

1. Find the laptop's IP on the network (`ipconfig` on Windows, `ip a` on Linux, `ifconfig` on macOS).
2. Allow port 8080 through the firewall.
3. On each phone (same Wi-Fi/hotspot) open `http://<laptop-ip>:8080/`.
4. Metrics: `http://<laptop-ip>:8080/stats.html`.

Some hotspots block devices from reaching each other (client isolation); use another hotspot or a router in that case.

## Documentation

- [`docs/DESIGN.md`](docs/DESIGN.md): architecture, additional features, performance evaluation (source of the PDF report)
- [`docs/PROTOCOLS.md`](docs/PROTOCOLS.md): both protocols in detail
