#!/usr/bin/env node
/**
 * 门禁：消费者争议文案不得泄漏「｜设备原文：」运维尾巴。
 *
 * 成因（2026-11-20 订单页真机截图）：后端 DisputeConsumerCopy.reviewCopy 直接把
 * ticket.reason 塞进 consumerReviewDetail，而 reason 含将邑上报的 classesVersion 等调试值；
 * C 端 dispute-copy.ts 只对 fallback 分支剥离，派生字段分支原样透传 ⇒ 顾客看到设备原文。
 *
 * 双端判据：后端派生前剥 + 前端派生字段再剥一道（传输层不可信），且完整 reason 仍保留在 DTO。
 * 用法：node scripts/check-dispute-vendor-tail.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const BACKEND_FILE = join(
  ROOT,
  'services/common/common-core/src/main/java/com/aicabinet/common/util/DisputeConsumerCopy.java'
);
export const FRONTEND_FILE = join(ROOT, 'clients/consumer-mp/src/utils/dispute-copy.ts');

/** 等长空格替换注释，保行号；本仓所有静态门禁统一口径。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    if (src.startsWith('//', i)) {
      while (i < src.length && src[i] !== '\n') {
        out += ' ';
        i++;
      }
    } else if (src.startsWith('/*', i)) {
      out += '  ';
      i += 2;
      while (i < src.length && !src.startsWith('*/', i)) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) {
        out += '  ';
        i += 2;
      }
    } else {
      out += src[i];
      i++;
    }
  }
  return out;
}

export function backendProblems(source) {
  const src = maskComments(source);
  const problems = [];
  if (!/String\s+raw\s*=\s*stripVendorDetail\s*\(/.test(src)) {
    problems.push('后端 reviewCopy 的 raw 未经 stripVendorDetail 直接派生消费者文案');
  }
  if (!/stripVendorDetail\s*\([^)]*\)\s*\{[\s\S]*?｜设备原文：/.test(src)) {
    problems.push('后端 stripVendorDetail 实现丢失「｜设备原文：」锚点');
  }
  if (!/resolvedDetail\s*\(\s*raw\s*,/.test(src)) {
    problems.push('后端结案详情未复用已剥离的 raw');
  }
  return problems;
}

/**
 * 提取具名函数的方法体（花括号配平，含签名行）。
 *
 * 🔴 2026-12-10：旧判据用**固定字符窗口** `resolvedConsumerDetail[\s\S]{0,600}?stripVendorTail`，
 * 而窗口长度是魔法数字——函数体加注释/加分支就会把距离撑破而误报。实测：同文件只是删了一支
 * 不可达死代码并补两行中文注释（maskComments 仍占字符），距离从 588 涨到 649 就被判
 * 「前端结案详情 reason 未剥离设备原文」，而剥离调用一字未动。
 *
 * 改为按**函数体边界**判定：同一函数内多远都算命中，跨到下一个函数才算漏。
 * 注释已由 maskComments 换成等长空格，括号配平不受影响。
 *
 * @param {string} src 已 maskComments 的源码
 * @param {string} name 函数名
 * @returns {string|null} 函数体（含签名）；找不到声明返回 null
 */
export function extractFunctionBody(src, name) {
  const decl = new RegExp(`function\\s+${name}\\s*\\(`);
  const m = decl.exec(src);
  if (!m) return null;
  const open = src.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  for (let j = open; j < src.length; j++) {
    if (src[j] === '{') depth += 1;
    else if (src[j] === '}') {
      depth -= 1;
      if (depth === 0) return src.slice(m.index, j + 1);
    }
  }
  // 未配平（源码语法错）→ 取到末尾，由门禁其余判据兜底，不静默放行
  return src.slice(m.index);
}

export function frontendProblems(source) {
  const src = maskComments(source);
  const problems = [];
  if (!/function\s+stripVendorTail[\s\S]{0,240}?｜设备原文：/.test(src)) {
    problems.push('前端 stripVendorTail 实现丢失「｜设备原文：」锚点');
  }
  if (!/stripVendorTail\s*\(\s*ticket\.consumerReviewDetail\s*\)/.test(src)) {
    problems.push('前端派生字段 consumerReviewDetail 未过 stripVendorTail');
  }
  if (!/stripVendorTail\s*\(\s*ticket\.consumerReviewTitle\s*\)/.test(src)) {
    problems.push('前端派生字段 consumerReviewTitle 未过 stripVendorTail');
  }
  if (!/localizeConsumerDisputeReason[\s\S]{0,240}?stripVendorTail\s*\(/.test(src)) {
    problems.push('前端 localizeConsumerDisputeReason 未剥离设备原文');
  }
  const resolvedBody = extractFunctionBody(src, 'resolvedConsumerDetail');
  if (
    !resolvedBody ||
    !/stripVendorTail\s*\(\s*localizeDisputeReason\s*\(/.test(resolvedBody)
  ) {
    problems.push('前端结案详情 reason 未剥离设备原文');
  }
  return problems;
}

export function run() {
  const problems = [
    ...backendProblems(readFileSync(BACKEND_FILE, 'utf8')).map((p) => `backend: ${p}`),
    ...frontendProblems(readFileSync(FRONTEND_FILE, 'utf8')).map((p) => `frontend: ${p}`)
  ];
  if (problems.length) {
    console.error('[check-dispute-vendor-tail] FAIL:\n' + problems.join('\n'));
    process.exit(1);
  }
  console.log('[check-dispute-vendor-tail] OK：双端消费者文案均剥设备原文，完整 reason 仍留源数据');
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  run();
}
