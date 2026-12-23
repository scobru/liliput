// Liliput calls: Radica's libp2p voice calls (radica ui/src/calls.ts, callLibp2p.ts, rtcNode.ts), so a Liliput can call
// a Liliput or anyone on Radica with calls on, and be called by them.
// - the signal (invite, accept, decline, hangup, setup) goes sealed, as a `call_signal` entry, in the callee's inbox;
//   accept, decline and setup also in mine. One slot per author and peer (logfold.ts stateSlot): only a call's latest
//   signal matters.
// - the audio goes over rtc-node (libp2p-rtc), the node Liliput runs on the phone (RtcService.kt): Opus at 32 kb/s, one
//   `live` channel each way on /radica/call/audio/1, each packet `1|2` + f64 timestamp + Opus (callLibp2p.ts packChunk).
// - video (when both want it): VP8 the same way on /radica/call/video/1, drawn on this page, which CallActivity shows.
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, randomBytes } from "@noble/hashes/utils.js";
import { authorOf, encPubOf, HEX64, readKeyOf } from "./identity.js";
import { append, bodies, entriesOf, signEntry } from "./log.js";
import { open, readingKeysOf, roomOf, sealDirect } from "./messages.js";

export const AUDIO_PROTOCOL = "/radica/call/audio/1";
export const VIDEO_PROTOCOL = "/radica/call/video/1";
/** Radica's call video (callLibp2p.ts VIDEO, FRAME_MAX): VP8, 640x360 at most (or 360x640 portrait), 20 fps, 600 kb/s, keyframe every 40. */
const VIDEO = { codec: "vp8", width: 640, height: 360, framerate: 20, bitrate: 600_000, keyEvery: 40 };
const FRAME_MS = 1000 / VIDEO.framerate;
/** One byte sent back on a video channel we receive: "your next frame a keyframe, please" (TASK-096). */
export const KEY_REQUEST = 3;
export const RING_TIMEOUT_MS = 60_000;
export const CONNECT_TIMEOUT_MS = 60_000;
export const SETUP_TIMEOUT_MS = 6 * 60_000;
export const INVITE_MAX_AGE_MS = 120_000;
export const LOST_TIMEOUT_MS = 15_000;
const MAX_HELD_CHANNELS = 8;
const MESSAGES_POLL_MS = 30_000;
const MAX_WATCHED_CONVERSATIONS = 30;
const MAX_SIGNAL_BODY_BYTES = 64 * 1024;
const KINDS = ["invite", "accept", "decline", "hangup", "setup"];
const REASONS = ["busy", "declined", "unsupported", "timeout", "ended", "failed"];
const TRANSPORTS = ["webrtc", "libp2p"];
const enc = new TextEncoder();

/** The id an author writes a call signal to `peer` under (Radica logfold.ts stateSlot("call_signal", peer)). */
export const callSlot = (peer) => `call_signal:${bytesToHex(sha256(enc.encode(`call_signal|${peer}`)).slice(0, 12))}`;

/** Fit camera frame `w`x`h` into 640x360 (landscape) or 360x640 (portrait), preserving aspect ratio, never enlarging,
 *  both sides even and at least 2 (VP8 encoder requirement). */
export function fitFrame(w, h) {
  if (!(w > 0 && h > 0)) return null;
  const longSide = Math.max(w, h), shortSide = Math.min(w, h);
  const scale = Math.min(1, VIDEO.width / longSide, VIDEO.height / shortSide);
  const even = (x) => Math.max(2, 2 * Math.floor((x * scale) / 2));
  return { width: even(w), height: even(h) };
}

/** Lets through only channels of the PeerId named in the sealed signal (radica callLibp2p.ts createPeerGate).
 *  Until `verify(peerId)` is called, up to `MAX_HELD_CHANNELS` channels are held unread; extras are reset. */
export function createPeerGate(accept) {
  let peer = "";
  const held = [];
  const offer = (channel) => {
    if (peer && channel.peer === peer) accept(channel);
    else if (!peer && held.length < MAX_HELD_CHANNELS) held.push(channel);
    else channel.reset();
  };
  return {
    offer,
    verify(peerId) {
      peer = peerId;
      held.splice(0).forEach(offer);
    },
  };
}

