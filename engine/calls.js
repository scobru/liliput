// Liliput calls: Radica's libp2p voice calls (radica ui/src/calls.ts, callLibp2p.ts, rtcNode.ts), so a Liliput can call
// a Liliput or anyone on Radica with calls on, and be called by them.
// - the signal (invite, accept, decline, hangup) goes sealed, as a `call_signal` entry, in the callee's inbox; accept and
//   decline also in mine. One slot per author and peer (logfold.ts stateSlot): only a call's latest signal matters.
// - the audio goes over rtc-node (libp2p-rtc), the node Liliput runs on the phone (RtcService.kt): Opus at 32 kb/s, one
//   `live` channel each way on /radica/call/audio/1, each packet `1|2` + f64 timestamp + Opus (callLibp2p.ts packChunk).
// - video (when both want it): VP8 the same way on /radica/call/video/1, drawn on this page, which Messages shows.
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, randomBytes } from "@noble/hashes/utils.js";
import { authorOf, encPubOf, HEX64, readKeyOf } from "./identity.js";
import { append, bodies, entriesOf, signEntry } from "./log.js";
import { messages, open, readingKeyOf, seal } from "./messages.js";

export const AUDIO_PROTOCOL = "/radica/call/audio/1";
export const VIDEO_PROTOCOL = "/radica/call/video/1";
/** Radica's call video (callLibp2p.ts VIDEO, FRAME_MAX): VP8, 640x360 at most, 20 fps, 600 kb/s, a keyframe every 40. */
const VIDEO = { codec: "vp8", width: 640, height: 360, framerate: 20, bitrate: 600_000, keyEvery: 40 };
/** One byte sent back on a video channel we receive: "your next frame a keyframe, please" (TASK-096). */
export const KEY_REQUEST = 3;
export const RING_TIMEOUT_MS = 60_000;
export const CONNECT_TIMEOUT_MS = 60_000;
export const INVITE_MAX_AGE_MS = 120_000;
const KINDS = ["invite", "accept", "decline", "hangup", "setup"];
const REASONS = ["busy", "declined", "unsupported", "timeout", "ended", "failed"];
const enc = new TextEncoder();

/** The id an author writes a call signal to `peer` under (Radica logfold.ts stateSlot("call_signal", peer)). */
export const callSlot = (peer) => `call_signal:${bytesToHex(sha256(enc.encode(`call_signal|${peer}`)).slice(0, 12))}`;

/** A signal from decrypted, untrusted JSON with only the fields Radica sends, or null (calls.ts parseCallSignal). */
export function parseSignal(s) {
  if (!s || s.v !== 1 || typeof s.call !== "string" || !/^[0-9a-f]{32}$/.test(s.call)) return null;
  if (!KINDS.includes(s.kind) || !HEX64.test(s.from) || !HEX64.test(s.to)) return null;
  if (!["audio", "video"].includes(s.media) || !["webrtc", "libp2p"].includes(s.transport)) return null;
  const out = { v: 1, call: s.call, kind: s.kind, from: s.from, to: s.to, media: s.media, transport: s.transport };
  if (typeof s.sdp === "string" && s.sdp.length <= 32 * 1024) out.sdp = s.sdp;
  if (s.p2p && typeof s.p2p.peerId === "string" && s.p2p.peerId.length <= 128 && typeof s.p2p.hint === "string" && s.p2p.hint.length <= 8 * 1024)
    out.p2p = { peerId: s.p2p.peerId, hint: s.p2p.hint };
  if (REASONS.includes(s.reason)) out.reason = s.reason;
  if ((out.kind === "invite" || out.kind === "accept") && !(out.transport === "webrtc" ? out.sdp : out.p2p)) return null;
  return out;
}

/** The call signals in my inbox `entries` for me (to me, or my other devices' own), decrypted: [{ signal, author, ts }]. */
export function signalsOf(who, entries) {
  const me = authorOf(who), rk = readKeyOf(who), mine = encPubOf(who);
  const out = [];
  for (const { e, b } of bodies(entries)) {
    if (b?.type !== "call_signal" || typeof b.text !== "string" || !b.text.startsWith("e2e:")) continue;
    if (e.author !== me && b.to !== me) continue;
    const plain = e.author === me ? open(rk, b.to_enc_pub, b.text) : open(rk, b.enc_pub, b.copies?.[mine] ?? b.text);
    let signal = null;
    try { signal = plain && parseSignal(JSON.parse(plain)); } catch {}
    if (signal && signal.from === e.author) out.push({ signal, author: e.author, ts: e.ts });
  }
  return out.sort((x, y) => x.ts - y.ts);
}

