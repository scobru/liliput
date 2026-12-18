// Orto's Freenet vault (github.com/scobru/orto, contracts/vault and web/orto.js): the same keys, encryption and signed
// records as Orto, so notes and calendar events written here show up in Orto and the other way round.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { gcm } from "@noble/ciphers/aes.js";
import { ed25519 } from "@noble/curves/ed25519.js";
import { pbkdf2 } from "@noble/hashes/pbkdf2.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { asset, getJson, putJson, updateJson } from "./freenet.js";
import { HEX64, publicOf, visoAppSecret } from "./identity.js";

const enc = new TextEncoder(), dec = new TextDecoder();
export const ORTO_KEY = "9eBjDkH6ZXA6ehUyWBBjT6Xg4tQE4ALZjSsgXERds4yZ";
export const ORTO_PATH = `/v1/contract/web/${ORTO_KEY}/`;
export const ORTO_SCOPE = `contract/web/${ORTO_KEY}`;
// shortcut: blake3 of Orto's published web/orto_vault.wasm; if Orto ships new vault code, every vault moves: update it here
export const VAULT_CODE_HASH = "9dc54994277db1a9add692c946bdbcb0d212e373c60b3c38b5e9a584c6a6ecee";
const PREFIX = { vault: "vault-", calendar: "cal-", tasks: "task-", habits: "hab-" };

/** Orto's deriveKeys: PBKDF2-SHA256 (210000 rounds) of the password, salted with the username. */
export function deriveKeys(username, password) {
  const name = String(username).trim().toLowerCase();
  const bits = pbkdf2(sha256, enc.encode(password), enc.encode("zenos:v1:" + name), { c: 210000, dkLen: 64 });
  const key = bits.slice(0, 32);
  return { key, vaultSecret: bytesToHex(sha256(new Uint8Array([...enc.encode("orto-vault-v1|"), ...key]))) };
}

const saltOf = (s) => bytesToHex(sha256(enc.encode(s))).slice(0, 32);

/**
 * How this phone reaches an Orto vault. `id` is {secret} (Orto's own Freenet key, Settings, Copy secret key) or a Viso
 * persona: {sk: Orto's app key, persona, cert} from Sign in with Viso, or {sk, persona, signSk: the persona's key}.
 */
const contexts = new Map();
export function context(id) {
  const memo = JSON.stringify(id);
  if (contexts.has(memo)) return contexts.get(memo);
  let ctx;
  if (id.persona) {
    if (!HEX64.test(id.sk ?? "") || !HEX64.test(id.persona)) throw new Error("bad Orto identity");
    const { key } = deriveKeys("fn_" + publicOf(id.sk).slice(0, 16), id.sk); // what Orto's loginWithFreenetKey does
    ctx = {
      key, params: id.persona + saltOf("orto-vault-v1|viso|" + id.persona) + bytesToHex(enc.encode(ORTO_PATH)),
      signer: id.signSk ?? id.sk, cert: id.signSk ? null : id.cert ?? null,
    };
  } else {
    if (!HEX64.test(id.secret ?? "")) throw new Error("An Orto key is 64 hex characters");
    const { key, vaultSecret } = deriveKeys("fn_" + publicOf(id.secret).slice(0, 16), id.secret);
    ctx = { key, params: publicOf(vaultSecret) + saltOf("orto-vault-v1|" + vaultSecret), signer: vaultSecret, cert: null };
  }
  contexts.set(memo, ctx);
  return ctx;
}

/** The Orto identity of a Viso persona whose key this phone holds (Messages, Import Viso seed). */
export const fromPersona = (personaSk) => ({ sk: visoAppSecret(personaSk, ORTO_SCOPE), persona: publicOf(personaSk), signSk: personaSk });

export function vaultKey(paramsHex) {
  const hash = hexToBytes(VAULT_CODE_HASH);
  return new ContractKey(blake3(new Uint8Array([...hash, ...hexToBytes(paramsHex)])), hash);
}

const b64 = (u8) => btoa(Array.from(u8, (b) => String.fromCharCode(b)).join(""));
const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

/** Orto's seal: "e1." + base64(iv || AES-256-GCM(JSON)). */
export function seal(key, value) {
  const iv = randomBytes(12);
  return "e1." + b64(new Uint8Array([...iv, ...gcm(key, iv).encrypt(enc.encode(JSON.stringify(value)))]));
}
export function unseal(key, data) {
  if (!String(data).startsWith("e1.")) throw new Error("not sealed");
  const raw = unb64(data.slice(3));
  return JSON.parse(dec.decode(gcm(key, raw.subarray(0, 12)).decrypt(raw.subarray(12))));
}

/** contracts/vault record_msg. */
export const recordMsg = (params, key, r) => `orto1|${params}|${key}|${r.updated_at}|${r.deleted}|${r.data}`;

/** Every record of `coll` that opens with this key: {soul, ...value, updatedAt}. */
export function recordsOf(ctx, state, coll) {
  const out = [];
  for (const [k, r] of Object.entries(state?.records ?? {})) {
    if (!k.startsWith(coll + ":") || r.deleted) continue;
    try { out.push({ ...unseal(ctx.key, r.data), soul: k.slice(coll.length + 1), updatedAt: r.updated_at }); } catch { /* not ours */ }
  }
  return out;
}

/** Signed records for `items` ([{soul?, value}]), one delta. */
export function signedDelta(ctx, coll, items, now = Date.now()) {
  const records = {}, souls = [];
  for (const { soul, value } of items) {
    const s = soul || PREFIX[coll] + now.toString(36) + bytesToHex(randomBytes(4));
    const { soul: _s, updatedAt: _u, ...clean } = value;
    const r = { data: seal(ctx.key, clean), updated_at: now, deleted: false };
    records[`${coll}:${s}`] = { ...r, sig: bytesToHex(ed25519.sign(enc.encode(recordMsg(ctx.params, `${coll}:${s}`, r)), hexToBytes(ctx.signer))), cert: ctx.cert };
    souls.push(s);
  }
  return { delta: { records, updated_at: now }, souls };
}

const COLLS = ["vault", "calendar", "tasks", "habits"];
const checkColl = (coll) => { if (!COLLS.includes(coll)) throw new Error(`unknown Orto collection ${coll}`); };

/** Notes ("vault") or events ("calendar") of the vault `id` opens. */
export async function list(id, coll) {
  checkColl(coll);
  const ctx = context(id);
  return recordsOf(ctx, await getJson(vaultKey(ctx.params)), coll);
}

/** Writes notes or events; a missing vault is created, as Orto does. Returns the souls. */
export async function put(id, coll, items) {
  checkColl(coll);
  const ctx = context(id);
  const { delta, souls } = signedDelta(ctx, coll, items);
  const key = vaultKey(ctx.params);
  if (await getJson(key)) await updateJson(key, delta);
  else await putJson(key, await asset("orto_vault.wasm", VAULT_CODE_HASH), hexToBytes(ctx.params), delta).catch((e) => {
    if (/already exists|duplicate/i.test(String(e))) return updateJson(key, delta); // there, with an empty state
    throw e;
  });
  return souls;
}
