import { test } from "node:test";
import assert from "node:assert/strict";
import { newSecret, publicOf } from "./identity.js";
import { signEntry } from "./log.js";
import { newestSet, openBackup, sealBackup } from "./backup.js";

const who = { sk: newSecret() }, me = publicOf(who.sk), name = `liliput-backup/${me}`;
const part = (set, i, n, data, beat) => signEntry(who, name, { type: "liliput_backup", set, i, n, data }, { now: set, id: `b${i}`, beat });

test("a backup opens only with the same identity", () => {
  const json = JSON.stringify({ app: "liliput", note: "è".repeat(100000) });
  const b64 = sealBackup(who, json);
  assert.equal(openBackup(who, b64), json);
  assert.throws(() => openBackup({ sk: newSecret() }, b64));
});

test("the newest complete set wins; a replacement beats the slot's signature", () => {
  const old = [part(1, 0, 2, "AA"), part(1, 1, 2, "BB")];
  assert.deepEqual(newestSet(old, me), { set: 1, data: "AABB" });
  const half = [part(2, 0, 2, "CC", old[0].sig)]; // b1 of set 2 missing: set 1 still stands
  assert.ok(half[0].sig > old[0].sig);
  assert.deepEqual(newestSet([old[1], ...half], me), null);
  assert.deepEqual(newestSet([...old, part(3, 0, 1, "DD")], me), { set: 3, data: "DD" });
  const other = signEntry({ sk: newSecret() }, name, { type: "liliput_backup", set: 9, i: 0, n: 1, data: "EE" });
  assert.deepEqual(newestSet([...old, other], me), { set: 1, data: "AABB" }); // only my own entries count
});
