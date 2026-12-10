#!/usr/bin/env node
/**
 * check-dispute-vendor-tail 的负向夹具：真树绿 + 三种注入红 + 真树字节零残留。
 */
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import {
  BACKEND_FILE,
  FRONTEND_FILE,
  backendProblems,
  extractFunctionBody,
  frontendProblems
} from './check-dispute-vendor-tail.mjs';

const TAG = '[check-dispute-vendor-tail.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const md5 = (p) => createHash('md5').update(readFileSync(p)).digest('hex');

const backendBefore = md5(BACKEND_FILE);
const frontendBefore = md5(FRONTEND_FILE);
const backend = readFileSync(BACKEND_FILE, 'utf8');
const frontend = readFileSync(FRONTEND_FILE, 'utf8');
assert(backend.length > 1000, '后端源文件读取失败（锚点漂移）');
assert(frontend.length > 1000, '前端源文件读取失败（锚点漂移）');
assert(backendProblems(backend).length === 0, '真实后端必须绿');
assert(frontendProblems(frontend).length === 0, '真实前端必须绿');

const rawInjected = backend.replace(
  'String raw = stripVendorDetail(reason == null ? "" : reason.trim());',
  'String raw = reason == null ? "" : reason.trim();'
);
assert(rawInjected !== backend, '注入锚点 String raw 找不到');
assert(
  backendProblems(rawInjected).some((p) => p.includes('未经 stripVendorDetail')),
  '后端恢复透传 reason 必须红'
);

const anchorInjected = backend.replace(
  'value.indexOf("｜设备原文：")',
  'value.indexOf("__gone__")'
);
assert(anchorInjected !== backend, '注入锚点设备原文字符串找不到');
assert(
  backendProblems(anchorInjected).some((p) => p.includes('锚点')),
  '后端剥离锚点被改掉必须红'
);

const derivedInjected = frontend.replace(
  'stripVendorTail(ticket.consumerReviewDetail)',
  'ticket.consumerReviewDetail'
);
assert(derivedInjected !== frontend, '注入锚点 consumerReviewDetail 找不到');
assert(
  frontendProblems(derivedInjected).some((p) => p.includes('consumerReviewDetail')),
  '前端派生字段绕过剥离必须红'
);

// 2026-12-10：判据从固定 600 字符窗口改为函数体边界后的回归对
// ① 剥离调用被移除 → 仍必须红（证明没把门禁放宽成摆设）
const resolvedInjected = frontend.replace(
  'const reason = stripVendorTail(localizeDisputeReason(ticket.reason));',
  'const reason = localizeDisputeReason(ticket.reason);'
);
assert(resolvedInjected !== frontend, '注入锚点 resolvedConsumerDetail 的 stripVendorTail 找不到');
assert(
  frontendProblems(resolvedInjected).some((p) => p.includes('结案详情 reason 未剥离')),
  '前端结案详情绕过剥离必须红'
);

// ② 函数体加长（注释/分支增长）不得误报——旧 600 字符窗口判据在此必红
const padded = frontend.replace(
  'const reason = stripVendorTail(localizeDisputeReason(ticket.reason));',
  `// ${'x'.repeat(1500)}\n  const reason = stripVendorTail(localizeDisputeReason(ticket.reason));`
);
assert(padded !== frontend, '注入锚点找不到（padding）');
assert(
  frontendProblems(padded).length === 0,
  '函数体加长不得误报——旧 600 字符窗口判据在此会红'
);

// ③ extractFunctionBody 边界：命中 / 未命中 / 不跨函数
const resolvedBody = extractFunctionBody(frontend, 'resolvedConsumerDetail');
assert(
  resolvedBody !== null && resolvedBody.includes('stripVendorTail(localizeDisputeReason'),
  'extractFunctionBody 应取到含剥离调用的函数体'
);
assert(extractFunctionBody(frontend, '__NOT_EXIST__') === null, '不存在的函数应返回 null');

assert(md5(BACKEND_FILE) === backendBefore, '后端真树被写入污染');
assert(md5(FRONTEND_FILE) === frontendBefore, '前端真树被写入污染');
console.log(
  `${TAG} OK：${checks} 项断言全过（真树绿 / 四种注入红 / 函数体加长不误报 / md5 零污染）`
);
