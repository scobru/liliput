// Who is writing: a Liliput identity, as the Kotlin side stores it and hands it to every engine call.
//   { sk }                       a local identity (Liliput's own, or a Radica local one): sk signs and reads
//   { sk, rk, persona }          from a Viso seed: sk is the persona's own key, rk Radica's app key (reads)
//   { sk, persona, cert }        from "Sign in with Viso": sk is Radica's app key, cert Viso's delegation to it
// The number is always the persona's public key; others seal to the reading key (Radica's profile enc_pub for a
// Viso persona, the number itself for a local one).
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { gcm } from "@noble/ciphers/aes.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { RADICA_PATH } from "./radica.js";

const enc = new TextEncoder();
export const HEX64 = /^[0-9a-f]{64}$/;

export const newSecret = () => bytesToHex(randomBytes(32));
export const publicOf = (secretHex) => bytesToHex(ed25519.getPublicKey(hexToBytes(secretHex)));
export const authorOf = (who) => who.persona ?? publicOf(who.sk);
export const readKeyOf = (who) => who.rk ?? who.sk;
export const encPubOf = (who) => publicOf(readKeyOf(who));
export const signWith = (who, msg) => bytesToHex(ed25519.sign(enc.encode(msg), hexToBytes(who.sk)));

/** Throws unless `k` is a number someone can have: 64 lowercase hex characters that are an Ed25519 public key. */
export function checkNumber(k) {
  if (!HEX64.test(k)) throw new Error("not a Radica key");
  try { ed25519.Point.fromHex(k); } catch { throw new Error("not a valid number (no key has it)"); }
}

// ---- Viso (scobru/viso common/src/derive.rs, connect.rs; radica ui/src/whoiam.ts, visoSeal.ts)

export const RADICA_SCOPE = "contract/web/" + RADICA_PATH.split("/")[4];
const kdf = (context, ikm) => blake3(ikm, { context: enc.encode(context) });

/** A Viso persona's own key: BLAKE3 derive_key("whoiam identity v1", seed || index as u32 LE). */
export function visoPersonaKey(seedHex, index) {
  const ikm = new Uint8Array(36);
  ikm.set(hexToBytes(seedHex), 0);
  new DataView(ikm.buffer).setUint32(32, index, true);
  return bytesToHex(kdf("whoiam identity v1", ikm));
}

/** The secret Viso gives app `scope` for a persona: BLAKE3 derive_key("viso app secret v1", persona key || scope). */
export function visoAppSecret(personaSkHex, scope) {
  return bytesToHex(kdf("viso app secret v1", new Uint8Array([...hexToBytes(personaSkHex), ...enc.encode(scope)])));
}

/** The identity of persona `index` of a Viso seed, as Radica sees it. The seed itself is not kept. */
export function fromVisoSeed(seedHex, index) {
  const s = String(seedHex).trim().toLowerCase();
  if (!HEX64.test(s)) throw new Error("a Viso seed is 64 hex characters");
  if (!Number.isInteger(index) || index < 0) throw new Error("bad persona number");
  const sk = visoPersonaKey(s, index);
  return { sk, rk: visoAppSecret(sk, RADICA_SCOPE), persona: publicOf(sk) };
}

/** Radica's canonical address, the `base` its Viso certificates are signed for. */
export const CANONICAL_BASE = `http://127.0.0.1:7509${RADICA_PATH}`;

/** Start "Sign in with Viso": the URL to open in Viso and what finishing needs (kept by the caller, single use). */
export function visoStart(node, visoKey, appKey = null) {
  const xPriv = x25519.utils.randomSecretKey();
  const epk = bytesToHex(x25519.getPublicKey(xPriv));
  // on the same node as Viso, so Viso derives the app's key. Radica certificates name its canonical address; other
  // apps (Orto) sign for the address they return to.
  const returnUrl = `http://${node}${appKey ? `/v1/contract/web/${appKey}/` : RADICA_PATH}`;
  const base = appKey ? returnUrl : CANONICAL_BASE;
  const challenge = `wd1.${publicOf(newSecret())}.${epk}`; // key=v1: Viso swaps in the app key it derives
  const url = `http://${node}/v1/contract/web/${visoKey}/?connect=v1&challenge=${challenge}` +
    `&return=${encodeURIComponent(returnUrl)}&base=${encodeURIComponent(base)}&key=v1&epk=${epk}`;
  return { url, returnUrl, pending: { xPriv: bytesToHex(xPriv), epk, base } };
}

