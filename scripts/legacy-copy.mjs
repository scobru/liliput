// Makes app/src/main/assets/legacy.json from Radica's copy of the old public records (radica ui/src/legacySnapshot.json,
// which its capture script checked): only the comments and likes, and of them only what Liliput shows.
//   node scripts/legacy-copy.mjs ../radica/ui/src/legacySnapshot.json
// Run it again after Radica's `npm run legacy:snapshot -- --prune`, before each release.
import { readFileSync, writeFileSync } from "node:fs";

const from = JSON.parse(readFileSync(process.argv[2], "utf8"));
if (from.v !== 1 || !from.feeds) throw new Error("not a copy made by Radica's legacy:snapshot");
const map = (o, f) => Object.fromEntries(Object.entries(o ?? {}).map(([k, v]) => [k, f(v)]));
const feeds = map(from.feeds, (posts) => map(posts, (p) => ({
  comments: map(p.comments, ({ author, text, timestamp }) => ({ author, text, timestamp })),
  likes: map(p.likes, ({ liked, ts }) => ({ liked, ts })),
})));
const count = (k) => Object.values(feeds).flatMap(Object.values).reduce((n, p) => n + Object.keys(p[k]).length, 0);
writeFileSync(new URL("../app/src/main/assets/legacy.json", import.meta.url), `${JSON.stringify({ feeds })}\n`);
console.log(`${count("comments")} comments and ${count("likes")} likes in legacy.json`);
