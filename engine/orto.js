// Orto's Freenet vault (github.com/scobru/orto, contracts/vault and web/orto.js): the same keys, encryption and signed
// records as Orto, so notes and calendar events written here show up in Orto and the other way round.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { gcm } from "@noble/ciphers/aes.js";
import { ed25519 } from "@noble/curves/ed25519.js";
import { pbkdf2 } from "@noble/hashes/pbkdf2.js";
import { sha256 } from "@noble/hashes/sha2.js";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes, randomBytes } from "@noble/hashes/utils.js";
import { encodeFEC, regenerateShard } from "freenet-blob/fec";
import { asset, getChunk, getJson, putChunk, putJson, updateJson } from "./freenet.js";
import { HEX64, publicOf, visoAppSecret } from "./identity.js";

const enc = new TextEncoder(), dec = new TextDecoder();
export const ORTO_KEY = "9eBjDkH6ZXA6ehUyWBBjT6Xg4tQE4ALZjSsgXERds4yZ";
export const ORTO_PATH = `/v1/contract/web/${ORTO_KEY}/`;
export const ORTO_SCOPE = `contract/web/${ORTO_KEY}`;
export const PUBLIC_BLOG_SALT = "6f72746f2d7075626c69632d626c6f67"; // ASCII "orto-public-blog" (16 bytes)
// shortcut: blake3 of Orto's published web/orto_vault.wasm; if Orto ships new vault code, every vault moves: update it here
export const VAULT_CODE_HASH = "9dc54994277db1a9add692c946bdbcb0d212e373c60b3c38b5e9a584c6a6ecee";
const PREFIX = { vault: "vault-", calendar: "cal-", tasks: "task-", habits: "hab-", secrets: "sc-", contacts: "ct-", posts: "post-" };
const B58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

export function toBase58(bytes) {
  const d = [];
  for (const byte of bytes) {
    let carry = byte;
    for (let i = 0; i < d.length; i++) { carry += d[i] << 8; d[i] = carry % 58; carry = (carry / 58) | 0; }
    while (carry) { d.push(carry % 58); carry = (carry / 58) | 0; }
  }
  let out = "";
  for (const byte of bytes) { if (byte) break; out += "1"; }
  return out + d.reverse().map((x) => B58[x]).join("");
}

export function fromBase58(str) {
  const s = String(str || "").trim();
  const bytes = [0];
  for (const c of s) {
    let carry = B58.indexOf(c);
    if (carry < 0) throw new Error("Invalid Base58 key");
    for (let i = 0; i < bytes.length; i++) {
      carry += bytes[i] * 58;
      bytes[i] = carry & 0xff;
      carry >>= 8;
    }
    while (carry > 0) { bytes.push(carry & 0xff); carry >>= 8; }
  }
  let zeros = 0;
  while (zeros < s.length && s[zeros] === "1") zeros++;
  const hasValue = bytes.length > 1 || bytes[0] !== 0;
  const out = new Uint8Array(zeros + (hasValue ? bytes.length : 0));
  if (hasValue) {
    for (let i = 0; i < bytes.length; i++) out[zeros + i] = bytes[bytes.length - 1 - i];
  }
  return out;
}

