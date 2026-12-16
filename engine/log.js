// Radica's log contract (radica log-contract/src/lib.rs): named append-only logs of signed entries.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { ed25519 } from "@noble/curves/ed25519.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { getJson, putJson, updateJson } from "./freenet.js";
import { authorOf, signWith } from "./identity.js";
import { RADICA_PATH } from "./radica.js";

// shortcut: Radica's current log contract (radica ui/src/legacy.ts CURRENT.log, ui/src/wasm/log.wasm) is pinned;
// what is kept only under older log generations is not read. Bump with Radica's log.wasm.
export const LOG_CODE_HASH = "8fcda219199793fe05925782cd973175af513834eb5b7d18f39dfe81b5508458";
export const POW_BITS = 12;
const enc = new TextEncoder();

const lp = (tag, fields) => `${tag}|` + fields.map((f) => `${enc.encode(String(f)).length}:${f}`).join("");
const paramsOf = (name) => enc.encode(`radica/${name}|${RADICA_PATH}`);

export function logKey(name) {
  const hash = hexToBytes(LOG_CODE_HASH), params = paramsOf(name);
  const pre = new Uint8Array(hash.length + params.length);
  pre.set(hash, 0);
  pre.set(params, hash.length);
  return new ContractKey(blake3(pre), hash);
}

export const entryMsg2 = (name, e) =>
  lp("radica/log/v2", [bytesToHex(paramsOf(name)), e.author, e.id, e.ts, bytesToHex(blake3(enc.encode(e.body))), e.nonce]);

function leadingZeroBits(bytes) {
  let n = 0;
  for (const b of bytes) {
    n += Math.clz32(b) - 24;
    if (b) break;
  }
  return n;
}
export const powBits = (msg) => leadingZeroBits(blake3(enc.encode(msg)));
export const ownLog = (name, author) => name.split("/").pop() === author;

/**
 * A signed v2 entry for log `name`, with proof of work unless the log is the author's own (`<kind>/<number>`).
 * `id` names a slot to replace: the contract keeps, under one key, the entry with the larger signature, so the
 * nonce is moved on until the signature beats `beat` (the one there now).
 */
export function signEntry(who, name, body, { now = Date.now(), id, beat } = {}) {
  const author = authorOf(who);
  const e = { author, id: id ?? now.toString(36) + Math.random().toString(36).slice(2, 8), ts: now, body: JSON.stringify(body), sig: "", v: 2, nonce: 0 };
  if (who.cert) e.cert = who.cert;
  const pow = !ownLog(name, author);
  for (let tries = 0; ; tries++) {
    if (pow) while (powBits(entryMsg2(name, e)) < POW_BITS) e.nonce++;
    e.sig = signWith(who, entryMsg2(name, e));
    if (!beat || e.sig > beat || tries > 200) return e;
    e.nonce++;
  }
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

export const entriesOf = async (name) => Object.values((await getJson(logKey(name)))?.entries ?? {});

/** Add `entries` to log `name`: an update when the log exists, else a put of the contract with them. */
export async function append(name, entries) {
  const delta = { entries: Object.fromEntries(entries.map((e) => [`${e.author}:${e.id}`, e])) };
  const key = logKey(name);
  if (await getJson(key)) await updateJson(key, delta);
  else await putJson(key, await code(), paramsOf(name), delta);
}

/** The parsed bodies of `entries`, with their entry. */
export function* bodies(entries) {
  for (const e of entries) {
    try { yield { e, b: JSON.parse(e.body) }; } catch {}
  }
}

export const verifyEntry = (name, e) => ed25519.verify(hexToBytes(e.sig), enc.encode(entryMsg2(name, e)), hexToBytes(e.author));