/** One audio packet on the wire: `1` (key; Opus packets all are) or `2`, the f64 timestamp in µs, the Opus data. */
export function packChunk(type, timestamp, data) {
  const bytes = new Uint8Array(9 + data.byteLength);
  bytes[0] = type === "key" ? 1 : 2;
  new DataView(bytes.buffer).setFloat64(1, timestamp);
  bytes.set(data, 9);
  return bytes;
}

export function parseChunk(bytes) {
  if (bytes.length <= 9 || bytes.length > 512 * 1024 || (bytes[0] !== 1 && bytes[0] !== 2)) return null;
  const timestamp = new DataView(bytes.buffer, bytes.byteOffset).getFloat64(1);
  if (!Number.isSafeInteger(Math.trunc(timestamp))) return null;
  return { type: bytes[0] === 1 ? "key" : "delta", timestamp, data: bytes.subarray(9) };
}

/** Seal `signal` to `peer`, into their inbox (and mine for an answer, so my other devices stop ringing). */
async function sendSignal(who, peer, signal) {
  const toEncPub = await readingKeyOf(peer);
  const body = { type: "call_signal", to: peer, text: seal(readKeyOf(who), toEncPub, JSON.stringify(signal)), enc_pub: encPubOf(who), to_enc_pub: toEncPub };
  const me = authorOf(who), id = callSlot(peer);
  const write = async (name) => {
    const there = (await entriesOf(name).catch(() => [])).find((e) => e.author === me && e.id === id);
    await append(name, [signEntry(who, name, body, { id, beat: there?.sig })]);
  };
  if (signal.kind === "accept" || signal.kind === "decline") void write(`inbox/${me}`).catch(() => {});
  await write(`inbox/${peer}`);
}

// ---- rtc-node's WebSocket protocol v3 (libp2p-rtc PROTOCOL.md; radica ui/src/rtcNode.ts), the part a call needs

class Rtc {
  static connect(url, token) {
    return new Promise((resolve, reject) => {
      const r = new Rtc();
      const ws = (r.ws = new WebSocket(url, "libp2p-rtc.v3"));
      ws.binaryType = "arraybuffer";
      ws.onerror = () => reject(new Error("Liliput's call node did not answer"));
      ws.onclose = () => { reject(new Error("Liliput's call node did not answer")); r.gone(); };
      ws.onmessage = (e) => r.onMessage(e.data);
      ws.onopen = async () => {
        try {
          const ok = await r.request("hello", { version: 3, regular: { tor: true }, app: "Liliput", scopes: { protocols: ["/radica/"], status: false }, auth: { token } });
          if (!ok?.regular?.peerId) throw new Error("the call node gave no identity");
          r.peerId = ok.regular.peerId;
          r.hint = typeof ok.regular.hint === "string" ? ok.regular.hint : "";
          resolve(r);
        } catch (e) { ws.close(); reject(e); }
      };
    });
  }

  constructor() { this.nextId = 1; this.pending = new Map(); this.channels = new Map(); this.handlers = new Map(); this.closed = false; this.onclose = null; }

  request(op, params = {}) {
    if (this.closed) return Promise.reject(new Error("the call node closed"));
    const id = this.nextId++;
    return new Promise((resolve, reject) => { this.pending.set(id, { resolve, reject }); this.ws.send(JSON.stringify({ id, op, ...params })); });
  }

  async register(protocol, onChannel) {
    this.handlers.set(protocol, onChannel);
    await this.request("register", { protocol, framing: "live" });
  }

  async open(peer, protocol, hint) {
    const { ch } = await this.request("open", { peer, protocol, framing: "live", ...(hint ? { hint } : {}) });
    return this.channel(ch, peer, protocol);
  }