export function parseBlogKey(input) {
  let raw = String(input ?? "").trim();
  const m = /(?:^|[#&?])\/?blog=([^&#]+)/i.exec(raw);
  if (m) {
    raw = decodeURIComponent(m[1]).split("/")[0].trim();
  }
  if (HEX64.test(raw.toLowerCase())) {
    const pubHex = raw.toLowerCase();
    return { pubHex, key: toBase58(hexToBytes(pubHex)) };
  }
  if (/^[1-9A-HJ-NP-Za-km-z]{32,45}$/.test(raw)) {
    const bytes = fromBase58(raw);
    if (bytes.length === 32) return { pubHex: bytesToHex(bytes), key: toBase58(bytes) };
  }
  throw new Error("Paste an Orto blog key (Base58 or 64 hex)");
}

const b64 = (u8) => btoa(Array.from(u8, (b) => String.fromCharCode(b)).join(""));
const unb64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

/** Orto's deriveKeys: PBKDF2-SHA256 (210000 rounds) of the password, salted with the username. */
export function deriveKeys(username, password) {
  const name = String(username).trim().toLowerCase();
  const bits = pbkdf2(sha256, enc.encode(password), enc.encode("zenos:v1:" + name), { c: 210000, dkLen: 64 });
  const key = bits.slice(0, 32);
  return { name, key, auth: b64(bits.slice(32)), vaultSecret: bytesToHex(sha256(new Uint8Array([...enc.encode("orto-vault-v1|"), ...key]))) };
}

const saltOf = (s) => bytesToHex(sha256(enc.encode(s))).slice(0, 32);

/**
 * How this phone reaches an Orto vault. `id` is {secret} (Orto's own Freenet key, Settings, Copy secret key) or a Viso
 * persona: {sk: Orto's app key, persona, cert} from Sign in with Viso, or {sk, persona, signSk: the persona's key},
 * or an Orto server account from serverLogin: {server, name, key, auth, token}.
 */
const contexts = new Map();
export function context(id) {
  const memo = JSON.stringify(id);
  if (contexts.has(memo)) return contexts.get(memo);
  let ctx;
  if (id.server) {
    if (!HEX64.test(id.key ?? "")) throw new Error("bad Orto server sign-in");
    ctx = { key: hexToBytes(id.key) };
  } else if (id.persona) {
    if (!HEX64.test(id.sk ?? "") || !HEX64.test(id.persona)) throw new Error("bad Orto identity");
    const { key } = deriveKeys("fn_" + publicOf(id.sk).slice(0, 16), id.sk); // what Orto's loginWithFreenetKey does
    ctx = {
      key, params: id.persona + saltOf("orto-vault-v1|viso|" + id.persona) + bytesToHex(enc.encode(ORTO_PATH)),
      signer: id.signSk ?? id.sk, cert: id.signSk ? null : id.cert ?? null,
    };
  } else {
    if (!HEX64.test(id.secret ?? "")) throw new Error("An Orto key is 64 hex characters");
    const { key, vaultSecret } = deriveKeys("fn_" + publicOf(id.secret).slice(0, 16), id.secret);
    ctx = { key, params: publicOf(vaultSecret) + saltOf("orto-vault-v1|" + vaultSecret), signer: vaultSecret, cert: null };
  }
  contexts.set(memo, ctx);
  return ctx;
}

/** The Orto identity of a Viso persona whose key this phone holds (Messages, Import Viso seed). */
export const fromPersona = (personaSk) => ({ sk: visoAppSecret(personaSk, ORTO_SCOPE), persona: publicOf(personaSk), signSk: personaSk });

export function vaultKey(paramsHex) {
  const hash = hexToBytes(VAULT_CODE_HASH);
  return new ContractKey(blake3(new Uint8Array([...hash, ...hexToBytes(paramsHex)])), hash);
}


/** Orto's seal: "e1." + base64(iv || AES-256-GCM(JSON)). */
export function seal(key, value) {
  const iv = randomBytes(12);
  return "e1." + b64(new Uint8Array([...iv, ...gcm(key, iv).encrypt(enc.encode(JSON.stringify(value)))]));
}
export function unseal(key, data) {
  if (!String(data).startsWith("e1.")) throw new Error("not sealed");
  const raw = unb64(data.slice(3));
  return JSON.parse(dec.decode(gcm(key, raw.subarray(0, 12)).decrypt(raw.subarray(12))));
}

/** contracts/vault record_msg. */
export const recordMsg = (params, key, r) => `orto1|${params}|${key}|${r.updated_at}|${r.deleted}|${r.data}`;

/** Every record of `coll` that opens with this key: {soul, ...value, updatedAt}. */
export function recordsOf(ctx, state, coll) {
  const out = [];
  for (const [k, r] of Object.entries(state?.records ?? {})) {
    if (!k.startsWith(coll + ":") || r.deleted) continue;
    try { out.push({ ...unseal(ctx.key, r.data), soul: k.slice(coll.length + 1), updatedAt: r.updated_at }); } catch { /* not ours */ }
  }
  return out;
}

/** Signed records for `items` ([{soul?, value}]), one delta. */
export function signedDelta(ctx, coll, items, now = Date.now()) {
  const records = {}, souls = [];
  for (const { soul, value } of items) {
    const s = soul || PREFIX[coll] + now.toString(36) + bytesToHex(randomBytes(4));
    const { soul: _s, updatedAt: _u, ...clean } = value;
    const r = { data: seal(ctx.key, clean), updated_at: now, deleted: false };
    records[`${coll}:${s}`] = { ...r, sig: bytesToHex(ed25519.sign(enc.encode(recordMsg(ctx.params, `${coll}:${s}`, r)), hexToBytes(ctx.signer))), cert: ctx.cert };
    souls.push(s);
  }
  return { delta: { records, updated_at: now }, souls };
}

const COLLS = ["vault", "calendar", "tasks", "habits", "secrets", "contacts", "files"];
const checkColl = (coll) => { if (!COLLS.includes(coll)) throw new Error(`unknown Orto collection ${coll}`); };

// ---- an Orto server (server.js) instead of Freenet: the same sealed records, under /api/c/<coll> ----

const serverUrl = (s) => {
  const u = String(s ?? "").trim().replace(/\/+$/, "");
  return /^https?:\/\//i.test(u) ? u : "https://" + u;
};

async function login(server, name, auth, otp) {
  const r = await fetch(server + "/api/login", {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ name, auth, ...(otp && { otp: String(otp) }) }),
  });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.error || `Orto server: HTTP ${r.status}`);
  return j.token;
}

