// The Freenet node's WebSocket API, from a page whose base URL is the node (same-origin).
import {
  ContractContainer, ContractKey, ContractType, DeltaUpdate, FreenetWsApi, GetRequest, PutRequest,
  UpdateData, UpdateDataType, UpdateRequest, WasmContractV1,
} from "@freenetorg/freenet-stdlib";
import { ContractCodeT } from "@freenetorg/freenet-stdlib/common";
import { RelatedContractsT } from "@freenetorg/freenet-stdlib/client-request";
import { blake3 } from "@noble/hashes/blake3.js";
import { bytesToHex, hexToBytes } from "@noble/hashes/utils.js";

const TIMEOUT_MS = 15000;
const asBytes = (b) => Array.from(b);
const enc = new TextEncoder(), dec = new TextDecoder();

export const withTimeout = (p, ms = TIMEOUT_MS) => {
  let t;
  return Promise.race([p, new Promise((_, rej) => { t = setTimeout(() => rej(new Error("Freenet request timeout")), ms); })])
    .finally(() => clearTimeout(t));
};

let apiP;
export function api() {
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

/** A contract's state as JSON, or null when the network has none. */
export async function getJson(key) {
  try {
    const r = await withTimeout((await api()).get(new GetRequest(key, false, false)));
    return r.state.length ? JSON.parse(dec.decode(Uint8Array.from(r.state))) : null;
  } catch (e) {
    if (/not found/i.test(String(e))) return null;
    throw e;
  }
}

/** Put a new contract with `value` as its first state. */
export const putJson = (key, code, params, value) => putBytes(key, code, params, enc.encode(JSON.stringify(value)), true);

async function putBytes(key, code, params, bytes, subscribe) {
  const contract = new WasmContractV1(new ContractCodeT(asBytes(code), asBytes(key.codePart())), asBytes(params), key);
  await withTimeout((await api()).put(new PutRequest(new ContractContainer(ContractType.WasmContractV1, contract), asBytes(bytes), new RelatedContractsT(), subscribe)));
}

/** Stores one piece of a file under the hash of its content (freenet-blob's chunk contract, as Orto does); returns its address. */
export async function putChunk(code, codeHashHex, content) {
  const hash = hexToBytes(codeHashHex), params = blake3(content);
  const key = new ContractKey(blake3(new Uint8Array([...hash, ...params])), hash);
  for (let left = 2; ; left--) {
    try {
      await putBytes(key, code, params, content, false);
      return key.encode();
    } catch (e) {
      if (!/timeout|closed/i.test(String(e))) throw e;
      // the node may have it and only the answer was lost
      const got = await withTimeout((await api()).get(new GetRequest(key, false, false))).catch(() => null);
      if (got?.state?.length === content.length) return key.encode();
      if (!left) throw e;
    }
  }
}

/** One piece of a file, from the address [putChunk] returned. */
export async function getChunk(addr) {
  return getBytes(ContractKey.fromInstanceId(addr));
}

/** A contract's state as it is. */
export async function getBytes(key) {
  return Uint8Array.from((await withTimeout((await api()).get(new GetRequest(key, false, false)))).state);
}

/** Send `value` as a delta; the contract merges it and refuses it whole if anything in it is forged. */
export async function updateJson(key, value) {
  const bytes = asBytes(enc.encode(JSON.stringify(value)));
  await withTimeout((await api()).update(new UpdateRequest(key, new UpdateData(UpdateDataType.DeltaUpdate, new DeltaUpdate(bytes)))));
}

const assets = new Map();
/** A contract's code, served from the app's assets (Engine.kt), checked against the code hash its key names. */
export function asset(file, hashHex) {
  if (!assets.has(file))
    assets.set(file, fetch(`/liliput-engine/${file}`).then(async (r) => {
      if (!r.ok) throw new Error(`${file}: HTTP ${r.status}`);
      const b = new Uint8Array(await r.arrayBuffer());
      if (bytesToHex(blake3(b)) !== hashHex) throw new Error(`${file} is not the contract it should be`);
      return b;
    }).catch((e) => { assets.delete(file); throw e; }));
  return assets.get(file);
}
