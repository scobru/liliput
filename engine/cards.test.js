import { test } from "node:test";
import assert from "node:assert/strict";
import { ed25519 } from "@noble/curves/ed25519.js";
import { gcm } from "@noble/ciphers/aes.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { hexToBytes } from "@noble/hashes/utils.js";
import { card, commentMsg3, learnName, likeMsg3, livePosts, makeComment, makeLike, marked, openPoster, readable, rich } from "./cards.js";
import { publicOf } from "./identity.js";
import { powBits } from "./log.js";
import { RADICA_PATH } from "./radica.js";

const sk = "07".repeat(32), me = publicOf(sk), ann = "a".repeat(64), H = "b".repeat(64), K = "c".repeat(64);
const post = (o) => ({ id: "post_1_p2", author: ann, category: "thought", caption: "", timestamp: 1, likes: {}, comments: {}, ...o });

test("cards: links show where they go, not the whole address", () => {
  learnName(ann, "Ann");
  assert.deepEqual(rich("see https://www.example.com/a/long/path/that/never/ends?utm=1#x."), ["see ", { t: "example.com/a/long/path/that/ne…", u: "https://www.example.com/a/long/path/that/never/ends?utm=1#x" }, "."]);
  assert.deepEqual(rich("**Hi** [the *site*](https://x.org) @" + ann), ["Hi ", { t: "the *site*", u: "https://x.org" }, " ", { t: "@Ann", p: ann }]);
  assert.deepEqual(rich(`${RADICA_PATH}#post=post_9_p1&author=${ann}`), [{ t: "↪ Ann", by: "Ann", post: `${ann}/post_9_p1` }]);
  assert.deepEqual(rich(`http://127.0.0.1:7509${RADICA_PATH}#user=${ann}`), [{ t: "@Ann", p: ann }]);
  const id = RADICA_PATH.split("/")[4];
  assert.deepEqual(rich(`freenet:${id}/#/r/1`), [{ t: `Freenet ${id.slice(0, 6)}…`, u: `/v1/contract/web/${id}/#/r/1`, app: id }]);
  assert.deepEqual(rich(`${RADICA_PATH}#join_room=x&name=Garden%20club`), [{ t: "💬 Garden club", u: `${RADICA_PATH}#join_room=x&name=Garden%20club` }]);
  assert.deepEqual(rich("[x](javascript:alert(1)) a_b `code` # no"), ["x (javascript:alert(1)) a_b code # no"]);
});

test("cards: Radica's data lines leave the text, pictures named in it are kept", () => {
  assert.deepEqual(readable(`Party\nradica-event:end=2026-12-25T10:00:00Z`), { text: "Party", media: [] });
  assert.deepEqual(readable(`nice ![x](radica-media:${H})\nradica-reply:${ann}:comm_1`), { text: "nice", media: [{ r: H }] });
  assert.equal(readable(`📰 **T**\nsub\n\nradica-article:${H}`).text, "📰 **T**\nsub");
  assert.equal(readable("![](gifs/a.gif)").text, "GIF");
});

test("cards: pictures, video covers, likes and comments of a post", () => {
  const c = card(post({
    media_uri: `radica-media:${H} data:image/png;base64,AAAA radica-video:${ann}:${K}:${H} https://pics.org/a.png`,
    likes: { [me]: { liked: true }, [ann]: { liked: false } }, comments: { a: { text: "x" }, b: { text: "" } }, is_nsfw: true,
  }), me);
  assert.deepEqual(c.media, [{ r: H }, { r: `feed:${ann}:post_1_p2:1` }, { r: `${H}:${K}`, v: true }]);
  assert.deepEqual(c.text, [{ t: "pics.org/a.png", u: "https://pics.org/a.png" }]);
  assert.deepEqual([c.likes, c.liked, c.comments, c.nsfw], [1, true, 1, true]);
  assert.ok(card(post({ category: "event", event_date: "2027-01-08T00:00:00.000Z" })).date);
  assert.equal(card(post({ event_date: "2027-01-08T00:00:00.000Z" })).date, undefined); // when a living post withers
  assert.equal(card(post({ caption: `T radica-article:${H}` })).article, `${RADICA_PATH}#article=post_1_p2&author=${ann}`);
});

test("cards: only the owner's posts, not deleted, with something to show", () => {
  const posts = { 1: post({ id: "1", caption: "a" }), 2: post({ id: "2", caption: "b" }), 3: post({ id: "3" }), 4: post({ id: "4", media_uri: `radica-media:${H}` }), 5: post({ id: "5", caption: "z", author: me }) };
  assert.deepEqual(livePosts({ posts, deleted: { 2: {} } }, ann).map((p) => p.id), ["1", "4"]);
  assert.deepEqual(livePosts(null, ann), []);
});

test("cards: a hold counts until its author takes it back, and only from that author", () => {
  const e = (author, ts, target, hold) => ({ author, ts, body: JSON.stringify({ type: "report", target, hold }) });
  const is = (b) => b.hold === true;
  assert.deepEqual(marked([e(ann, 3, "x", false), e(ann, 1, "x", true), e(ann, 2, "y", true), e(me, 2, "z", true)], ann, "report", is), ["y"]);
});

test("cards: a video's cover opens with its key", () => {
  const iv = new Uint8Array(12).fill(5), plain = new Uint8Array([1, 2, 3]);
  assert.deepEqual(openPoster(new Uint8Array([...iv, ...gcm(hexToBytes(K), iv).encrypt(plain)]), K), plain);
});

test("cards: likes and comments are signed v3, with proof of work for someone else's feed", () => {
  const ok = (msg, sig) => ed25519.verify(hexToBytes(sig), new TextEncoder().encode(msg), hexToBytes(me));
  const l = makeLike({ sk }, ann, "p1", true, 5);
  assert.ok(ok(likeMsg3(ann, "p1", me, l), l.sig) && powBits(likeMsg3(ann, "p1", me, l)) >= 12);
  assert.equal(makeLike({ sk }, me, "p1", true, 5).nonce, 0);
  const c = makeComment({ sk }, ann, "p1", " hello ", 1765000000000, 8);
  assert.ok(ok(commentMsg3(ann, c), c.sig) && powBits(commentMsg3(ann, c)) >= 12);
  assert.equal(c.text, "hello");
  const [, ts, nonce] = /^comm_(\d+)_p(\d+)$/.exec(c.id);
  assert.equal(sha256(new TextEncoder().encode(`radica:pow:v1:comment:${me}:${ts}:${nonce}`))[0], 0);
  assert.throws(() => makeComment({ sk }, ann, "p1", "  "), /Write something/);
});