/**
 * Signs in to an Orto server with Orto's username and password (and a two-factor code, if the account has one).
 * The identity kept on the phone is {server, name, key, auth, token}: the encryption key and the login secret,
 * never the password.
 */
export async function serverLogin(server, username, password, otp) {
  if (!String(username ?? "").trim() || !password) throw new Error("Username and password are required");
  const base = serverUrl(server);
  const { name, key, auth } = deriveKeys(username, password);
  return { server: base, name, key: bytesToHex(key), auth, token: await login(base, name, auth, otp) };
}

const tokens = new Map(); // server|name -> a token newer than the one saved in the identity
const api = async (id, method, path, body, headers) => (await request(id, method, path, body, headers)).json().catch(() => ({}));
async function request(id, method, path, body, headers) {
  const memo = id.server + "|" + id.name;
  for (let retry = true; ; retry = false) {
    const r = await fetch(id.server + "/api" + path, {
      method, headers: { authorization: "Bearer " + (tokens.get(memo) ?? id.token), ...(body && { "content-type": body instanceof Uint8Array ? "application/octet-stream" : "application/json" }), ...headers },
      body: body instanceof Uint8Array ? body : body && JSON.stringify(body),
    });
    if (r.status === 401 && retry) { // the session ran out: sign in again with the saved login secret
      tokens.set(memo, await login(id.server, id.name, id.auth).catch((e) => {
        throw new Error(/two-factor/i.test(e.message) ? "Orto session expired: disconnect and sign in again" : e.message);
      }));
      continue;
    }
    if (!r.ok) throw new Error((await r.json().catch(() => ({}))).error || `Orto server: HTTP ${r.status}`);
    return r;
  }
}

