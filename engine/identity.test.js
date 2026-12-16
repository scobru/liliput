import { test } from "node:test";
import assert from "node:assert/strict";
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { gcm } from "@noble/ciphers/aes.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { CANONICAL_BASE, connectMessage, fromVisoSeed, newSecret, openEsk, publicOf, RADICA_SCOPE, visoAppSecret, visoFinish, visoPersonaKey, visoStart } from "./identity.js";

const enc = new TextEncoder();
const seven = "07".repeat(32);

test("Viso derivation matches Viso's golden vectors (common/src/derive.rs)", () => {
  assert.equal(publicOf(visoPersonaKey(seven, 0)), "2a76f1666f3aac4f859a1f35300050b69275202d3b880d9f165083c92818b0b5");
  assert.equal(publicOf(visoPersonaKey(seven, 1)), "e62a914becffd666c412644071c11b1787347bf1c1b7c77a2cc5997921a673eb");
  assert.equal(visoAppSecret(visoPersonaKey(seven, 0), "contract/web/AppA"), "6e828acbcc0982c608d2bcda05338e52d0ff46a77c72a84d1252109f28ea3682");
  assert.equal(RADICA_SCOPE, "contract/web/Ex88TLL48HQPA6CuYQuhc2zKFjcEdUeHbreNBrfVL2Sw");
  const who = fromVisoSeed(seven, 0);
  assert.equal(who.persona, "2a76f1666f3aac4f859a1f35300050b69275202d3b880d9f165083c92818b0b5");
  assert.equal(who.rk, visoAppSecret(who.sk, RADICA_SCOPE));
  assert.throws(() => fromVisoSeed("xyz", 0), /64 hex/);
});

/** Viso's side of the connect flow (ui/src/actions.rs connect_ok_url + seal_app_secret), for a persona key. */
function visoAnswers(start, personaSk, ts = Date.now()) {
  const sec = visoAppSecret(personaSk, RADICA_SCOPE);
  const ch = `wd1.${publicOf(sec)}.${start.pending.epk}`;
  const vPriv = x25519.utils.randomSecretKey(), vEpk = x25519.getPublicKey(vPriv);
  const shared = x25519.getSharedSecret(vPriv, hexToBytes(start.pending.epk));
  const key = hkdf(sha256, shared, new Uint8Array([...vEpk, ...hexToBytes(start.pending.epk)]), enc.encode("viso connect v1 app secret"), 32);
  const esk = `${bytesToHex(vEpk)}.${bytesToHex(gcm(key, new Uint8Array(12), enc.encode(ch)).encrypt(hexToBytes(sec)))}`;
  const pk = publicOf(personaSk);
  const sig = bytesToHex(ed25519.sign(connectMessage(hexToBytes(pk), CANONICAL_BASE, ch, ts), hexToBytes(personaSk)));
  return { url: `${start.returnUrl}?viso=ok&pk=${pk}&sig=${sig}&challenge=${ch}&ts=${ts}#esk=${esk}`, sec, pk };
}

test("Sign in with Viso: opens the handed key and checks Viso's signature", () => {
  const persona = newSecret();
  const start = visoStart("127.0.0.1:7509", "GzHy3jnEtj26EoGqMsBpoawcY378hK9kp91rTcNYiAac");
  assert.match(start.url, /connect=v1&challenge=wd1\.[0-9a-f]{64}\.[0-9a-f]{64}&return=.*&key=v1&epk=/);
  const { url, sec, pk } = visoAnswers(start, persona);
  const who = visoFinish(url, start.pending);
  assert.equal(who.sk, sec);
  assert.equal(who.persona, pk);
  assert.equal(who.cert.base, CANONICAL_BASE);
  // someone else's answer, or a tampered one, is refused
  assert.throws(() => visoFinish(url, visoStart("127.0.0.1:7509", "x").pending), /not the one Liliput asked for/);
  assert.throws(() => visoFinish(url.replace(/sig=([0-9a-f])/, (_, c) => `sig=${c === "0" ? "1" : "0"}`), start.pending), /signature/);
  assert.throws(() => visoFinish(url.replace("viso=ok", "viso=denied"), start.pending), /chose not to share/);
  assert.throws(() => openEsk(url.split("esk=")[1], bytesToHex(x25519.utils.randomSecretKey()), who.cert.challenge), /different request/);
});
