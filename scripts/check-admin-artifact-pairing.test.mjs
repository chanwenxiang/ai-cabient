#!/usr/bin/env node
/**
 * check-admin-artifact-pairing 的范围基点决策夹具（MA-293，2026-11-15）。
 *
 * 主门禁的 --selftest 已覆盖主判据与豁免约束；本夹具钉住**范围基点**这一层：
 * CI push 注入 `github.event.before`（ADMIN_PAIR_CI_BEFORE）后必须走权威直连范围、
 * 引用缺失必须红——那是两处历史 fail-open（SKIP 假绿 / mb==head 恒绿）的解药。
 *
 *   node scripts/check-admin-artifact-pairing.test.mjs
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { pairingRangePlan } from './lib/admin-pairing-base.mjs';

const TAG = '[check-admin-artifact-pairing.test]';
let checks = 0;

function check(name, fn) {
  fn();
  checks += 1;
  console.log(`  ✓ ${name}`);
}

// ① 本地（无 CI before）+ merge-base 失败 ⇒ 维持 SKIP 语义（不误伤首次推送）
check('无 CI before + merge-base 失败 ⇒ skip', () => {
  const p = pairingRangePlan({
    ciBefore: '',
    beforeRefExists: false,
    mergeBaseOk: false,
    mergeBaseOut: '',
    head: 'h1'
  });
  assert.equal(p.action, 'skip');
});

// ② 本地 + mb==head ⇒ ok-empty（真「无待推提交」）
check('无 CI before + mb==head ⇒ ok-empty', () => {
  const p = pairingRangePlan({
    ciBefore: '',
    beforeRefExists: false,
    mergeBaseOk: true,
    mergeBaseOut: 'h1',
    head: 'h1'
  });
  assert.equal(p.action, 'ok-empty');
});

// ③ 本地正常 ⇒ proceed（merge-base 作基点）
check('无 CI before + mb<head ⇒ proceed(mb)', () => {
  const p = pairingRangePlan({
    ciBefore: '',
    beforeRefExists: false,
    mergeBaseOk: true,
    mergeBaseOut: 'base1',
    head: 'h1'
  });
  assert.equal(p.action, 'proceed');
  assert.equal(p.rangeBase, 'base1');
});

// ④ CI before + 引用不存在 ⇒ fail（原 SKIP 假绿的解药）
check('CI before 引用缺失 ⇒ fail', () => {
  const p = pairingRangePlan({
    ciBefore: 'abc123',
    beforeRefExists: false,
    mergeBaseOk: false,
    mergeBaseOut: '',
    head: 'h1'
  });
  assert.equal(p.action, 'fail');
});

// ⑤ CI before 存在 ⇒ proceed（权威基点直连，绕开恒真的 mb==head）
check('CI before 存在 ⇒ proceed(before)', () => {
  const p = pairingRangePlan({
    ciBefore: 'abc123',
    beforeRefExists: true,
    mergeBaseOk: true,
    mergeBaseOut: 'h1',
    head: 'h1'
  });
  assert.equal(p.action, 'proceed');
  assert.equal(p.rangeBase, 'abc123');
});

// ⑥ CI before == head（空推送边缘）⇒ ok-empty
check('CI before == HEAD ⇒ ok-empty', () => {
  const p = pairingRangePlan({
    ciBefore: 'h1',
    beforeRefExists: true,
    mergeBaseOk: true,
    mergeBaseOut: 'h1',
    head: 'h1'
  });
  assert.equal(p.action, 'ok-empty');
});

// ⑦ ciBefore 前后空白被 trim
check('ciBefore 空白 trim', () => {
  const p = pairingRangePlan({
    ciBefore: '  abc123 \n',
    beforeRefExists: true,
    mergeBaseOk: true,
    mergeBaseOut: 'h1',
    head: 'h2'
  });
  assert.equal(p.action, 'proceed');
  assert.equal(p.rangeBase, 'abc123');
});

// 批 17：INERT 自证缓存按「输入 blob sha」记账（不是 head）——head 一提交就变，
// 按 head 记账会让豁免一提交就失效（实测踩过）
{
  const src = readFileSync('scripts/check-admin-artifact-pairing.mjs', 'utf8');
  const ok = (cond, msg) => {
    if (!cond) {
      console.error(`[check-admin-artifact-pairing.test] FAIL：${msg}`);
      process.exit(1);
    }
  };
  ok(
    src.includes('cached.inputs && cached.inputs[f]'),
    '缓存必须按输入 blob sha 记账（cached.inputs[f] === sha）'
  );
  ok(src.includes('blobSha('), 'sha 必须经 git rev-parse HEAD:path 现算（防陈旧）');
  ok(src.includes('verifiedAt'), '缓存文件必须带取证时点');
  ok(
    src.includes('err: inertCacheOk ? null : err'),
    '传给 resolvePairing 的 err 必须保留错误文案（err && !inertCacheOk 会把报错吞成布尔 true）'
  );
  // 2026-12-12：缓存写入必须以「真跑过重建」为前提——修前 `if (prove)` 无条件写，
  // err 为空/缓存已豁免时根本没跑 rebuild，却把「rebuild verified byte-identical」
  // 这个没做过的结论写进已跟踪入库的文件（默认模式读它即可免检放行）。
  ok(
    src.includes('let rebuildRan = false') && src.includes('rebuildRan = true'),
    '必须用 rebuildRan 标记「真跑过重建」'
  );
  ok(
    src.includes('if (prove && rebuildRan)'),
    '写缓存必须同时要求 prove 与 rebuildRan（修前 `if (prove)` 在 err 为空时也写「已验证」）'
  );
  ok(
    src.includes('const unchanged =') && src.includes('if (!unchanged)'),
    '结论（inputs blob sha）没变不得重写缓存——verifiedAt 每次都变会把已跟踪文件改脏'
  );
  // 2026-12-16 ESLint 告警清理：删掉重复/失效的 inertCacheOk 赋值，只允许 sha 比对这一处
  ok(
    (src.match(/^\s*inertCacheOk\s*=/gm) || []).length === 1,
    'inertCacheOk 只允许一处赋值（禁止保留 async 谓词或重复赋值）'
  );
  checks++;
}
console.log(`${TAG} OK：${checks} 项断言全过（范围基点三态：fail / skip / ok-empty / proceed）`);