  channel(id, peer, protocol) {
    const c = { id, peer, protocol, credit: 0, closed: false, onmessage: null, onclosed: null, ongap: null };
    c.send = (data) => {
      if (c.closed || c.credit === 0) return false; // live media: dropped, not queued
      const frame = new Uint8Array(4 + data.byteLength);
      new DataView(frame.buffer).setUint32(0, id);
      frame.set(data, 4);
      c.credit--;
      this.ws.send(frame);
      return true;
    };
    c.reset = () => { if (!c.closed) this.request("reset", { ch: id }).catch(() => {}); };
    this.channels.set(id, c);
    return c;
  }

  close() { try { this.ws.close(); } catch {} }

  gone() {
    if (this.closed) return;
    this.closed = true;
    for (const { reject } of this.pending.values()) reject(new Error("the call node closed"));
    this.pending.clear();
    for (const c of this.channels.values()) { c.closed = true; c.onclosed?.(); }
    this.channels.clear();
    this.onclose?.();
  }

  onMessage(data) {
    if (typeof data !== "string") {
      if (data.byteLength < 4) return;
      this.channels.get(new DataView(data).getUint32(0))?.onmessage?.(new Uint8Array(data, 4));
      return;
    }
    let m;
    try { m = JSON.parse(data); } catch { return; }
    const waiting = m?.id === undefined ? undefined : this.pending.get(m.id);
    if (waiting) {
      this.pending.delete(m.id);
      return m.err ? waiting.reject(new Error(`call node: ${m.err.message ?? m.err.code}`)) : waiting.resolve(m.ok);
    }
    if (m?.ev === "incoming") {
      const c = this.channel(m.ch, m.peer, m.protocol);
      const h = this.handlers.get(m.protocol);
      return h ? h(c) : c.reset();
    }
    if (m?.ev === "hint" && (m.as === undefined || m.as === "regular") && typeof m.hint === "string") return void (this.hint = m.hint);
    const c = this.channels.get(m?.ch);
    if (!c) return;
    if (m.ev === "credit") c.credit += Number(m.messages) || 0;
    else if (m.ev === "gap") c.ongap?.();
    else if (m.ev === "closed") { c.closed = true; this.channels.delete(c.id); c.onclosed?.(); }
  }
}

// ---- The call: one at a time. Kotlin polls `callState` and shows it.

let cur = null; // { call, peer, role, state, media: "audio"|"video", asked, remote, node, av, timer, since }
let watching = null; // { who, url, token, timer }
const handled = new Set();
let last = { state: "idle" };
const now = () => Date.now();

function finish(reason) {
  const c = cur;
  if (!c) return;
  cur = null;
  last = { state: "ended", peer: c.peer, reason };
  clearTimeout(c.timer);
  c.av?.stop();
  c.node?.close();
}

const arm = (c, ms, reason) => { clearTimeout(c.timer); c.timer = setTimeout(() => cur === c && hangupWith(c, reason), ms); };

function hangupWith(c, reason) {
  const kind = c.role === "callee" && c.state === "incoming" ? "decline" : "hangup";
  void sendSignal(watching.who, c.peer, signalOf(c, kind, { reason })).catch(() => {});
  finish(reason);
}

const signalOf = (c, kind, extra = {}) => ({ v: 1, call: c.call, kind, from: authorOf(watching.who), to: c.peer, media: c.media, transport: "libp2p", ...extra });

/** The page the engine runs in becomes the call's picture: their video full size, ours small in a corner. */
function screen() {
  document.body.style.cssText = "margin:0;background:#000;overflow:hidden";
  const remote = Object.assign(document.createElement("canvas"), { width: 2, height: 2 });
  remote.style.cssText = "position:fixed;inset:0;width:100%;height:100%;object-fit:contain";
  const local = Object.assign(document.createElement("video"), { muted: true, playsInline: true, autoplay: true });
  local.style.cssText = "position:fixed;right:8px;bottom:8px;width:28%;transform:scaleX(-1)";
  document.body.append(remote, local);
  return { remote, local, remove() { remote.remove(); local.srcObject = null; local.remove(); } };
}

/**
 * Mic (and camera) -> Opus (and VP8) -> our channels; their channels -> decoders -> speaker (and the page).
 * `sending.audio|video` and the receive side are set as channels open; `dropVideo()` makes it a voice call.
 */