/** Notes ("vault") or events ("calendar") of the vault `id` opens. */
export async function list(id, coll) {
  checkColl(coll);
  const ctx = context(id);
  if (id.server) {
    const records = {};
    for (const r of await api(id, "GET", "/c/" + coll)) records[`${coll}:${r.soul}`] = { data: r.data, updated_at: r.updatedAt, deleted: false };
    return recordsOf(ctx, { records }, coll);
  }
  return recordsOf(ctx, await getJson(vaultKey(ctx.params)), coll);
}

export function blogContext(id) {
  if (id.persona) {
    if (!HEX64.test(id.sk ?? "") || !HEX64.test(id.persona)) throw new Error("bad Orto identity");
    return {
      ownerHex: id.persona,
      key: toBase58(hexToBytes(id.persona)),
      params: id.persona + PUBLIC_BLOG_SALT + bytesToHex(enc.encode(ORTO_PATH)),
      authorAlias: "fn_" + publicOf(id.sk).slice(0, 16),
      signer: id.signSk ?? id.sk,
      cert: id.signSk ? null : id.cert ?? null,
    };
  }
  if (!HEX64.test(id.secret ?? "")) throw new Error("An Orto key is 64 hex characters");
  const { vaultSecret } = deriveKeys("fn_" + publicOf(id.secret).slice(0, 16), id.secret);
  const ownerHex = publicOf(vaultSecret);
  return {
    ownerHex,
    key: toBase58(hexToBytes(ownerHex)),
    params: ownerHex + PUBLIC_BLOG_SALT,
    authorAlias: "fn_" + publicOf(id.secret).slice(0, 16),
    signer: vaultSecret,
    cert: null,
  };
}

export function blogInfo(id) {
  if (id.server) return { key: "", url: `${id.server}/blog/${encodeURIComponent(id.name)}` }; // the server's public blog page
  const b = blogContext(id);
  return { key: b.key, pubHex: b.ownerHex };
}

export function publicPostsOf(states) {
  const merged = new Map();
  for (const st of states) {
    for (const [k, r] of Object.entries(st?.records ?? {})) {
      if (!k.startsWith("posts:") || !r) continue;
      const cur = merged.get(k);
      if (!cur || r.updated_at > cur.updated_at || (r.updated_at === cur.updated_at && String(r.sig || "") > String(cur.sig || ""))) {
        merged.set(k, r);
      }
    }
  }
  const out = [];
  for (const [k, r] of merged) {
    if (r.deleted) continue;
    let rec;
    try { rec = JSON.parse(r.data); } catch { continue; }
    if (!rec || (!rec.title && !rec.content)) continue;
    const soul = k.slice(6);
    out.push({
      soul,
      id: rec.id || soul,
      title: String(rec.title || ""),
      content: String(rec.content || ""),
      tags: Array.isArray(rec.tags) ? rec.tags.join(", ") : String(rec.tags || ""),
      authorAlias: String(rec.authorAlias || ""),
      createdAt: Number(rec.createdAt) || r.updated_at || 0,
      updatedAt: r.updated_at || 0,
    });
  }
  return out.sort((a, b) => b.createdAt - a.createdAt);
}

export function signedBlogDelta(bctx, post, now = Date.now()) {
  const soul = post.soul || `post-${now}`;
  const deleted = !!post.deleted;
  const data = deleted ? "" : JSON.stringify({
    id: post.id || soul,
    title: String(post.title || "").trim(),
    content: String(post.content || "").trim(),
    tags: String(post.tags || "").trim(),
    authorAlias: String(post.authorAlias || bctx.authorAlias).trim().slice(0, 60),
    authorPub: bctx.authorAlias,
    createdAt: Number(post.createdAt) || now,
    deleted: false,
  });
  const r = { data, updated_at: now, deleted };
  const key = `posts:${soul}`;
  const records = {
    [key]: { ...r, sig: bytesToHex(ed25519.sign(enc.encode(recordMsg(bctx.params, key, r)), hexToBytes(bctx.signer))), cert: bctx.cert },
  };
  return { delta: { records, updated_at: now }, soul };
}

