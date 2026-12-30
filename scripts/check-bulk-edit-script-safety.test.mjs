#!/usr/bin/env node
/**
 * `check-bulk-edit-script-safety.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 * 门禁尾部有 main 守卫，import 不会扫真实树。
 *
 *   node scripts/check-bulk-edit-script-safety.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { checkOneFile } from './check-bulk-edit-script-safety.mjs';

const TAG = '[check-bulk-edit-script-safety.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'bulk-edit-safety-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}

try {
  // 1) 五条件齐备且无 import 守卫 ⇒ 命中替换行
  {
    const hits = checkOneFile(
      fixture('danger.mjs', [
        "import { readFileSync, writeFileSync } from 'node:fs';",
        'const files = readdirSync("src");',
        'for (const f of files) {',
        '  const s = readFileSync(f, "utf8");',
        '  writeFileSync(f, s.replace(/foo/g, "bar"));',
        '}',
        "const target = 'a.ts';"
      ])
    );
    assert(hits.length === 1, `危险批量脚本应命中 1 行替换，实际 ${hits.length}`);
    assert(hits[0].line === 5, `命中行号应为 5，实际 ${hits[0].line}`);
  }

  // 2) 有 skip import 守卫 ⇒ 放行
  {
    const hits = checkOneFile(
      fixture('guarded.mjs', [
        "import { readFileSync, writeFileSync } from 'node:fs';",
        'const files = readdirSync("src");',
        'for (const f of files) {',
        "  const s = readFileSync(f, 'utf8');",
        "  if (f.startsWith('import')) continue;",
        '  writeFileSync(f, s.replace(/foo/g, "bar"));',
        '}',
        "const target = 'a.ts';"
      ])
    );
    assert(hits.length === 0, `带 import 守卫应放行：${JSON.stringify(hits)}`);
  }

  // 3) 只读不写 ⇒ 不是批量修代码脚本，不关心
  {
    const hits = checkOneFile(
      fixture('readonly.mjs', [
        "import { readFileSync } from 'node:fs';",
        'const files = readdirSync("src");',
        "for (const f of files) readFileSync(f, 'utf8').replace(/a/g, 'b');"
      ])
    );
    assert(hits.length === 0, `只读脚本不应命中：${JSON.stringify(hits)}`);
  }

  // 4) 没有 replace ⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('noreplace.mjs', [
        "import { readFileSync, writeFileSync } from 'node:fs';",
        'const files = readdirSync("src");',
        "for (const f of files) writeFileSync(f, readFileSync(f, 'utf8'));"
      ])
    );
    assert(hits.length === 0, `无替换不应命中：${JSON.stringify(hits)}`);
  }

  // 5) 目标只有 CSS/JSON/Vue（无 import 概念）⇒ 不命中
  {
    const hits = checkOneFile(
      fixture('cssonly.mjs', [
        "import { readFileSync, writeFileSync } from 'node:fs';",
        'const files = readdirSync("styles");',
        "for (const f of files) writeFileSync(f, readFileSync(f, 'utf8').replace(/\\.css/g, '.css'));"
      ])
    );
    assert(hits.length === 0, `CSS 目标不应命中：${JSON.stringify(hits)}`);
  }
} finally {
  try {
    rmSync(dir, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
    );
  }
}

console.log(`${TAG} OK：${checks} 条断言通过`);
