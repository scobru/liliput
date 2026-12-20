// Liliput messages: Radica's encrypted direct messages, so a Liliput can write to another Liliput or to anyone on
// Radica Messenger. Must match Radica's ui/src/crypto.ts, freenet.ts and logfold.ts:
// - a conversation is the log `dm/<a>:<b>` (the two numbers sorted); a message is `{"type":"chat","message":…}`;
//   the first one also leaves `{"type":"dm_ref","room":<id>}` in `inbox/<peer>` and `inbox/<me>`;
// - the text is `e2e:<iv hex>:<ciphertext hex>`: AES-256-GCM under the raw X25519 secret of the two reading keys;
// - `chat_edit` / `chat_delete` (in the conversation's log) change or take out a message: an edit only by its sender,
//   a delete by its sender for both, by the other person for themselves only; `chat_clear` (up to a time) and
//   `chat_remove` (a conversation, until a newer message) go in my own inbox and only change my view.
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { gcm } from "@noble/ciphers/aes.js";
import { bytesToHex, hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { authorOf, checkNumber, encPubOf, HEX64, readKeyOf, signWith } from "./identity.js";
import { append, bodies, entriesOf, signEntry } from "./log.js";
import { getFeed } from "./radica.js";

const enc = new TextEncoder(), dec = new TextDecoder();
export const roomOf = (a, b) => (a < b ? `${a}:${b}` : `${b}:${a}`);

const sharedKey = (readKeyHex, peerEncPub) =>
  x25519.getSharedSecret(ed25519.utils.toMontgomerySecret(hexToBytes(readKeyHex)), ed25519.utils.toMontgomery(hexToBytes(peerEncPub)));

export function seal(readKeyHex, peerEncPub, text) {
  const iv = randomBytes(12);
  return `e2e:${bytesToHex(iv)}:${bytesToHex(gcm(sharedKey(readKeyHex, peerEncPub), iv).encrypt(enc.encode(text)))}`;
}

/** The text, or null when it is not sealed between these two keys. */
export function open(readKeyHex, peerEncPub, sealed) {
  const [tag, iv, ct] = String(sealed).split(":");
  if (tag !== "e2e" || !iv || !ct) return null;
  try {
    return dec.decode(gcm(sharedKey(readKeyHex, peerEncPub), hexToBytes(iv)).decrypt(hexToBytes(ct)));
  } catch {
    return null;
  }
}

const KEYS_CACHE_TTL_MS = 60_000;
const keysCache = new Map(); // pubkey -> { at, keys }

/** Device keys `persona` revoked (radica ui/src/logfold.ts revokedDeviceKeys): a revoke is permanent. */
export function revokedDeviceKeys(entries, persona) {
  const out = new Set();
  for (const { e, b } of bodies(entries)) {
    if (e.author === persona && b?.type === "device_revoke" && HEX64.test(b.enc_pub)) out.add(b.enc_pub);
  }
  return out;
}

/** Unrevoked encryption keys announced in `devices/<persona>`, oldest first (radica ui/src/logfold.ts deviceKeyTimes). */
export function deviceKeyTimes(entries, persona) {
  const revoked = revokedDeviceKeys(entries, persona);
  const seen = new Map();
  for (const { e, b } of bodies(entries)) {
    if (e.author !== persona || b?.type === "device_revoke" || !HEX64.test(b?.enc_pub) || revoked.has(b.enc_pub)) continue;
    seen.set(b.enc_pub, Math.max(seen.get(b.enc_pub) ?? 0, e.ts));
  }
  return new Map([...seen].sort((a, z) => a[1] - z[1]));
}

async function deviceKeysOf(pubkey, force = false) {
  const hit = keysCache.get(pubkey);
  if (!force && hit && Date.now() - hit.at < KEYS_CACHE_TTL_MS) return hit.keys;
  const entries = await entriesOf(`devices/${pubkey}`).catch(() => []);
  const keys = [...deviceKeyTimes(entries, pubkey).keys()];
  keysCache.set(pubkey, { at: Date.now(), keys });
  return keys;
}

/** Reading key + unrevoked device keys for `peer` (and `who`'s own devices when `who` is given). */
export async function readingKeysOf(who, peer) {
  const me = who ? authorOf(who) : null;
  const [feed, peerDeviceKeys, myDeviceKeys] = await Promise.all([
    getFeed(peer, { fast: true }).catch(() => null),
    deviceKeysOf(peer),
    me ? deviceKeysOf(me) : Promise.resolve([]),
  ]);
  const profKey = feed?.profile?.enc_pub;
  const toEncPub = typeof profKey === "string" && HEX64.test(profKey)
    ? profKey
    : peerDeviceKeys.at(-1) ?? peer;
  return { toEncPub, peerDeviceKeys, myDeviceKeys };
}

/** The key a persona reads direct messages with: its Radica profile's, newest announced device key, or its own number. */
export async function readingKeyOf(number) {
  return (await readingKeysOf(null, number)).toEncPub;
}

/** Seal `plaintext` from `who` to `peer` with multi-device `copies` (matching radica ui/src/freenet.ts sealDirect). */
export async function sealDirect(who, peer, plaintext, { perSide = Infinity, mineFirst = false, maxBodyBytes = 0 } = {}) {
  const rk = readKeyOf(who), myEncPub = encPubOf(who);
  const { toEncPub, peerDeviceKeys, myDeviceKeys } = await readingKeysOf(who, peer);
  const text = seal(rk, toEncPub, plaintext);
  const newest = (keys) => keys.slice(-perSide).reverse();
  const sides = [newest(peerDeviceKeys), newest(myDeviceKeys)];
  if (mineFirst) sides.reverse();
  const others = [...new Set(sides.flat())].filter((k) => k !== toEncPub && k !== myEncPub);
  const body = { text, enc_pub: myEncPub, to_enc_pub: toEncPub };
  if (others.length) {
    const copies = Object.fromEntries(others.map((k) => [k, seal(rk, k, plaintext)]));
    body.copies = copies;
    if (maxBodyBytes > 0) {
      const keys = Object.keys(copies);
      while (keys.length && JSON.stringify(body).length > maxBodyBytes) delete copies[keys.pop()];
      if (!Object.keys(copies).length) delete body.copies;
    }
  }
  return body;
}

/** My clears (room -> up to when) and removals (peer -> up to when), from my own entries in my inbox. */
function hidesOf(inbox, me) {
  const cleared = {}, removed = {};
  for (const { e, b } of bodies(inbox)) {
    if (e.author !== me || typeof b.upto !== "number") continue;
    if (b.type === "chat_clear" && typeof b.room === "string") cleared[b.room] = Math.max(cleared[b.room] ?? 0, b.upto);
    if (b.type === "chat_remove" && typeof b.peer === "string") removed[b.peer] = Math.max(removed[b.peer] ?? 0, b.upto);
  }
  return { cleared, removed };
}

/** Radica's foldChat for one conversation, as I see it: [{ id, mine, text, ts, edited }], oldest first. */
export function fold(who, peer, entries, clearedUpTo = 0) {
  const me = authorOf(who), room = roomOf(me, peer), rk = readKeyOf(who);
  const msgs = new Map(), edits = [], deletes = [];
  for (const { e, b } of bodies(entries)) {
    if (e.author !== me && e.author !== peer) continue; // anyone can append to a log; only these two count
    if (b.type === "chat" && b.message?.sender === e.author && b.message.room_id === room && typeof b.message.id === "string")
      msgs.set(`${e.author}:${b.message.id}`, b.message);
    else if (b.type === "chat_edit" && b.roomId === room && typeof b.messageId === "string" && typeof b.text === "string")
      edits.push({ author: e.author, id: b.messageId, text: b.text, ts: e.ts });
    else if ((b.type === "chat_delete" || b.type === "chat_burn") && b.roomId === room && typeof b.messageId === "string")
      deletes.push({ author: e.author, id: b.messageId });
  }
  for (const ed of edits.sort((x, y) => x.ts - y.ts)) {
    const m = msgs.get(`${ed.author}:${ed.id}`);
    if (m) msgs.set(`${ed.author}:${ed.id}`, { ...m, text: ed.text, copies: m.copies, edited_at: ed.ts });
  }
  for (const d of deletes) // the sender takes it out for both; I take anyone's out of my own view
    for (const [k, m] of msgs) if (m.id === d.id && (d.author === m.sender || d.author === me)) msgs.delete(k);
  const out = [];
  for (const m of msgs.values()) {
    const ts = Number(m.timestamp) || 0;
    if (ts <= clearedUpTo) continue;
    const mine = m.sender === me;
    // A sender seals to the recipient's reading key (to_enc_pub) with its own (enc_pub): the X25519 secret is the same
    // from both sides. Copies (`copies[key]`) go to other device keys: this phone reads the one sealed to its key.
    const myKey = encPubOf(who);
    const copy = m.copies?.[myKey];
    const plain = copy && m.enc_pub
      ? open(rk, m.enc_pub, copy)
      : (m.text && open(rk, mine ? m.to_enc_pub || peer : m.enc_pub || peer, m.text));
    out.push({ id: m.id, mine, ts, edited: !!m.edited_at, text: plain ?? "(could not decrypt)" });
  }
  return out.sort((a, b) => a.ts - b.ts);
}

/** The conversation with `peer`, oldest first. */
export async function messages(who, peer) {
  checkNumber(peer);
  const me = authorOf(who), room = roomOf(me, peer);
  const [log, inbox] = await Promise.all([entriesOf(`dm/${room}`), entriesOf(`inbox/${me}`)]);
  return fold(who, peer, log, hidesOf(inbox, me).cleared[room] ?? 0);
}

/** People I have a conversation with (from the `dm_ref`s in my inbox), newest first, without the ones I removed. */
export async function conversations(who) {
  const me = authorOf(who);
  const inbox = await entriesOf(`inbox/${me}`);
  const { removed } = hidesOf(inbox, me);
  const last = new Map();
  for (const { e, b } of bodies(inbox)) {
    const room = b?.type === "dm_ref" ? b.room : b?.type === "chat" && b.message?.sender === e.author ? b.message.room_id : null;
    const m = /^([0-9a-f]{64}):([0-9a-f]{64})$/.exec(room ?? "");
    const peer = m && (m[1] === me ? m[2] : m[2] === me ? m[1] : null);
    if (peer) last.set(peer, Math.max(last.get(peer) ?? 0, e.ts));
  }
  const peers = [...last].map(([peer, ts]) => ({ peer, ts }));
  await Promise.all(peers.map(async (p) => {
    if (removed[p.peer] !== undefined) {
      // a removed conversation comes back with a message newer than the removal
      const newest = fold(who, p.peer, await entriesOf(`dm/${roomOf(me, p.peer)}`).catch(() => [])).at(-1)?.ts ?? 0;
      if (newest <= removed[p.peer]) p.hidden = true;
      else p.ts = Math.max(p.ts, newest);
    }
    if (!p.hidden) p.name = (await getFeed(p.peer).catch(() => null))?.profile?.display_name || "";
  }));
  return peers.filter((p) => !p.hidden).sort((a, b) => b.ts - a.ts);
}

/** Send `text` to `peer`; returns the message as `messages` lists it. */
export async function send(who, peer, text, now = Date.now()) {
  checkNumber(peer);
  if (!text.trim()) throw new Error("empty message");
  const me = authorOf(who), room = roomOf(me, peer);
  const sealedBody = await sealDirect(who, peer, text);
  const id = `msg_${now}_${Math.random().toString(36).substring(2, 8)}`;
  const sig = signWith(who, `${id}:${room}:${me}:${peer}:${sealedBody.text}:${now}`);
  const message = { id, room_id: room, sender: me, recipient: peer, timestamp: now, sig, ...sealedBody };
  await append(`dm/${room}`, [signEntry(who, `dm/${room}`, { type: "chat", message }, { now })]);
  // the first message tells both inboxes about the conversation (as Radica does, once per conversation)
  const mine = await entriesOf(`inbox/${me}`);
  if (![...bodies(mine)].some(({ e, b }) => e.author === me && b.type === "dm_ref" && b.room === room)) {
    const ref = { type: "dm_ref", room };
    await append(`inbox/${peer}`, [signEntry(who, `inbox/${peer}`, ref, { now })]);
    await append(`inbox/${me}`, [signEntry(who, `inbox/${me}`, ref, { now })]);
  }
  return { id, mine: true, text, ts: now, edited: false };
}

/** Change the text of my message `id` (Radica shows it as edited). */
export async function edit(who, peer, id, text) {
  checkNumber(peer);
  if (!text.trim()) throw new Error("empty message");
  const room = roomOf(authorOf(who), peer);
  const sealedBody = await sealDirect(who, peer, text);
  const body = { type: "chat_edit", roomId: room, messageId: id, ...sealedBody };
  await append(`dm/${room}`, [signEntry(who, `dm/${room}`, body)]);
}

/** Take message `id` out: for both if it is mine, from my own view if it is theirs. */
export async function remove(who, peer, id) {
  checkNumber(peer);
  const room = roomOf(authorOf(who), peer);
  await append(`dm/${room}`, [signEntry(who, `dm/${room}`, { type: "chat_delete", roomId: room, messageId: id })]);
}

/** Empty the conversation in my view (on every device of mine; theirs keeps its copy). */
export async function clear(who, peer, now = Date.now()) {
  checkNumber(peer);
  const me = authorOf(who);
  await append(`inbox/${me}`, [signEntry(who, `inbox/${me}`, { type: "chat_clear", room: roomOf(me, peer), upto: now }, { now })]);
}

/** Take the conversation off my list, until they write again. */
export async function forget(who, peer, now = Date.now()) {
  checkNumber(peer);
  const me = authorOf(who);
  await append(`inbox/${me}`, [signEntry(who, `inbox/${me}`, { type: "chat_remove", peer, upto: now }, { now })]);
}