async function startAv(c) {
  const video = c.media === "video";
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    video: video ? { width: VIDEO.width, height: VIDEO.height, frameRate: VIDEO.framerate, facingMode: "user" } : false,
  });
  const ctx = new AudioContext({ sampleRate: 48_000 });
  const sending = { audio: null, video: null };
  const codecs = [];
  let stopped = false, next = 0, needKey = true, wantKey = true, keyAsked = 0, view = null, receivingVideo = null;
  const keep = (x) => (codecs.push(x), x);

  // their audio, with a small jitter buffer (radica opusPlayback.ts schedule: 60 ms lead, at most 300 ms ahead)
  const audioOut = keep(new AudioDecoder({
    output: (data) => {
      const buffer = ctx.createBuffer(1, data.numberOfFrames, data.sampleRate);
      data.copyTo(buffer.getChannelData(0), { planeIndex: 0, format: "f32-planar" });
      data.close();
      if (next < ctx.currentTime) next = ctx.currentTime + 0.06;
      if (next > ctx.currentTime + 0.3) return;
      const src = ctx.createBufferSource();
      src.buffer = buffer;
      src.connect(ctx.destination);
      src.start(next);
      next += buffer.duration;
    },
    error: () => {},
  }));
  audioOut.configure({ codec: "opus", sampleRate: 48_000, numberOfChannels: 1 });

  // their video, drawn on the page; after lost frames, nothing until the next keyframe (asked for, once a second)
  const askKey = () => {
    if (!receivingVideo || now() - keyAsked < 1000) return;
    if (receivingVideo.send(new Uint8Array([KEY_REQUEST]))) keyAsked = now();
  };
  const freshVideoOut = () => {
    const d = keep(new VideoDecoder({
      output: (frame) => {
        if (view) {
          if (view.remote.width !== frame.displayWidth || view.remote.height !== frame.displayHeight)
            Object.assign(view.remote, { width: frame.displayWidth, height: frame.displayHeight });
          view.remote.getContext("2d").drawImage(frame, 0, 0);
        }
        frame.close();
      },
      error: () => {},
    }));
    d.configure({ codec: "vp8", optimizeForLatency: true });
    return d;
  };
  let videoOut = video ? freshVideoOut() : null;

  const audioIn = keep(new AudioEncoder({ output: (chunk) => {
    const data = new Uint8Array(chunk.byteLength);
    chunk.copyTo(data);
    sending.audio?.send(packChunk(chunk.type, chunk.timestamp, data));
  }, error: () => {} }));
  const videoIn = video ? keep(new VideoEncoder({ output: (chunk) => {
    if (!sending.video || (needKey && chunk.type !== "key")) return;
    const data = new Uint8Array(chunk.byteLength);
    chunk.copyTo(data);
    needKey = !sending.video.send(packChunk(chunk.type, chunk.timestamp, data)); // no credit: they are behind
  }, error: () => {} })) : null;

  const pump = (track, each) => {
    const reader = new MediaStreamTrackProcessor({ track }).readable.getReader();
    (async () => {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) return;
        if (stopped || track.readyState === "ended") { value.close(); return reader.cancel().catch(() => {}); }
        try { each(value); } finally { value.close(); }
      }
    })().catch(() => {});
  };
  const mic = stream.getAudioTracks()[0];
  pump(mic, (a) => {
    if (audioIn.state === "unconfigured") audioIn.configure({ codec: "opus", sampleRate: a.sampleRate, numberOfChannels: 1, bitrate: 32_000 });
    audioIn.encode(a);
  });
  let frames = 0;
  const camera = stream.getVideoTracks()[0];
  if (camera) {
    view = screen();
    view.local.srcObject = new MediaStream([camera]);
    pump(camera, (f) => {
      if (videoIn.state === "closed") return;
      if (videoIn.state === "unconfigured")
        videoIn.configure({ codec: "vp8", width: f.displayWidth, height: f.displayHeight, bitrate: VIDEO.bitrate, framerate: VIDEO.framerate, latencyMode: "realtime" });
      if (videoIn.encodeQueueSize <= 2) videoIn.encode(f, { keyFrame: needKey || frames++ % VIDEO.keyEvery === 0 });
    });
  }

  return {
    sending,
    /** A channel they opened to us: their audio or their video. */
    receive(ch) {
      const isVideo = ch.protocol === VIDEO_PROTOCOL;
      if (isVideo && !videoOut) return ch.reset();
      if (isVideo) { receivingVideo = ch; wantKey = true; }
      ch.onmessage = (b) => {
        const chunk = parseChunk(b);
        if (!chunk || stopped) return;
        if (!isVideo) {
          if (audioOut.state === "configured") audioOut.decode(new EncodedAudioChunk({ type: "key", timestamp: chunk.timestamp, data: chunk.data }));
          return;
        }
        if (videoOut.state === "closed") { videoOut = freshVideoOut(); wantKey = true; askKey(); }
        if (chunk.type !== "key" && (wantKey || videoOut.decodeQueueSize > 10)) { wantKey = true; return askKey(); }
        wantKey = false;
        try { videoOut.decode(new EncodedVideoChunk(chunk)); } catch { wantKey = true; }
      };
      ch.ongap = () => { if (isVideo) { wantKey = true; askKey(); } };
    },
    /** Our video channel: a one-byte message on it is their key request. */
    sendVideo(ch) {
      sending.video = ch;
      needKey = true;
      ch.onmessage = (b) => { if (b.length === 1 && b[0] === KEY_REQUEST) needKey = true; };
    },
    /** They took it as voice: camera off, no video either way. */
    dropVideo() {
      camera?.stop();
      if (videoIn && videoIn.state !== "closed") videoIn.close();
      if (videoOut && videoOut.state !== "closed") videoOut.close();
      videoOut = null;
      sending.video?.reset();
      sending.video = null;
      receivingVideo?.reset();
      view?.remove();
      view = null;
    },
    stop() {
      stopped = true;
      for (const t of stream.getTracks()) t.stop();
      for (const x of codecs) if (x.state !== "closed") x.close();
      view?.remove();
      void ctx.close();
    },
  };
}