/** A signal from decrypted, untrusted JSON with only the fields Radica sends, or null (calls.ts parseCallSignal). */
export function parseSignal(s) {
  if (!s || s.v !== 1 || typeof s.call !== "string" || !/^[0-9a-f]{32}$/.test(s.call)) return null;
  if (!KINDS.includes(s.kind) || !HEX64.test(s.from) || !HEX64.test(s.to)) return null;
  if (!["audio", "video"].includes(s.media) || !TRANSPORTS.includes(s.transport)) return null;
  const out = { v: 1, call: s.call, kind: s.kind, from: s.from, to: s.to, media: s.media, transport: s.transport };
  if (typeof s.sdp === "string" && s.sdp.length <= 32 * 1024) out.sdp = s.sdp;
  if (s.p2p && typeof s.p2p.peerId === "string" && s.p2p.peerId.length <= 128 && typeof s.p2p.hint === "string" && s.p2p.hint.length <= 8 * 1024)
    out.p2p = { peerId: s.p2p.peerId, hint: s.p2p.hint };
  if (REASONS.includes(s.reason)) out.reason = s.reason;
  if (out.kind === "invite" && Array.isArray(s.audioOnly)) {
    const list = TRANSPORTS.filter((t) => s.audioOnly.includes(t));
    if (list.length) out.audioOnly = list;
  }
  if ((out.kind === "invite" || out.kind === "accept") && !(out.transport === "webrtc" ? out.sdp : out.p2p)) return null;
  return out;
}

/** The call signals in my inbox `entries` for me (to me, or my other devices' own), decrypted: [{ signal, author, ts }].
 *  Mine come first so an answer from another device of mine is processed before the invite it answered (calls.ts). */
export function signalsOf(who, entries) {
  const me = authorOf(who), rk = readKeyOf(who), mine = encPubOf(who);
  const out = [];
  for (const { e, b } of bodies(entries)) {
    if (b?.type !== "call_signal" || typeof b.text !== "string" || !b.text.startsWith("e2e:")) continue;
    if (e.author !== me && b.to !== me) continue;
    const copy = b.copies?.[mine];
    const plain = copy && b.enc_pub
      ? open(rk, b.enc_pub, copy)
      : open(rk, e.author === me ? b.to_enc_pub : b.enc_pub, b.text);
    let signal = null;
    try { signal = plain && parseSignal(JSON.parse(plain)); } catch {}
    if (signal && signal.from === e.author) out.push({ signal, author: e.author, ts: e.ts });
  }
  return out.sort((x, y) => Number(y.author === me) - Number(x.author === me) || x.ts - y.ts);
}

/** One audio/video packet on the wire: `1` (key; Opus packets all are) or `2`, the f64 timestamp in µs, the data. */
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

let signalQueue = Promise.resolve();
const lastBeat = new Map(); // `${logName}|${slotId}` -> highest sig written

/** Seal `signal` to `peer`, into their inbox (and mine for accept/decline/setup, so my other devices stop ringing).
 *  Serialized so a quick hang-up never overtakes its invite (radica freenet.ts sendCallSignal). */
function sendSignal(who, peer, signal) {
  const sent = signalQueue.then(async () => {
    const answered = signal.kind === "accept" || signal.kind === "decline" || signal.kind === "setup";
    const sealed = await sealDirect(who, peer, JSON.stringify(signal), {
      perSide: 4,
      mineFirst: answered,
      maxBodyBytes: MAX_SIGNAL_BODY_BYTES,
    });
    const body = { type: "call_signal", to: peer, ...sealed };
    const me = authorOf(who), id = callSlot(peer);
    const write = async (name) => {
      const there = (await entriesOf(name).catch(() => [])).find((e) => e.author === me && e.id === id);
      const localKey = `${name}|${id}`;
      const prev = lastBeat.get(localKey) ?? "";
      const beat = there?.sig && there.sig > prev ? there.sig : prev || undefined;
      const entry = signEntry(who, name, body, { id, beat });
      lastBeat.set(localKey, entry.sig);
      await append(name, [entry]);
    };
    if (answered) void write(`inbox/${me}`).catch(() => {});
    await write(`inbox/${peer}`);
  });
  signalQueue = sent.catch(() => {});
  return sent;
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
    const c = { id, peer, protocol, credit: 0, closed: false, onmessage: null, onclosed: null, ongap: null, onstalled: null, onresumed: null };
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
    else if (m.ev === "stalled" || m.ev === "eof") c.onstalled?.();
    else if (m.ev === "resumed") c.onresumed?.();
    else if (m.ev === "closed") { c.closed = true; this.channels.delete(c.id); c.onclosed?.(); }
  }
}

