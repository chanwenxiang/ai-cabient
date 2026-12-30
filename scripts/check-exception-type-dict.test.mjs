#!/usr/bin/env node
/**
 * check-exception-type-dict 的负向夹具（S8③：判据改动必须同批有可执行用例）。
 *
 * 覆盖判据：
 *   ① 合规（类型在字典里且 ≤32）⇒ 绿；
 *   ② 类型不在字典里 ⇒ 红；
 *   ③ 类型超长（> ops_exception.exception_type varchar(32)）⇒ 红（2026-12-13 MA-641 新增判据）；
 *   ④ 读不到 SysDictBootstrap ⇒ 红（fail-closed，绝不当成「没问题」）；
 *   ⑤ 标题词表只改后端一侧（前端漏改）⇒ 红（2026-12-28 同源对账）；
 *   ⑥ 通用英文词 OPEN 两侧一起加回替换集 ⇒ 红（会改写正常标题）；
 *   ⑦ 读不到前端 exception-title.ts ⇒ 红（fail-closed）。
 *
 * 用法：node scripts/check-exception-type-dict.test.mjs
 * 沙箱：.tmp/exception-dict-selftest/（跑完即删，不碰真实树）
 *
 * 子进程一律走 scripts/lib/async-spawn.mjs（check-gate-runtime-hygiene 禁止 spawnSync）。
 */
import { copyFileSync, mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import { cleanupSandboxesBestEffort, makeSandbox } from './lib/gate-sandbox.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-exception-type-dict.test]';
let SANDBOX = '';
let GATE = '';
let SVC = '';
// 2026-12-30 gate-root-env-ban：门禁扫描根固定脚本相对仓根，夹具把门禁
// 本体复制进沙箱 scripts/ 后 spawn 副本（副本仓根即沙箱），不传环境变量。
// writeTree 每次用 mkdtempSync 建全新沙箱（准备阶段不 rmSync，避免批量护栏），
// 复制动作放在 runGate 内每次执行。
const GATE_SRC = join(ROOT, 'scripts', 'check-exception-type-dict.mjs');
const createdDirs = [];

let failed = 0;
function check(name, cond, detail = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failed++;
    console.log(`  RED  ${name} —— ${detail}`);
  }
}

