// Radica feeds (read only): the node checks every signature in a feed contract, so the state it hands back is
// what the owner signed.
import { ContractKey } from "@freenetorg/freenet-stdlib";
import { getJson } from "./freenet.js";
import { blake3 } from "@noble/hashes/blake3.js";

// shortcut: Radica's feed contract generations (radica ui/src/legacy.ts, CURRENT.feed then LEGACY.feed) are pinned
// here; when Radica ships a new contract.wasm, add its hash at the front or new feeds read as "not published".
export const FEED_CODE_HASHES = [
  "1de9075bc1c26691d00dccfc15bccb11a8a6aea13424d2eab1de835b6a581bce", // v4
  "e2809fdacbeeccd70a43a9651d6d59b8591a2d35ca0581ef709dd02f17a53367", // v3
  "34c54f5687fa2807470907a05bd72070c03215505f8dcd1e35eb8c169e02343c", // v2
  "6eed3cbfb9e9931660dc86c13834a1e24c4e14e547cd66cd2eb1f7a59950d5b6",
  "b1dd80fb71ed06047ded921e00dc4ad330c92cfd6299a1427423c56b5d8bba73",
];
export const RADICA_PATH = "/v1/contract/web/Ex88TLL48HQPA6CuYQuhc2zKFjcEdUeHbreNBrfVL2Sw/";
const hexBytes = (h) => Uint8Array.from(h.match(/../g) ?? [], (b) => parseInt(b, 16));

/** Contract key of a persona's feed, as Radica derives it: BLAKE3(code hash || owner key || app path). */
export function feedKey(ownerHex, codeHashHex) {
  const hash = hexBytes(codeHashHex), owner = hexBytes(ownerHex), app = new TextEncoder().encode(RADICA_PATH);
  const pre = new Uint8Array(hash.length + owner.length + app.length);
  pre.set(hash, 0);
  pre.set(owner, hash.length);
  pre.set(app, hash.length + owner.length);
  return new ContractKey(blake3(pre), hash);
}

/** A persona's feed as Radica stores it (JSON), or null when it was never published under any generation. */
export async function getFeed(ownerHex) {
  if (!/^[0-9a-f]{64}$/.test(ownerHex)) throw new Error("not a Radica key");
  let lastErr;
  for (const codeHash of FEED_CODE_HASHES) {
    try {
      const feed = await getJson(feedKey(ownerHex, codeHash));
      if (feed) return feed;
    } catch (e) {
      lastErr = e;
    }
  }
  if (lastErr) throw lastErr;
  return null;
}
