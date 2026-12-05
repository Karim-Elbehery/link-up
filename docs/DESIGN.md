# Design Document (source of the PDF)

**PDF rules (each missed rule costs 0.25):** max **3 pages**, **single-spaced**, **11-12 pt** font, PDF file, clear section headings, bullets instead of long paragraphs. Commit the PDF to the repo.

## 1. Overview (A)
- Goal, architecture diagram, technology choices and why

## 2. Network and transport (A)
- Same Wi-Fi/hotspot, LAN IP, firewall; TCP via WebSocket; heartbeat + idle timeout for dead connections

## 3. Application-layer protocols (B) - 3 pts
- **Protocol A (JSON):** message types, format, meaning of each field, rules, example frame
- **Protocol B (Compact):** message types, format, meaning of each field, rules, example frame
- **How they differ:** format, type codes, escaping, strictness, measured size/latency

## 4. Reliability (B)
- `msgId` dedup, ACK, global `seq`, save-before-ACK, replay on reconnect, client resend

## 5. Additional feature 1 - registration and persistent storage (A)
- **What it does**
- **How it works + main design decision** (password hashing scheme, token storage, schema)
- **Known limits**

## 6. Additional feature 2 - symmetric end-to-end encryption (C)
- **What it does**
- **How it works + main design decision** (algorithm and library, how the key reaches both phones without the server seeing it)
- **Known limits** (e.g. shared passphrase, metadata like sender/recipient/time is visible to the server)

## 7. Performance evaluation (A, B, C) - 3 metrics
For EACH metric: setup (message size, number of clients, protocol, distance), 10+ samples, results table or chart, short explanation.
- Latency (C), throughput/scalability vs number of clients (A), protocol A vs B (B)
- Optional: encrypted vs unencrypted

## 8. Team contributions
- Who built what (must match the commit history)
