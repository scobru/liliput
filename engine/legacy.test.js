import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { addOld, oldRecords, removedOf } from "./legacy.js";
import { card } from "./cards.js";
import { carried } from "./posts.js";

const ann = "a".repeat(64), bob = "b".repeat(64), carl = "c".repeat(64);
const c = (author, text, more) => ({ author, text, timestamp: 1, ...more });
const feeds = { [ann]: { p1: { comments: { [`${bob}:1`]: c(bob, "old"), [`${bob}:2`]: c(bob, "deleted since") }, likes: { [bob]: { liked: true, ts: 1 }, [carl]: { liked: true, ts: 1 } } } } };
const feed = () => ({ posts: { p1: { id: "p1", author: ann, caption: "x", comments: { [`${bob}:2`]: c(bob, "", { v: 3 }) }, likes: { [carl]: { liked: false, ts: 2, v: 3 } } }, p2: { id: "p2", author: ann, caption: "y" } } });

test("legacy: old comments and likes show, what the network has counts first, and none is carried to the new contract", () => {
  const f = addOld(feed(), ann, { feeds, gone: new Set() }), shown = card(f.posts.p1, bob);
  assert.deepEqual([shown.comments, shown.likes, shown.liked], [1, 1, true]);
  assert.deepEqual(f.posts.p2.comments, {});
  const p = carried(f).posts.p1;
  assert.deepEqual([Object.keys(p.comments), Object.keys(p.likes)], [[`${bob}:2`], [carl]]);
  assert.equal(addOld(null, ann, { feeds, gone: new Set() }), null);
  assert.deepEqual(addOld(feed(), "constructor", { feeds, gone: new Set() }).posts.p2.likes, {});
});

test("legacy: who removed their old records is hidden, also in a feed not yet migrated; newer records stay", () => {
  const e = (author, type) => ({ author, body: JSON.stringify({ type }) });
  const gone = removedOf({ entries: { a: e(bob, "legacy_remove"), b: e(carl, "edit"), c: { author: ann, body: "{" }, d: { author: ann, body: "null" } } });
  assert.deepEqual([...gone], [bob]);
  assert.equal(removedOf(null).size, 0);
  const f = feed();
  f.posts.p2.comments = { [`${bob}:3`]: c(bob, "old, on the old contract"), [`${bob}:4`]: c(bob, "new", { v: 3 }) };
  addOld(f, ann, { feeds, gone });
  assert.deepEqual(Object.keys(f.posts.p1.comments), [`${bob}:2`]);
  assert.deepEqual(Object.keys(f.posts.p1.likes), [carl]);
  assert.deepEqual(Object.keys(f.posts.p2.comments), [`${bob}:4`]);
});

test("legacy: nothing of the copy shows until the removals are read; a failure is tried again", async (t) => {
  t.mock.method(globalThis, "fetch", async () => new Response(JSON.stringify({ feeds })));
  assert.deepEqual((await oldRecords(async () => { throw new Error("timeout"); })).feeds, {});
  const got = await oldRecords(async () => ({ entries: { a: { author: bob, body: '{"type":"legacy_remove"}' } } }));
  assert.deepEqual([got.feeds, [...got.gone]], [feeds, [bob]]);
});

test("legacy: the copy in the app has only what Liliput shows, no signatures or certificates", () => {
  const { feeds } = JSON.parse(readFileSync(new URL("../app/src/main/assets/legacy.json", import.meta.url)));
  for (const p of Object.values(feeds).flatMap(Object.values)) {
    for (const x of Object.values(p.comments)) assert.deepEqual(Object.keys(x).sort(), ["author", "text", "timestamp"]);
    for (const x of Object.values(p.likes)) assert.deepEqual(Object.keys(x).sort(), ["liked", "ts"]);
  }
});