/** Our node session; their channels (from their peer id only) play once the media is up. */
async function connectNode(c) {
  const node = await Rtc.connect(watching.url, watching.token);
  if (cur !== c) { node.close(); throw new Error("the call ended"); }
  c.node = node;
  node.onclose = () => cur === c && finish("failed");
  const take = (ch) => {
    if (cur !== c || !c.av || (c.remote && ch.peer !== c.remote.peerId)) return ch.reset();
    c.av.receive(ch);
    if (c.state !== "connected") { c.state = "connected"; c.since = now(); clearTimeout(c.timer); }
  };
  await node.register(AUDIO_PROTOCOL, take);
  await node.register(VIDEO_PROTOCOL, take);
  return { peerId: node.peerId, hint: node.hint };
}

/** Our sending channels to them (audio, and video in a video call), each retried until it opens or the call ends. */
function openTo(c) {
  for (const kind of c.media === "video" ? ["audio", "video"] : ["audio"]) void openOne(c, kind);
}

async function openOne(c, kind) {
  let hint = c.remote.hint;
  while (cur === c && (kind === "audio" || c.media === "video")) {
    try {
      const ch = await c.node.open(c.remote.peerId, kind === "video" ? VIDEO_PROTOCOL : AUDIO_PROTOCOL, hint);
      if (cur !== c || (kind === "video" && c.media !== "video")) return ch.reset();
      if (kind === "video") c.av.sendVideo(ch);
      else c.av.sending.audio = ch;
      ch.onclosed = () => {
        if (cur !== c || !c.av) return;
        c.av.sending[kind] = null;
        void openOne(c, kind);
      };
      return;
    } catch {
      hint = ""; // a stale hint: let the node look them up
      await new Promise((r) => setTimeout(r, 2000));
    }
  }
}

async function poll() {
  const w = watching;
  if (!w) return;
  try {
    const me = authorOf(w.who);
    for (const { signal: s, author, ts } of signalsOf(w.who, await entriesOf(`inbox/${me}`))) {
      const key = `${s.call}:${s.kind}:${author}`;
      if (handled.has(key)) continue;
      handled.add(key);
      onSignal(s, author, ts);
    }
  } catch {}
}

