# Application-Layer Protocols (OWNER: Member B)

Both protocols run over WebSocket (`/ws/json`, `/ws/compact`) and carry the same logical message:
`msgId, type, from, to, seq, timestamp, body`. Fill in this file as the code is written; it must match the code exactly.

NOTE: Compact Codec contains no escaping on pipe symbols ( | ), so users are forbidden from having pipes in their usernames

## Message types (shared)

| Type  | Direction        | Meaning                                     | `body`                                  |
| ----- | ---------------- | ------------------------------------------- | --------------------------------------- |
| HELLO | client -> server | "I am `from`"                               | login token                             |
| CHAT  | both             | chat message                                | text (ciphertext when encryption is on) |
| ACK   | server -> client | message `body` (a msgId) was received/saved | the acknowledged msgId                  |
| SYNC  | client -> server | send everything with seq greater than N     | N (last seq seen)                       |
| PING  | both             | heartbeat every ~3 s                        | empty                                   |
| ERROR | server -> client | something was rejected                      | reason                                  |

(TODO B: confirm which field carries the acknowledged msgId in ACK and keep it consistent in both protocols.)

## Field meanings

(TODO B: one row per field: type, who sets it, rules, e.g. `seq` is assigned by the server, 0 from clients.)

## Protocol A - JSON

- Format, example frame, validation rules, error cases (TODO B)

## Protocol B - Compact

- Frame: `T|msgId|from|to|seq|timestamp|base64(body)`; `T` is one letter: H, C, A, S, P, E
- Rules: exactly 7 fields; body is Base64 of UTF-8 so it can hold any character (`|`, newlines, Arabic); example frame and error cases (TODO B)

## How A and B differ

- Named keys vs positional fields; full type names vs one-letter codes; JSON escaping vs Base64 body; tolerant parsing vs strict field count
- Measured frame size / latency difference (TODO B: link to the benchmark table)

## Reliability rules (both protocols)

- Client creates a unique `msgId`; server ignores a repeated `msgId` but still ACKs it
- Server saves the message before sending the ACK; client resends until ACKed
- On reconnect the client sends SYNC with its last seq; the server replays newer messages one frame each

### View SQLite DB Command:

```
python -c "import sqlite3; [print(r) for r in sqlite3.connect('messaging.db').execute('select seq,msg_id,sender,recipient,body from messages order by seq')]"
```
