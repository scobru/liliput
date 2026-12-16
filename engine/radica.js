// Radica feeds for Liliput's native Radica reader. Runs in a hidden WebView whose base URL is the Freenet node,
// so the WebSocket below is same-origin. Read only: the node checks every signature in a feed contract, so the
// state it hands back is what the owner signed.
import { ContractKey, FreenetWsApi, GetRequest } from "@freenetorg/freenet-stdlib";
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
const TIMEOUT_MS = 15000;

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

let apiP;
function api() {
  return (apiP ??= new Promise((resolve, reject) => {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    let a;
    const fail = (e) => { apiP = undefined; reject(e); };
    const t = setTimeout(() => fail(new Error("Freenet node did not answer")), 8000);
    a = new FreenetWsApi(new URL(`${proto}://${location.host}/v1/contract/command`), {
      onContractPut() {}, onContractGet() {}, onContractUpdate() {}, onContractUpdateNotification() {},
      onContractNotFound() {}, onDelegateResponse() {}, onErr() {},
      onOpen() { clearTimeout(t); resolve(a); },
      onClose() { clearTimeout(t); fail(new Error("Freenet connection closed")); },
    });
  }));
}

/** A persona's feed as Radica stores it (JSON), or null when it was never published under any generation. */
export async function getFeed(ownerHex) {
  if (!/^[0-9a-f]{64}$/.test(ownerHex)) throw new Error("not a Radica key");
  let lastErr;
  for (const codeHash of FEED_CODE_HASHES) {
    let t;
    try {
      const client = await api();
      const r = await Promise.race([
        client.get(new GetRequest(feedKey(ownerHex, codeHash), false, false)),
        new Promise((_, rej) => { t = setTimeout(() => rej(new Error("Freenet request timeout")), TIMEOUT_MS); }),
      ]).finally(() => clearTimeout(t));
      if (r.state.length) return JSON.parse(new TextDecoder().decode(Uint8Array.from(r.state)));
    } catch (e) {
      if (!/not found/i.test(String(e))) lastErr = e;
    }
  }
  if (lastErr) throw lastErr;
  return null;
}

// Bridge: Kotlin calls LiliputEngine.feed(id, hex); the answer comes back through the LiliputBridge interface.
if (typeof window !== "undefined") {
  window.LiliputEngine = {
    feed(id, ownerHex) {
      getFeed(ownerHex).then(
        (feed) => window.LiliputBridge.done(id, JSON.stringify(feed), ""),
        (e) => window.LiliputBridge.done(id, "", String(e?.message ?? e)),
      );
    },
  };
}