function onSignal(s, author, ts) {
  const me = authorOf(watching.who);
  const c = cur;
  if (author === me) { // another device of mine answered
    if (c?.call === s.call && c.role === "callee" && c.state === "incoming" && (s.kind === "accept" || s.kind === "decline")) finish("answered elsewhere");
    return;
  }
  if (s.to !== me) return;
  if (s.kind === "invite") {
    if (now() - ts > INVITE_MAX_AGE_MS || c?.call === s.call) return;
    const incoming = { call: s.call, peer: author, role: "callee", state: "incoming", media: s.media, asked: s.media, remote: s.p2p };
    if (c) return void sendSignal(watching.who, author, signalOf(incoming, "decline", { reason: "busy" })).catch(() => {});
    // Radica's ring rule (canRingMe): only someone I have written to rings me
    return void messages(watching.who, author).then((msgs) => {
      if (cur || !msgs.some((m) => m.mine)) return;
      if (!s.p2p) return void sendSignal(watching.who, author, signalOf(incoming, "decline", { reason: "unsupported" })).catch(() => {});
      cur = incoming;
      arm(incoming, RING_TIMEOUT_MS, "timeout");
    }).catch(() => {});
  }
  if (!c || c.call !== s.call || c.peer !== author) return;
  if (s.kind === "accept" && c.role === "caller" && c.state === "ringing") {
    if (s.transport !== "libp2p" || !s.p2p) return finish("failed");
    c.remote = s.p2p;
    c.state = "connecting";
    if (c.media === "video" && s.media === "audio") { c.media = "audio"; c.av?.dropVideo(); } // they took it as voice
    arm(c, CONNECT_TIMEOUT_MS, "failed");
    openTo(c);
  } else if (s.kind === "decline" || s.kind === "hangup") finish(s.reason ?? (s.kind === "decline" ? "declined" : "ended"));
}

/** Listen for calls (CallService, while calls are on): `url` and `token` are Liliput's rtc-node. */
export function callWatch(who, url, token) {
  if (watching) clearInterval(watching.timer);
  watching = { who, url, token, timer: setInterval(poll, 3000) };
  void poll();
  return true;
}

export function callUnwatch() {
  if (cur) hangupWith(cur, "ended");
  if (watching) clearInterval(watching.timer);
  watching = null;
  return true;
}

/** Ring `peer`; `media` "video" for a video call. */
export async function callStart(peer, media = "audio") {
  if (!watching) throw new Error("calls are not ready");
  if (cur) throw new Error("already in a call");
  const kind = media === "video" ? "video" : "audio";
  const c = (cur = { call: bytesToHex(randomBytes(16)), peer, role: "caller", state: "ringing", media: kind, asked: kind });
  try {
    c.av = await startAv(c);
    const p2p = await connectNode(c);
    if (cur !== c) return false;
    await sendSignal(watching.who, peer, signalOf(c, "invite", { p2p }));
    arm(c, RING_TIMEOUT_MS, "timeout");
    return true;
  } catch (e) {
    if (cur === c) finish("failed");
    throw e;
  }
}

/** Take the incoming call; `media` "audio" takes a video call as voice. */
export async function callAnswer(media) {
  const c = cur;
  if (!c || c.state !== "incoming") return false;
  if (media === "audio") c.media = "audio";
  c.state = "connecting";
  arm(c, CONNECT_TIMEOUT_MS, "failed");
  try {
    c.av = await startAv(c);
    const p2p = await connectNode(c);
    if (cur !== c) return false;
    await sendSignal(watching.who, c.peer, signalOf(c, "accept", { p2p }));
    openTo(c);
    return true;
  } catch (e) {
    if (cur === c) hangupWith(c, "failed");
    throw e;
  }
}

/** Decline the incoming call, or hang up. */
export function callHangup() {
  if (cur) hangupWith(cur, cur.role === "callee" && cur.state === "incoming" ? "declined" : "ended");
  return true;
}

/** { state: idle | ringing | incoming | connecting | connected | ended, peer, media, since, reason }; "ended" is read once. */
export function callState() {
  if (cur) return { state: cur.state, peer: cur.peer, media: cur.media, since: cur.since ?? 0 };
  const out = last;
  last = { state: "idle" };
  return out;
}
