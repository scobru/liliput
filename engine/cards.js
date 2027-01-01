// Radica posts as the phone shows them: text cut into pieces (words, links, people), pictures to load on their own,
// likes and comments. Formats follow Radica's ui/src/caption.ts, media.ts, videoRefs.ts, commentThread.ts, repost.ts.
import { blake3 } from "@noble/hashes/blake3.js";
import { gcm } from "@noble/ciphers/aes.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { getBytes, updateJson, withTimeout } from "./freenet.js";
import { authorOf, checkNumber, signWith } from "./identity.js";
import { addOld, oldRecords } from "./legacy.js";
import { append, bodies, entriesOf, lp, powBits, signEntry, POW_BITS } from "./log.js";
import { MAX_CAPTION, grind } from "./posts.js";
import { RADICA_PATH, feedKey, feedCodeOf, getFeed } from "./radica.js";

const enc = new TextEncoder();
const MEDIA_CODE_HASH = "393faa96c8109d08700643c3bc419266dce25a0f380db6e16ce4ee6a125d0762"; // radica ui/src/legacy.ts CURRENT.media
const COMMENT_POW_BITS = 16; // radica ui/src/pow.ts: readers hide a newcomer's comment without it
const short = (k) => k.slice(0, 8);

const names = new Map(); // key -> display name, from every profile and hello seen
export function learnName(key, name) { if (typeof name === "string" && name.trim()) names.set(key, name.trim().slice(0, 40)); }
export const nameOf = (key) => names.get(key) ?? short(key);

// ---- Text

const CONTRACT_RE = /^(?:freenet:|(?:https?:\/\/[^/\s]+)?\/v[12]\/contract\/(?:web\/)?)([1-9A-HJ-NP-Za-km-z]{32,50})\/?(\S*)$/;
const TOKEN_RE = new RegExp([
  /(?<![@!])\[([^\]\r\n]{1,256})\][ \t\r\n]*\(([^)\s]+)\)/, // 1, 2: [label](url)
  /@\[([^\]\n]{1,64})\]\(rv:[0-9A-Za-z]+\)/, // 3: River's mention
  /@([0-9a-f]{64})(?![0-9a-f])/, // 4: Radica's mention
  /((?:https?:\/\/|freenet:[1-9A-HJ-NP-Za-km-z]{32}|\/v[12]\/contract\/)[^\s<>"']+)/, // 5: a bare link
].map((r) => r.source).join("|"), "g");

