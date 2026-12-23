import { test } from "node:test";
import assert from "node:assert/strict";
import { gcm } from "@noble/ciphers/aes.js";
import { ed25519 } from "@noble/curves/ed25519.js";
import { hexToBytes } from "@noble/hashes/utils.js";
import { blogContext, blogInfo, context, deriveKeys, download, fromPersona, list, listPosts, parseBlogKey, put, putPost, serverLogin, PUBLIC_BLOG_SALT, publicPostsOf, recordMsg, recordsOf, seal, sealChunk, signedBlogDelta, signedDelta, toBase58, unseal, upload, ORTO_PATH } from "./orto.js";
import { publicOf } from "./identity.js";

// Checked once against Orto's own web/orto.js (deriveKeys, encrypt/decrypt, login + _vaultStart + _vaultFlush).
const secret = "11".repeat(32);

test("orto: local key — params are the vault key's pubkey and salt; records verify and open", () => {
  const ctx = context({ secret });
  assert.equal(ctx.params.length, 96);
  assert.equal(ctx.params.slice(0, 64), publicOf(ctx.signer));
  const { delta, souls } = signedDelta(ctx, "vault", [{ value: { title: "t", body: "b", soul: "x", updatedAt: 1 } }], 1765000000000);
  const [k, r] = Object.entries(delta.records)[0];
  assert.equal(k, `vault:${souls[0]}`);
  assert.ok(souls[0].startsWith("vault-"));
  assert.ok(ed25519.verify(hexToBytes(r.sig), new TextEncoder().encode(recordMsg(ctx.params, k, r)), hexToBytes(ctx.params.slice(0, 64))));
  assert.deepEqual(unseal(ctx.key, r.data), { title: "t", body: "b" }); // soul and updatedAt stay out of the record
  const listed = recordsOf(ctx, delta, "vault");
  assert.equal(listed[0].title, "t");
  assert.equal(listed[0].soul, souls[0]);
});

test("orto: a Viso persona owns the vault, with Orto's app path; the persona's own key signs without a certificate", () => {
  const personaSk = "22".repeat(32);
  const id = fromPersona(personaSk);
  const ctx = context(id);
  assert.equal(ctx.params.slice(0, 64), publicOf(personaSk));
  assert.equal(Buffer.from(ctx.params.slice(96), "hex").toString(), ORTO_PATH);
  assert.equal(ctx.signer, personaSk);
  assert.equal(ctx.cert, null);
});

test("orto: records of other collections, deleted ones and foreign ciphertext are skipped", () => {
  const ctx = context({ secret });
  const other = context({ secret: "33".repeat(32) });
  const state = { records: {
    "vault:a": { data: seal(ctx.key, { title: "mine" }), updated_at: 2, deleted: false },
    "vault:b": { data: seal(other.key, { title: "theirs" }), updated_at: 2, deleted: false },
    "vault:c": { data: "", updated_at: 3, deleted: true },
    "calendar:d": { data: seal(ctx.key, { title: "event" }), updated_at: 2, deleted: false },
  } };
  assert.deepEqual(recordsOf(ctx, state, "vault").map((r) => r.title), ["mine"]);
  assert.deepEqual(recordsOf(ctx, state, "calendar").map((r) => r.title), ["event"]);
});

test("orto: tasks and habits collections use expected soul prefixes and round-trip", () => {
  const ctx = context({ secret });
  const taskRes = signedDelta(ctx, "tasks", [{ value: { title: "Buy milk", status: "todo", trash: false } }], 1765000000000);
  assert.ok(taskRes.souls[0].startsWith("task-"));
  const tasks = recordsOf(ctx, taskRes.delta, "tasks");
  assert.equal(tasks.length, 1);
  assert.equal(tasks[0].title, "Buy milk");
  assert.equal(tasks[0].status, "todo");

  const habitRes = signedDelta(ctx, "habits", [{ value: { name: "Meditate", days: ["2026-12-18"], trash: false } }], 1765000000000);
  assert.ok(habitRes.souls[0].startsWith("hab-"));
  const habits = recordsOf(ctx, habitRes.delta, "habits");
  assert.equal(habits.length, 1);
  assert.equal(habits[0].name, "Meditate");
  assert.deepEqual(habits[0].days, ["2026-12-18"]);
});

