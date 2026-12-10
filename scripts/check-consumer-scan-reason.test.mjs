#!/usr/bin/env node
/**
 * `check-consumer-scan-reason.mjs` 的负向夹具（铁律 4：新门禁必须证明「能红」）。
 *
 * 做法：先读**真实源码**构造一份本该通过的输入，再逐项破坏，断言每种破坏都被点名。
 * 不用手写假源码——假源码容易和真实结构漂移，验证会变成自欺。
 *
 * 覆盖：
 *  ① 真实仓库当前必须绿（否则门禁一上线就红）；
 *  ② 调用 `safeScanCode()` ⇒ 红；
 *  ③ import 了 `safeScanCode` 但没调用 ⇒ 仍红（导入即违规）；
 *  ④ 注释里写 `safeScanCode` ⇒ 不红（maskComments 生效）；
 *  ⑤ `safeScanCodeWithReason` 不被误判为 `safeScanCode`；
 *  ⑥ 全树没有 `safeScanCodeWithReason` ⇒ 防空转红；
 *  ⑦ 扫描文件数不足 ⇒ 防空转红。
 *
 *   node scripts/check-consumer-scan-reason.test.mjs
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkScanReason, maskComments } from './check-consumer-scan-reason.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-consumer-scan-reason.test]';
let checks = 0;

function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, out);
      continue;
    }
    if (!/\.(vue|ts)$/.test(name)) continue;
    if (/\.(test|spec)\.ts$/.test(name)) continue;
    out.push(full);
  }
  return out;
}

function realEntries() {
  const dir = join(ROOT, 'clients', 'consumer-mp', 'src');
  return walk(dir).map((full) => ({
    rel: relative(ROOT, full).replaceAll('\\', '/'),
    source: readFileSync(full, 'utf8')
  }));
}

const base = realEntries();
const indexEntry = base.find((e) => e.rel.endsWith('pages/index/index.vue'));
assert(!!indexEntry, '找不到 pages/index/index.vue（夹具依赖真实文件）');

// ① 真实仓库当前必须绿
{
  const { failures } = checkScanReason(base);
  assert(failures.length === 0, `真实仓库应通过，却报：${failures.join(' | ')}`);
}

// ② 调用 safeScanCode ⇒ 红
{
  const broken = base.map((e) =>
    e === indexEntry ? { ...e, source: `${e.source}\nconst raw = await safeScanCode();\n` } : e
  );
  const { failures } = checkScanReason(broken);
  assert(
    failures.some((f) => f.includes('safeScanCode') && f.includes('index.vue')),
    `注入 safeScanCode 调用应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ③ 只 import 不调用 ⇒ 仍红
{
  const broken = base.map((e) =>
    e === indexEntry
      ? {
          ...e,
          source: `import { safeScanCode } from '@aicabinet/shared-uni/safe-uni-call';\n${e.source}`
        }
      : e
  );
  const { failures } = checkScanReason(broken);
  assert(failures.length > 0, '仅 import safeScanCode 也应报红');
}

// ④ 注释里出现 safeScanCode ⇒ 不红（且不能被当成违规）
{
  const commented = base.map((e) =>
    e === indexEntry
      ? { ...e, source: `${e.source}\n// 历史实现用 safeScanCode()，已改\n/* safeScanCode */\n` }
      : e
  );
  const { failures } = checkScanReason(commented);
  assert(failures.length === 0, `注释里的 safeScanCode 不应报红：${failures.join(' | ')}`);
}

// ⑤ safeScanCodeWithReason 不被误判
{
  const masked = maskComments('const r = await safeScanCodeWithReason();');
  assert(
    !/\bsafeScanCode\b/.test(masked),
    'safeScanCodeWithReason 不得被词边界误判为 safeScanCode'
  );
  const { failures } = checkScanReason(
    base.map((e) =>
      e === indexEntry
        ? { ...e, source: `${e.source}\nconst r = await safeScanCodeWithReason();\n` }
        : e
    )
  );
  assert(failures.length === 0, '新增 safeScanCodeWithReason 调用不应报红');
}

// ⑥ 全树没有 safeScanCodeWithReason ⇒ 防空转红
{
  const stripped = base.map((e) => ({
    ...e,
    source: e.source.replaceAll('safeScanCodeWithReason', 'scanCodeWithReasonX')
  }));
  const { failures } = checkScanReason(stripped);
  assert(
    failures.some((f) => f.includes('判据已退化')),
    `去掉全部 safeScanCodeWithReason 应触发防空转红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ⑦ 扫描文件数不足 ⇒ 防空转红
{
  const { failures } = checkScanReason(base.slice(0, 3));
  assert(
    failures.some((f) => f.includes('路径表达式可能已失效')),
    `文件数不足应触发防空转红，实际：${failures.join(' | ') || '（无）'}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过（真实仓库绿 + 6 种破坏均被点名）`);
