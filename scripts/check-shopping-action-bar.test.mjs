#!/usr/bin/env node
/**
 * `check-shopping-action-bar.mjs` 的负向夹具。
 *
 * 2026-12-08 用户拍板形态：单行平分（关门提示+购物车）、刷新/求助按钮删除。
 * 每个断言 = 注入一个违规变体必须红；真实仓面必须绿（正负双向验证）。
 *
 *   node scripts/check-shopping-action-bar.test.mjs
 */
import { readFileSync } from 'node:fs';
import { CART_BAR_FILE, actionBarProblems } from './check-shopping-action-bar.mjs';

const TAG = '[check-shopping-action-bar.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const real = readFileSync(CART_BAR_FILE, 'utf8');
assert(real.length > 2000, '真实 HomeCartBar.vue 读取失败（锚点漂移）');
assert(actionBarProblems(real).length === 0, '真实仓面必须绿');

// 1) live 购物车闸被拆除（mockEnabled 条件移除）
const noGate = real.replace(
  'v-if="!mockEnabled"\n        class="door-status door-status--standalone"',
  'class="door-status door-status--standalone"'
);
assert(noGate !== real, '注入锚点 v-if="!mockEnabled" 找不到');
assert(
  actionBarProblems(noGate).some((p) => p.includes('mockEnabled 闸')),
  'live 购物车闸被拆必须红'
);

// 2) 居中状态条类被删（模板与样式段全部替换，防 replace 单次只换第一处）
const noStandalone = real.replaceAll('door-status--standalone', 'door-status-x');
assert(noStandalone !== real, '注入锚点 door-status--standalone 找不到');
assert(
  actionBarProblems(noStandalone).some((p) => p.includes('door-status--standalone')),
  '删除居中状态条必须红'
);

// 3) 已删按钮回加（反向判据）
const regressed = real.replace(
  '<text class="door-status-title">请关门</text>',
  '<text class="door-status-title">请关门</text><button class="cart-help-btn">刷新状态</button>'
);
assert(regressed !== real, '注入锚点「请关门」文案找不到');
assert(
  actionBarProblems(regressed).some((p) => p.includes('刷新状态')),
  '回加已删按钮必须红'
);

// 4) 遗留选择器回加
const legacy = real.replace(
  '.shopping-single-row {',
  '.live-door-actions {}\n.shopping-single-row {'
);
assert(legacy !== real, '注入锚点 .shopping-single-row 找不到');
assert(
  actionBarProblems(legacy).some((p) => p.includes('遗留选择器')),
  '回加遗留选择器必须红'
);

// 5) 主操作热区缩小
const smallHit = real.replace(
  '.cart-shop-main {\n  flex: 1;\n  min-width: 88rpx;\n  min-height: 88rpx;',
  '.cart-shop-main {\n  flex: 1;\n  min-width: 88rpx;\n  min-height: 64rpx;'
);
assert(smallHit !== real, '注入锚点 88rpx 热区找不到');
assert(
  actionBarProblems(smallHit).some((p) => p.includes('88rpx')),
  '缩小主操作热区必须红'
);

// 6) 购物态分层破坏
const flat = real.replace('flex-direction: column;', 'flex-direction: row;');
assert(flat !== real, '注入锚点购物态分层找不到');
assert(
  actionBarProblems(flat).some((p) => p.includes('flex-direction: column')),
  '把购物车与状态重新混排必须红'
);

// 7) a11y live-region 被删（属性跨行与同行两种形态都覆盖）
const noA11y = real.replaceAll('role="status"', '').replaceAll('aria-live="polite"', '');
assert(noA11y !== real, '注入锚点 role=status 找不到');
assert(
  actionBarProblems(noA11y).some((p) => p.includes('live-region')),
  '删除读屏 live-region 必须红'
);

// 8) 裸色值新增
const nakedColor = real.replace('color: var(--text-primary);', 'color: #115e59;');
assert(nakedColor !== real, '注入锚点令牌色找不到');
assert(
  actionBarProblems(nakedColor).some((p) => p.includes('令牌')),
  '新增裸色值必须红'
);

console.log(`${TAG} OK：${checks} 项断言全过（真树绿 / 八种注入红）`);
