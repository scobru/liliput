// Liliput messages: Radica's encrypted direct messages, so a Liliput can write to another Liliput or to anyone on
// Radica Messenger. A Liliput's "number" is a Radica local identity: an Ed25519 key (its 32-byte seed stays on the
// phone, its public key is the number). Must match Radica's ui/src/crypto.ts, freenet.ts and log-contract/src/lib.rs:
// - a conversation is the log `dm/<a>:<b>` (the two public keys sorted); each message is a log entry whose body is
//   `{"type":"chat","message":ChatMessage}`; the first one also leaves `{"type":"dm_ref","room":<id>}` in
//   `inbox/<peer>` and `inbox/<me>`, so both sides find the conversation;
// - the text is `e2e:<iv hex>:<ciphertext hex>`: AES-256-GCM under the raw X25519 secret of the two keys;
// - an entry is signed the v2 way (`radica/log/v2|...`) with 12 bits of proof of work unless the log is the signer's.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { gcm } from "@noble/ciphers/aes.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { getJson, putJson, updateJson } from "./freenet.js";
import { getFeed, RADICA_PATH } from "./radica.js";

// shortcut: Radica's current log contract (radica ui/src/legacy.ts CURRENT.log, ui/src/wasm/log.wasm) is pinned;
// conversations kept only under older log generations are not read. Bump with Radica's log.wasm.
export const LOG_CODE_HASH = "8fcda219199793fe05925782cd973175af513834eb5b7d18f39dfe81b5508458";
export const POW_BITS = 12;
const enc = new TextEncoder(), dec = new TextDecoder();
const HEX64 = /^[0-9a-f]{64}$/;

export const newSecret = () => bytesToHex(randomBytes(32));
export const publicOf = (secretHex) => bytesToHex(ed25519.getPublicKey(hexToBytes(secretHex)));
/** Throws unless `k` is a number someone can have: 64 lowercase hex characters that are an Ed25519 public key. */
export function checkNumber(k) {
  if (!HEX64.test(k)) throw new Error("not a Radica key");
  try { ed25519.Point.fromHex(k); } catch { throw new Error("not a valid number (no key has it)"); }
}

export const roomOf = (a, b) => (a < b ? `${a}:${b}` : `${b}:${a}`);

// ---- log contract

const lp = (tag, fields) => `${tag}|` + fields.map((f) => `${enc.encode(String(f)).length}:${f}`).join("");
const paramsOf = (name) => enc.encode(`radica/${name}|${RADICA_PATH}`);

export function logKey(name) {
  const hash = hexToBytes(LOG_CODE_HASH), params = paramsOf(name);
  const pre = new Uint8Array(hash.length + params.length);
  pre.set(hash, 0);
  pre.set(params, hash.length);
  return new ContractKey(blake3(pre), hash);
}

export function entryMsg2(name, e) {
  return lp("radica/log/v2", [bytesToHex(paramsOf(name)), e.author, e.id, e.ts, bytesToHex(blake3(enc.encode(e.body))), e.nonce]);
}

function leadingZeroBits(bytes) {
  let n = 0;
  for (const b of bytes) {
    n += Math.clz32(b) - 24;
    if (b) break;
  }
  return n;
}
export const powBits = (msg) => leadingZeroBits(blake3(enc.encode(msg)));

/** A signed v2 entry for log `name`; proof of work unless the log is the signer's own (`<kind>/<my key>`). */
export function signEntry(secretHex, name, body, now = Date.now()) {
  const author = publicOf(secretHex);
  const e = { author, id: now.toString(36) + Math.random().toString(36).slice(2, 8), ts: now, body: JSON.stringify(body), sig: "", v: 2, nonce: 0 };
  if (name.split("/").pop() !== author) while (powBits(entryMsg2(name, e)) < POW_BITS) e.nonce++;
  e.sig = bytesToHex(ed25519.sign(enc.encode(entryMsg2(name, e)), hexToBytes(secretHex)));
  return e;
}

let logCode;
async function code() {
  logCode ??= fetch("/liliput-engine/log.wasm").then(async (r) => {
    if (!r.ok) throw new Error(`log.wasm: HTTP ${r.status}`);
    const b = new Uint8Array(await r.arrayBuffer());
    if (bytesToHex(blake3(b)) !== LOG_CODE_HASH) throw new Error("log.wasm is not Radica's log contract");
    return b;
  });
  return logCode;
}

const entriesOf = async (name) => Object.values((await getJson(logKey(name)))?.entries ?? {});

/** Add `entries` to log `name`: an update when the log exists, else a put of the contract with them. */
async function append(name, entries) {
  const delta = { entries: Object.fromEntries(entries.map((e) => [`${e.author}:${e.id}`, e])) };
  const key = logKey(name);
  if (await getJson(key)) await updateJson(key, delta);
  else await putJson(key, await code(), paramsOf(name), delta);
}

// ---- messages

const sharedKey = (secretHex, peerEncPub) =>
  x25519.getSharedSecret(ed25519.utils.toMontgomerySecret(hexToBytes(secretHex)), ed25519.utils.toMontgomery(hexToBytes(peerEncPub)));

