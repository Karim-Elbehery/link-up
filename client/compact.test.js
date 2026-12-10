const assert = require("node:assert/strict");
const { encodeCompact, decodeCompact } = require("./compact.js");

// golden frame: the SAME literal is asserted in the Java test below
const m = {
  msgId: "m1",
  type: "CHAT",
  from: "ali",
  to: "sara",
  seq: 5,
  timestamp: 99,
  body: "a|b\n",
};
assert.equal(encodeCompact(m), "C|m1|ali|sara|5|99|YXxiCg==");
assert.deepEqual(decodeCompact("C|m1|ali|sara|5|99|YXxiCg=="), m);

// round trip of the rubric's special characters
for (const body of [
  "",
  "مرحبا",
  'say "hi" {x}',
  "a|b",
  "back\\slash",
  "literal \\n \\t",
  "line1\nline2",
  "😀",
]) {
  const x = { ...m, body };
  assert.deepEqual(decodeCompact(encodeCompact(x)), x);
}

// errors
assert.throws(() => decodeCompact("C|a|b")); // wrong field count
assert.throws(() => decodeCompact("Z|m1|a|b|1|1|")); // unknown type
assert.throws(() => decodeCompact("C|m1|a|b|x|1|")); // bad number
assert.throws(() => decodeCompact("C|m1|a|b|1|1|!!!")); // bad Base64
assert.throws(() => encodeCompact({ ...m, from: "a|b" })); // pipe in unescaped field
console.log("compact.js OK");
