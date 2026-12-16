// Compatibility with Radica: the reference here is Radica's own code (shared/protocol.js) and its WebCrypto sealing
// (ui/src/crypto.ts encryptDirectMessage), re-done with Node's WebCrypto.
import { test } from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { checkNumber, entryMsg2, newSecret, open, powBits, publicOf, roomOf, seal, signEntry, POW_BITS } from "./messages.js";
import { RADICA_PATH } from "./radica.js";

const enc = new TextEncoder();
// Radica shared/protocol.js (zero-dependency), copied verbatim: logEntryMessage2 and lp
const lp = (tag, fields) => `${tag}|` + fields.map((f) => `${enc.encode(String(f)).length}:${f}`).join("");
function logEntryMessage2(log, app, author, id, ts, bodyHashHex, nonce) {
  const params = bytesToHex(enc.encode(`radica/${log}|${app}`));
  return lp("radica/log/v2", [params, author, id, ts, bodyHashHex, nonce]);
}

const alice = newSecret(), bob = newSecret();
const A = publicOf(alice), B = publicOf(bob);

test("entry message matches Radica's logEntryMessage2", () => {
  const e = { author: A, id: "abc", ts: 1797431400000, body: '{"type":"chat","message":{"text":"è"}}', nonce: 7 };
  const want = logEntryMessage2("dm/x:y", RADICA_PATH, e.author, e.id, e.ts, bytesToHex(blake3(enc.encode(e.body))), e.nonce);
  assert.equal(entryMsg2("dm/x:y", e), want);
});

test("entries are signed, with proof of work except in my own log", () => {
  const room = roomOf(A, B);
  const e = signEntry(alice, `dm/${room}`, { type: "chat" });
  assert.ok(powBits(entryMsg2(`dm/${room}`, e)) >= POW_BITS);
  assert.ok(ed25519.verify(hexToBytes(e.sig), enc.encode(entryMsg2(`dm/${room}`, e)), hexToBytes(A)));
  const own = signEntry(alice, `inbox/${A}`, { type: "dm_ref", room });
  assert.equal(own.nonce, 0);
  assert.equal(roomOf(A, B), roomOf(B, A));
});

async function radicaSeal(mySecretHex, peerPubHex, text) {
  const shared = x25519.getSharedSecret(ed25519.utils.toMontgomerySecret(hexToBytes(mySecretHex)), ed25519.utils.toMontgomery(hexToBytes(peerPubHex)));
  const key = await webcrypto.subtle.importKey("raw", shared, { name: "AES-GCM" }, false, ["encrypt", "decrypt"]);
  const iv = webcrypto.getRandomValues(new Uint8Array(12));
  const ct = new Uint8Array(await webcrypto.subtle.encrypt({ name: "AES-GCM", iv }, key, enc.encode(text)));
  return { s: `e2e:${bytesToHex(iv)}:${bytesToHex(ct)}`, key };
}

test("reads what Radica seals, and Radica reads what Liliput seals", async () => {
  const { s, key } = await radicaSeal(bob, A, "ciao da Radica");
  assert.equal(open(alice, B, s), "ciao da Radica");
  const mine = seal(alice, B, "ciao da Liliput");
  const [, iv, ct] = mine.split(":");
  const back = await webcrypto.subtle.decrypt({ name: "AES-GCM", iv: hexToBytes(iv) }, key, hexToBytes(ct));
  assert.equal(new TextDecoder().decode(back), "ciao da Liliput");
  assert.equal(open(bob, A, mine), "ciao da Liliput");
  assert.equal(open(newSecret(), A, mine), null); // a third key cannot
});

test("numbers must be real keys", () => {
  checkNumber(A);
  assert.throws(() => checkNumber("ab".repeat(32)), /not a valid number/);
  assert.throws(() => checkNumber(A.toUpperCase()), /not a Radica key/);
});
