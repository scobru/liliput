// The old comments and likes that Radica's feed v5 refuses, from a fixed copy in the app (radica TASK-154): shown on
// posts, never sent. Who removes their old records in Radica (`legacy_remove` in the "post-edits" log) is hidden here too.
import { getJson, withTimeout } from "./freenet.js";
import { bodies, logKey } from "./log.js";

const WAIT_MS = 4000, REMOVED_TTL_MS = 5 * 60_000;

let fileP;
const file = () => (fileP ??= fetch("/liliput-engine/legacy.json").then((r) => {
  if (!r.ok) throw new Error(`legacy.json: HTTP ${r.status}`);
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

/** The copy, for [addOld]. Nothing of it shows while the removals cannot be read. */
export const oldRecords = (get = getJson) =>
  withTimeout(Promise.all([file(), removed(get)]), WAIT_MS).then(([f, gone]) => ({ feeds: f.feeds ?? {}, gone }), () => ({ feeds: {}, gone: new Set() }));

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
