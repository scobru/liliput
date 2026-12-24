#!/usr/bin/env node
// Scans Kotlin sources for UI strings (t(...) calls, screenTitle, MiniApps, ThemeManager, etc.)
// and checks every app/src/main/assets/lang/*.json dictionary for missing keys or mismatched {0} placeholders.
// Usage: node scripts/check-i18n.mjs [--write-template]

import fs from "node:fs";
import path from "node:path";

const ROOT = path.resolve(import.meta.dirname, "..");
const SRC_DIR = path.join(ROOT, "app", "src", "main", "java", "com", "vibe", "retralauncher");
const LANG_DIR = path.join(ROOT, "app", "src", "main", "assets", "lang");

function unescapeKotlinString(raw) {
  return raw
    .replace(/\\n/g, "\n")
    .replace(/\\r/g, "\r")
    .replace(/\\t/g, "\t")
    .replace(/\\"/g, '"')
    .replace(/\\\\/g, "\\");
}

function readStringLiteral(src, pos) {
  if (src[pos] !== '"') return null;
  let i = pos + 1;
  let raw = "";
  while (i < src.length) {
    const c = src[i];
    if (c === "\\") {
      if (i + 1 >= src.length) return null;
      raw += c + src[i + 1];
      i += 2;
      continue;
    }
    if (c === '"') return { value: unescapeKotlinString(raw), next: i + 1 };
    raw += c;
    i++;
  }
  return null;
}

function readConcatenatedString(src, start) {
  let i = start;
  let out = "";
  let any = false;
  while (i < src.length) {
    while (i < src.length && /\s/.test(src[i])) i++;
    const lit = readStringLiteral(src, i);
    if (!lit) break;
    any = true;
    out += lit.value;
    i = lit.next;
    while (i < src.length && /\s/.test(src[i])) i++;
    if (src[i] === "+") {
      i++;
      continue;
    }
    break;
  }
  return any ? out : null;
}

function extractFromKotlin(src) {
  const keys = new Set();

  // Match t("...") and .t("...")
  const tCall = /(?:^|[^\w])t\(/g;
  let m;
  while ((m = tCall.exec(src)) !== null) {
    const argStart = m.index + m[0].length;
    // Skip function definition `fun t(` or `fun Context.t(`
    const before = src.slice(Math.max(0, m.index - 20), m.index + m[0].length);
    if (/\bfun\s+(?:Context\.)?t\($/.test(before)) continue;
    const val = readConcatenatedString(src, argStart);
    if (val !== null) keys.add(val);
  }

  // Match override val screenTitle = "..."
  for (const sm of src.matchAll(/override\s+val\s+screenTitle\s*=\s*"([^"]+)"/g)) {
    keys.add(unescapeKotlinString(sm[1]));
  }

  const sounds = fs.readFileSync(path.join(SRC_DIR, "Sounds.kt"), "utf8");
  const sMatch = sounds.match(/val levels\s*=\s*listOf\(([^)]+)\)/);
  if (sMatch) for (const s of sMatch[1].matchAll(/"([^"]+)"/g)) keys.add(s[1]);

  return keys;
}

function extractCatalogKeys() {
  const keys = new Set();
  const miniApps = fs.readFileSync(path.join(SRC_DIR, "MiniApps.kt"), "utf8");
  const allMatch = miniApps.match(/val all:[\s\S]*?listOf\(([\s\S]*?)\)\.filter/);
  if (allMatch) {
    for (const m of allMatch[1].matchAll(/"([^"]+)"\s+to\s+/g)) keys.add(m[1]);
  }

  const themeMgr = fs.readFileSync(path.join(SRC_DIR, "ThemeManager.kt"), "utf8");
  for (const m of themeMgr.matchAll(/Palette\("([^"]+)"/g)) keys.add(m[1]);
  for (const m of themeMgr.matchAll(/val (?:styles|modes)\s*=\s*listOf\(([^)]+)\)/g)) {
    for (const s of m[1].matchAll(/"([^"]+)"/g)) keys.add(s[1]);
  }

  const wallpapers = fs.readFileSync(path.join(SRC_DIR, "Wallpapers.kt"), "utf8");
  const wMatch = wallpapers.match(/val names\s*=\s*listOf\(([^)]+)\)/);
  if (wMatch) for (const s of wMatch[1].matchAll(/"([^"]+)"/g)) keys.add(s[1]);

  const weather = fs.readFileSync(path.join(SRC_DIR, "Weather.kt"), "utf8");
  const dMatch = weather.match(/fun describe\(code: Int\)[\s\S]*?else -> "--"/);
  if (dMatch) for (const s of dMatch[0].matchAll(/->\s*"([^"]+)"/g)) if (s[1] !== "--") keys.add(s[1]);

  const logic = fs.readFileSync(path.join(SRC_DIR, "RatioLogic.kt"), "utf8");
  for (const m of logic.matchAll(/^    [A-Z]+\("([^"]+)"\)[,;]/gm)) keys.add(m[1]); // clock styles
  const cats = logic.match(/DEFAULT_ORDER = listOf\(([^)]+)\)/);
  if (cats) for (const m of cats[1].matchAll(/"([^"]+)"/g)) keys.add(m[1]);
  keys.add("Shortcuts"); // a category outside the default order
  const managers = fs.readFileSync(path.join(SRC_DIR, "RatioManagers.kt"), "utf8");
  const sections = managers.match(/fun sectionLabel\(key: String\)[\s\S]*?else -> key/);
  if (sections) for (const m of sections[0].matchAll(/->\s*"([^"]+)"/g)) keys.add(m[1]);
  for (const s of ["Focus", "Break"]) keys.add(s); // Pomodoro phases

  const miniLogic = fs.readFileSync(path.join(SRC_DIR, "MiniLogic.kt"), "utf8");
  for (const m of miniLogic.matchAll(/"(Length|Weight|Volume|Speed|Temperature)"/g)) keys.add(m[1]);
  for (const d of ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"]) keys.add(d);
  for (const m of miniLogic.matchAll(/\btr\("([^"]+)"\)/g)) keys.add(m[1]);
  for (const dir of ["Outgoing", "Missed", "Incoming"]) {
    for (const kind of ["voice", "video"]) keys.add(`${dir} ${kind}`);
  }
  keys.add("off");

  const sounds = fs.readFileSync(path.join(SRC_DIR, "Sounds.kt"), "utf8");
  const sMatch = sounds.match(/val levels\s*=\s*listOf\(([^)]+)\)/);
  if (sMatch) for (const s of sMatch[1].matchAll(/"([^"]+)"/g)) keys.add(s[1]);

  return keys;
}

function placeholders(str) {
  return [...str.matchAll(/\{(\d+)\}/g)].map((m) => m[1]).sort().join(",");
}

const allKeys = new Set(extractCatalogKeys());
for (const file of fs.readdirSync(SRC_DIR).filter((f) => f.endsWith(".kt"))) {
  const src = fs.readFileSync(path.join(SRC_DIR, file), "utf8");
  for (const k of extractFromKotlin(src)) allKeys.add(k);
}

const sortedKeys = [...allKeys].sort((a, b) => a.localeCompare(b));
console.log(`Extracted ${sortedKeys.length} translatable keys.`);

if (process.argv.includes("--write-template")) {
  const tmpl = Object.fromEntries(sortedKeys.map((k) => [k, k]));
  const out = path.join(ROOT, "scripts", "i18n-template.json");
  fs.writeFileSync(out, JSON.stringify(tmpl, null, 2) + "\n");
  console.log(`Wrote ${path.relative(ROOT, out)}`);
  process.exit(0);
}

if (!fs.existsSync(LANG_DIR)) {
  console.error(`Missing ${LANG_DIR}`);
  process.exit(1);
}

const langFiles = fs.readdirSync(LANG_DIR).filter((f) => f.endsWith(".json") && !f.startsWith("_"));
let failed = false;

for (const file of langFiles) {
  const full = path.join(LANG_DIR, file);
  const dict = JSON.parse(fs.readFileSync(full, "utf8"));
  const missing = sortedKeys.filter((k) => !(k in dict));
  const extra = Object.keys(dict).filter((k) => !allKeys.has(k));
  const badPlaceholders = sortedKeys.filter((k) => (k in dict) && placeholders(k) !== placeholders(dict[k]));

  console.log(`[${file}] ${Object.keys(dict).length} entries | missing: ${missing.length} | extra: ${extra.length} | placeholder mismatch: ${badPlaceholders.length}`);
  if (missing.length) {
    failed = true;
    console.log("  Missing:", missing);
  }
  if (badPlaceholders.length) {
    failed = true;
    console.log("  Bad placeholders:", badPlaceholders);
  }
}

process.exit(failed ? 1 : 0);