test("orto: secrets round-trip as Orto writes them, on Freenet and on a server, and only as ciphertext", async () => {
  const ctx = context({ secret });
  const value = { name: "Mail", kind: "password", username: "ada", secret: "hunter2\nline", url: "", notes: "", tags: ["home"], createdAt: 1, trash: false };
  const { delta, souls } = signedDelta(ctx, "secrets", [{ value }], 1765000000000);
  assert.ok(souls[0].startsWith("sc-"));
  assert.ok(!JSON.stringify(delta).includes("hunter2"));
  assert.deepEqual(recordsOf(ctx, delta, "secrets"), [{ ...value, soul: souls[0], updatedAt: 1765000000000 }]);

  const store = new Map();
  globalThis.fetch = async (url, { method, body }) => {
    const soul = url.match(/\/api\/c\/secrets\/?(.*)$/)[1];
    if (method === "PUT") store.set(soul, { soul, ...JSON.parse(body), updatedAt: 5 });
    return { ok: true, status: 200, json: async () => (method === "GET" ? [...store.values()] : {}) };
  };
  const id = { server: "https://orto.example", name: "me", key: "44".repeat(32), auth: "a", token: "t" };
  const [soul] = await put(id, "secrets", [{ value }]);
  assert.ok(!store.get(soul).data.includes("hunter2"));
  assert.deepEqual(await list(id, "secrets"), [{ ...value, soul, updatedAt: 5 }]);
  delete globalThis.fetch;
});

test("orto: contacts are written under Orto's soul prefix and read back", () => {
  const ctx = context({ secret });
  const value = { name: "Ada", phones: ["+39 333 1234567"], emails: [], org: "", notes: "", tags: ["work"], pub: "", addedAt: 1, trash: false };
  const { delta, souls } = signedDelta(ctx, "contacts", [{ value }], 1765000000000);
  assert.ok(souls[0].startsWith("ct-"));
  assert.deepEqual(recordsOf(ctx, delta, "contacts"), [{ ...value, soul: souls[0], updatedAt: 1765000000000 }]);
});

test("orto: public blog params, Base58 key parsing, and signed post round-trip", () => {
  const personaSk = "22".repeat(32);
  const id = fromPersona(personaSk);
  const bctx = blogContext(id);
  const info = blogInfo(id);
  assert.equal(info.pubHex, publicOf(personaSk));
  assert.equal(bctx.params, publicOf(personaSk) + PUBLIC_BLOG_SALT + Buffer.from(ORTO_PATH).toString("hex"));
  assert.deepEqual(parseBlogKey(info.key), info);
  assert.deepEqual(parseBlogKey(`https://127.0.0.1:7509/#blog=${info.key}/post-1`), info);

  const { delta, soul } = signedBlogDelta(bctx, { title: "Hello Orto", content: "Body text", tags: "freenet, notes" }, 1766000000000);
  const [k, r] = Object.entries(delta.records)[0];
  assert.equal(k, `posts:${soul}`);
  assert.ok(ed25519.verify(hexToBytes(r.sig), new TextEncoder().encode(recordMsg(bctx.params, k, r)), hexToBytes(publicOf(personaSk))));
  const posts = publicPostsOf([delta]);
  assert.equal(posts.length, 1);
  assert.equal(posts[0].title, "Hello Orto");
  assert.equal(posts[0].tags, "freenet, notes");
});

test("orto: an Orto server account — login sends Orto's auth secret; records and posts round-trip through /api/c", async () => {
  const store = { vault: new Map(), posts: new Map() }, calls = [];
  globalThis.fetch = async (url, { method, headers, body }) => {
    calls.push({ url, method, auth: headers.authorization, body: body && JSON.parse(body) });
    const ok = (j) => ({ ok: true, status: 200, json: async () => j });
    if (url.endsWith("/api/login")) return ok({ token: "t1" });
    const [, coll, soul] = url.match(/\/api\/c\/([^/]+)\/?(.*)$/);
    if (method === "PUT") store[coll].set(soul, { soul: decodeURIComponent(soul), ...JSON.parse(body), updatedAt: 5 });
    if (method === "DELETE") store[coll].delete(soul);
    return ok(method === "GET" ? [...(store[coll]?.values() ?? [])] : {});
  };
  const id = await serverLogin("orto.example/", "Me", "pw");
  assert.equal(id.server, "https://orto.example");
  assert.equal(id.name, "me");
  assert.equal(calls[0].body.auth, deriveKeys("me", "pw").auth);
  assert.ok(!JSON.stringify(id).includes("pw"));
  const [soul] = await put(id, "vault", [{ value: { title: "hi", body: "b", soul: "x", updatedAt: 1 } }]);
  assert.ok(soul.startsWith("vault-"));
  assert.equal(calls[1].auth, "Bearer t1");
  assert.ok(calls[1].body.data.startsWith("e1.")); // the server sees ciphertext
  assert.deepEqual((await list(id, "vault")).map((n) => [n.title, n.soul, n.updatedAt]), [["hi", soul, 5]]);
  const post = await putPost(id, { title: "Hello", content: "world" });
  assert.deepEqual((await listPosts(id)).map((p) => [p.title, p.soul, p.authorAlias]), [["Hello", post, "me"]]);
  await putPost(id, { soul: post, deleted: true });
  assert.equal((await listPosts(id)).length, 0);
  assert.equal(blogInfo(id).url, "https://orto.example/blog/me");
  delete globalThis.fetch;
});