/** Writes notes or events; a missing vault is created, as Orto does. Returns the souls. */
export async function put(id, coll, items) {
  checkColl(coll);
  const ctx = context(id);
  if (id.server) {
    const souls = [];
    for (const { soul, value } of items) {
      const s = soul || PREFIX[coll] + Date.now().toString(36) + bytesToHex(randomBytes(4));
      const { soul: _s, updatedAt: _u, ...clean } = value;
      await api(id, "PUT", `/c/${coll}/${encodeURIComponent(s)}`, { data: seal(ctx.key, clean), encrypted: true });
      souls.push(s);
    }
    return souls;
  }
  const { delta, souls } = signedDelta(ctx, coll, items);
  const key = vaultKey(ctx.params);
  if (await getJson(key)) await updateJson(key, delta);
  else await putJson(key, await asset("orto_vault.wasm", VAULT_CODE_HASH), hexToBytes(ctx.params), delta).catch((e) => {
    if (/already exists|duplicate/i.test(String(e))) return updateJson(key, delta); // there, with an empty state
    throw e;
  });
  return souls;
}

/** Your public posts: plain JSON on an Orto server (/api/c/posts), signed records on Freenet. */
export async function listPosts(id) {
  if (id.server) {
    const records = {};
    for (const r of await api(id, "GET", "/c/posts")) records[`posts:${r.soul}`] = { data: JSON.stringify(r), updated_at: r.updatedAt, deleted: false };
    return publicPostsOf([{ records }]);
  }
  const bctx = blogContext(id);
  const state = await getJson(vaultKey(bctx.params));
  return publicPostsOf([state]);
}

export async function putPost(id, post) {
  if (id.server) {
    const soul = post.soul || `post-${Date.now()}`;
    if (post.deleted) await api(id, "DELETE", `/c/posts/${encodeURIComponent(soul)}`);
    else await api(id, "PUT", `/c/posts/${encodeURIComponent(soul)}`, { // what Orto's publishBlogPost sends
      id: post.id || soul, title: String(post.title || "").trim(), content: String(post.content || "").trim(),
      tags: String(post.tags || "").trim(), authorAlias: id.name, authorPub: id.name, createdAt: Number(post.createdAt) || Date.now(), deleted: false,
    });
    return soul;
  }
  const bctx = blogContext(id);
  const { delta, soul } = signedBlogDelta(bctx, post);
  const key = vaultKey(bctx.params);
  if (await getJson(key)) await updateJson(key, delta);
  else await putJson(key, await asset("orto_vault.wasm", VAULT_CODE_HASH), hexToBytes(bctx.params), delta).catch((e) => {
    if (/already exists|duplicate/i.test(String(e))) return updateJson(key, delta);
    throw e;
  });
  return soul;
}

export async function readBlog(targetInput) {
  const { pubHex, key } = parseBlogKey(targetInput);
  const directParams = pubHex + PUBLIC_BLOG_SALT;
  const visoParams = pubHex + PUBLIC_BLOG_SALT + bytesToHex(enc.encode(ORTO_PATH));
  const [vDirect, vViso] = await Promise.all([getJson(vaultKey(directParams)), getJson(vaultKey(visoParams))]);
  return { key, pubHex, found: !!(vDirect || vViso), posts: publicPostsOf([vDirect, vViso]) };
}

// ---- photos and videos: Orto's uploadFileChunked. Encrypted 1 MiB pieces, and an index entry in the `files` collection ----

const CHUNK = 1 << 20;
const MB = 1 << 20;
const CHUNK_CODE_HASH = "30fddbebd481226e049fdcad6119cd902cdc1c2c1fb9ae7db4c9b530b36a7263"; // blake3 of Orto's web/chunk.wasm
// shortcut: a Freenet file is held in memory for its recovery pieces, so 50 MB at most; compute them while streaming to go higher
const FREENET_MAX = 50 * MB;