// ---- The call: one at a time. Kotlin polls `callState` and shows it.

let cur = null; // { call, peer, role, state, media: "audio"|"video", asked, remote, node, gate, av, timer, lostTimer, since, peerSetup }
let watching = null; // { who, url, token, timer, newest: peer -> their last message, read, reading, readAt }
let polling = false;
let lastInboxEntries = [];
let inboxPeers = {};
const handled = new Set();
const endedCalls = new Set();
let last = { state: "idle" };
const now = () => Date.now();
const hasTrackProcessor = () => typeof MediaStreamTrackProcessor === "function";

function finish(reason) {
  const c = cur;
  if (!c) return;
  cur = null;
  endedCalls.add(c.call);
  last = { state: "ended", peer: c.peer, reason };
  clearTimeout(c.timer);
  clearTimeout(c.lostTimer);
  c.av?.stop();
  c.node?.close();
}

const arm = (c, ms, reason) => { clearTimeout(c.timer); c.timer = setTimeout(() => cur === c && hangupWith(c, reason), ms); };

function markLost(c) {
  if (cur !== c || c.state !== "connected" || c.lostTimer) return;
  c.lostTimer = setTimeout(() => {
    if (cur === c) hangupWith(c, "failed");
  }, LOST_TIMEOUT_MS);
}

function clearLost(c) {
  if (!c || !c.lostTimer) return;
  clearTimeout(c.lostTimer);
  c.lostTimer = null;
}

function hangupWith(c, reason) {
  const kind = c.role === "callee" && c.state === "incoming" ? "decline" : "hangup";
  void sendSignal(watching.who, c.peer, signalOf(c, kind, { reason })).catch(() => {});
  finish(reason);
}

const signalOf = (c, kind, extra = {}) => ({ v: 1, call: c.call, kind, from: authorOf(watching.who), to: c.peer, media: c.media, transport: "libp2p", ...extra });

/** The page the engine runs in becomes the call's picture: their video full size, ours small in a corner. */
function screen(facing = "user") {
  document.body.style.cssText = "margin:0;background:#000;overflow:hidden";
  const remote = Object.assign(document.createElement("canvas"), { width: 2, height: 2 });
  remote.style.cssText = "position:fixed;inset:0;width:100%;height:100%;object-fit:contain";
  const local = Object.assign(document.createElement("video"), { muted: true, playsInline: true, autoplay: true });
  local.style.cssText = `position:fixed;right:8px;bottom:8px;width:28%;transform:${facing === "user" ? "scaleX(-1)" : "none"}`;
  document.body.append(remote, local);
  return { remote, local, remove() { remote.remove(); local.srcObject = null; local.remove(); } };
}

/**
 * Mic (and camera) -> Opus (and VP8) -> our channels; their channels -> decoders -> speaker (and the page).
 * Supports mute, camera toggle, camera facing switch, frame downscaling, element-capture fallback, and channel stall recovery.
 */
