#!/usr/bin/env node
/**
 * check-exception-type-dict 的负向夹具（S8③：判据改动必须同批有可执行用例）。
 *
 * 覆盖四条判据：
 *   ① 合规（类型在字典里且 ≤32）⇒ 绿；
 *   ② 类型不在字典里 ⇒ 红；
 *   ③ 类型超长（> ops_exception.exception_type varchar(32)）⇒ 红（2026-12-13 MA-641 新增判据）；
 *   ④ 读不到 SysDictBootstrap ⇒ 红（fail-closed，绝不当成「没问题」）。
 *
 * 用法：node scripts/check-exception-type-dict.test.mjs
 * 沙箱：.tmp/exception-dict-selftest/（跑完即删，不碰真实树）
 *
 * 子进程一律走 scripts/lib/async-spawn.mjs（check-gate-runtime-hygiene 禁止 spawnSync）。
 */
import { mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = join(ROOT, 'scripts', 'check-exception-type-dict.mjs');
const SANDBOX = join(ROOT, '.tmp', 'exception-dict-selftest');
const SVC = join(SANDBOX, 'services/trade-service/src/main/java/com/aicabinet/trade/service');

let failed = 0;
function check(name, cond, detail = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failed++;
    console.log(`  RED  ${name} —— ${detail}`);
  }
}

function writeTree({ dictEntries, reportTypes, withBootstrap = true }) {
  rmSync(SANDBOX, { recursive: true, force: true });
  mkdirSync(SVC, { recursive: true });
  if (withBootstrap) {
    const pairs = dictEntries.map(([t, label]) => `                "${t}", "${label}"`).join(',\n');
    writeFileSync(
      join(SVC, 'SysDictBootstrap.java'),
      `package com.aicabinet.trade.service;

import java.util.HashMap;
import java.util.Map;

public class SysDictBootstrap {
    public void seedCatalog() {
        Map<String, Object> map = new HashMap<>();
        map.put("exception_type", m(
${pairs}));
    }
}
`,
      'utf8'
    );
  }
  writeFileSync(
    join(SVC, 'Foo.java'),
    `package com.aicabinet.trade.service;

public class Foo {
    public void run(OpsExceptionService opsExceptionService) {
${reportTypes
  .map((t) => `        opsExceptionService.report("${t}", "HIGH", null, null, "标题", "详情");`)
  .join('\n')}
    }
}
`,
    'utf8'
  );
}

async function runGate() {
  const r = await runAsync(process.execPath, [GATE], {
    cwd: ROOT,
    env: { ...process.env, EXCEPTION_DICT_ROOT: SANDBOX }
  });
  return { status: r.status, out: `${r.stdout || ''}${r.stderr || ''}` };
}

try {
  // ① 合规 ⇒ 绿
  writeTree({
    dictEntries: [
      ['TYPE_OK', '正常类型'],
      ['TYPE_TWO', '第二个类型']
    ],
    reportTypes: ['TYPE_OK', 'TYPE_TWO']
  });
  let r = await runGate();
  check(
    '① 类型在字典里且 ≤32 ⇒ 绿 rc=0',
    r.status === 0 && r.out.includes('PASS'),
    `rc=${r.status} ${r.out}`
  );

  // ② 不在字典里 ⇒ 红
  writeTree({
    dictEntries: [['TYPE_OK', '正常类型']],
    reportTypes: ['TYPE_OK', 'TYPE_ABSENT']
  });
  r = await runGate();
  check(
    '② 代码写了字典里没有的类型 ⇒ 红',
    r.status === 1 && r.out.includes('字典没有'),
    `rc=${r.status} ${r.out}`
  );

  // ③ 超长（33 > 32）⇒ 红
  const longType = 'X'.repeat(33);
  writeTree({
    dictEntries: [
      ['TYPE_OK', '正常类型'],
      [longType, '超长类型']
    ],
    reportTypes: ['TYPE_OK', longType]
  });
  r = await runGate();
  check(
    '③ 类型超长（33 > 32）⇒ 红且点名',
    r.status === 1 && r.out.includes('超长'),
    `rc=${r.status} ${r.out}`
  );
  check(
    '③ 红信息写明列宽与后果',
    r.out.includes('varchar(32)') && r.out.includes('value too long'),
    r.out
  );

  // ④ fail-closed：读不到 SysDictBootstrap ⇒ 红
  writeTree({ dictEntries: [], reportTypes: ['TYPE_OK'], withBootstrap: false });
  r = await runGate();
  check('④ 读不到 SysDictBootstrap ⇒ 红（fail-closed）', r.status !== 0, `rc=${r.status} ${r.out}`);
} finally {
  rmSync(SANDBOX, { recursive: true, force: true });
}

if (failed) {
  console.error(`[check-exception-type-dict.test] FAIL：${failed} 条用例未通过`);
  process.exit(1);
}
console.log('[check-exception-type-dict.test] OK：全部用例通过');