const chunkAad = (nonce, i, n) => {
  const aad = new Uint8Array(nonce.length + 8), v = new DataView(aad.buffer);
  aad.set(nonce); v.setUint32(nonce.length, i); v.setUint32(nonce.length + 4, n);
  return aad;
};
const openChunk = (key, body, nonce, i, n) => gcm(key, body.subarray(0, 12), chunkAad(nonce, i, n)).decrypt(body.subarray(12));

/** One encrypted piece: iv(12) | AES-GCM(plain) | tag(16), bound to the file (nonce), its place `i` and the count `n`. */
export function sealChunk(key, plain, nonce, i, n) {
  const iv = randomBytes(12);
  const ct = gcm(key, iv, chunkAad(nonce, i, n)).encrypt(plain), out = new Uint8Array(12 + ct.length);
  out.set(iv); out.set(ct, 12);
  return out;
}

/** The file at `url` in CHUNK pieces, read as they are sent; a piece is only valid until the next one. */
async function* pieces(url) {
  const r = await fetch(url);
  if (!r.ok) throw new Error("Cannot read the file");
  const reader = r.body.getReader(), buf = new Uint8Array(CHUNK);
  let at = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      for (let from = 0; from < value.length;) {
        const part = value.subarray(from, from + CHUNK - at);
        buf.set(part, at); at += part.length; from += part.length;
        if (at === CHUNK) { yield buf; at = 0; }
      }
    }
    if (at) yield buf.subarray(0, at);
  } finally { reader.cancel().catch(() => {}); }
}

/** Runs `f(attempt)` again if the network drops: a phone changes network in the middle of a video. */
async function retrying(f) {
  for (let i = 0; ; i++) {
    try { return await f(i); }
    catch (e) {
      if (i >= 3 || !(e instanceof TypeError)) throw e; // fetch throws TypeError when there was no answer at all
      await new Promise((r) => setTimeout(r, 1000 << i));
    }
  }
}

/** Adds a piece to a server upload. */
const append = (id, tmp, body, offset) => retrying((i) =>
  api(id, "PUT", `/files/${tmp}/append`, body, { "x-offset": String(offset) }).catch((e) => {
    if (!i || e.message !== `Offset mismatch: ${offset + body.length}`) throw e; // else it had arrived, only the answer was lost
  }));

let transfer = null; // the upload or download under way: {done: 0..1, stopped}
export const transferProgress = () => transfer?.done ?? 0;
export const transferStop = () => { if (transfer) transfer.stopped = true; };
const startTransfer = () => {
  const job = (transfer = { done: 0, stopped: false });
  return (done) => { if (job.stopped) throw new Error("Stopped"); job.done = done; };
};

