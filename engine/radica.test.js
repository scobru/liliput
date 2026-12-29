import { test } from "node:test";
import assert from "node:assert/strict";
import { blake3 } from "@noble/hashes/blake3.js";
import { readFileSync } from "node:fs";
import { entriesOf, logKey, LOG_CODE_HASH, OLD_LOG_CODE_HASH } from "./log.js";
import { feedKey, getFeed, FEED_CODE_HASHES, RADICA_PATH } from "./radica.js";

test("feed key is BLAKE3(code hash || owner || app path), code hash kept", () => {
  const owner = "ab".repeat(32), code = FEED_CODE_HASHES[0];
  const hex = (b) => Buffer.from(b).toString("hex");
  const want = blake3(Buffer.concat([Buffer.from(code, "hex"), Buffer.from(owner, "hex"), Buffer.from(RADICA_PATH)]));
  const k = feedKey(owner, code);
  assert.equal(hex(k.bytes()), hex(want));
  assert.equal(hex(k.codePart()), code);
});

test("rejects anything but a 64-hex key before touching the network", async () => {
  await assert.rejects(getFeed("not-a-key"), /not a Radica key/);
  await assert.rejects(getFeed("AB".repeat(32)), /not a Radica key/);
});

test("handles: first claim wins, the second claimant gets nothing", async () => {
  const { foldHandles } = await import("./handles.js");
  const a = "a".repeat(64), b = "b".repeat(64);
  const claim = (author, ts) => ({ author, id: `h${ts}`, ts, sig: "", body: JSON.stringify({ type: "handle_claim", handle: "alice" }) });
  const { byHandle } = foldHandles([claim(b, 2), claim(a, 1)]);
  assert.equal(byHandle.get("alice"), a);
});

test("the contracts in the app are the ones the engine names", () => {
  const hash = (f) => Buffer.from(blake3(readFileSync(new URL(`../app/src/main/assets/${f}`, import.meta.url)))).toString("hex");
  assert.equal(hash("feed.wasm"), FEED_CODE_HASHES[0]);
  assert.equal(hash("log.wasm"), LOG_CODE_HASH);
});

test("a log is read with what only the previous contract has, looked up once; the newer entry counts", async () => {
  const states = {
    [logKey("dm/x").encode()]: { entries: { a: { id: "a", ts: 5 }, b: { id: "b", ts: 1 } } },
    [logKey("dm/x", OLD_LOG_CODE_HASH).encode()]: { entries: { a: { id: "a", ts: 2 }, b: { id: "b", ts: 3 }, c: { id: "c", ts: 1 } } },
  };
  const asked = [];
  const get = async (k) => (asked.push(k.encode()), states[k.encode()] ?? null);
  const read = async () => (await entriesOf("dm/x", get)).map((e) => `${e.id}${e.ts}`).sort();
  assert.deepEqual(await read(), ["a5", "b3", "c1"]);
  assert.deepEqual(await read(), ["a5", "b3", "c1"]);
  assert.equal(asked.length, 3);
  // the previous one does not answer: the current one is enough. The current one failing is an error, as before
  const failing = (bad) => async (k) => { if (k.encode() === logKey("dm/y", bad).encode()) throw new Error("timeout"); return { entries: { a: { id: "a", ts: 1 } } }; };
  assert.equal((await entriesOf("dm/y", failing(OLD_LOG_CODE_HASH))).length, 1);
  await assert.rejects(entriesOf("dm/y", failing(LOG_CODE_HASH)), /timeout/);
});
