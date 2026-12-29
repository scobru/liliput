import { test } from "node:test";
import assert from "node:assert/strict";
import { ed25519 } from "@noble/curves/ed25519.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { hexToBytes } from "@noble/hashes/utils.js";
import { carried, makePost, postMsg3, helloAuthors } from "./posts.js";
import { publicOf } from "./identity.js";

const sk = "07".repeat(32);

test("posts: a thought is signed v3 and carries its proof of work in the id", () => {
  const p = makePost({ sk }, "  hello Radica  ", 1765000000000, 8);
  assert.equal(p.author, publicOf(sk));
  assert.equal(p.caption, "hello Radica");
  assert.equal(postMsg3(p), `radica/post/v3|${p.id.length}:${p.id}64:${p.author}7:thought12:hello Radica0:0:0:0:5:false13:1765000000000`);
  assert.ok(ed25519.verify(hexToBytes(p.sig), new TextEncoder().encode(postMsg3(p)), hexToBytes(p.author)));
  const [, ts, nonce] = /^post_(\d+)_p(\d+)$/.exec(p.id);
  assert.equal(Number(ts), p.timestamp);
  assert.equal(sha256(new TextEncoder().encode(`radica:pow:v1:post:${p.author}:${ts}:${nonce}`))[0], 0);
});

test("posts: empty or oversized captions are refused", () => {
  assert.throws(() => makePost({ sk }, "   ", 1, 1), /Write something/);
  assert.throws(() => makePost({ sk }, "x".repeat(4001), 1, 1), /Too long/);
});

test("posts: hello authors, most recently seen first, other entries ignored", () => {
  const a = "a".repeat(64), b = "b".repeat(64);
  const e = (author, ts, type) => ({ author, ts, body: JSON.stringify({ type }) });
  assert.deepEqual(helloAuthors([e(a, 1, "hello"), e(b, 2, "hello"), e(a, 3, "hello"), e(b, 9, "other")]), [a, b]);
});

test("posts: an older feed is carried without the comments and likes today's contract refuses", () => {
  const feed = { owner: "a", profile: { bio: "x" }, posts: { p: { id: "p", comments: { c1: { v: 3 }, c2: {} }, likes: { l1: {}, l2: { v: 3 } } }, q: { id: "q" } } };
  const out = carried(feed);
  assert.deepEqual(out.profile, feed.profile);
  assert.deepEqual(out.posts.p, { id: "p", comments: { c1: { v: 3 } }, likes: { l2: { v: 3 } } });
  assert.deepEqual(out.posts.q, { id: "q", comments: {}, likes: {} });
});