test("orto: a video goes to a server in Orto's encrypted pieces, survives a lost answer, and is listed once it is whole", async () => {
  const size = 2 * (1 << 20) + 5, file = new Uint8Array(size).map((_, i) => i * 7), ctx = context({ server: "https://orto.example", key: "44".repeat(32) });
  const id = { server: "https://orto.example", name: "me", key: "44".repeat(32), auth: "a", token: "t" };
  const parts = [], index = [];
  let maxUpload = 1e9, drop = true;
  globalThis.fetch = async (url, { method, headers, body } = {}) => {
    const ok = (j) => ({ ok: true, status: 200, json: async () => j });
    if (url === "/file") return new Response(file);
    if (url.endsWith("/api/config")) return ok({ maxUpload });
    if (url.endsWith("/files/begin")) return ok({ id: "tmp" });
    if (url.endsWith("/append")) {
      const have = parts.reduce((n, p) => n + p.length, 0);
      if (Number(headers["x-offset"]) !== have) return { ok: false, status: 409, json: async () => ({ error: "Offset mismatch: " + have }) };
      parts.push(body);
      if (drop) { drop = false; throw new TypeError("Failed to fetch"); } // stored, but the answer never came
      return ok({});
    }
    if (url.endsWith("/tmp/finish")) return ok({ id: "f1" });
    assert.equal(method, "PUT");
    index.push([url, unseal(ctx.key, JSON.parse(body).data)]);
    return ok({});
  };
  const meta = await upload(id, { url: "/file", name: "v.mp4", type: "video/mp4", size });
  assert.deepEqual(index, [["https://orto.example/api/c/files/f1", meta]]);
  assert.deepEqual([meta.id, meta.chunked.size, meta.chunked.n, parts.length], ["f1", 1 << 20, 3, 3]);
  const nonce = Buffer.from(meta.chunked.nonce, "base64");
  const plain = parts.map((p, i) => { // Orto's openChunk
    const aad = Buffer.alloc(24); nonce.copy(aad); aad.writeUInt32BE(i, 16); aad.writeUInt32BE(3, 20);
    return gcm(ctx.key, p.subarray(0, 12), aad).decrypt(p.subarray(12));
  });
  assert.ok(Buffer.concat(plain).equals(Buffer.from(file)));

  parts.length = 0;
  await assert.rejects(upload(id, { url: "/file", name: "v.mp4", type: "video/mp4", size: size + 1 }), /changed/);
  maxUpload = 1 << 20;
  await assert.rejects(upload(id, { url: "/file", name: "v.mp4", type: "video/mp4", size }), /^Error: Too big: 1 MB/);
  assert.equal(index.length, 1); // nothing half sent is listed
  delete globalThis.fetch;
});

test("orto: downloads give the file back, from Orto's pieces and from its older single blob, and refuse a tampered one", async () => {
  const id = { server: "https://orto.example", name: "me", key: "44".repeat(32), auth: "a", token: "t" }, { key } = context(id);
  const file = new Uint8Array((1 << 20) + 9).map((_, i) => i * 5), nonce = new Uint8Array(16).fill(3);
  const pieces = [sealChunk(key, file.subarray(0, 1 << 20), nonce, 0, 2), sealChunk(key, file.subarray(1 << 20), nonce, 1, 2)];
  let stored = Buffer.concat(pieces);
  globalThis.fetch = async (_, { headers }) => {
    const r = /^bytes=(\d+)-(\d+)$/.exec(headers.range ?? "");
    return new Response(r ? stored.subarray(+r[1], +r[2] + 1) : stored);
  };
  const read = async (meta) => { const out = []; await download(id, meta, (b) => out.push(Buffer.from(b))); return Buffer.concat(out); };
  const meta = { id: "f", size: file.length, encrypted: true, chunked: { size: 1 << 20, n: 2, nonce: Buffer.from(nonce).toString("base64") } };
  assert.ok((await read(meta)).equals(Buffer.from(file)));
  stored = Buffer.concat([pieces[0], pieces[0]]); // a piece in the wrong place
  await assert.rejects(read(meta));
  stored = Buffer.from(seal(key, Buffer.from(file).toString("base64")));
  assert.ok((await read({ id: "f", size: file.length, encrypted: true })).equals(Buffer.from(file)));
  delete globalThis.fetch;
});
