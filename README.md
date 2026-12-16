# CSEN 503 - Real-Time Client-Server Messaging System

A real-time chat application. One laptop runs the **server** (Java); each phone opens the **client** (a web page) on the same local network and chats through the server.

- **Server:** Java 21, Maven, Javalin (HTTP + WebSocket), SQLite
- **Client:** plain HTML/CSS/JavaScript (works in a phone browser, no install)
- **Desktop client:** JavaFX (Eclipse), uses Protocol B
- **Team:**
  - Karim Elbehery -- 64-4140
  - Salma Islam -- 64-25819
  - Adam Mohamed -- 64-1157

## Features

- Many simultaneous clients; two-way chat with a separate chat log per user
- Reliable delivery: no loss, no duplicates, messages sent while a phone is offline arrive when it reconnects
- Two application-layer protocols over WebSocket: **A** (JSON) and **B** (compact positional text) - see [`docs/PROTOCOLS.md`](docs/PROTOCOLS.md)
- Live server metrics at `/stats` and `/stats.html`
- Additional features: **registration/login with persistent history** and **symmetric end-to-end encryption**
- Handles dropped connections: a closed or silent phone is removed within about 10 seconds and nobody else is affected

## Repository layout

```
client/        web client (index.html, app.js, compact.js, style.css, stats.html, nacl.min.js)
desktop-client/ JavaFX desktop client (Maven project, open it in Eclipse)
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

Encryption: type the same passphrase on every device at login (leave it empty for no encryption).

Desktop client: in Eclipse use File > Import > Maven > Existing Maven Projects, pick `desktop-client/`, then run `Launcher.java` as a Java Application (or `mvn javafx:run` inside `desktop-client/`). Enter the laptop IP, port 8080 and your account.

Some hotspots block devices from reaching each other (client isolation); use another hotspot or a router in that case.

## Benchmark

With the server running on port 8080:

```bash
cd server
java -cp target/classes edu.guc.messaging.benchmark.LoadClient
# writes benchmark/scalability.csv
```

`N` is the number of sender/receiver pairs, so each run opens `2N` WebSocket clients. The generator measures the receiver's `CHAT` frame (end-to-end delivery), not server ACK latency. Use `java -cp target/classes ...` after `mvn test`/`mvn compile`; `mvn package` also puts the class in the shaded jar.

## Documentation

- [`docs/DESIGN.md`](docs/DESIGN.md): architecture, additional features, performance evaluation (source of the PDF report)
- [`docs/PROTOCOLS.md`](docs/PROTOCOLS.md): both protocols in detail
