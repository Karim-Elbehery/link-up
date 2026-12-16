let ws = null;
let me = null;
let token = '';
let protocol = 'json';
let key = null;

let chats = {};
let pending = {};
let lastSeq = 0;
let shown = new Set();
let unread = {};
let currentPeer = null;

let retry = 1000;
const MAX_RETRY = 5000;
let lastRx = Date.now();
let reconnectTimer = null;
let connectTimer = null;
let loggedIn = false;
let onlineSince = 0;

const sentAt = {};
const ackTimes = [];
const e2eTimes = [];

const $ = (id) => document.getElementById(id);

function uuid() {
  const b = crypto.getRandomValues(new Uint8Array(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = [...b].map((x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

function makeMessage(type, to, body) {
  return { msgId: uuid(), type, from: me, to: to || '', seq: 0, timestamp: Date.now(), body: body || '' };
}

function encode(msg) {
  return protocol === 'compact' ? encodeCompact(msg) : JSON.stringify(msg);
}

function decode(raw) {
  return protocol === 'compact' ? decodeCompact(raw) : JSON.parse(raw);
}

function sendRaw(msg) {
  if (!ws || ws.readyState !== WebSocket.OPEN) return false;
  ws.send(encode(msg));
  return true;
}

function makeKey(passphrase) {
  if (!passphrase) return null;
  if (typeof nacl === 'undefined') {
    alert('nacl.min.js is missing in client/, messages will NOT be encrypted');
    return null;
  }
  return nacl.hash(new TextEncoder().encode(passphrase)).slice(0, 32);
}

function encrypt(text) {
  const nonce = nacl.randomBytes(24);
  const box = nacl.secretbox(new TextEncoder().encode(text), nonce, key);
  const all = new Uint8Array(24 + box.length);
  all.set(nonce);
  all.set(box, 24);
  return btoa(String.fromCharCode(...all));
}

function decrypt(b64) {
  try {
    const all = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
    const plain = nacl.secretbox.open(all.slice(24), all.slice(0, 24), key);
    return plain ? new TextDecoder().decode(plain) : '[cannot decrypt]';
  } catch (e) {
    return '[cannot decrypt]';
  }
}

function save() {
  localStorage.setItem('chat_' + me, JSON.stringify({ chats, pending, lastSeq }));
}

function load() {
  const saved = JSON.parse(localStorage.getItem('chat_' + me) || '{}');
  chats = saved.chats || {};
  pending = saved.pending || {};
  lastSeq = saved.lastSeq || 0;
  shown = new Set();
  for (const peer in chats) for (const m of chats[peer]) shown.add(m.msgId);
  unread = {};
  currentPeer = null;
}

function addMessage(peer, m) {
  if (!chats[peer]) chats[peer] = [];
  chats[peer].push(m);
  if (peer === currentPeer) renderLog();
  else if (!m.mine) unread[peer] = (unread[peer] || 0) + 1;
  renderConvs();
}

function setMessageStatus(msgId, status) {
  for (const peer in chats) {
    for (const m of chats[peer]) {
      if (m.msgId === msgId) {
        m.status = status;
        if (peer === currentPeer) renderLog();
        return;
      }
    }
  }
}

function openChat(peer) {
  currentPeer = peer;
  unread[peer] = 0;
  if (!chats[peer]) chats[peer] = [];
  $('peerTitle').textContent = 'Chat with ' + peer;
  renderLog();
  renderConvs();
}

function renderConvs() {
  const box = $('convs');
  box.innerHTML = '';
  for (const peer in chats) {
    const b = document.createElement('button');
    b.className = 'conv' + (peer === currentPeer ? ' active' : '');
    b.textContent = unread[peer] ? `${peer} (${unread[peer]})` : peer;
    b.onclick = () => openChat(peer);
    box.appendChild(b);
  }
}

function renderLog() {
  const log = $('log');
  log.innerHTML = '';
  for (const m of chats[currentPeer] || []) {
    const li = document.createElement('li');
    li.textContent = m.text;
    li.className = m.mine ? 'me' : 'them';
    if (m.mine && m.status === 'sending') {
      const s = document.createElement('small');
      s.textContent = 'sending...';
      li.appendChild(s);
    }
    log.appendChild(li);
  }
  log.scrollTop = log.scrollHeight;
}

function setStatus(text) {
  $('status').textContent = text;
}

function sendChat(to, text) {
  const msg = makeMessage('CHAT', to, key ? encrypt(text) : text);
  pending[msg.msgId] = msg;
  shown.add(msg.msgId);
  sentAt[msg.msgId] = Date.now();
  addMessage(to, { msgId: msg.msgId, text, mine: true, status: 'sending' });
  sendRaw(msg);
  save();
}

function handleAck(m) {
  const id = m.body;
  if (!pending[id]) return;
  delete pending[id];
  if (sentAt[id]) {
    ackTimes.push(Date.now() - sentAt[id]);
    delete sentAt[id];
  }
  setMessageStatus(id, 'sent');
  save();
}

function handleChat(m) {
  const seq = Number(m.seq) || 0;
  if (seq > lastSeq) lastSeq = seq;
  if (pending[m.msgId]) handleAck({ body: m.msgId });

  if (shown.has(m.msgId)) {
    save();
    return;
  }
  shown.add(m.msgId);

  const mine = m.from === me;
  const peer = mine ? m.to : m.from;
  const text = key ? decrypt(m.body) : m.body;
  const age = Date.now() - Number(m.timestamp);
  if (!mine && age >= 0 && age < 10000 && Number(m.timestamp) > onlineSince) e2eTimes.push(age);
  addMessage(peer, { msgId: m.msgId, text, mine, status: 'sent' });
  save();
}

function handleError(m) {
  setStatus('server error: ' + m.body);
  if (/token|login|auth/i.test(m.body)) logout('please log in again (' + m.body + ')');
}

function connect() {
  if (!loggedIn) return;
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;
  clearTimeout(reconnectTimer);
  reconnectTimer = null;
  const scheme = location.protocol === 'https:' ? 'wss' : 'ws';
  const socket = new WebSocket(`${scheme}://${location.host}/ws/${protocol}`);
  ws = socket;
  setStatus('connecting...');

  // A connection attempt that hangs must not block later retries.
  clearTimeout(connectTimer);
  connectTimer = setTimeout(() => {
    if (ws !== socket || socket.readyState !== WebSocket.CONNECTING) return;
    socket.onopen = socket.onmessage = socket.onclose = null;
    try {
      socket.close();
    } catch (e) {}
    ws = null;
    setStatus('connection timed out, retrying...');
    scheduleReconnect();
  }, 5000);

  socket.onopen = () => {
    if (ws !== socket) return;
    clearTimeout(connectTimer);
    connectTimer = null;
    retry = 1000;
    lastRx = Date.now();
    onlineSince = Date.now();
    setStatus(`online as ${me} (${protocol}${key ? ', encrypted' : ''})`);
    sendRaw(makeMessage('HELLO', '', token));
    for (const id in pending) sendRaw(pending[id]);
    sendRaw(makeMessage('SYNC', '', String(lastSeq)));
  };

  socket.onmessage = (e) => {
    if (ws !== socket) return;
    lastRx = Date.now();
    let m;
    try {
      m = decode(e.data);
    } catch (err) {
      console.log('could not decode frame', e.data);
      return;
    }
    if (m.type === 'ACK') handleAck(m);
    else if (m.type === 'CHAT') handleChat(m);
    else if (m.type === 'ERROR') handleError(m);
  };

  socket.onclose = () => {
    if (ws !== socket) return;
    clearTimeout(connectTimer);
    connectTimer = null;
    ws = null;
    setStatus('offline, reconnecting...');
    scheduleReconnect();
  };
}

function scheduleReconnect() {
  if (!loggedIn) return;
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;
  clearTimeout(reconnectTimer);
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connect();
  }, retry);
  retry = Math.min(retry * 2, MAX_RETRY);
}

function reconnectNow() {
  if (!loggedIn) return;
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;
  if (ws) {
    const old = ws;
    ws = null;
    old.onclose = null;
    try {
      old.close();
    } catch (e) {}
  }
  retry = 1000;
  connect();
}

setInterval(() => {
  if (!ws || ws.readyState !== WebSocket.OPEN) return;
  if (Date.now() - lastRx > 6000) {
    const old = ws;
    ws = null;
    old.onclose = null;
    try {
      old.close();
    } catch (e) {}
    setStatus('connection lost, reconnecting...');
    scheduleReconnect();
    return;
  }
  sendRaw(makeMessage('PING'));
}, 3000);

window.addEventListener('online', reconnectNow);
document.addEventListener('visibilitychange', () => {
  if (!document.hidden) reconnectNow();
});

function showLoginError(text) {
  $('loginError').textContent = text;
}

async function post(path, username, password) {
  const res = await fetch(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  });
  const text = await res.text();
  let error = '';
  try {
    error = JSON.parse(text).error || '';
  } catch (e) {}
  return { status: res.status, ok: res.ok, text, error };
}

async function auth(register) {
  const username = $('username').value.trim();
  const password = $('password').value;
  showLoginError('');
  if (!username || !password) return showLoginError('enter a username and a password');
  if (username.includes('|')) return showLoginError('username cannot contain |');

  try {
    if (register) {
      const r = await post('/api/register', username, password);
      if (!r.ok) return showLoginError(r.error || 'register failed (' + r.status + ')');
    }
    const r = await post('/api/login', username, password);
    if (!r.ok) return showLoginError(r.error || 'wrong username or password');
    token = JSON.parse(r.text).token;
  } catch (e) {
    return showLoginError('cannot reach the server');
  }
  startChat(username);
}

function startChat(username) {
  me = username;
  protocol = $('protocol').value;
  key = makeKey($('passphrase').value);
  load();
  loggedIn = true;
  $('login').hidden = true;
  $('chat').hidden = false;
  $('peerTitle').textContent = 'pick a chat';
  $('log').innerHTML = '';
  renderConvs();
  retry = 1000;
  connect();
}

function logout(reason) {
  loggedIn = false;
  clearTimeout(reconnectTimer);
  clearTimeout(connectTimer);
  reconnectTimer = null;
  connectTimer = null;
  if (ws) {
    const old = ws;
    ws = null;
    old.onclose = null;
    try {
      old.close();
    } catch (e) {}
  }
  token = '';
  $('chat').hidden = true;
  $('login').hidden = false;
  showLoginError(reason || '');
}

function avg(list) {
  if (list.length === 0) return '-';
  return (list.reduce((a, b) => a + b, 0) / list.length).toFixed(1);
}

function latencyReport() {
  const text =
    `send -> ACK: ${ackTimes.length} samples, avg ${avg(ackTimes)} ms\n` +
    `send -> received: ${e2eTimes.length} samples, avg ${avg(e2eTimes)} ms\n` +
    `protocol ${protocol}, encryption ${key ? 'on' : 'off'}\n` +
    `ack times: ${ackTimes.join(', ')}\n` +
    `received times: ${e2eTimes.join(', ')}`;
  console.log(text);
  return text;
}

$('loginBtn').onclick = () => auth(false);
$('registerBtn').onclick = () => auth(true);
$('logoutBtn').onclick = () => logout();
$('status').onclick = () => alert(latencyReport());

$('newChatBtn').onclick = () => {
  const peer = $('newPeer').value.trim();
  if (!peer || peer.includes('|')) return;
  $('newPeer').value = '';
  openChat(peer);
};

$('sendBtn').onclick = () => {
  const text = $('text').value;
  if (!text.trim() || !currentPeer) return;
  sendChat(currentPeer, text);
  $('text').value = '';
};

$('text').addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault();
    $('sendBtn').click();
  }
});
