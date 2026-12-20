// Compatibility with Radica: the reference here is Radica's own code (shared/protocol.js) and its WebCrypto sealing
// (ui/src/crypto.ts encryptDirectMessage), re-done with Node's WebCrypto.
import { test } from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";
import { ed25519, x25519 } from "@noble/curves/ed25519.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { checkNumber, newSecret, publicOf } from "./identity.js";
import { entryMsg2, powBits, signEntry, POW_BITS } from "./log.js";
import { deviceKeyTimes, fold, open, revokedDeviceKeys, roomOf, seal } from "./messages.js";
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
  const e = signEntry({ sk: alice }, `dm/${room}`, { type: "chat" });
  assert.ok(powBits(entryMsg2(`dm/${room}`, e)) >= POW_BITS);
  assert.ok(ed25519.verify(hexToBytes(e.sig), enc.encode(entryMsg2(`dm/${room}`, e)), hexToBytes(A)));
  const own = signEntry({ sk: alice }, `inbox/${A}`, { type: "dm_ref", room });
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

const chat = (who, peer, id, text, ts) => {
  const me = publicOf(who.sk);
  const m = { id, room_id: roomOf(me, peer), sender: me, recipient: peer, text: seal(who.sk, peer, text), timestamp: ts, enc_pub: me, to_enc_pub: peer };
  return signEntry(who, `dm/${m.room_id}`, { type: "chat", message: m }, { now: ts });
};
const act = (who, peer, body, ts) => signEntry(who, `dm/${roomOf(publicOf(who.sk), peer)}`, body, { now: ts });

test("fold: edits by the sender, deletes for both or for me, clears", () => {
  const a = { sk: alice }, b = { sk: bob }, room = roomOf(A, B);
  const log = [
    chat(a, B, "m1", "uno", 1000), chat(b, A, "m2", "due", 2000), chat(a, B, "m3", "tre", 3000),
    act(a, B, { type: "chat_edit", roomId: room, messageId: "m1", text: seal(alice, B, "UNO") }, 4000),
    act(b, A, { type: "chat_edit", roomId: room, messageId: "m1", text: seal(bob, A, "forged") }, 5000), // not the sender
    act(a, B, { type: "chat_delete", roomId: room, messageId: "m3" }, 6000), // mine: gone for both
    act(a, B, { type: "chat_delete", roomId: room, messageId: "m2" }, 7000), // theirs: gone for me only
  ];
  assert.deepEqual(fold(a, B, log).map((m) => [m.id, m.text, m.edited]), [["m1", "UNO", true]]);
  assert.deepEqual(fold(b, A, log).map((m) => [m.id, m.text]), [["m1", "UNO"], ["m2", "due"]]);
  assert.deepEqual(fold(b, A, log, 1500).map((m) => m.id), ["m2"]);
});

test("deviceKeyTimes filters revoked keys and sorts oldest first", () => {
  const k1 = publicOf(newSecret()), k2 = publicOf(newSecret()), k3 = publicOf(newSecret());
  const entries = [
    { author: A, ts: 100, body: JSON.stringify({ type: "device", enc_pub: k1 }) },
    { author: A, ts: 50, body: JSON.stringify({ type: "device", enc_pub: k2 }) },
    { author: A, ts: 200, body: JSON.stringify({ type: "device", enc_pub: k3 }) },
    { author: A, ts: 250, body: JSON.stringify({ type: "device_revoke", enc_pub: k1 }) },
    { author: A, ts: 300, body: JSON.stringify({ type: "device", enc_pub: k1 }) }, // re-announce ignored
    { author: B, ts: 400, body: JSON.stringify({ type: "device_revoke", enc_pub: k2 }) }, // wrong author ignored
  ];
  assert.deepEqual([...revokedDeviceKeys(entries, A)], [k1]);
  assert.deepEqual([...deviceKeyTimes(entries, A).keys()], [k2, k3]);
});

test("fold decrypts copies on own messages sent from another Viso device", () => {
  const aliceDev2 = newSecret();
  const A2 = publicOf(aliceDev2);
  const room = roomOf(A, B);
  const m = {
    id: "m_multi", room_id: room, sender: A, recipient: B,
    text: seal(aliceDev2, B, "da altro dispositivo"), timestamp: 5000,
    enc_pub: A2, to_enc_pub: B, copies: { [A]: seal(aliceDev2, A, "da altro dispositivo") },
  };
  const log = [signEntry({ sk: alice }, `dm/${room}`, { type: "chat", message: m }, { now: 5000 })];
  assert.deepEqual(fold({ sk: alice }, B, log).map((x) => [x.id, x.mine, x.text]), [["m_multi", true, "da altro dispositivo"]]);
});