/** Viso's `connect_message`: "whoiam-connect-v1" || pk || u32le len || base || u32le len || challenge || u64le ts. */
export function connectMessage(pk, base, challenge, ts) {
  const b = enc.encode(base), c = enc.encode(challenge);
  const out = new Uint8Array(17 + 32 + 4 + b.length + 4 + c.length + 8);
  const dv = new DataView(out.buffer);
  let o = 0;
  out.set(enc.encode("whoiam-connect-v1"), o); o += 17;
  out.set(pk, o); o += 32;
  dv.setUint32(o, b.length, true); o += 4;
  out.set(b, o); o += b.length;
  dv.setUint32(o, c.length, true); o += 4;
  out.set(c, o); o += c.length;
  dv.setBigUint64(o, BigInt(ts), true);
  return out;
}

/** Open Viso's v1 `esk` (X25519, HKDF-SHA256, AES-256-GCM, the challenge as AAD) with our one-time key. */
export function openEsk(esk, xPrivHex, challenge) {
  const [vEpk, ct] = String(esk).split(".");
  if (!HEX64.test(vEpk ?? "") || !/^[0-9a-f]{96}$/.test(ct ?? "")) throw new Error("malformed key from Viso");
  const xPriv = hexToBytes(xPrivHex), ourPub = x25519.getPublicKey(xPriv);
  if (!challenge.endsWith(`.${bytesToHex(ourPub)}`)) throw new Error("Viso answered a different request");
  const shared = x25519.getSharedSecret(xPriv, hexToBytes(vEpk));
  const key = hkdf(sha256, shared, new Uint8Array([...hexToBytes(vEpk), ...ourPub]), enc.encode("viso connect v1 app secret"), 32);
  return bytesToHex(gcm(key, new Uint8Array(12), enc.encode(challenge)).decrypt(hexToBytes(ct)));
}

/** Finish "Sign in with Viso" from the URL Viso sent the user back to: checks Viso's signature, opens the key. */
export function visoFinish(callbackUrl, pending) {
  const u = new URL(callbackUrl);
  const q = u.searchParams;
  if (q.get("viso") !== "ok") throw new Error("You chose not to share a persona in Viso.");
  const persona = q.get("pk") ?? "", challenge = q.get("challenge") ?? "", ts = Number(q.get("ts")), sig = q.get("sig") ?? "";
  checkNumber(persona);
  if (!/^wd1\.[0-9a-f]{64}\.[0-9a-f]+$/.test(challenge) || challenge.split(".")[2] !== pending.epk) throw new Error("This sign-in is not the one Liliput asked for. Try again.");
  if (!Number.isFinite(ts) || Math.abs(Date.now() - ts) > 10 * 60 * 1000) throw new Error("The sign-in expired or the phone's clock is off. Try again.");
  if (!ed25519.verify(hexToBytes(sig), connectMessage(hexToBytes(persona), pending.base ?? CANONICAL_BASE, challenge, ts), hexToBytes(persona)))
    throw new Error("Viso's signature does not check out.");
  const esk = new URLSearchParams(u.hash.slice(1)).get("esk");
  if (!esk) throw new Error("Viso did not hand over Radica's key (an old Viso?).");
  const sk = openEsk(esk, pending.xPriv, challenge);
  if (publicOf(sk) !== challenge.split(".")[1]) throw new Error("The key Viso handed over does not match its signature.");
  return { sk, persona, cert: { base: pending.base ?? CANONICAL_BASE, challenge, ts, sig } };
}
