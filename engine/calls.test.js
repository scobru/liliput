// Compatibility with Radica's calls: the reference is Radica's own code (ui/src/logfold.ts stateSlot,
// ui/src/callLibp2p.ts packChunk, ui/src/calls.ts parseCallSignal), copied here where it is small.
import { test } from "node:test";
import assert from "node:assert/strict";
import { sha256 } from "@noble/hashes/sha2.js";
import { newSecret, publicOf } from "./identity.js";
import { callSlot, createPeerGate, fitFrame, inboxRefs, newestFrom, packChunk, parseChunk, parseSignal, signalsOf } from "./calls.js";
import { roomOf, seal } from "./messages.js";

// Radica logfold.ts stateSlot, verbatim but for the types
function stateSlot(type, subject) {
  const h = sha256(new TextEncoder().encode(`${type}|${String(subject ?? "")}`));
  return `${type}:${Array.from(h.slice(0, 12), (x) => x.toString(16).padStart(2, "0")).join("")}`;
}
// Radica callLibp2p.ts packChunk, verbatim but for the types
function radicaPack(chunk) {
  const bytes = new Uint8Array(9 + chunk.byteLength);
  bytes[0] = chunk.type === "key" ? 1 : 2;
  new DataView(bytes.buffer).setFloat64(1, chunk.timestamp);
  chunk.copyTo(bytes.subarray(9));
  return bytes;
}

const alice = newSecret(), bob = newSecret();
const A = publicOf(alice), B = publicOf(bob);
const call = "0123456789abcdef0123456789abcdef";

test("a call signal's slot is Radica's", () => assert.equal(callSlot(B), stateSlot("call_signal", B)));

test("audio packets are Radica's", () => {
  const data = new Uint8Array([9, 8, 7, 6]);
  const ours = packChunk("key", 123456, data);
  assert.deepEqual(ours, radicaPack({ type: "key", timestamp: 123456, byteLength: 4, copyTo: (into) => into.set(data) }));
  assert.deepEqual(parseChunk(ours), { type: "key", timestamp: 123456, data });
  assert.equal(parseChunk(packChunk("delta", 1, data)).type, "delta");
  assert.equal(parseChunk(new Uint8Array(9)), null);
  assert.equal(parseChunk(new Uint8Array([3, 0, 0, 0, 0, 0, 0, 0, 0, 1])), null);
});

test("parseSignal keeps only what Radica sends", () => {
  const p2p = { peerId: "12D3KooWabc", hint: "" };
  const invite = { v: 1, call, kind: "invite", from: A, to: B, media: "video", transport: "libp2p", p2p, extra: 1, audioOnly: ["libp2p", "bogus"] };
  assert.deepEqual(parseSignal(invite), { v: 1, call, kind: "invite", from: A, to: B, media: "video", transport: "libp2p", p2p, audioOnly: ["libp2p"] });
  assert.equal(parseSignal({ v: 1, call, kind: "hangup", from: A, to: B, media: "audio", transport: "libp2p", audioOnly: ["libp2p"] }).audioOnly, undefined);
  assert.equal(parseSignal({ ...invite, p2p: undefined }), null); // an invite needs its description
  assert.equal(parseSignal({ ...invite, call: "nope" }), null);
  assert.deepEqual(parseSignal({ v: 1, call, kind: "hangup", from: A, to: B, media: "audio", transport: "libp2p", reason: "ended" }).reason, "ended");
});

test("a signal sealed by one side is read by the other, and by the sender's own devices", () => {
  const signal = { v: 1, call, kind: "invite", from: A, to: B, media: "audio", transport: "libp2p", p2p: { peerId: "p", hint: "h" } };
  const body = { type: "call_signal", to: B, text: seal(alice, B, JSON.stringify(signal)), enc_pub: A, to_enc_pub: B };
  const entries = [{ author: A, id: callSlot(B), ts: 5, body: JSON.stringify(body), sig: "s" }];
  assert.deepEqual(signalsOf({ sk: bob }, entries), [{ signal, author: A, ts: 5 }]);
  assert.deepEqual(signalsOf({ sk: alice }, entries), [{ signal, author: A, ts: 5 }]);
  // someone else's signal, or one claiming another sender, is not ours to hear
  assert.deepEqual(signalsOf({ sk: newSecret() }, entries), []);
  const forged = [{ ...entries[0], author: publicOf(newSecret()) }];
  assert.deepEqual(signalsOf({ sk: bob }, forged), []);
});

