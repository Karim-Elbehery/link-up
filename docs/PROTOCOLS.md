# Application-Layer Protocols

Both protocols run over WebSocket (`/ws/json`, `/ws/compact`) and carry the same logical message:
`msgId, type, from, to, seq, timestamp, body`.

## Message types (shared)

| Type  | Direction                             | Meaning                           | `body`                                                         |
| ----- | ------------------------------------- | --------------------------------- | -------------------------------------------------------------- |
| HELLO | client -> server                      | identifies the connection         | login token from `/api/login` (checked by the server)          |
| CHAT  | client -> server, server -> recipient | chat message                      | message text, or base64 ciphertext when the passphrase is set  |
| ACK   | server -> client                      | "I received/saved this `msgId`"   | the acknowledged `msgId`                                       |
| SYNC  | client -> server                      | "replay everything after seq N"   | last seq seen, as a decimal string (empty or `0` = everything) |
| PING  | both                                  | heartbeat                         | empty; the server echoes it back                               |
| ERROR | server -> client                      | a frame or operation was rejected | reason text                                                    |

The ACK's `body` is the acknowledged `msgId`; the ACK frame itself has a new `msgId`.
PING is echoed but not counted in `/stats`; every other received frame is counted.

## Field meanings

| Field       | Set by                                                  | Rules                                                                                                                                                                                                                                              |
| ----------- | ------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `msgId`     | sender (client or server)                               | unique per logical message; non-empty and pipe-free for CHAT; primary dedup key; server-generated replies get a fresh UUID                                                                                                                         |
| `type`      | sender                                                  | one of the names above; compact uses `H C A S P E`                                                                                                                                                                                                 |
| `from`      | client for HELLO/CHAT/SYNC; server for generated frames | username; with WebSocket auth, CHAT/SYNC use the authenticated session and a mismatching `from` is rejected; non-empty and pipe-free for CHAT; server-generated ACK/ERROR/PING frames use `server`, and a delivered CHAT keeps the original sender |
| `to`        | client for CHAT; server for generated frames            | recipient username; non-empty and pipe-free for CHAT; empty for HELLO/SYNC; ACK and PING echo address the sender; ERROR usually has an empty `to`                                                                                                  |
| `seq`       | server for CHAT; clients send `0`                       | global increasing number assigned before saving; replies use `0`; SYNC's `body` is the last seq the client has                                                                                                                                     |
| `timestamp` | client for HELLO/CHAT; server for replies               | epoch milliseconds; not used for ordering (seq is)                                                                                                                                                                                                 |
| `body`      | sender                                                  | per-type value from the table above; JSON escapes it, compact Base64-encodes the UTF-8 bytes                                                                                                                                                       |

## Protocol A - JSON

- One JSON object per WebSocket text frame; the keys are the seven fields above.
- Example:

```json
{
  "msgId": "123e4567-e89b-42d3-a456-426614174000",
  "type": "CHAT",
  "from": "ali",
  "to": "sara",
  "seq": 0,
  "timestamp": 1760000000000,
  "body": "hi"
}
```

- `type` uses the full names. `seq` and `timestamp` are JSON numbers.
- Strings are JSON-escaped, so the body may contain `|`, newlines, quotes, Arabic, etc.
- The server uses Jackson's default strict mapping: unknown fields are rejected. Missing string fields become `""`; `type` is required.
- CHAT validation: `msgId`, `from` and `to` must be non-empty and pipe-free. With WebSocket auth enabled, `from` must match the authenticated user.
- Error cases: invalid JSON, missing/unknown `type`, wrong field types, blank CHAT identity fields, or a pipe in `msgId`/`from`/`to`. The server replies with `ERROR` (or reports a `ProtocolException` as `ERROR`).

## Protocol B - Compact

- Grammar:

```text
frame  = type "|" msgId "|" from "|" to "|" seq "|" timestamp "|" base64(body)
type   = "H" | "C" | "A" | "S" | "P" | "E"
```

- Exactly 7 fields; empty fields are preserved.
- `seq` and `timestamp` are decimal signed 64-bit integers.
- `body` is Base64 of the UTF-8 bytes, so it can contain `|`, newlines, Arabic, etc.
- `msgId`, `from` and `to` are **not escaped** and must not contain `|`. The server rejects such a CHAT frame with `ERROR`; `CompactCodec.encode` and `compact.js` throw instead of producing a frame whose fields have shifted.
- Example (body `hello`):

```text
C|123e4567-e89b-42d3-a456-426614174000|ali|sara|42|1760000000000|aGVsbG8=
```

- Error cases: field count not equal to 7, unknown type code, non-numeric `seq`/`timestamp`, invalid Base64, or a pipe in `msgId`/`from`/`to`. Invalid Base64 and bad numbers are rejected; malformed UTF-8 is replaced with U+FFFD by the Java decoder, while `compact.js` throws.
- `client/compact.js` implements the same rules and throws on the same invalid cases; `client/compact.test.js` checks them.

## How A and B differ

- Named keys vs positional fields; full type names vs one-letter codes; JSON escaping vs Base64 body; tolerant JSON mapping vs a strict 7-field count.
- Pipe restriction: JSON can carry a `|` in any string, but compact identity fields cannot. The server therefore rejects pipes in CHAT `msgId`/`from`/`to` for **both** protocols, so a JSON sender cannot produce a message that later breaks a compact recipient.
- Measured size for the same representative CHAT (UUID `msgId`, `ali` -> `sara`, seq 42, timestamp 1760000000000), counted as UTF-8 bytes:
  - body `hello`: JSON **137** bytes, compact **73** bytes (64 bytes / 46.7% smaller).
  - body `مرحبا`: JSON **142** bytes, compact **81** bytes (61 bytes / 43.0% smaller).
  - The committed A/B benchmark results are in [`server/benchmark/protocol_comparison.csv`](../server/benchmark/protocol_comparison.csv): 100 samples per protocol (5 pairs, 10 clients), avg CHAT frame 128.0 B (JSON) vs 64.5 B (compact), with avg delivery latency 368.18 ms vs 422.19 ms on one loopback run (explained in `DESIGN.md` section 8.2). The scalability benchmark in [`server/benchmark/scalability.csv`](../server/benchmark/scalability.csv) exercises **JSON only**.

## Reliability rules (both protocols)

- The client creates a unique `msgId`; the server stores it as a primary key and ignores a repeated `msgId` but still ACKs it.
- The server saves a CHAT message before sending the ACK; a failed save produces `ERROR` and no ACK.
- The server assigns the global `seq`. A duplicate resend can consume a seq number and leave a gap, so clients compare `seq > lastSeq`, not contiguity.
- On reconnect a client sends SYNC with its last seq; the server replays every message where the user is sender or recipient, in seq order, one frame each.
- Clients keep unACKed CHATs and resend them with the same `msgId` after a reconnect, send PING every 3 s and send SYNC with the highest `seq` seen right after HELLO.
- With WebSocket auth enabled, HELLO must carry a valid token and CHAT/SYNC take their identity from the session. `Main` enables WebSocket auth because the login screen sends the token in HELLO.

### View SQLite DB Command:

```bash
python -c "import sqlite3; [print(r) for r in sqlite3.connect('messaging.db').execute('select seq,msg_id,sender,recipient,body from messages order by seq')]"
```
