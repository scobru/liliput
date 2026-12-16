import { test } from "node:test";
import assert from "node:assert/strict";
import { blake3 } from "@noble/hashes/blake3.js";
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