test("signalsOf sorts own-device signals first and decrypts copies on own entries", () => {
  const aliceDev2 = newSecret();
  const A2 = publicOf(aliceDev2);
  const invite = { v: 1, call, kind: "invite", from: B, to: A, media: "audio", transport: "libp2p", p2p: { peerId: "pb", hint: "" } };
  const accept = { v: 1, call, kind: "accept", from: A, to: B, media: "audio", transport: "libp2p", p2p: { peerId: "pa", hint: "" } };
  const peerEntry = { author: B, id: callSlot(A), ts: 10, body: JSON.stringify({ type: "call_signal", to: A, text: seal(bob, A, JSON.stringify(invite)), enc_pub: B, to_enc_pub: A }), sig: "s1" };
  const ownEntry = {
    author: A, id: callSlot(B), ts: 20, sig: "s2",
    body: JSON.stringify({
      type: "call_signal", to: B, text: seal(aliceDev2, B, JSON.stringify(accept)),
      enc_pub: A2, to_enc_pub: B, copies: { [A]: seal(aliceDev2, A, JSON.stringify(accept)) },
    }),
  };
  const out = signalsOf({ sk: alice }, [peerEntry, ownEntry]);
  assert.deepEqual(out.map((x) => x.signal.kind), ["accept", "invite"]);
});

test("createPeerGate holds early channels until verify, enforces peer id, and caps queue at 8", () => {
  const accepted = [];
  const gate = createPeerGate((ch) => accepted.push(ch.id));
  const mk = (id, peer) => ({ id, peer, resetCount: 0, reset() { this.resetCount++; } });
  const early = Array.from({ length: 9 }, (_, i) => mk(i, i % 2 === 0 ? "good" : "bad"));
  early.forEach((ch) => gate.offer(ch));
  assert.deepEqual(accepted, []);
  assert.equal(early[8].resetCount, 1); // overflow dropped
  gate.verify("good");
  assert.deepEqual(accepted, [0, 2, 4, 6]);
  assert.equal(early[1].resetCount, 1);
  assert.equal(early[3].resetCount, 1);
  const lateBad = mk(99, "bad");
  gate.offer(lateBad);
  assert.equal(lateBad.resetCount, 1);
  gate.offer(mk(100, "good"));
  assert.deepEqual(accepted, [0, 2, 4, 6, 100]);
});

test("fitFrame preserves landscape and portrait bounds with even dimensions", () => {
  assert.deepEqual(fitFrame(1280, 720), { width: 640, height: 360 });
  assert.deepEqual(fitFrame(720, 1280), { width: 360, height: 640 });
  assert.deepEqual(fitFrame(320, 240), { width: 320, height: 240 });
  const odd = fitFrame(641, 359);
  assert.equal(odd.width % 2, 0);
  assert.equal(odd.height % 2, 0);
  assert.ok(odd.width <= 640 && odd.height <= 360);
  assert.equal(fitFrame(0, 100), null);
});

test("new messages: who started a conversation, whom I answered, what I removed", () => {
  const entry = (author, ts, body) => ({ author, ts, body: JSON.stringify(body) });
  const room = roomOf(A, B);
  const { refs, removed, answered } = inboxRefs(A, [
    entry(B, 10, { type: "dm_ref", room }),
    entry(A, 12, { type: "dm_ref", room }),
    entry(A, 15, { type: "chat_remove", peer: B, upto: 14 }),
    entry(B, 20, { type: "dm_ref", room: "x:y" }),
    entry(publicOf(newSecret()), 25, { type: "dm_ref", room }), // not one of the two
    entry(B, 30, { type: "call_signal", to: A }),
  ]);
  assert.deepEqual(refs, { [B]: 10 });
  assert.deepEqual(removed, { [B]: 14 });
  assert.deepEqual([...answered], [B]);
});

test("new messages: only theirs, and only after my last one", () => {
  const room = roomOf(A, B), C = publicOf(newSecret());
  const chat = (author, ts, over = {}) => ({ author, ts, body: JSON.stringify({ type: "chat", message: { sender: author, room_id: room, ...over } }) });
  assert.equal(newestFrom(A, B, [chat(B, 10), chat(A, 20), chat(B, 30)]), 30);
  assert.equal(newestFrom(A, B, [chat(B, 10), chat(A, 20)]), 0);
  assert.equal(newestFrom(A, B, [chat(C, 40), chat(B, 50, { sender: C }), chat(B, 60, { room_id: "other" })]), 0); // anyone can append to a log
  assert.equal(newestFrom(A, B, []), 0);
});
