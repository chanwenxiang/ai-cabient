/**
 * 自测：`check-channel-terminal-coverage` 必须**会红**（渠道终态在处理文件里根本没有分支证据）
 * 且**不假红**（注释里出现的终态不算证据；非终态缺显式跳过只提示）。
 * Run: node scripts/check-channel-terminal-coverage.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import {
  hasSkipEvidence,
  hasTerminalEvidence,
  judge,
  maskJavaComments
} from './check-channel-terminal-coverage.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-channel-terminal-coverage.test]';

let failures = 0;
function check(name, cond, extra = '') {
  if (cond) {
    console.log(`  ok   ${name}`);
  } else {
    failures++;
    console.error(`  RED  ${name}${extra ? ` —— ${extra}` : ''}`);
  }
}

const okSrc = `package demo;
public class Reconciler {
    public void advance(String status) {
        if (status.isBlank() || "PROCESSING".equalsIgnoreCase(status)) {
            return;
        }
        if ("SUCCESS".equalsIgnoreCase(status)) {
            confirm();
        } else if ("ABNORMAL".equalsIgnoreCase(status)) {
            fail();
        } else if ("CLOSED".equalsIgnoreCase(status)) {
            fail();
        }
    }
}`;

const missingClosedSrc = `package demo;
public class Reconciler {
    public void advance(String status) {
        if ("PROCESSING".equalsIgnoreCase(status)) {
            return;
        }
        if ("SUCCESS".equalsIgnoreCase(status)) {
            confirm();
        } else if ("ABNORMAL".equalsIgnoreCase(status)) {
            fail();
        } else {
            // 兜底：CLOSED 落这里 ⇒ 永久悬挂
        }
    }
}`;

const commentOnlySrc = `package demo;
public class Reconciler {
    // 历史：曾经只处理 SUCCESS / ABNORMAL；CLOSED 落进兜底 else（MA-617）
    /* TODO: 补 CLOSED 与 "CLOSED".equalsIgnoreCase(status) 分支 */
    public void advance(String status) {
        if ("SUCCESS".equalsIgnoreCase(status)) {
            confirm();
        } else if ("ABNORMAL".equalsIgnoreCase(status)) {
            fail();
        }
    }
}`;

const reader = (map) => (file) =>
  Object.prototype.hasOwnProperty.call(map, file) ? map[file] : null;

// ── ① 绿：终态齐全 ────────────────────────────────────────────────────────
{
  const cases = [
    {
      channel: 'WECHAT_REFUND',
      field: 'status',
      terminals: ['SUCCESS', 'CLOSED', 'ABNORMAL'],
      nonTerminals: ['PROCESSING'],
      file: 'demo/Reconciler.java'
    }
  ];
  const r = judge(cases, reader({ 'demo/Reconciler.java': okSrc }));
  check(
    '绿：终态齐全 + 非终态显式 continue ⇒ 无违规无提示',
    r.problems.length === 0 && r.hints.length === 0,
    JSON.stringify(r)
  );
  check('绿：实扫计数 = 1', r.checked === 1);
}

// ── ② 红：缺终态必须点名 ──────────────────────────────────────────────────
{
  const cases = [
    {
      channel: 'WECHAT_REFUND',
      field: 'status',
      terminals: ['SUCCESS', 'CLOSED', 'ABNORMAL'],
      nonTerminals: ['PROCESSING'],
      file: 'demo/Reconciler.java'
    }
  ];
  const r = judge(cases, reader({ 'demo/Reconciler.java': missingClosedSrc }));
  check('红：缺 CLOSED 分支证据必须判红', r.problems.length === 1, JSON.stringify(r));
  check('红：点名缺的是 CLOSED', /CLOSED/.test(r.problems[0] || ''), r.problems[0]);
  check(
    '红：SUCCESS / ABNORMAL 有证据不该被点名',
    !/SUCCESS、|ABNORMAL、/.test(r.problems[0] || ''),
    r.problems[0]
  );
}

// ── ③ 注释里的终态不算证据 ────────────────────────────────────────────────
{
  const masked = maskJavaComments(commentOnlySrc);
  check('剥注释：注释里的 "CLOSED".equalsIgnoreCase 被涂掉', !/"CLOSED"/.test(masked));
  check('剥注释：字符串字面量保留', /"SUCCESS"/.test(masked));
  const r = judge(
    [
      {
        channel: 'WECHAT_REFUND',
        field: 'status',
        terminals: ['SUCCESS', 'CLOSED', 'ABNORMAL'],
        nonTerminals: [],
        file: 'demo/Reconciler.java'
      }
    ],
    reader({ 'demo/Reconciler.java': commentOnlySrc })
  );
  check(
    '红：只在注释里出现的终态不算证据',
    r.problems.length === 1 && /CLOSED/.test(r.problems[0]),
    JSON.stringify(r)
  );
}

// ── ④ 登记表卫生：文件不存在 / 自相矛盾 / 结构缺字段 ──────────────────────
{
  const r = judge(
    [
      {
        channel: 'WECHAT_REFUND',
        field: 'status',
        terminals: ['SUCCESS'],
        nonTerminals: [],
        file: 'demo/Nope.java'
      }
    ],
    reader({})
  );
  check(
    '漂移：登记的 file 读不到 ⇒ 红（fail-closed）',
    r.problems.length === 1 && /读不到/.test(r.problems[0]),
    JSON.stringify(r)
  );
}
{
  const r = judge(
    [
      {
        channel: 'X',
        field: 'status',
        terminals: ['SUCCESS', 'CLOSED'],
        nonTerminals: ['CLOSED'],
        file: 'demo/Reconciler.java'
      }
    ],
    reader({ 'demo/Reconciler.java': okSrc })
  );
  check(
    '自相矛盾：terminals 与 nonTerminals 有交集 ⇒ 红',
    r.problems.length === 1 && /自相矛盾/.test(r.problems[0]),
    JSON.stringify(r)
  );
}
{
  const r = judge(
    [{ channel: 'X', field: 'status', terminals: [], file: 'demo/Reconciler.java' }],
    reader({})
  );
  check('结构：terminals 为空数组 ⇒ 红', r.problems.length === 1, JSON.stringify(r));
  const empty = judge([], reader({}));
  check('结构：cases 为空 ⇒ 红（扫描面塌了）', empty.problems.length === 1 && empty.checked === 0);
}

// ── ⑤ 非终态缺显式跳过：只提示不判红 ─────────────────────────────────────
{
  const src = `public class R {
    void a(String status) {
        if ("SUCCESS".equals(status)) { ok(); }
        if ("CLOSED".equals(status)) { ok(); }
        if ("ABNORMAL".equals(status)) { ok(); }
        log.info("status={}", status);
    }
}`;
  const r = judge(
    [
      {
        channel: 'X',
        field: 'status',
        terminals: ['SUCCESS', 'CLOSED', 'ABNORMAL'],
        nonTerminals: ['PROCESSING'],
        file: 'demo/R.java'
      }
    ],
    reader({ 'demo/R.java': src })
  );
  check(
    '提示：非终态无跳过证据 ⇒ 只提示不判红',
    r.problems.length === 0 && r.hints.length === 1,
    JSON.stringify(r)
  );
  check(
    '提示：hasSkipEvidence 对无 continue/return 的源码返回 false',
    !hasSkipEvidence(maskJavaComments(src), 'PROCESSING')
  );
  check(
    '证据：常量引用后跟 equals 也算（TRADE_SUCCESS.equals）',
    hasTerminalEvidence('if (TRADE_SUCCESS.equals(s)) {}', 'TRADE_SUCCESS')
  );
}

// ── ⑥ 真实登记表 × 真实源码：当前树必须绿 ────────────────────────────────
{
  const registryPath = join(ROOT, 'scripts', 'channel-terminal-states.json');
  check('登记表存在', existsSync(registryPath));
  const registry = JSON.parse(readFileSync(registryPath, 'utf8'));
  const r = judge(registry.cases, (file) => {
    const abs = resolve(ROOT, file);
    return existsSync(abs) ? readFileSync(abs, 'utf8') : null;
  });
  check('真实树绿：登记的每个 case 终态证据齐全', r.problems.length === 0, r.problems.join(' | '));
  check(
    '真实树：实扫文件数 = 登记 case 数',
    r.checked === registry.cases.length,
    `${r.checked}/${registry.cases.length}`
  );
}

// ── ⑦ 门禁 CLI 在当前树必须绿 ────────────────────────────────────────────
{
  const r = await runAsync(
    process.execPath,
    [join(ROOT, 'scripts/check-channel-terminal-coverage.mjs')],
    {
      cwd: ROOT
    }
  );
  check(
    'CLI：当前树 rc=0',
    r.status === 0,
    `rc=${r.status} ${(r.stderr || r.stdout || '').slice(0, 300)}`
  );
}

if (failures) {
  console.error(`${TAG} RED：${failures} 条断言失败`);
  process.exit(1);
}
console.log(`${TAG} OK：绿/红/注释遮蔽/登记表卫生/提示不判红/真实树全部按预期`);
