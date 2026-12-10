// Protocol B (compact) in the browser. OWNER: Member B (C plugs it into app.js).
// Frame:  T|msgId|from|to|seq|timestamp|base64(body)     T = H C A S P E  (see docs/PROTOCOLS.md)

const COMPACT_TYPE_TO_CODE = {
  HELLO: "H",
  CHAT: "C",
  ACK: "A",
  SYNC: "S",
  PING: "P",
  ERROR: "E",
};
const COMPACT_CODE_TO_TYPE = Object.fromEntries(
  Object.entries(COMPACT_TYPE_TO_CODE).map(([type, code]) => [code, type]),
);
const COMPACT_FIELD_COUNT = 7;

// btoa()/atob() only handle Latin-1 and BREAK on Arabic. Always go through UTF-8 bytes:
function utf8ToBase64(str) {
  const bytes = new TextEncoder().encode(str);
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin);
}
function base64ToUtf8(b64) {
  const bin = atob(b64);
  const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0));
  return new TextDecoder("utf-8", { fatal: true }).decode(bytes);
}

// TODO (B): msg = {msgId, type, from, to, seq, timestamp, body}  ->  "C|id|ali|sara|0|1760000000000|aGk="
function encodeCompact(m) {
  const code = COMPACT_TYPE_TO_CODE[m.type];
  if (!code) throw new Error("Unknown type: " + m.type);
  const msgId = m.msgId ?? "",
    from = m.from ?? "",
    to = m.to ?? "";
  // these three fields are not escaped, so '|' would shift every later field
  if ([msgId, from, to].some((s) => s.includes("|"))) {
    throw new Error("msgId, from and to must not contain '|'");
  }
  return [
    code,
    msgId,
    from,
    to,
    m.seq ?? 0,
    m.timestamp ?? 0,
    utf8ToBase64(m.body ?? ""),
  ].join("|");
}

// TODO (B): the reverse. Throw on a wrong field count or unknown type code.
function decodeCompact(raw) {
  const f = raw.split("|");
  if (f.length !== COMPACT_FIELD_COUNT) {
    throw new Error(
      "Expected " + COMPACT_FIELD_COUNT + " fields but got " + f.length,
    );
  }
  const type = COMPACT_CODE_TO_TYPE[f[0]];
  if (!type) throw new Error("Unknown type code: " + f[0]);
  if (!/^-?\d+$/.test(f[4]) || !/^-?\d+$/.test(f[5]))
    throw new Error("Malformed compact frame");
  let body;
  try {
    body = base64ToUtf8(f[6]);
  } catch (e) {
    throw new Error("Malformed compact frame");
  }
  return {
    msgId: f[1],
    type,
    from: f[2],
    to: f[3],
    seq: Number(f[4]),
    timestamp: Number(f[5]),
    body,
  };
}

if (typeof module !== "undefined")
  module.exports = { encodeCompact, decodeCompact };
