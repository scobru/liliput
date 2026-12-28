// Radica posts: write a thought to my own feed, and read the global feed (everyone who said hello on Radica).
import { sha256 } from "@noble/hashes/sha2.js";
import { asset, getJson, putJson, updateJson, withTimeout } from "./freenet.js";
import { card, heldSoon, learnName, livePosts } from "./cards.js";
import { authorOf, signWith } from "./identity.js";
import { addOld, oldRecords } from "./legacy.js";
import { entriesOf, lp } from "./log.js";
import { FEED_CODE_HASHES, RADICA_PATH, feedKey, getFeed, invalidateFeedCache } from "./radica.js";

const enc = new TextEncoder();
const CURRENT = FEED_CODE_HASHES[0];
export const POST_POW_BITS = 18; // radica ui/src/pow.ts: a newcomer's post without it is covered in Radica
export const MAX_CAPTION = 4000; // the feed contract's MAX_TEXT, in bytes

/** The feed contract's v3 post message (contract/src/lib.rs post_msg3). */
export const postMsg3 = (p) =>
  lp("radica/post/v3", [p.id, p.author, p.category, p.caption, p.media_uri || "", p.community_id || "", p.location || "", p.event_date || "", !!p.is_nsfw, p.timestamp]);

function zeroBits(b) {
  let n = 0;
  for (const x of b) { if (x === 0) { n += 8; continue; } return n + Math.clz32(x) - 24; }
  return n;
}

/** Radica's anti-bot proof for a post or a comment: a nonce whose SHA-256 over the challenge starts with `bits` zero bits. */
export function grind(kind, author, ts, bits) {
  const pre = `radica:pow:v1:${kind}:${author}:${ts}:`;
  for (let nonce = 0; ; nonce++) if (zeroBits(sha256(enc.encode(pre + nonce))) >= bits) return nonce;
}

/** A signed thought by `who`, ready for its feed. */
export function makePost(who, caption, now = Date.now(), bits = POST_POW_BITS) {
  const text = String(caption ?? "").trim();
  if (!text) throw new Error("Write something first");
  if (enc.encode(text).length > MAX_CAPTION) throw new Error("Too long for one post (4000 bytes)");
  const author = authorOf(who);
  const post = {
    id: `post_${now}_p${grind("post", author, now, bits)}`, author, category: "thought", caption: text,
    is_nsfw: false, timestamp: now, sig: "", likes: {}, comments: {}, v: 3, ...(who.cert ? { cert: who.cert } : {}),
  };
  post.sig = signWith(who, postMsg3(post));
  return post;
}

/** Publishes a thought and answers it ready to show. */
export const publishCard = async (who, caption) => card(await publish(who, caption), authorOf(who));

/** A feed as today's contract takes it: comments and likes from before v3 signatures would get the whole feed refused. */
export function carried(feed) {
  const v3 = (o) => Object.fromEntries(Object.entries(o ?? {}).filter(([, r]) => r.v === 3));
  return { ...feed, posts: Object.fromEntries(Object.entries(feed.posts ?? {}).map(([id, p]) => [id, { ...p, comments: v3(p.comments), likes: v3(p.likes) }])) };
}

/** Publishes a thought on `who`'s Radica feed, making the feed under today's contract if it is not there yet. */
export async function publish(who, caption) {
  const post = makePost(who, caption);
  const owner = post.author, key = feedKey(owner, CURRENT);
  if (await getJson(key)) {
    await updateJson(key, { owner, posts: { [post.id]: post }, following: [] });
    invalidateFeedCache(owner);
    return post;
  }
  const code = await asset("feed.wasm", CURRENT);
  const params = new Uint8Array([...owner.match(/../g).map((b) => parseInt(b, 16)), ...enc.encode(RADICA_PATH)]);
  const found = await getFeed(owner).catch(() => null), old = found && carried(found); // an older generation: carried forward, as Radica does
  try {
    await putJson(key, code, params, { ...(old ?? {}), owner, posts: { ...(old?.posts ?? {}), [post.id]: post } });
  } catch (e) {
    if (!old) throw e;
    await putJson(key, code, params, { owner, posts: { [post.id]: post } }); // the old state did not carry: Radica merges it later
  }
  invalidateFeedCache(owner);
  return post;
}

/** Everyone who said hello in Radica's people and directory logs, most recent first. */
export function helloAuthors(entries) {
  const seen = new Map();
  for (const e of entries) {
    let b;
    try { b = JSON.parse(e.body); } catch { continue; }
    if (b?.type !== "hello") continue;
    if (/^[0-9a-f]{64}$/.test(e.author) && e.ts > (seen.get(e.author) ?? 0)) { seen.set(e.author, e.ts); learnName(e.author, b.display_name); }
  }
  return [...seen].sort((a, b) => b[1] - a[1]).map(([k]) => k);
}

async function mapLimit(items, limit, fn) {
  const out = new Array(items.length);
  let next = 0;
  const worker = async () => {
    while (next < items.length) {
      const i = next++;
      out[i] = await fn(items[i], i);
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return out;
}

/** The newest posts of the people seen most recently on Radica, plus `extra` keys (me, people I saved); `me` marks my likes. */
export async function globalFeed(extra = [], me = "", people = 20, max = 60) {
  const holdP = heldSoon(), oldP = oldRecords();
  // TASK-118: `people` is the state-slot phone book; `directory` may be huge/slow, so cap wait at 2.5 s and skip if `people` suffices.
  const dirP = withTimeout(entriesOf("directory"), 2500).catch(() => []);
  const peopleEntries = await entriesOf("people").catch(() => []);
  let authors = helloAuthors(peopleEntries);
  if (authors.length < people) {
    const dirEntries = await dirP;
    authors = helloAuthors([...peopleEntries, ...dirEntries]);
  }
  const keys = [...new Set([...extra.filter((k) => /^[0-9a-f]{64}$/.test(k)), ...authors.slice(0, people)])];
  const feeds = await mapLimit(keys, 6, (k) => getFeed(k, { fast: true }).catch(() => null));
  const posts = [], old = await oldP;
  feeds.forEach((f, i) => {
    if (!f) return;
    learnName(keys[i], f.profile?.display_name);
    posts.push(...livePosts(addOld(f, keys[i], old), keys[i]));
  });
  const hold = await holdP;
  return posts.filter((p) => p.author === me || !hold.has(`${p.author}:${p.id}`))
    .sort((a, b) => b.timestamp - a.timestamp).slice(0, max).map((p) => card(p, me));
}
