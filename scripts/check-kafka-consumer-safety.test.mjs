#!/usr/bin/env node
/**
 * `check-kafka-consumer-safety.mjs` 的负向用例（S8④ 首条夹具，随 WA-003 DLT 消费者判据改动补齐）。
 *
 *   node scripts/check-kafka-consumer-safety.test.mjs
 */
import { runAsync } from './lib/async-spawn.mjs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  inspectCatches,
  matchPair,
  isTerminalDltListener
} from './check-kafka-consumer-safety.mjs';

const TAG = '[check-kafka-consumer-safety.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// ── 负例：吞异常的 catch 必须被识别为不重抛 ──
const swallowBody = `
  try {
    dispatcher.dispatch(msg);
  } catch (Exception e) {
    log.warn("swallowed {}", e.getMessage());
  }
`;
const swallowResults = inspectCatches(swallowBody);
assert(swallowResults.length === 1, '负例应检出 1 个 catch');
assert(swallowResults[0].ok === false, '吞异常 catch 必须判 ok=false（catch 必重抛判据）');

// ── 正例：重抛 catch 放行 ──
const rethrowBody = `
  try {
    dispatcher.dispatch(msg);
  } catch (Exception e) {
    throw new IllegalStateException("dispatch failed", e);
  }
`;
const rethrowResults = inspectCatches(rethrowBody);
assert(rethrowResults.length === 1 && rethrowResults[0].ok === true, '重抛 catch 必须判 ok=true');

// ── 负例：括号不配对 ──
const broken = 'try { } catch (Exception e) { log.warn("x", e);';
const brokenResults = inspectCatches(broken);
assert(
  brokenResults.length === 1 &&
    brokenResults[0].ok === false &&
    brokenResults[0].reason === '括号不配对',
  '括号不配对必须报 reason'
);

// ── matchPair 基础 ──
assert(matchPair('{ a { b } }', 0) === 10, '花括号配平定位');
assert(matchPair('{ a', 0) === -1, '不配对返回 -1');

// ── 门禁本体 --self-test（自检含判据自证）必须绿：异步 execFile（铁律 43） ──
const _selfTest = await runAsync(
  process.execPath,
  [
    resolve(dirname(fileURLToPath(import.meta.url)), 'check-kafka-consumer-safety.mjs'),
    '--self-test'
  ],
  { cwd: resolve(dirname(fileURLToPath(import.meta.url)), '..') }
);
// 该门禁的 selfCheck 在模块加载时直接执行；直接整跑一次主路径也应绿
const full = await runAsync(
  process.execPath,
  [resolve(dirname(fileURLToPath(import.meta.url)), 'check-kafka-consumer-safety.mjs')],
  { cwd: resolve(dirname(fileURLToPath(import.meta.url)), '..') }
);
assert(full.status === 0, `门禁主路径须绿：${full.stderr || full.stdout}`);

// ── isTerminalDltListener（dev 侧新增判据）：DLT 终态监听=仅 _DLT 主题+告警+error 留痕 ──
const terminalBody =
  'opsAlertDispatcher.sendAfterCommit("T", "t", "d"); log.error("dead letter {}", e);';
assert(
  isTerminalDltListener(['NOTIFY_DISPATCH_REQUEST_DLT'], terminalBody) === true,
  '合法 DLT 终态监听放行'
);
assert(
  isTerminalDltListener(['NOTIFY_DISPATCH_REQUEST'], terminalBody) === false,
  '非 DLT 主题必须判否'
);
assert(
  isTerminalDltListener(['NOTIFY_DISPATCH_REQUEST_DLT'], 'log.info("no alert")') === false,
  '缺告警必须判否'
);
console.log(`${TAG} OK：${checks} 条断言全过`);
