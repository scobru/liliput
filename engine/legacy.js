// The old comments and likes that Radica's feed v5 refuses, from the fixed copy Radica's maintainer publishes on Freenet
// (radica TASK-154, container radica-legacy): shown on posts, never sent. Who removes their old records in Radica (`legacy_remove` in the "post-edits" log) is hidden here too.
import { getJson, withTimeout } from "./freenet.js";
import { bodies, logKey } from "./log.js";

/** Radica's ui/freenet-assets.json "legacyKey"; "" means no copy: then nothing old shows. */
export const LEGACY_KEY = "CKP3cxDoyngtJbWmpfdMmDkuwWTydM6tDrcPUCrcqeGB";
const WAIT_MS = 4000, REMOVED_TTL_MS = 5 * 60_000;

let fileP;
const page = (key, name = "") => fetch(`/v1/contract/web/${key}/${name}`, { credentials: "omit" });
// the main page first: only that makes the node unpack the container's latest version, without whoever was taken out of it
const file = (key) => (fileP ??= page(key).catch(() => {}).then(() => page(key, "liliput.json")).then((r) => {
  if (!r.ok) throw new Error(`liliput.json: HTTP ${r.status}`);
  return r.json();
}).catch((e) => { fileP = undefined; throw e; }));

/** Who asked Radica to take their old records away. The contract checked the signatures. */
export const removedOf = (state) => new Set([...bodies(Object.values(state?.entries ?? {}))].filter(({ b }) => b?.type === "legacy_remove").map(({ e }) => e.author));

let removedP, removedAt = 0;
function removed(get) {
  if (removedP && Date.now() - removedAt < REMOVED_TTL_MS) return removedP;
  removedAt = Date.now();
  const p = get(logKey("post-edits")).then(removedOf);
  p.catch(() => { if (removedP === p) removedP = undefined; });
  return (removedP = p);
}

const NONE = { feeds: {}, gone: new Set() };
/** The copy, for [addOld]. Nothing of it shows while the removals cannot be read. */
export const oldRecords = (get = getJson, key = LEGACY_KEY) => !key ? Promise.resolve(NONE) :
  withTimeout(Promise.all([file(key), removed(get)]), WAIT_MS).then(([f, gone]) => ({ feeds: f.feeds ?? {}, gone }), () => NONE);

/** Adds to the posts of `owner`'s feed the old comments and likes they lack; takes out the old-format ones of who removed them. */
export function addOld(feed, owner, { feeds, gone }) {
  const mix = (old, now, authorOf) => {
    const all = { ...old, ...now };
    for (const [k, r] of Object.entries(all)) if (r && !r.v && gone.has(authorOf(k, r))) delete all[k];
    return all;
  };
  for (const [id, p] of Object.entries(feed?.posts ?? {})) {
    if (!p) continue;
    const old = Object.hasOwn(feeds, owner) && Object.hasOwn(feeds[owner], id) ? feeds[owner][id] : {};
    p.comments = mix(old.comments, p.comments, (_, c) => c.author);
    p.likes = mix(old.likes, p.likes, (k) => k);
  }
  return feed;
}
