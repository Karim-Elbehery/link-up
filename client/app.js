// Web client. OWNER: Member C.
// Walking skeleton only: connect, send HELLO, send/receive CHAT (JSON protocol).
// TODO (C): per-user chat logs, ACK + pending resend, reconnect with backoff + heartbeat,
//           SYNC on reconnect, dedup by msgId, login screen, compact protocol, encryption.

let ws = null;
let me = null;
const $ = (id) => document.getElementById(id);

// crypto.randomUUID() is unavailable over plain http:// on a LAN, so build a UUID ourselves.
function uuid() {
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

function sendMessage(type, to, body) {
  const msg = { msgId: uuid(), type, from: me, to: to || '', seq: 0, timestamp: Date.now(), body: body || '' };
  ws.send(JSON.stringify(msg)); // TODO (C): use encodeCompact(msg) when "compact" is selected
  return msg;
}

function addLine(text, cls) {
  const li = document.createElement('li');
  li.textContent = text; // textContent (never innerHTML): quotes, braces and <tags> show exactly as typed
  li.className = cls;
  $('log').appendChild(li);
  $('log').scrollTop = $('log').scrollHeight;
}

function connect() {
  me = $('username').value.trim();
  if (!me) return;
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  ws = new WebSocket(`${scheme}://${location.host}/ws/json`); // TODO (C): honour the protocol dropdown
  ws.onopen = () => {
    $('login').hidden = true;
    $('chat').hidden = false;
    $('status').textContent = 'connected as ' + me;
    sendMessage('HELLO'); // TODO (C): body = login token
    // TODO (C): resend pending messages, then send SYNC with the highest seq seen
  };
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.type === 'CHAT') addLine(`${m.from}: ${m.body}`, 'them'); // TODO (C): dedup by msgId, per-peer logs
    if (m.type === 'ERROR') addLine('error: ' + m.body, 'them');
  };
  ws.onclose = () => { $('status').textContent = 'disconnected'; /* TODO (C): reconnect + heartbeat */ };
}

$('connectBtn').onclick = connect;
$('sendBtn').onclick = () => {
  const text = $('text').value; // keep inner line breaks; only skip empty messages
  const to = $('to').value.trim();
  if (!text.trim() || !to) return;
  sendMessage('CHAT', to, text);
  addLine(text, 'me');
  $('text').value = '';
};
$('text').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); $('sendBtn').click(); }
});