/** Uploads one file ({url, name, type, size, thumb?}) as Orto's Photos and Media do; returns its index entry. */
export async function upload(id, { url, name, type, size, thumb }) {
  const ctx = context(id), nonce = randomBytes(16), step = startTransfer();
  const changed = () => new Error("The file changed while it was being read");
  if (!(size > 0)) throw new Error("The file is empty");
  let fileId, chunked;
  if (id.server) {
    const n = Math.ceil(size / CHUNK), { maxUpload } = await api(id, "GET", "/config");
    if (maxUpload && size + n * 28 > maxUpload) throw new Error(`Too big: ${Math.floor(maxUpload / MB)} MB at most on this Orto server`);
    const { id: tmp } = await api(id, "POST", "/files/begin");
    let i = 0, read = 0, sent = 0;
    for await (const plain of pieces(url)) {
      read += plain.length;
      if (read > size) throw changed();
      const body = sealChunk(ctx.key, plain, nonce, i++, n);
      await append(id, tmp, body, sent);
      sent += body.length;
      step(read / size);
    }
    if (read !== size) throw changed();
    fileId = (await api(id, "POST", `/files/${tmp}/finish`)).id;
    chunked = { size: CHUNK, n, nonce: b64(nonce) };
  } else {
    if (size > FREENET_MAX) throw new Error(`Too big: ${FREENET_MAX / MB} MB at most on Freenet`);
    const r = await fetch(url);
    if (!r.ok) throw new Error("Cannot read the file");
    const bytes = new Uint8Array(await r.arrayBuffer());
    if (bytes.length !== size) throw changed();
    const code = await asset("chunk.wasm", CHUNK_CODE_HASH);
    const { shards, k, m, totalShards, shardSize, originalSize } = encodeFEC(bytes, { shardSize: CHUNK });
    const addrs = [];
    for (const [i, s] of shards.entries()) {
      step(i / totalShards);
      addrs.push(await putChunk(code, CHUNK_CODE_HASH, sealChunk(ctx.key, s.data, nonce, i, totalShards)));
    }
    step(1);
    fileId = `fn_${addrs[0].slice(0, 16)}_${Date.now().toString(36)}`;
    chunked = {
      size: shardSize, n: k, nonce: b64(nonce), freenetChunks: addrs.slice(0, k), parityChunks: addrs.slice(k),
      fec: { enabled: true, k, m, total: totalShards, shardSize, originalSize },
    };
  }
  const meta = { id: fileId, name, size, encrypted: true, chunked, addedAt: Date.now(), ...(type && { type }), ...(thumb && { thumb }) };
  await put(id, "files", [{ soul: fileId, value: meta }]);
  return meta;
}

/** Piece `i` of a file on Freenet; one the network lost is rebuilt from any `fec.k` others. */
async function freenetPiece(ctx, { freenetChunks, parityChunks = [], fec, n }, nonce, i) {
  const all = [...freenetChunks, ...parityChunks], total = fec?.enabled ? fec.total ?? all.length : n;
  const open = async (j) => openChunk(ctx.key, await getChunk(all[j]), nonce, j, total);
  try { return await open(i); }
  catch (e) {
    if (!fec?.enabled) throw e;
    const have = [];
    for (let j = 0; j < all.length && have.length < fec.k; j++) {
      if (j !== i) await open(j).then((data) => have.push({ index: j, data }), () => {});
    }
    if (have.length < fec.k) throw new Error("Freenet no longer has all of this file");
    return regenerateShard(have, i, fec);
  }
}

/** Reads the file of index entry `meta`, whichever way Orto stored it, and hands its bytes in order to `write`. */
export async function download(id, meta, write) {
  const ctx = context(id), step = startTransfer(), path = `/files/${encodeURIComponent(meta.id)}`;
  const get = (headers) => retrying(async () => new Uint8Array(await (await request(id, "GET", path, undefined, headers)).arrayBuffer()));
  let left = meta.size;
  const next = (plain) => {
    const part = plain.subarray(0, left); // recovery pads the last piece
    write(part);
    left -= part.length;
    step(1 - left / meta.size);
  };
  if (meta.chunked) {
    const { size, n, nonce: nonce64, freenetChunks } = meta.chunked, nonce = unb64(nonce64), stored = size + 28;
    if (!freenetChunks && !id.server) throw new Error("This file is not on Freenet");
    for (let i = 0; i < n; i++) {
      step(1 - left / meta.size);
      next(freenetChunks ? await freenetPiece(ctx, meta.chunked, nonce, i)
        : openChunk(ctx.key, await get({ range: `bytes=${i * stored}-${(i + 1) * stored - 1}` }), nonce, i, n));
    }
  } else { // Orto's older uploads, and its command line below 4 MB: one sealed base64 string, or the plain file
    if (!id.server) throw new Error("This file is not on Freenet");
    const body = await get();
    const plain = meta.encrypted ? unb64(unseal(ctx.key, dec.decode(body))) : body;
    for (let at = 0; at < plain.length; at += CHUNK) next(plain.subarray(at, at + CHUNK));
  }
  if (left) throw new Error("The file in Orto is incomplete");
}
