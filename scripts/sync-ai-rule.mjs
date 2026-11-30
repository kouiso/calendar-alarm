#!/usr/bin/env node
// Generates per-AI entry points from the canonical sources:
//   AGENTS.md            -> GEMINI.md, .github/copilot-instructions.md,
//                         .cursor/rules/calendar-alarm.mdc
//   .agents/skills/*     -> .claude/skills/<name>/SKILL.md stubs (canonical stays in .agents)
//                         ただし SKILL.md のほかに assets/ などの付属ファイルを持つ Skill は、
//                         スタブだと ${CLAUDE_SKILL_DIR} が指す先に付属ファイルが無いので、
//                         .claude/skills/<name> を .agents/skills/<name> への相対リンクにする
// Usage:
//   node scripts/sync-ai-rule.mjs          write generated files (idempotent)
//   node scripts/sync-ai-rule.mjs --check  exit 1 if any generated file is stale
import {
  existsSync,
  lstatSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  readlinkSync,
  rmSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const CHECK = process.argv.includes("--check");
const PROLOG =
  "<!-- AUTO-GENERATED from AGENTS.md / .agents/skills by scripts/sync-ai-rule.mjs — DO NOT EDIT DIRECTLY -->";

const agents = readFileSync(join(ROOT, "AGENTS.md"), "utf8");

const targets = [
  ["GEMINI.md", `${PROLOG}\n\n${agents}`],
  [".github/copilot-instructions.md", `${PROLOG}\n\n${agents}`],
  [
    ".cursor/rules/calendar-alarm.mdc",
    `---\ndescription: ${JSON.stringify("calendar-alarm workspace rules (canonical: AGENTS.md)")}\nalwaysApply: true\n---\n\n${PROLOG}\n\n${agents}`,
  ],
];

// .claude/skills/<name>/SKILL.md stubs point at the canonical skill.
const skillsDir = join(ROOT, ".agents/skills");
const linkedSkills = [];
if (existsSync(skillsDir)) {
  for (const name of readdirSync(skillsDir)) {
    const canonical = join(skillsDir, name, "SKILL.md");
    if (!existsSync(canonical)) continue;
    if (readdirSync(join(skillsDir, name)).some((entry) => entry !== "SKILL.md")) {
      linkedSkills.push(name);
      continue;
    }
    const text = readFileSync(canonical, "utf8");
    const description = text.match(/^description:\s*(.+)$/m)?.[1]?.trim() ?? "";
    targets.push([
      `.claude/skills/${name}/SKILL.md`,
      `---\nname: ${name}\ndescription: ${JSON.stringify(description)}\n---\n\n${PROLOG}\n\nCanonical source: \`.agents/skills/${name}/SKILL.md\` — read that file and follow it.\n`,
    ]);
  }
}

// 正本の Skill を消した・名前を変えた時に、生成済みのスタブだけが残らないようにする。
// 手で置いた Claude 専用 Skill は消さない (生成物の印 PROLOG があるものだけが対象)
const generatedSkills = new Set(targets.map(([rel]) => rel).filter((rel) => rel.startsWith(".claude/skills/")));
const orphans = [];
const claudeSkillsDir = join(ROOT, ".claude/skills");
if (existsSync(claudeSkillsDir)) {
  for (const name of readdirSync(claudeSkillsDir)) {
    const rel = `.claude/skills/${name}/SKILL.md`;
    const path = join(ROOT, rel);
    if (linkedSkills.includes(name)) continue;
    // 正本が消えて宙に浮いたリンクも孤児として消す。ただし手で置いたリンクを巻き込まんよう、
    // 生成が張るリンク先 (../../.agents/skills/<name>) の物だけを対象にする
    const entry = join(claudeSkillsDir, name);
    if (
      lstatSync(entry).isSymbolicLink() &&
      !existsSync(path) &&
      readlinkSync(entry) === `../../.agents/skills/${name}`
    ) {
      orphans.push(name);
      continue;
    }
    if (generatedSkills.has(rel) || !existsSync(path)) continue;
    if (readFileSync(path, "utf8").includes(PROLOG)) orphans.push(name);
  }
}

// CLAUDE.md は AGENTS.md へ移行済み。入口を二重に持たないよう、復活したら検出して消す
let stale = 0;
if (existsSync(join(ROOT, "CLAUDE.md"))) {
  stale += 1;
  if (CHECK) {
    console.log("retired: CLAUDE.md (指示の正本は AGENTS.md)");
  } else {
    rmSync(join(ROOT, "CLAUDE.md"));
    console.log("removed: CLAUDE.md");
  }
}
for (const name of orphans) {
  stale += 1;
  if (CHECK) {
    console.log(`orphan: .claude/skills/${name}/SKILL.md`);
    continue;
  }
  rmSync(join(claudeSkillsDir, name), { recursive: true, force: true });
  console.log(`removed: .claude/skills/${name}`);
}
for (const name of linkedSkills) {
  const rel = `.claude/skills/${name}`;
  const path = join(ROOT, rel);
  const want = `../../.agents/skills/${name}`;
  const info = lstatSync(path, { throwIfNoEntry: false });
  if (info?.isSymbolicLink() && readlinkSync(path) === want) continue;
  stale += 1;
  if (CHECK) {
    console.log(`stale: ${rel} (link to ${want})`);
    continue;
  }
  rmSync(path, { recursive: true, force: true });
  mkdirSync(dirname(path), { recursive: true });
  symlinkSync(want, path);
  console.log(`linked: ${rel} -> ${want}`);
}
for (const [rel, content] of targets) {
  const path = join(ROOT, rel);
  // 付属ファイルが無くなってスタブに戻る Skill は、ディレクトリがまだリンクのままだと
  // スタブが正本の SKILL.md を上書きしてしまう。書く前に実ディレクトリへ置き換える
  const dirInfo = lstatSync(dirname(path), { throwIfNoEntry: false });
  const dirIsLink = rel.startsWith(".claude/skills/") && dirInfo?.isSymbolicLink();
  if (!dirIsLink && existsSync(path) && readFileSync(path, "utf8") === content) continue;
  stale += 1;
  if (CHECK) {
    console.log(`stale: ${rel}${dirIsLink ? " (directory is still a link)" : ""}`);
    continue;
  }
  if (dirIsLink) rmSync(dirname(path), { recursive: true, force: true });
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
  console.log(`wrote: ${rel}`);
}
if (CHECK && stale > 0) {
  console.error(`\n${stale} generated file(s) out of date — run scripts/sync-ai-rule.mjs`);
  process.exit(1);
}
if (!stale) console.log("AI rule files already in sync");
