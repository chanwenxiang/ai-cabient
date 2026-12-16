#!/usr/bin/env node
/**
 * 小程序页面清单采集（P0 前置，测试计划 §10 / §14.2 / §17）。
 *
 * 从 `clients/consumer-mp/src/pages.json` 与 `clients/merchant-mp/src/pages.json`
 * 解析主包 pages 与 subPackages（pages.json 带 `// #ifdef` 条件注释，按 JSONC 去注释再解析）。
 * 产出 `docs/testing/mp-page-inventory.json`，已有条目的 `status/screenshot/note` 按平台+路径保留。
 *
 * 用法：
 *   node scripts/testing/collect-mp-pages.mjs            # 生成/合并清单
 *   node scripts/testing/collect-mp-pages.mjs --check    # 校验清单与 pages.json 对齐（不写盘）
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');
export const DEFAULT_OUT = 'docs/testing/mp-page-inventory.json';

const APPS = [
  { platform: 'consumer-mp', label: '微信消费端', pagesJson: 'clients/consumer-mp/src/pages.json' },
  { platform: 'merchant-mp', label: '微信商户端', pagesJson: 'clients/merchant-mp/src/pages.json' }
];

/** JSONC 去注释（保留字符串内内容）+ 去尾逗号。 */
export function parseJsonc(text) {
  let out = '';
  let i = 0;
  let inStr = false;
  while (i < text.length) {
    const c = text[i];
    if (inStr) {
      out += c;
      if (c === '\\') {
        if (i + 1 < text.length) out += text[++i];
      } else if (c === '"') {
        inStr = false;
      }
      i++;
      continue;
    }
    if (c === '"') {
      inStr = true;
      out += c;
      i++;
      continue;
    }
    if (text.startsWith('//', i)) {
      while (i < text.length && text[i] !== '\n') i++;
      continue;
    }
    if (text.startsWith('/*', i)) {
      i += 2;
      while (i < text.length && !text.startsWith('*/', i)) i++;
      i += 2;
      continue;
    }
    out += c;
    i++;
  }
  out = out.replace(/,(\s*[}\]])/g, '$1');
  return JSON.parse(out);
}

export function collectPagesFromJsonc(text) {
  const cfg = parseJsonc(text);
  const pages = [];
  for (const p of cfg.pages || []) {
    if (p?.path) pages.push({ path: p.path, kind: 'main' });
  }
  for (const sub of cfg.subPackages || cfg.subpackages || []) {
    const root = String(sub.root || '').replace(/\/+$/, '');
    for (const p of sub.pages || []) {
      if (!p?.path) continue;
      pages.push({ path: `${root}/${p.path}`.replace(/\/+/g, '/'), kind: `subPackage:${root}` });
    }
  }
  return pages;
}

function gitSha(root) {
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], { cwd: root, encoding: 'utf8' }).trim();
  } catch {
    return 'unknown';
  }
}

export function collectAllPages(root = ROOT) {
  const result = {};
  for (const app of APPS) {
    const abs = join(root, app.pagesJson);
    const pages = existsSync(abs) ? collectPagesFromJsonc(readFileSync(abs, 'utf8')) : [];
    result[app.platform] = { ...app, pages };
  }
  return result;
}

function main() {
  const args = process.argv.slice(2);
  const check = args.includes('--check');
  const outIdx = args.indexOf('--out');
  const outRel = outIdx >= 0 ? args[outIdx + 1] : DEFAULT_OUT;
  const outAbs = resolve(ROOT, outRel);
  const collected = collectAllPages(ROOT);
  const existing = existsSync(outAbs) ? JSON.parse(readFileSync(outAbs, 'utf8')) : null;
  const prevByKey = new Map((existing?.entries || []).map((e) => [`${e.platform} ${e.path}`, e]));
  const entries = [];
  for (const app of Object.values(collected)) {
    if (app.pages.length === 0) {
      console.error(
        `[collect-mp-pages] FAIL：${app.pagesJson} 解析出 0 页（解析器漂移或文件缺失）`
      );
      process.exit(1);
    }
    for (const p of app.pages) {
      const prev = prevByKey.get(`${app.platform} ${p.path}`);
      entries.push({
        platform: app.platform,
        path: p.path,
        kind: p.kind,
        status: prev?.status || 'UNPROCESSED',
        screenshot: prev?.screenshot ?? null,
        note: prev?.note ?? null
      });
    }
  }
  if (check) {
    const prevKeys = new Set((existing?.entries || []).map((e) => `${e.platform} ${e.path}`));
    const curKeys = new Set(entries.map((e) => `${e.platform} ${e.path}`));
    const missing = [...curKeys].filter((k) => !prevKeys.has(k));
    const stale = [...prevKeys].filter((k) => !curKeys.has(k));
    if (missing.length || stale.length) {
      for (const k of missing) console.error(`[collect-mp-pages] FAIL 清单缺页面：${k}`);
      for (const k of stale)
        console.error(`[collect-mp-pages] FAIL 清单有 pages.json 已不存在的页面：${k}`);
      process.exit(1);
    }
    console.log(`[collect-mp-pages] OK：页面清单与 pages.json 对齐（${curKeys.size} 页）`);
    return;
  }
  const counts = {};
  for (const e of entries) counts[e.platform] = (counts[e.platform] || 0) + 1;
  const registry = {
    meta: {
      generatedAt: new Date().toISOString(),
      gitSha: gitSha(ROOT),
      source: 'clients/*-mp/src/pages.json（pages + subPackages）',
      totalPages: entries.length,
      byPlatform: counts
    },
    entries
  };
  if (!existing) mkdirSync(dirname(outAbs), { recursive: true });
  writeFileSync(outAbs, `${JSON.stringify(registry, null, 2)}\n`, 'utf8');
  console.log(
    `[collect-mp-pages] 写入 ${outRel}：${entries.length} 页（${Object.entries(counts)
      .map(([k, v]) => `${k}=${v}`)
      .join(', ')}）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) main();