export function seal(secretHex, peerEncPub, text) {
  const iv = randomBytes(12);
  return `e2e:${bytesToHex(iv)}:${bytesToHex(gcm(sharedKey(secretHex, peerEncPub), iv).encrypt(enc.encode(text)))}`;
}

/** The text, or null when it is not sealed between these two keys. */
export function open(secretHex, peerEncPub, sealed) {
  const [tag, iv, ct] = String(sealed).split(":");
  if (tag !== "e2e" || !iv || !ct) return null;
  try {
    return dec.decode(gcm(sharedKey(secretHex, peerEncPub), hexToBytes(iv)).decrypt(hexToBytes(ct)));
  } catch {
    return null;
  }
}

/** The key a persona reads direct messages with: its profile's, else its own (a local identity). */
async function encPubOf(pubkey) {
  const enc = (await getFeed(pubkey).catch(() => null))?.profile?.enc_pub;
  return typeof enc === "string" && HEX64.test(enc) ? enc : pubkey;
}

/** The plain text of message `m` in my conversation with `peer`, or a placeholder. */
function textOf(secretHex, me, peer, m) {
  const mine = m.sender === me;
  // A sender seals to the recipient's reading key (to_enc_pub) with its own (enc_pub); the X25519 secret is the
  // same from both sides. Copies (`copies[key]`) go to other device keys: this phone reads the one sealed to `me`.
  const other = mine ? m.to_enc_pub || peer : m.enc_pub || peer;
  const sealed = !mine && m.to_enc_pub && m.to_enc_pub !== me ? m.copies?.[me] : m.text;
  return (sealed && open(secretHex, other, sealed)) ?? "(could not decrypt)";
}

/** The conversation with `peer`, oldest first: [{ id, mine, text, ts }]. */
export async function messages(secretHex, peer) {
  checkNumber(peer);
  const me = publicOf(secretHex), room = roomOf(me, peer);
  const out = [];
  for (const e of await entriesOf(`dm/${room}`)) {
    if (e.author !== me && e.author !== peer) continue; // anyone can append to a log; only these two count
    let b;
    try { b = JSON.parse(e.body); } catch { continue; }
    const m = b?.type === "chat" ? b.message : null;
    if (!m || m.sender !== e.author || m.room_id !== room || typeof m.text !== "string") continue;
    out.push({ id: m.id, mine: m.sender === me, text: textOf(secretHex, me, peer, m), ts: Number(m.timestamp) || e.ts });
  }
  const seen = new Set();
  return out.filter((m) => !seen.has(m.id) && seen.add(m.id)).sort((a, b) => a.ts - b.ts);
}

/** People I have a conversation with, from the `dm_ref`s (and older inline messages) in my inbox, newest first. */
export async function conversations(secretHex) {
  const me = publicOf(secretHex);
  const last = new Map();
  for (const e of await entriesOf(`inbox/${me}`)) {
    let b;
    try { b = JSON.parse(e.body); } catch { continue; }
    const room = b?.type === "dm_ref" ? b.room : b?.type === "chat" && b.message?.sender === e.author ? b.message.room_id : null;
    const m = /^([0-9a-f]{64}):([0-9a-f]{64})$/.exec(room ?? "");
    const peer = m && (m[1] === me ? m[2] : m[2] === me ? m[1] : null);
    if (peer) last.set(peer, Math.max(last.get(peer) ?? 0, e.ts));
  }
  const peers = [...last].sort((a, b) => b[1] - a[1]).map(([peer, ts]) => ({ peer, ts }));
  await Promise.all(peers.map(async (p) => {
    p.name = (await getFeed(p.peer).catch(() => null))?.profile?.display_name || "";
  }));
  return peers;
}

/** Send `text` to `peer`; returns the message as `messages` lists it. */
export async function send(secretHex, peer, text, now = Date.now()) {
  checkNumber(peer);
  if (!text.trim()) throw new Error("empty message");
  const me = publicOf(secretHex), room = roomOf(me, peer);
  const toEncPub = await encPubOf(peer);
  const sealed = seal(secretHex, toEncPub, text);
  const id = `msg_${now}_${Math.random().toString(36).substring(2, 8)}`;
  const sig = bytesToHex(ed25519.sign(enc.encode(`${id}:${room}:${me}:${peer}:${sealed}:${now}`), hexToBytes(secretHex)));
  const message = { id, room_id: room, sender: me, recipient: peer, text: sealed, timestamp: now, sig, enc_pub: me, to_enc_pub: toEncPub };
  await append(`dm/${room}`, [signEntry(secretHex, `dm/${room}`, { type: "chat", message }, now)]);
  // the first message tells both inboxes about the conversation (as Radica does, once per conversation)
  const mine = await entriesOf(`inbox/${me}`);
  if (!mine.some((e) => e.author === me && e.body.includes(room) && /"dm_ref"/.test(e.body))) {
    const ref = { type: "dm_ref", room };
    await append(`inbox/${peer}`, [signEntry(secretHex, `inbox/${peer}`, ref, now)]);
    await append(`inbox/${me}`, [signEntry(secretHex, `inbox/${me}`, ref, now)]);
  }
  return { id, mine: true, text, ts: now };
}
