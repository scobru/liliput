// Radica's log contract (radica log-contract/src/lib.rs): named append-only logs of signed entries.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { ed25519 } from "@noble/curves/ed25519.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { asset, getJson, putJson, updateJson, withTimeout } from "./freenet.js";
import { authorOf, signWith } from "./identity.js";
import { RADICA_PATH } from "./radica.js";

// shortcut: Radica's current log contract (radica ui/src/legacy.ts CURRENT.log, ui/src/wasm/log.wasm) is pinned, with
// the one before it, which is only read: Radica carries a conversation over when it is opened there, and somebody who
// only uses Liliput still finds the old messages. On a new log.wasm, move the first hash to the second.
export const LOG_CODE_HASH = "84efb902b685e88766d01113c6d734bf33a619a925ecc203f418f2dfd7218e23"; // v4
export const OLD_LOG_CODE_HASH = "8fcda219199793fe05925782cd973175af513834eb5b7d18f39dfe81b5508458"; // v3
const OLD_TIMEOUT_MS = 6000, OLD_RETRY_MS = 60_000;
export const POW_BITS = 12;
const enc = new TextEncoder();

export const lp = (tag, fields) => `${tag}|` + fields.map((f) => `${enc.encode(String(f)).length}:${f}`).join("");
const paramsOf = (name) => enc.encode(`radica/${name}|${RADICA_PATH}`);

export function logKey(name, codeHash = LOG_CODE_HASH) {
  const hash = hexToBytes(codeHash), params = paramsOf(name);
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

const code = () => asset("log.wasm", LOG_CODE_HASH);

const old = new Map();
/** What log `name` held under the previous contract: looked up once per run, again after a minute if the node did not
 *  answer, so a slow lookup does not hold up every read. */
function oldEntries(name, get) {
  const hit = old.get(name);
  if (hit && Date.now() < hit.until) return hit.entries;
  const o = { until: Infinity };
  o.entries = withTimeout(get(logKey(name, OLD_LOG_CODE_HASH)), OLD_TIMEOUT_MS).then((s) => s?.entries ?? {}, () => {
    o.until = Date.now() + OLD_RETRY_MS;
    return {};
  });
  old.set(name, o);
  return o.entries;
}

/** The entries of log `name`, with those only the previous contract has; under one key the newer entry counts. */
export async function entriesOf(name, get = getJson) {
  const [state, before] = await Promise.all([get(logKey(name)), oldEntries(name, get)]);
  const all = { ...before };
  for (const [k, e] of Object.entries(state?.entries ?? {})) if (!(all[k]?.ts > e.ts)) all[k] = e;
  return Object.values(all);
}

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
