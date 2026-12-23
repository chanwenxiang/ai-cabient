#!/usr/bin/env node
/**
 * 把本仓库唯一源 skills 同步到本地 DSH 生成目录 `.dsh/skills`。
 *
 * 唯一源（均 git 跟踪）：
 *   - `.cursor/skills/<name>/`：全运行时共享的基础 Skill（含 Cursor 专用路由版）
 *   - `.dsh-src/skills/<name>/`：DSH 运行时专用覆盖层——同名 Skill 整目录覆盖 Cursor 版，
 *     以及仅 DSH 需要的 Skill（如把 `.cursor/rules/*.mdc` 提炼成的规则型 Skill）。
 *
 * 生成物 `.dsh/skills` 已 gitignore，请勿直接改。本脚本**不执行任何删除**（遵循仓内禁循环删除规则）：
 * 默认覆盖写入并把多余/陈旧的 Skill 列出来提示；`--check` 模式下任何不一致（缺/多/内容不同）都会 exit 1。
 *
 * 用法：
 *   node scripts/sync-dsh-skills.mjs          # 同步（复制 + 覆盖）
 *   node scripts/sync-dsh-skills.mjs --check  # 只校验不同步，用于门禁/提交前自查
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const BASE_DIR = path.join(REPO_ROOT, '.cursor/skills');
const OVERLAY_DIR = path.join(REPO_ROOT, '.dsh-src/skills');
const TARGET_DIR = path.join(REPO_ROOT, '.dsh/skills');

function listSkillDirs(root) {
  if (!fs.existsSync(root)) return [];
  return fs
    .readdirSync(root, { withFileTypes: true })
    .filter((d) => d.isDirectory() && !d.name.startsWith('.'))
    .map((d) => d.name)
    .sort();
}

/** 递归收集目录内所有文件 -> Map<相对路径(正斜杠), Buffer>。 */
function readDirFiles(root, prefix = '', out = new Map()) {
  for (const entry of fs
    .readdirSync(root, { withFileTypes: true })
    .sort((a, b) => a.name.localeCompare(b.name))) {
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    const abs = path.join(root, entry.name);
    if (entry.isDirectory()) {
      readDirFiles(abs, rel, out);
    } else if (entry.isFile()) {
      out.set(rel, fs.readFileSync(abs));
    }
  }
  return out;
}

/** 构建期望快照：Map<skillName, Map<relFile, Buffer>>。 */
function buildExpected() {
  const expected = new Map();
  for (const name of listSkillDirs(BASE_DIR)) {
    expected.set(name, readDirFiles(path.join(BASE_DIR, name)));
  }
  for (const name of listSkillDirs(OVERLAY_DIR)) {
    expected.set(name, readDirFiles(path.join(OVERLAY_DIR, name)));
  }
  return expected;
}

function collectMismatches(expected) {
  const issues = [];
  const expectedFiles = new Set();
  for (const [name, files] of expected) {
    for (const [rel, buf] of files) {
      const targetRel = `${name}/${rel}`;
      expectedFiles.add(targetRel);
      const abs = path.join(TARGET_DIR, ...targetRel.split('/'));
      if (!fs.existsSync(abs)) {
        issues.push(`缺失: .dsh/skills/${targetRel}`);
      } else if (!fs.readFileSync(abs).equals(buf)) {
        issues.push(`内容不一致: .dsh/skills/${targetRel}`);
      }
    }
  }
  if (fs.existsSync(TARGET_DIR)) {
    for (const rel of readDirFiles(TARGET_DIR).keys()) {
      if (!expectedFiles.has(rel)) {
        issues.push(`多余(不在唯一源中): .dsh/skills/${rel}`);
      }
    }
  }
  return issues;
}

function main() {
  const checkOnly = process.argv.includes('--check');
  const expected = buildExpected();
  if (checkOnly) {
    const issues = collectMismatches(expected);
    if (issues.length > 0) {
      console.error(
        `FAIL: .dsh/skills 与唯一源不同步（共 ${issues.length} 处），请先运行 node scripts/sync-dsh-skills.mjs`
      );
      for (const issue of issues.slice(0, 30)) console.error(`  - ${issue}`);
      process.exit(1);
    }
    console.log(`OK: .dsh/skills 与唯一源同步（${expected.size} 个 Skill）`);
    return;
  }

  let copiedFiles = 0;
  for (const [name, files] of expected) {
    for (const [rel, buf] of files) {
      const abs = path.join(TARGET_DIR, name, ...rel.split('/'));
      fs.mkdirSync(path.dirname(abs), { recursive: true });
      // 内容相同不写盘，避免无意义刷新 mtime 干扰 DSH catalog 监听
      if (!fs.existsSync(abs) || !fs.readFileSync(abs).equals(buf)) {
        fs.writeFileSync(abs, buf);
        copiedFiles += 1;
      }
    }
  }
  const issuesAfter = collectMismatches(expected);
  console.log(
    `已同步 ${expected.size} 个 Skill（新写入/更新 ${copiedFiles} 个文件）到 .dsh/skills`
  );
  if (issuesAfter.length > 0) {
    console.warn(
      `提示：.dsh/skills 仍有 ${issuesAfter.length} 处非本次来源的多余文件（脚本不自动删除），如需清理请手动删除后重跑 --check：`
    );
    for (const issue of issuesAfter.slice(0, 10)) console.warn(`  - ${issue}`);
  }
}

main();
