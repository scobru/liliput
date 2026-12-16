// Liliput's backup on Freenet: the same JSON as the backup file, sealed with a key only this identity can make
// (BLAKE3 derive_key("liliput backup v1", reading key)), in the owner log `liliput-backup/<number>` of Radica's log
// contract. Split in slots b0, b1, …: a new backup replaces the old one in place, so the log does not grow.
// The network sees when and how big, never what; the Messages key is never in it (the Kotlin side leaves it out).
import { gcm } from "@noble/ciphers/aes.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { authorOf, readKeyOf } from "./identity.js";
import { append, bodies, entriesOf, signEntry } from "./log.js";

const enc = new TextEncoder(), dec = new TextDecoder();
const CHUNK = 40000; // base64 characters per entry: under the contract's 64 KiB body with room for the JSON around it
const keyOf = (who) => blake3(hexToBytes(readKeyOf(who)), { context: enc.encode("liliput backup v1") });
const logOf = (who) => `liliput-backup/${authorOf(who)}`;

function toB64(u8) {
  let s = "";
  for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode(...u8.subarray(i, i + 0x8000));
  return btoa(s);
}
const fromB64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

export function sealBackup(who, json) {
  const iv = randomBytes(12);
  const ct = gcm(keyOf(who), iv).encrypt(enc.encode(json));
  return toB64(new Uint8Array([...iv, ...ct]));
}

export function openBackup(who, b64) {
  const blob = fromB64(b64);
  return dec.decode(gcm(keyOf(who), blob.subarray(0, 12)).decrypt(blob.subarray(12)));
}

/** The newest complete backup among `entries`: { set, data } or null. */
export function newestSet(entries, me) {
  const sets = new Map();
  for (const { e, b } of bodies(entries)) {
    if (e.author !== me || b.type !== "liliput_backup" || !Number.isInteger(b.i) || !Number.isInteger(b.n) || typeof b.data !== "string") continue;
    const s = sets.get(b.set) ?? { n: b.n, parts: [] };
    if (s.n === b.n) s.parts[b.i] = b.data;
    sets.set(b.set, s);
  }
  const done = [...sets].filter(([, s]) => s.parts.filter((p) => p !== undefined).length === s.n).sort((a, b) => b[0] - a[0]);
  return done.length ? { set: done[0][0], data: done[0][1].parts.join("") } : null;
}

/** Store `json` as this identity's backup; returns when it was made. */
export async function saveBackup(who, json, now = Date.now()) {
  const data = sealBackup(who, json);
  const chunks = [];
  for (let i = 0; i < data.length; i += CHUNK) chunks.push(data.slice(i, i + CHUNK));
  const name = logOf(who), me = authorOf(who);
  const sigs = new Map([...bodies(await entriesOf(name))].filter(({ e }) => e.author === me).map(({ e }) => [e.id, e.sig]));
  const entries = chunks.map((part, i) =>
    signEntry(who, name, { type: "liliput_backup", set: now, i, n: chunks.length, data: part }, { now, id: `b${i}`, beat: sigs.get(`b${i}`) }));
  await append(name, entries);
  return now;
}

/** This identity's newest backup on Freenet: { json, ts }, or null when there is none. */
export async function loadBackup(who) {
  const found = newestSet(await entriesOf(logOf(who)), authorOf(who));
  return found ? { json: openBackup(who, found.data), ts: found.set } : null;
}
