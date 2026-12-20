// Shared Freenet leaderboard for Liliput Run, stored in a named Radica log contract.
import { append, bodies, entriesOf, signEntry } from "./log.js";
import { authorOf } from "./identity.js";

export const LEADERBOARD_LOG = "liliput-run-scores";

/** Keeps the best valid score per author, sorted highest first. */
export function foldLeaderboard(entries, limit = 20) {
  const best = new Map();
  for (const { e, b } of bodies(entries)) {
    if (b?.type !== "score") continue;
    const score = Number(b.score);
    if (!Number.isInteger(score) || score < 0) continue;
    const prev = best.get(e.author);
    if (!prev || score > prev.score || (score === prev.score && e.ts > prev.ts)) {
      best.set(e.author, {
        author: e.author,
        name: String(b.name || "").trim().slice(0, 24),
        score,
        ts: Number(b.ts) || e.ts || 0,
        sig: e.sig || "",
      });
    }
  }
  return [...best.values()]
    .sort((a, b) => b.score - a.score || a.ts - b.ts)
    .slice(0, limit)
    .map(({ author, name, score, ts }) => ({ author, name, score, ts }));
}

export async function runnerLeaderboard() {
  return foldLeaderboard(await entriesOf(LEADERBOARD_LOG));
}

export async function runnerSubmitScore(who, score, name = "") {
  const cleanScore = Math.floor(Number(score));
  if (!Number.isFinite(cleanScore) || cleanScore <= 0) return runnerLeaderboard();
  const entries = await entriesOf(LEADERBOARD_LOG);
  const me = authorOf(who);
  const mine = entries.filter((e) => e.author === me).sort((a, b) => b.ts - a.ts);
  const prevBest = foldLeaderboard(mine, 1)[0]?.score ?? 0;
  if (cleanScore <= prevBest) return foldLeaderboard(entries);
  const entry = signEntry(
    who,
    LEADERBOARD_LOG,
    { type: "score", name: String(name || "").trim().slice(0, 24), score: cleanScore, ts: Date.now() },
    { id: "score", beat: mine[0]?.sig },
  );
  await append(LEADERBOARD_LOG, [entry]);
  return foldLeaderboard([...entries, entry]);
}
