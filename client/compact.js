// Protocol B (compact) in the browser. OWNER: Member B (C plugs it into app.js).
// Frame:  T|msgId|from|to|seq|timestamp|base64(body)     T = H C A S P E  (see docs/PROTOCOLS.md)

// btoa()/atob() only handle Latin-1 and BREAK on Arabic. Always go through UTF-8 bytes:
function b64EncodeUtf8(str) {
  const bytes = new TextEncoder().encode(str);
  let bin = "";
  bytes.forEach((b) => {
    bin += String.fromCharCode(b);
  });
  return btoa(bin);
}
function b64DecodeUtf8(b64) {
  const bin = atob(b64);
  const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0));
  return new TextDecoder().decode(bytes);
}

const TYPE_TO_CODE = {
  HELLO: "H",
  CHAT: "C",
  ACK: "A",
  SYNC: "S",
  PING: "P",
  ERROR: "E",
};
const CODE_TO_TYPE = Object.fromEntries(
  Object.entries(TYPE_TO_CODE).map(([k, v]) => [v, k]),
);

// TODO (B): msg = {msgId, type, from, to, seq, timestamp, body}  ->  "C|id|ali|sara|0|1760000000000|aGk="
function encodeCompact(msg) {
  throw new Error("TODO Member B");
}

// TODO (B): the reverse. Throw on a wrong field count or unknown type code.
function decodeCompact(raw) {
  throw new Error("TODO Member B");
}
