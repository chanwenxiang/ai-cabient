#!/usr/bin/env node
/**
 * check-dispute-video-gate.mjs — DisputeService resolve 路径必须过视频 review gate
 *
 * 背景：DisputeService 有 prepareResolveTicket（运营侧）和 prepareResolveAsMerchant（商户侧）
 * 两个 resolve 前置校验入口。历史上曾出现某个 resolve 分支漏调 validateVideoReviewGate
 * 导致无视频核验就结案的问题。本门禁保证：DisputeService.java 里所有 prepareResolve*
 * / resolve* 方法体内，必须出现 `validateVideoReviewGate` 调用。
 *
 * node scripts/check-dispute-video-gate.mjs
 * node scripts/check-dispute-video-gate.mjs --self-test
 */
import { existsSync, mkdirSync, writeFileSync, rmSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-dispute-video-gate]';

const DISPUTE_FILE = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'java',
  'com',
  'aicabinet',
  'trade',
  'service',
  'DisputeService.java'
);

const REQUIRED_GATE = 'validateVideoReviewGate';

const OPS_EXCEPTION_FILE = join(
  root,
  'services',
  'trade-service',
  'src',
  'main',
  'java',
  'com',
  'aicabinet',
  'trade',
  'service',
  'OpsExceptionService.java'
);