async function startAv(c) {
  const video = c.media === "video";
  let facing = "user";
  let muted = false;
  let cameraOff = false;
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    video: video ? { width: VIDEO.width, height: VIDEO.height, frameRate: VIDEO.framerate, facingMode: { ideal: facing } } : false,
  });
  const ctx = new AudioContext({ sampleRate: 48_000 });
  void ctx.resume().catch(() => {});
  const sending = { audio: null, video: null };
  const receiving = { audio: null, video: null };
  const codecs = [];
  let stopped = false, next = 0, needKey = true, wantKey = true, keyAsked = 0, view = null;
  let camera = stream.getVideoTracks()[0] ?? null;
  let activeVideoTrack = camera;
  let encodedSize = "";
  let frames = 0;
  let videoEpoch = null;
  let lastVideoTs = -1;
  const scaleCanvas = typeof document !== "undefined" ? document.createElement("canvas") : null;
  const scaleCtx = scaleCanvas?.getContext("2d") ?? null;
  const keep = (x) => (codecs.push(x), x);

  const ensureAudioRunning = () => {
    if (!stopped && ctx.state === "suspended") void ctx.resume().catch(() => {});
  };

  // their audio, with a small jitter buffer (radica opusPlayback.ts schedule: 60 ms lead, at most 300 ms ahead)
  const audioOut = keep(new AudioDecoder({
    output: (data) => {
      ensureAudioRunning();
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

  // their video, drawn on the page capped at 640px; after lost frames, nothing until the next keyframe (asked for, once a second)
  const askKey = () => {
    if (!receiving.video || now() - keyAsked < 1000) return;
    if (receiving.video.send(new Uint8Array([KEY_REQUEST]))) keyAsked = now();
  };
  const freshVideoOut = () => {
    const d = keep(new VideoDecoder({
      output: (frame) => {
        if (view) {
          const scale = Math.min(1, 640 / Math.max(frame.displayWidth, frame.displayHeight));
          const w = Math.max(1, Math.round(frame.displayWidth * scale));
          const h = Math.max(1, Math.round(frame.displayHeight * scale));
          if (view.remote.width !== w || view.remote.height !== h)
            Object.assign(view.remote, { width: w, height: h });
          view.remote.getContext("2d").drawImage(frame, 0, 0, w, h);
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

  const ensureVideoEncoder = (w, h) => {
    if (!videoIn || videoIn.state === "closed") return null;
    const tag = `${w}x${h}`;
    if (encodedSize !== tag) {
      if (encodedSize) needKey = true;
      encodedSize = tag;
      videoIn.configure({ codec: "vp8", width: w, height: h, bitrate: VIDEO.bitrate, framerate: VIDEO.framerate, latencyMode: "realtime" });
    }
    return videoIn;
  };

  const encodeVideoFrame = (f) => {
    const target = fitFrame(f.displayWidth, f.displayHeight);
    if (!target) return;
    const encoder = ensureVideoEncoder(target.width, target.height);
    if (!encoder || encoder.encodeQueueSize > 2) return;
    if (target.width === f.displayWidth && target.height === f.displayHeight) {
      encoder.encode(f, { keyFrame: needKey || frames++ % VIDEO.keyEvery === 0 });
      return;
    }
    if (!scaleCanvas || !scaleCtx) {
      encoder.encode(f, { keyFrame: needKey || frames++ % VIDEO.keyEvery === 0 });
      return;
    }
    if (scaleCanvas.width !== target.width || scaleCanvas.height !== target.height)
      Object.assign(scaleCanvas, target);
    scaleCtx.drawImage(f, 0, 0, target.width, target.height);
    const scaled = new VideoFrame(scaleCanvas, { timestamp: f.timestamp });
    try {
      encoder.encode(scaled, { keyFrame: needKey || frames++ % VIDEO.keyEvery === 0 });
    } finally {
      scaled.close();
    }
  };

  const pump = (track, each, isCurrent = () => true) => {
    const reader = new MediaStreamTrackProcessor({ track }).readable.getReader();
    (async () => {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) return;
        if (stopped || !isCurrent() || track.readyState === "ended") { value.close(); return reader.cancel().catch(() => {}); }
        try { each(value); } finally { value.close(); }
      }
    })().catch(() => {});
  };

  const grabFrames = (track) => {
    if (!view || !scaleCanvas || !scaleCtx) return;
    const preview = view.local;
    const t0 = performance.now();
    const epoch = (videoEpoch ??= t0);
    let n = 0;
    const tick = () => {
      if (stopped || !videoOut || activeVideoTrack !== track || track.readyState === "ended") return;
      if (preview.readyState >= 2) {
        const target = fitFrame(preview.videoWidth, preview.videoHeight);
        if (target) {
          if (scaleCanvas.width !== target.width || scaleCanvas.height !== target.height) Object.assign(scaleCanvas, target);
          scaleCtx.drawImage(preview, 0, 0, target.width, target.height);
          const encoder = ensureVideoEncoder(target.width, target.height);
          if (encoder && encoder.encodeQueueSize <= 2) {
            const timestamp = (lastVideoTs = Math.max(Math.round((performance.now() - epoch) * 1000), lastVideoTs + 1));
            const frame = new VideoFrame(scaleCanvas, { timestamp });
            try { encoder.encode(frame, { keyFrame: needKey || frames++ % VIDEO.keyEvery === 0 }); } finally { frame.close(); }
          }
        }
      }
      let next = n + 1;
      const curNow = performance.now();
      if (t0 + next * FRAME_MS < curNow) next = Math.floor((curNow - t0) / FRAME_MS) + 1;
      n = next;
      setTimeout(tick, Math.max(0, t0 + next * FRAME_MS - curNow));
    };
    tick();
  };

  const startVideoTrack = (track) => {
    activeVideoTrack = track;
    if (view) {
      view.local.srcObject = new MediaStream([track]);
      view.local.style.transform = facing === "user" ? "scaleX(-1)" : "none";
      void view.local.play?.().catch?.(() => {});
    }
    if (hasTrackProcessor()) pump(track, encodeVideoFrame, () => activeVideoTrack === track && Boolean(videoOut));
    else grabFrames(track);
  };

  const mic = stream.getAudioTracks()[0];
  if (mic) {
    pump(mic, (a) => {
      if (audioIn.state === "unconfigured") audioIn.configure({ codec: "opus", sampleRate: a.sampleRate, numberOfChannels: 1, bitrate: 32_000 });
      audioIn.encode(a);
    });
  }
  if (camera) {
    view = screen(facing);
    startVideoTrack(camera);
  }

  return {
    sending,
    get muted() { return muted; },
    get cameraOff() { return cameraOff; },
    get facing() { return facing; },
    setMuted(on) {
      muted = Boolean(on);
      if (mic) mic.enabled = !muted;
    },
    setCameraOff(on) {
      cameraOff = Boolean(on);
      if (camera) camera.enabled = !cameraOff;
    },
    async switchCamera() {
      if (stopped || !videoOut || !camera) return false;
      const nextFacing = facing === "user" ? "environment" : "user";
      const nextStream = await navigator.mediaDevices.getUserMedia({
        video: { width: VIDEO.width, height: VIDEO.height, frameRate: VIDEO.framerate, facingMode: { ideal: nextFacing } },
      });
      const nextTrack = nextStream.getVideoTracks()[0];
      if (!nextTrack || stopped || !videoOut) {
        nextStream.getTracks().forEach((t) => t.stop());
        return false;
      }
      const oldTrack = camera;
      facing = nextFacing;
      camera = nextTrack;
      camera.enabled = !cameraOff;
      needKey = true;
      startVideoTrack(camera);
      oldTrack.stop();
      return true;
    },
    /** A channel they opened to us: their audio or their video. */
    receive(ch) {
      const isVideo = ch.protocol === VIDEO_PROTOCOL;
      const kind = isVideo ? "video" : "audio";
      if (isVideo && !videoOut) return ch.reset();
      receiving[kind]?.reset();
      receiving[kind] = ch;
      if (isVideo) wantKey = true;
      else { ensureAudioRunning(); clearLost(c); }
      ch.onmessage = (b) => {
        if (receiving[kind] !== ch || stopped) return;
        const chunk = parseChunk(b);
        if (!chunk) return;
        if (!isVideo) {
          ensureAudioRunning();
          clearLost(c);
          if (audioOut.state === "configured") audioOut.decode(new EncodedAudioChunk({ type: "key", timestamp: chunk.timestamp, data: chunk.data }));
          return;
        }
        if (videoOut.state === "closed") { videoOut = freshVideoOut(); wantKey = true; askKey(); }
        if (chunk.type !== "key" && (wantKey || videoOut.decodeQueueSize > 10)) { wantKey = true; return askKey(); }
        wantKey = false;
        try { videoOut.decode(new EncodedVideoChunk(chunk)); } catch { wantKey = true; }
      };
      ch.ongap = () => { if (isVideo && receiving.video === ch) { wantKey = true; askKey(); } };
      ch.onstalled = () => { if (!isVideo && receiving.audio === ch) markLost(c); };
      ch.onresumed = () => { if (!isVideo && receiving.audio === ch) clearLost(c); };
      ch.onclosed = () => {
        if (receiving[kind] !== ch) return;
        receiving[kind] = null;
        if (!isVideo) markLost(c);
      };
    },
    /** Our video channel: a one-byte message on it is their key request. */
    sendVideo(ch) {
      sending.video = ch;
      needKey = true;
      ch.onmessage = (b) => { if (b.length === 1 && b[0] === KEY_REQUEST) needKey = true; };
    },
    /** They took it as voice: camera off, no video either way. */
    dropVideo() {
      activeVideoTrack = null;
      camera?.stop();
      camera = null;
      if (videoIn && videoIn.state !== "closed") videoIn.close();
      if (videoOut && videoOut.state !== "closed") videoOut.close();
      videoOut = null;
      sending.video?.reset();
      sending.video = null;
      receiving.video?.reset();
      receiving.video = null;
      view?.remove();
      view = null;
    },
    stop() {
      stopped = true;
      activeVideoTrack = null;
      for (const t of stream.getTracks()) t.stop();
      camera?.stop();
      for (const x of codecs) if (x.state !== "closed") x.close();
      view?.remove();
      void ctx.close();
    },
  };
}

/** Our node session; incoming channels pass through `createPeerGate` so only the verified peer is accepted. */
async function connectNode(c) {
  const node = await Rtc.connect(watching.url, watching.token);
  if (cur !== c) { node.close(); throw new Error("the call ended"); }
  c.node = node;
  node.onclose = () => cur === c && finish("failed");
  const gate = createPeerGate((ch) => {
    if (cur !== c || !c.av) return ch.reset();
    c.av.receive(ch);
    clearLost(c);
    if (c.state !== "connected") { c.state = "connected"; c.since = now(); clearTimeout(c.timer); }
  });
  c.gate = gate;
  await node.register(AUDIO_PROTOCOL, gate.offer);
  await node.register(VIDEO_PROTOCOL, gate.offer);
  if (c.remote?.peerId) gate.verify(c.remote.peerId);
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

/** Who I have a conversation with, from my inbox: { refs: peer -> when they started it, removed: peer -> up to when I took it
 *  off my list, answered: the peers I wrote to }. */
export function inboxRefs(me, entries) {
  const refs = {}, removed = {}, answered = new Set();
  for (const { e, b } of bodies(entries)) {
    if (e.author === me && b?.type === "chat_remove" && typeof b.peer === "string" && typeof b.upto === "number")
      removed[b.peer] = Math.max(removed[b.peer] ?? 0, b.upto);
    const room = b?.type === "dm_ref" ? b.room : b?.type === "chat" && b.message?.sender === e.author ? b.message.room_id : null;
    const m = /^([0-9a-f]{64}):([0-9a-f]{64})$/.exec(room ?? "");
    const peer = m && (m[1] === me ? m[2] : m[2] === me ? m[1] : null);
    if (!peer) continue;
    if (e.author === me) answered.add(peer);
    else if (e.author === peer) refs[peer] = Math.max(refs[peer] ?? 0, e.ts);
  }
  return { refs, removed, answered };
}

/** When `peer` last wrote in our conversation; 0 when I wrote after that (I have seen it, here or on another device). */
export function newestFrom(me, peer, entries) {
  const room = roomOf(me, peer);
  let theirs = 0, mine = 0;
  for (const { e, b } of bodies(entries)) {
    if (b?.type !== "chat" || b.message?.sender !== e.author || b.message.room_id !== room) continue;
    if (e.author === me) mine = Math.max(mine, e.ts);
    else if (e.author === peer) theirs = Math.max(theirs, e.ts);
  }
  return theirs > mine ? theirs : 0;
}

/** The inbox only tells when a conversation starts: later messages are in each conversation's own log, read here. */
async function readConversations(w, { refs, answered }) {
  const me = authorOf(w.who);
  // people I wrote to first, so that strangers cannot push them out
  const peers = Object.keys(refs)
    .sort((a, b) => answered.has(b) - answered.has(a) || Math.max(refs[b], w.newest[b] ?? 0) - Math.max(refs[a], w.newest[a] ?? 0))
    .slice(0, MAX_WATCHED_CONVERSATIONS);
  for (const peer of peers) {
    if (watching !== w) return;
    const ts = newestFrom(me, peer, await entriesOf(`dm/${roomOf(me, peer)}`).catch(() => []));
    if (ts) w.newest[peer] = ts;
  }
  w.read = true;
}

function updateInboxPeers(w, entries) {
  const found = inboxRefs(authorOf(w.who), entries);
  if (!cur && !w.reading && now() - w.readAt >= MESSAGES_POLL_MS) {
    w.reading = true;
    void readConversations(w, found).catch(() => {}).finally(() => { w.reading = false; w.readAt = now(); });
  }
  if (!w.read) return; // the first answer Kotlin gets is its starting point: it has to be complete
  const peers = {};
  for (const [peer, ts] of Object.entries(found.refs)) {
    const newest = Math.max(ts, w.newest[peer] ?? 0);
    if (newest > (found.removed[peer] ?? 0)) peers[peer] = newest;
  }
  inboxPeers = peers;
}

async function canRingMe(who, peer, entries) {
  const me = authorOf(who), room = roomOf(me, peer);
  for (const { e, b } of bodies(entries)) {
    if (e.author !== me) continue;
    if ((b?.type === "dm_ref" && b.room === room) || (b?.type === "chat" && b.message?.sender === me && b.message?.room_id === room)) {
      return true;
    }
  }
  const dm = await entriesOf(`dm/${room}`).catch(() => []);
  for (const { e, b } of bodies(dm)) {
    if (e.author === me && b?.type === "chat" && b.message?.sender === me && b.message?.room_id === room) return true;
  }
  return false;
}

function scheduleNextPoll(w) {
  if (watching !== w) return;
  clearTimeout(w.timer);
  const delay = cur && cur.state !== "connected" ? 2000 : 3000;
  w.timer = setTimeout(() => void poll(), delay);
}

async function poll() {
  const w = watching;
  if (!w || polling) return;
  polling = true;
  try {
    const me = authorOf(w.who);
    const entries = await entriesOf(`inbox/${me}`);
    lastInboxEntries = entries;
    updateInboxPeers(w, entries);
    for (const { signal: s, author, ts } of signalsOf(w.who, entries)) {
      const key = `${s.call}:${s.kind}:${author}`;
      if (handled.has(key)) continue;
      handled.add(key);
      onSignal(s, author, ts);
    }
  } catch {} finally {
    polling = false;
    scheduleNextPoll(w);
  }
}

function onSignal(s, author, ts) {
  const me = authorOf(watching.who);
  const c = cur;
  if (author === me) { // another device of mine answered
    if (s.kind === "accept" || s.kind === "decline" || s.kind === "setup") {
      endedCalls.add(s.call);
      if (c?.call === s.call && c.role === "callee" && c.state === "incoming") finish("answered elsewhere");
    }
    return;
  }
  if (s.to !== me) return;
  if (s.kind === "decline" || s.kind === "hangup") endedCalls.add(s.call);
  if (s.kind === "invite") {
    if (now() - ts > INVITE_MAX_AGE_MS || c?.call === s.call || endedCalls.has(s.call)) return;
    const media = s.audioOnly?.includes("libp2p") ? "audio" : s.media;
    const incoming = { call: s.call, peer: author, role: "callee", state: "incoming", media, asked: s.media, remote: s.p2p, peerSetup: false };
    if (c) return void sendSignal(watching.who, author, signalOf(incoming, "decline", { reason: "busy" })).catch(() => {});
    // Radica's ring rule (canRingMe): only someone I have written to rings me
    return void canRingMe(watching.who, author, lastInboxEntries).then((ok) => {
      if (!ok || cur || endedCalls.has(s.call)) return;
      if (!s.p2p) return void sendSignal(watching.who, author, signalOf(incoming, "decline", { reason: "unsupported" })).catch(() => {});
      cur = incoming;
      arm(incoming, RING_TIMEOUT_MS, "timeout");
    }).catch(() => {});
  }
  if (!c || c.call !== s.call || c.peer !== author) return;
  if (s.kind === "setup" && c.role === "caller" && c.state === "ringing") {
    c.peerSetup = true;
    arm(c, SETUP_TIMEOUT_MS, "timeout");
    return;
  }
  if (s.kind === "accept" && c.role === "caller" && c.state === "ringing") {
    if (s.transport !== "libp2p" || !s.p2p) return finish("failed");
    c.remote = s.p2p;
    c.state = "connecting";
    c.gate?.verify(s.p2p.peerId);
    if (c.media === "video" && s.media === "audio") { c.media = "audio"; c.av?.dropVideo(); } // they took it as voice
    arm(c, CONNECT_TIMEOUT_MS, "failed");
    openTo(c);
  } else if (s.kind === "decline" || s.kind === "hangup") finish(s.reason ?? (s.kind === "decline" ? "declined" : "ended"));
}

/** Listen for calls (CallService, while calls are on): `url` and `token` are Liliput's rtc-node. */
export function callWatch(who, url, token) {
  if (watching) clearTimeout(watching.timer);
  watching = { who, url, token, timer: null, newest: {}, read: false, reading: false, readAt: 0 };
  inboxPeers = {}; // another number's
  void poll();
  return true;
}

export function callUnwatch() {
  if (cur) hangupWith(cur, "ended");
  if (watching) clearTimeout(watching.timer);
  watching = null;
  return true;
}

/** Ring `peer`; `media` "video" for a video call. */
export async function callStart(peer, media = "audio") {
  if (!watching) throw new Error("calls are not ready");
  if (cur) throw new Error("already in a call");
  const kind = media === "video" ? "video" : "audio";
  const c = (cur = { call: bytesToHex(randomBytes(16)), peer, role: "caller", state: "ringing", media: kind, asked: kind, peerSetup: false });
  // Prefetch peer inbox and reading keys while AV & rtc-node start up
  void entriesOf(`inbox/${peer}`).catch(() => {});
  void readingKeysOf(watching.who, peer).catch(() => {});
  try {
    const av = await startAv(c);
    if (cur !== c) { av.stop(); return false; }
    c.av = av;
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
  void entriesOf(`inbox/${c.peer}`).catch(() => {});
  void readingKeysOf(watching.who, c.peer).catch(() => {});
  try {
    const av = await startAv(c);
    if (cur !== c) { av.stop(); return false; }
    c.av = av;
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

export function callSetMuted(on) {
  cur?.av?.setMuted(Boolean(on));
  return Boolean(cur?.av?.muted);
}

export function callSetCameraOff(on) {
  cur?.av?.setCameraOff(Boolean(on));
  return Boolean(cur?.av?.cameraOff);
}

export async function callSwitchCamera() {
  if (!cur?.av) return false;
  return await cur.av.switchCamera();
}

/** { state: idle | ringing | incoming | connecting | connected | ended, peer, media, since, reason, muted, cameraOff, facing, peerSetup, inboxPeers }; "ended" is read once. */
export function callState() {
  if (cur) {
    return {
      state: cur.state,
      peer: cur.peer,
      media: cur.media,
      since: cur.since ?? 0,
      muted: Boolean(cur.av?.muted),
      cameraOff: Boolean(cur.av?.cameraOff),
      facing: cur.av?.facing ?? "user",
      peerSetup: Boolean(cur.peerSetup),
      inboxPeers,
    };
  }
  const out = { ...last, inboxPeers };
  last = { state: "idle" };
  return out;
}