function writeTree({
  dictEntries,
  reportTypes,
  withBootstrap = true,
  titleDrift = null,
  withTitleTs = true
}) {
  SANDBOX = makeSandbox('exception-dict-selftest', join(ROOT, '.tmp'));
  createdDirs.push(SANDBOX);
  GATE = join(SANDBOX, 'scripts', 'check-exception-type-dict.mjs');
  SVC = join(SANDBOX, 'services/trade-service/src/main/java/com/aicabinet/trade/service');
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

  // 标题词表同源判据的合规样本：与真实 OpsExceptionService.normalizeTitle /
  // exception-title.ts 同形（12 条），titleDrift 注入漂移形态。
  const backendExtra =
    titleDrift === 'backend-only'
      ? '        text = text.replaceAll("\\\\bCANCELLED\\\\b", "已取消");\n'
      : titleDrift === 'generic'
        ? '        text = text.replaceAll("\\\\bOPEN\\\\b", "待处理");\n'
        : '';
  writeFileSync(
    join(SVC, 'OpsExceptionService.java'),
    `package com.aicabinet.trade.service;

public class OpsExceptionService {
    static String normalizeTitle(String title) {
        String text = title.trim();
        text = text.replaceAll("\\\\bNOTIFICATION_DEAD\\\\b", "通知重试达上限未送达");
        text = text.replaceAll("\\\\bDEVICE_EVENT_OUTBOX_DEAD\\\\b", "设备事件投递死信");
        text = text.replaceAll("\\\\b[A-Z][A-Z0-9]*_DEAD\\\\b", "死信");
        text = text.replaceAll("\\\\bDEAD_[A-Z][A-Z0-9]*\\\\b", "死信");
        text = text.replaceAll("\\\\bDEAD\\\\b", "死信（重试超限）");
        text = text.replaceAll("\\\\bFAILED\\\\b", "失败");
        text = text.replaceAll("\\\\bPENDING\\\\b", "待处理");
        text = text.replaceAll("\\\\bSENT\\\\b", "已投递");
        text = text.replaceAll("\\\\bPROCESSING\\\\b", "处理中");
        text = text.replaceAll("\\\\bRESOLVED\\\\b", "已解决");
        text = text.replaceAll("\\\\bARCHIVED\\\\b", "已归档");
        text = text.replaceAll("\\\\bTIMEOUT\\\\b", "超时");
${backendExtra}        return text;
    }
}
`,
    'utf8'
  );
  if (withTitleTs) {
    const tsDir = join(SANDBOX, 'clients/admin-vue/src/utils');
    mkdirSync(tsDir, { recursive: true });
    const frontendExtra = titleDrift === 'generic' ? ",\n  OPEN: '待处理'" : '';
    writeFileSync(
      join(tsDir, 'exception-title.ts'),
      `const TITLE_CODE_LABELS: Record<string, string> = {
  NOTIFICATION_DEAD: '通知重试达上限未送达',
  DEVICE_EVENT_OUTBOX_DEAD: '设备事件投递死信'
};
const TITLE_TOKEN_LABELS: Record<string, string> = {
  DEAD: '死信（重试超限）',
  FAILED: '失败',
  PENDING: '待处理',
  SENT: '已投递',
  PROCESSING: '处理中',
  RESOLVED: '已解决',
  ARCHIVED: '已归档',
  TIMEOUT: '超时'${frontendExtra}
};
export function normalizeExceptionTitle(title: string): string {
  let text = title;
  for (const [code, label] of Object.entries(TITLE_CODE_LABELS)) {
    text = text.replace(new RegExp('\\\\b' + code + '\\\\b', 'g'), label);
  }
  text = text.replace(/\\b[A-Z][A-Z0-9]*_DEAD\\b/g, '死信');
  text = text.replace(/\\bDEAD_[A-Z][A-Z0-9]*\\b/g, '死信');
  for (const [token, label] of Object.entries(TITLE_TOKEN_LABELS)) {
    text = text.replace(new RegExp('\\\\b' + token + '\\\\b', 'g'), label);
  }
  return text;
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
  mkdirSync(join(SANDBOX, 'scripts'), { recursive: true });
  copyFileSync(GATE_SRC, GATE);
  const r = await runAsync(process.execPath, [GATE], { cwd: ROOT });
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

  // ⑤ 标题词表只改后端 ⇒ 红
  writeTree({
    dictEntries: [['TYPE_OK', '正常类型']],
    reportTypes: ['TYPE_OK'],
    titleDrift: 'backend-only'
  });
  r = await runGate();
  check(
    '⑤ 标题词表只改后端一侧 ⇒ 红且点名不一致',
    r.status === 1 && r.out.includes('标题归一化词表前后端不一致'),
    `rc=${r.status} ${r.out}`
  );

  // ⑥ 通用词 OPEN 两侧一起加回 ⇒ 红
  writeTree({
    dictEntries: [['TYPE_OK', '正常类型']],
    reportTypes: ['TYPE_OK'],
    titleDrift: 'generic'
  });
  r = await runGate();
  check(
    '⑥ 通用英文词 OPEN 入替换集 ⇒ 红',
    r.status === 1 && r.out.includes('通用英文词 OPEN'),
    `rc=${r.status} ${r.out}`
  );

  // ⑦ fail-closed：读不到前端 exception-title.ts ⇒ 红
  writeTree({
    dictEntries: [['TYPE_OK', '正常类型']],
    reportTypes: ['TYPE_OK'],
    withTitleTs: false
  });
  r = await runGate();
  check(
    '⑦ 读不到 exception-title.ts ⇒ 红（fail-closed）',
    r.status === 1 && r.out.includes('exception-title.ts'),
    `rc=${r.status} ${r.out}`
  );
  // ⑧ 2026-12-30 gate-root-env-ban 负向：旧 EXCEPTION_DICT_ROOT 指空树不得改扫描根
  writeTree({
    dictEntries: [['TYPE_OK', '正常类型']],
    reportTypes: ['TYPE_OK']
  });
  mkdirSync(join(SANDBOX, 'scripts'), { recursive: true });
  copyFileSync(GATE_SRC, GATE);
  const envR = await runAsync(process.execPath, [GATE], {
    cwd: ROOT,
    env: { ...process.env, EXCEPTION_DICT_ROOT: join(SANDBOX, '__decoy_missing__') }
  });
  if (envR.status !== 0) {
    throw new Error(`旧 EXCEPTION_DICT_ROOT 负向失败（应仍按沙箱仓根判绿）：rc=${envR.status}`);
  }
  check(
    '⑧ 旧 EXCEPTION_DICT_ROOT 改根无效（仍按沙箱仓根判绿）',
    envR.status === 0,
    `rc=${envR.status}`
  );
} finally {
  cleanupSandboxesBestEffort(createdDirs, TAG);
}

if (failed) {
  console.error(`[check-exception-type-dict.test] FAIL：${failed} 条用例未通过`);
  process.exit(1);
}
console.log('[check-exception-type-dict.test] OK：全部用例通过');