const cut = (s, n) => (s.length > n ? s.slice(0, n - 1) + "…" : s);
/** Markdown marks out, words kept: the phone's text has one weight. */
const plain = (t) => t
  .replace(/^#{1,3}[ \t]+(?=\S)/gm, "")
  .replace(/\*\*(?=\S)([^*\n]*?\S)\*\*/g, "$1")
  .replace(/~~(?=\S)([^~\n]*?\S)~~/g, "$1")
  .replace(/```[a-zA-Z0-9_#-]*\n?|`(?=[^`\n]+`)|(?<=`[^`\n]+)`/g, "");

/** Where a link goes: { t: what to show, and one of u: address, p: persona, post: "<author>/<id>" }, or null if it is not one to open. */
export function link(url, label) {
  const params = new URLSearchParams(url.includes("#") ? url.slice(url.indexOf("#") + 1) : "");
  const m = CONTRACT_RE.exec(url);
  if (m) {
    const author = params.get("author") ?? "", who = params.get("user") ?? params.get("wall") ?? "";
    if (/^[\w-]{1,100}$/.test(params.get("post") ?? "") && /^[0-9a-f]{64}$/.test(author))
      return { t: label ?? `↪ ${nameOf(author)}`, ...(!label && { by: nameOf(author) }), post: `${author}/${params.get("post")}` };
    if (/^[0-9a-f]{64}$/.test(who)) return { t: label ?? `@${nameOf(who)}`, p: who };
    const u = `/v1/contract/web/${m[1]}/${m[2]}`;
    if (label) return { t: label, u };
    if (params.has("join_room") || params.has("river_invite")) return { t: `💬 ${cut(params.get("name") ?? "chat", 30)}`, u };
    return { t: `Freenet ${m[1].slice(0, 6)}…`, u, app: m[1] }; // the phone puts the dApp's name when it knows it
  }
  if (!/^https?:\/\/[^/\s]/i.test(url)) return null;
  return { t: label ?? cut(url.replace(/^https?:\/\/(www\.)?/i, "").replace(/[?#].*$/, "").replace(/\/$/, ""), 32), u: url };
}

/** A caption or comment in pieces: strings, and the links and people in between (see [link]). */
export function rich(text) {
  const out = [];
  const push = (s) => {
    if (typeof s === "string" && typeof out.at(-1) === "string") out[out.length - 1] += s;
    else if (s) out.push(s);
  };
  let last = 0;
  for (const m of text.matchAll(TOKEN_RE)) {
    push(plain(text.slice(last, m.index)));
    last = m.index + m[0].length;
    if (m[3]) push(`@${m[3]}`);
    else if (m[4]) push({ t: `@${nameOf(m[4])}`, p: m[4] });
    else {
      const trail = m[5] ? /[.,;:!?)\]]*$/.exec(m[5])[0] : ""; // "see https://x.org." does not link the full stop
      const url = m[2] ?? m[5].slice(0, m[5].length - trail.length);
      push(link(url, m[1] && plain(m[1])) ?? (m[1] ? `${plain(m[1])} (${url})` : url));
      push(trail);
    }
  }
  push(plain(text.slice(last)));
  return out;
}

/** What people read of a caption or comment, and the pictures named inside it. Radica's own data lines go. */
export function readable(raw) {
  const media = [];
  const keep = (_, h) => { media.push({ r: h }); return ""; };
  const text = String(raw ?? "")
    .replace(/(?:^|\n)radica-(?:event|reply):[^\n]*\s*$/, "")
    .replace(/(^|\s)radica-(?:article:[0-9a-f]{64}|video-blob:\S+)(?=\s|$)/gi, "$1")
    .replace(/!\[[^\]]*\]\(radica-media:([0-9a-f]{64})\)/g, keep)
    .replace(/!\[([^\]]*)\]\((https?:\/\/[^\s)]+)\)/g, (_, alt, u) => (alt.trim() ? `[${alt.trim()}](${u})` : ` ${u} `))
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, (_, alt) => alt.trim() || "GIF")
    .replace(/(?<=^|\s)radica-media:([0-9a-f]{64})(?=\s|$)/g, keep)
    .replace(/[ \t]+\n/g, "\n").replace(/\n{3,}/g, "\n\n").trim();
  return { text, media };
}

/** One post, ready to show. `me` marks my like. A picture kept inside the feed is named by its place, not copied here. */
export function card(p, me = "") {
  const { text, media } = readable(p.caption);
  const pieces = rich(text);
  String(p.media_uri ?? "").split(" ").filter(Boolean).forEach((u, i) => {
    let m;
    if ((m = /^radica-media:([0-9a-f]{64})$/.exec(u))) media.push({ r: m[1] });
    else if ((m = /^radica-video:[0-9a-f]{64}:([0-9a-f]{64})(?::([0-9a-f]{64}))?$/.exec(u))) media.push({ r: m[2] ? `${m[2]}:${m[1]}` : "", v: true });
    else if (/^data:image\//.test(u)) media.push({ r: `feed:${p.author}:${p.id}:${i}` });
    // a picture on some website: opened only on a tap, so its server does not learn who reads the feed
    else if (/^https?:\/\//.test(u)) pieces.push(pieces.length ? "\n" : "", link(u));
  });
  const article = /(?:^|\s)radica-article:[0-9a-f]{64}(?=\s|$)/i.test(p.caption ?? "");
  return {
    id: p.id, author: p.author, name: nameOf(p.author), ts: p.timestamp, text: pieces.filter(Boolean), media,
    likes: Object.values(p.likes ?? {}).filter((l) => l?.liked).length, liked: !!p.likes?.[me]?.liked,
    comments: Object.values(p.comments ?? {}).filter((c) => c?.text).length, // an empty comment is a deleted one
    ...(p.is_nsfw && { nsfw: true }),
    // on any other post `event_date` is when a living post withers (Radica TASK-178), not an event
    ...(p.category === "event" && p.event_date && { date: when(p.event_date) }),
    ...(article && { article: `${RADICA_PATH}#article=${p.id}&author=${p.author}` }),
    ...(media.some((m) => m.v) && { video: `${RADICA_PATH}#post=${p.id}&author=${p.author}` }),
  };
}

