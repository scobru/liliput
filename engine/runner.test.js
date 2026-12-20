import { test } from "node:test";
import assert from "node:assert/strict";
import { newSecret, publicOf } from "./identity.js";
import { signEntry } from "./log.js";
import { foldLeaderboard, LEADERBOARD_LOG } from "./runner.js";

test("runner: foldLeaderboard keeps highest score per author and sorts descending", () => {
  const k1 = newSecret(), k2 = newSecret();
  const who1 = { sk: k1 }, who2 = { sk: k2 };
  const e1a = signEntry(who1, LEADERBOARD_LOG, { type: "score", name: "Alice", score: 120, ts: 100 });
  const e1b = signEntry(who1, LEADERBOARD_LOG, { type: "score", name: "Alice", score: 340, ts: 200 });
  const e2 = signEntry(who2, LEADERBOARD_LOG, { type: "score", name: "Bob", score: 500, ts: 150 });
  const bad = signEntry(who2, LEADERBOARD_LOG, { type: "other", score: 9999 });

  const board = foldLeaderboard([e1a, e1b, e2, bad]);
  assert.equal(board.length, 2);
  assert.equal(board[0].author, publicOf(k2));
  assert.equal(board[0].score, 500);
  assert.equal(board[1].author, publicOf(k1));
  assert.equal(board[1].score, 340);
});