/** 屏蔽注释里的示例代码 */
function maskComments(content) {
  return content
    .replace(/\/\*[\s\S]*?\*\//g, (m) => ' '.repeat(m.length))
    .replace(/\/\/.*$/gm, (m) => ' '.repeat(m.length));
}

/** 简单方法体配对：Java 里跳过注释/字符串后，{ 和 } 计数找方法边界 */
function findMethodBodies(content, methodNamePattern = /prepareResolve\w+/) {
  const out = [];
  const masked = maskComments(content);

  // 默认只抓 prepareResolve 前缀的 public 方法（入口层）
  // private 的 resolve/doResolve 是内部分发，不需要直接过 gate
  const METHOD_SIG_RE = new RegExp(
    `^\\s*public\\s+(?:static\\s+)?(?:void|[A-Za-z0-9_<>\\[\\],\\s]+)\\s+(${methodNamePattern.source})\\s*\\(`,
    'gm'
  );
  for (const m of masked.matchAll(METHOD_SIG_RE)) {
    const name = m[1];
    const methodStart = m.index;

    // 从方法签名的 { 开始找配对 }
    let braceStart = masked.indexOf('{', m.index);
    if (braceStart === -1) continue;

    let depth = 0;
    let i = braceStart;
    let braceEnd = -1;
    while (i < masked.length) {
      if (masked[i] === '{') depth++;
      else if (masked[i] === '}') {
        depth--;
        if (depth === 0) {
          braceEnd = i;
          break;
        }
      }
      i++;
    }

    if (braceEnd === -1) continue;

    const bodyStart = braceStart;
    const bodyEnd = braceEnd + 1;
    // 🔴 必须取 mask 后的方法体：原实现用 `content.slice`（含注释）⇒ 只要注释里写了
    // `validateVideoReviewGate` 就算过闸，注释即豁免（2026-12-11 审阅）。mask 用等长空格占位，
    // 切片下标与原文一致。
    const body = masked.slice(bodyStart, bodyEnd);
    const bodyLineStart = content.slice(0, methodStart).split('\n').length;

    out.push({ name, body, bodyLineStart });
  }

  return out;
}

function checkDisputeService(filePath) {
  if (!existsSync(filePath)) {
    return { missing: true };
  }

  const content = readFileSync(filePath, 'utf-8');
  const methods = findMethodBodies(content);

  const failures = [];
  for (const m of methods) {
    if (!m.body.includes(REQUIRED_GATE)) {
      failures.push({
        method: m.name,
        line: m.bodyLineStart,
        msg: `方法体内未调用 ${REQUIRED_GATE} — resolve 必须过视频 review gate`
      });
    }
  }

  return { missing: false, methods, failures };
}

function checkOpsExceptionService(filePath) {
  if (!existsSync(filePath)) {
    return { missing: true };
  }

  const content = readFileSync(filePath, 'utf-8');
  const methods = findMethodBodies(content, /manualResolve/);

  const failures = [];
  if (methods.length === 0) {
    failures.push({
      method: 'manualResolve',
      line: 1,
      msg: `未找到 public manualResolve 方法 — 异常中心人工处置入口必须过 ${REQUIRED_GATE}`
    });
  }
  for (const m of methods) {
    if (!m.body.includes(REQUIRED_GATE)) {
      failures.push({
        method: m.name,
        line: m.bodyLineStart,
        msg: `方法体内未调用 ${REQUIRED_GATE} — 异常中心人工处置不得绕过录像核验闸`
      });
    }
  }

  return { missing: false, methods, failures };
}

function run() {
  const result = checkDisputeService(DISPUTE_FILE);

  if (result.missing) {
    console.error(`${TAG} FAIL：DisputeService.java 未找到`);
    process.exit(1);
  }

  console.log(`${TAG} 扫描 ${result.methods.length} 个 resolve 方法`);

  if (result.failures.length > 0) {
    console.error(`${TAG} FAIL：${result.failures.length} 个 resolve 方法未过视频 gate：`);
    for (const f of result.failures) {
      console.error(`  - ${f.method} (L${f.line}) — ${f.msg}`);
    }
    process.exit(1);
  }

  const opsResult = checkOpsExceptionService(OPS_EXCEPTION_FILE);
  if (opsResult.missing) {
    console.error(`${TAG} FAIL：OpsExceptionService.java 未找到`);
    process.exit(1);
  }
  console.log(`${TAG} 扫描 ${opsResult.methods.length} 个异常中心人工处置方法`);
  if (opsResult.failures.length > 0) {
    console.error(
      `${TAG} FAIL：${opsResult.failures.length} 个异常中心人工处置入口未过视频 gate：`
    );
    for (const f of opsResult.failures) {
      console.error(`  - ${f.method} (L${f.line}) — ${f.msg}`);
    }
    process.exit(1);
  }

  console.log(
    `${TAG} OK：${result.methods.length} 个 resolve 方法与 ${opsResult.methods.length} 个异常中心人工处置方法都过了 ${REQUIRED_GATE}`
  );
}

// -- Self-Test -------------------------------------------------------------
function selfTest() {
  console.log(`${TAG} 自检开始…`);
  const tmpDir = join(root, '.tmp', 'selftest-dispute-gate');
  mkdirSync(tmpDir, { recursive: true });

  const fixtures = [
    [
      'DisputeServiceBad.java',
      [
        'public class DisputeService {',
        '  public void prepareResolveTicket(Session session, ResolveRequest req) {',
        '    // 直接 resolve，跳过视频 gate',
        '    doResolveTicket(session, req);',
        '  }',
        '}'
      ].join('\n'),
      1,
      'prepareResolveTicket 未调 validateVideoReviewGate → FAIL'
    ],
    [
      'DisputeServiceGood.java',
      [
        'public class DisputeService {',
        '  public void prepareResolveTicket(Session session, ResolveRequest req) {',
        '    validateVideoReviewGate(session, req);',
        '    doResolveTicket(session, req);',
        '  }',
        '  public void prepareResolveAsMerchant(Session session, ResolveRequest req) {',
        '    validateVideoReviewGate(session, req);',
        '    doResolveAsMerchant(session, req);',
        '  }',
        '}'
      ].join('\n'),
      0,
      '两个 resolve 方法都调了 validateVideoReviewGate → PASS'
    ]
  ];

  let pass = 0,
    fail = 0;
  for (const [path, content, expectFailures, desc] of fixtures) {
    const f = join(tmpDir, path);
    writeFileSync(f, content);
    const result = checkDisputeService(f);
    const got = result.failures?.length ?? 0;
    if (got === expectFailures) {
      console.log(`  ✓ ${path}: ${desc}`);
      pass++;
    } else {
      console.error(`  ✗ ${path}: ${desc} — expected ${expectFailures} failures, got ${got}`);
      if (result.failures)
        for (const fr of result.failures) console.error(`    → ${fr.method}: ${fr.msg}`);
      fail++;
    }
  }

  try {
    rmSync(tmpDir, { recursive: true, force: true });
  } catch {}
  console.log(`${TAG} 自检结束：${pass}/${pass + fail} 通过`);
  process.exit(fail === 0 ? 0 : 1);
}

// 仅在直接执行时跑主链：被夹具 import 时不得顺手扫全树
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.includes('--self-test') || process.argv.includes('--selftest')) {
    selfTest();
  } else {
    run();
  }
}

export {
  run as checkDisputeVideoGate,
  checkDisputeService,
  checkOpsExceptionService,
  REQUIRED_GATE
};