/** An event's date on this phone's clock. */
function when(iso) {
  const d = new Date(iso), two = (n) => String(n).padStart(2, "0");
  if (/^\d{4}-\d{2}-\d{2}$/.test(iso) || isNaN(d)) return String(iso).slice(0, 10);
  return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())} ${two(d.getHours())}:${two(d.getMinutes())}`;
}

/** The posts of a feed its owner did not delete, that have something to show. */
export const livePosts = (feed, owner) =>
  Object.values(feed?.posts ?? {}).filter((p) => p.author === owner && !feed.deleted?.[p.id] && (p.caption || p.media_uri));

// ---- Moderation: what Radica's AI helper holds, unless a moderator let it through (radica ui/src/logfold.ts foldAiHolds)

const AI_REPORTER = "f7e890b950b78259767d164db5d28e3a685e0fcf8fc60ae1e927dd25b16ee191";
const MODERATORS = ["464b576da4cc5bcf31febd41a863ac251d04024c19f1786b24ca6620a0cce53b", "3ac3e7f1f7535888597dbd8b25e362fa153eb10bfedd1e2df1b50299d7f2bf98"];

/** Targets `author` last marked with `is(body)`, over their entries of `type`. */
export function marked(entries, author, type, is) {
  const on = new Map();
  for (const { e, b } of bodies([...entries].sort((x, y) => x.ts - y.ts)))
    if (e.author === author && b?.type === type && typeof b.target === "string") on.set(b.target, is(b));
  return [...on].filter(([, v]) => v).map(([t]) => t);
}

let heldAt = 0, heldP;
/** Posts ("<author>:<id>") on hold, read again every few minutes; none when the network does not answer in time. */
export function held() {
  if (heldP && Date.now() - heldAt < 5 * 60_000) return heldP;
  heldAt = Date.now();
  const p = (async () => {
    const out = new Set(marked(await entriesOf("reports"), AI_REPORTER, "report", (b) => b.on !== false && b.hold === true));
    if (out.size) await Promise.all(MODERATORS.map(async (m) => {
      for (const t of marked(await entriesOf(`blocklist/${m}`).catch(() => []), m, "dismiss", (b) => b.on !== false)) out.delete(t);
    }));
    return out;
  })().catch(() => { heldP = undefined; return new Set(); });
  return (heldP = p);
}
export const heldSoon = () => withTimeout(held(), 4000).catch(() => new Set());

// ---- Reading

/** A persona's profile and newest posts, or null when never published. */
export async function persona(owner, force = false, me = "") {
  const [feed, hold, old] = await Promise.all([getFeed(owner, force), heldSoon(), oldRecords()]);
  if (!feed) return null;
  addOld(feed, owner, old);
  learnName(owner, feed.profile?.display_name);
  const posts = livePosts(feed, owner).filter((p) => owner === me || !hold.has(`${owner}:${p.id}`)).sort((a, b) => b.timestamp - a.timestamp);
  return {
    name: feed.profile?.display_name ?? "", bio: feed.profile?.bio ?? "", total: posts.length,
    following: (feed.following ?? []).map((key) => ({ key, name: nameOf(key) })),
    posts: posts.slice(0, 100).map((p) => card(p, me)),
  };
}

const commentCard = (c) => {
  const { text, media } = readable(c.text);
  return { author: c.author, name: nameOf(c.author), ts: c.timestamp, text: rich(text), media };
};

/** A post and its comments, oldest first; null when it is gone. */
export async function post(author, id, me = "") {
  const [feed, hold, old] = await Promise.all([getFeed(author, true), heldSoon(), oldRecords()]);
  addOld(feed, author, old);
  learnName(author, feed?.profile?.display_name);
  const p = livePosts(feed, author).find((x) => x.id === id);
  if (!p || (author !== me && hold.has(`${author}:${id}`))) return null;
  const comments = Object.values(p.comments ?? {}).filter((c) => c?.text).sort((a, b) => a.timestamp - b.timestamp).slice(-200);
  const unknown = [...new Set(comments.map((c) => c.author))].filter((k) => !names.has(k)).slice(0, 12);
  await Promise.all(unknown.map((k) => getFeed(k, { fast: true }).then((f) => learnName(k, f?.profile?.display_name), () => {})));
  return { post: card(p, me), comments: comments.map(commentCard) };
}

const b64 = (bytes) => {
  let s = "";
  for (let i = 0; i < bytes.length; i += 8192) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
  return btoa(s);
};

/** Opens a sealed video cover: 12 bytes of IV, then AES-256-GCM. */
export const openPoster = (sealed, keyHex) => gcm(hexToBytes(keyHex), sealed.subarray(0, 12)).decrypt(sealed.subarray(12));

/** A picture named by a card ("<hash>", "<hash>:<key>" for a video's cover, or its place in a feed), as base64. */
export async function media(ref) {
  const inFeed = /^feed:([0-9a-f]{64}):(.+):(\d+)$/.exec(ref);
  if (inFeed) {
    const uri = (await getFeed(inFeed[1]))?.posts?.[inFeed[2]]?.media_uri?.split(" ").filter(Boolean)[Number(inFeed[3])];
    const m = /^data:image\/[\w.+-]+;base64,([A-Za-z0-9+/=]+)$/.exec(uri ?? "");
    if (!m) throw new Error("picture not found");
    return m[1];
  }
  const [hash, key] = ref.split(":");
  const code = hexToBytes(MEDIA_CODE_HASH), params = hexToBytes(hash);
  const bytes = await getBytes(new ContractKey(blake3(new Uint8Array([...code, ...params])), code));
  if (bytesToHex(blake3(bytes)) !== hash) throw new Error("picture not found");
  return b64(key ? openPoster(bytes, key) : bytes);
}

// ---- Likes and comments: signed by me, kept on the post in its author's feed (contract/src/lib.rs like_msg3, comment_msg3)

export const likeMsg3 = (owner, postId, liker, l) => lp("radica/like/v3", [owner, postId, liker, l.liked, l.ts, l.nonce]);
export const commentMsg3 = (owner, c) => lp("radica/comment/v3", [owner, c.post_id, c.id, c.author, c.text, c.timestamp, c.nonce]);

/** Signs `rec` with the proof of work the contract asks of anyone but the feed's owner. */
function sealed(who, owner, rec, msg) {
  const out = { ...rec, nonce: 0, v: 3, ...(who.cert && { cert: who.cert }) };
  if (authorOf(who) !== owner) while (powBits(msg(out)) < POW_BITS) out.nonce++;
  out.sig = signWith(who, msg(out));
  return out;
}

export const makeLike = (who, owner, postId, liked, ts = Date.now()) =>
  sealed(who, owner, { liked, ts }, (l) => likeMsg3(owner, postId, authorOf(who), l));

export function makeComment(who, owner, postId, raw, now = Date.now(), bits = COMMENT_POW_BITS) {
  const text = String(raw ?? "").trim(), author = authorOf(who);
  if (!text) throw new Error("Write something first");
  if (enc.encode(text).length > MAX_CAPTION) throw new Error("Too long for one comment (4000 bytes)");
  return sealed(who, owner, { id: `comm_${now}_p${grind("comment", author, now, bits)}`, post_id: postId, author, text, timestamp: now }, (c) => commentMsg3(owner, c));
}

async function livePost(owner, postId) {
  checkNumber(owner);
  const [feed, old] = await Promise.all([getFeed(owner), oldRecords()]);
  const p = livePosts(addOld(feed, owner, old), owner).find((x) => x.id === postId);
  if (!p) throw new Error("this post is gone");
  return p;
}

/** Adds my like or comment to the post, under the contract its author's feed was found at. */
async function put(owner, p, likes, comments) {
  await updateJson(feedKey(owner, feedCodeOf(owner)), { owner, posts: { [p.id]: { ...p, likes, comments } }, following: [] });
  p.likes = { ...p.likes, ...likes };
  p.comments = { ...p.comments, ...comments };
}

/** Radica's notice to the post's author; the like or comment stands even if this does not arrive. */
async function notify(who, owner, notif) {
  const from = authorOf(who);
  if (from === owner) return;
  await append(`inbox/${owner}`, [signEntry(who, `inbox/${owner}`, { type: "notif", notif: { ...notif, from } })]).catch(() => {});
}

/** Like the post, or take the like back. */
export async function like(who, owner, postId, liked) {
  const me = authorOf(who), p = await livePost(owner, postId);
  if (!!p.likes?.[me]?.liked !== liked) {
    // the newer of two likes wins, whatever this phone's clock says
    await put(owner, p, { [me]: makeLike(who, owner, postId, liked, Math.max(Date.now(), (p.likes?.[me]?.ts ?? 0) + 1)) }, {});
    if (liked) void notify(who, owner, { type: "like", text: "liked your post.", linkPostId: postId });
  }
  return card(p, me);
}

/** Comment on the post; answers the comment, ready to show. */
export async function comment(who, owner, postId, text) {
  const p = await livePost(owner, postId), c = makeComment(who, owner, postId, text);
  await put(owner, p, {}, { [`${c.author}:${c.id}`]: c });
  void notify(who, owner, { type: "comment", text: `commented: "${cut(c.text, 36)}"`, linkPostId: postId, linkPostOwner: owner, linkCommentId: c.id });
  return commentCard(c);
}
