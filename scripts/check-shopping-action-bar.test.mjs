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

// 1) 单行容器被破坏（space-between 移除）
const noSplit = real.replace(
  '.shopping-single-row {\n  display: flex;\n  align-items: center;\n  justify-content: space-between;',
  '.shopping-single-row {\n  display: flex;\n  align-items: center;'
);
assert(noSplit !== real, '注入锚点 shopping-single-row space-between 找不到');
assert(
  actionBarProblems(noSplit).some((p) => p.includes('单行平分')),
  '拆掉单行平分必须红'
);

// 2) 已删按钮回加（反向判据）
const regressed = real.replace(
  '<text class="door-status-title">请关门</text>',
  '<text class="door-status-title">请关门</text><button class="cart-help-btn">刷新状态</button>'
);
assert(regressed !== real, '注入锚点「请关门」文案找不到');
assert(
  actionBarProblems(regressed).some((p) => p.includes('刷新状态')),
  '回加已删按钮必须红'
);

// 3) 遗留选择器回加
const legacy = real.replace(
  '.shopping-single-row {',
  '.live-door-actions {}\n.shopping-single-row {'
);
assert(legacy !== real, '注入锚点 .shopping-single-row 找不到');
assert(
  actionBarProblems(legacy).some((p) => p.includes('遗留选择器')),
  '回加遗留选择器必须红'
);

// 4) 主操作热区缩小
const smallHit = real.replace(
  '.cart-shop-main {\n  flex: 1;\n  min-width: 88rpx;\n  min-height: 88rpx;',
  '.cart-shop-main {\n  flex: 1;\n  min-width: 88rpx;\n  min-height: 64rpx;'
);
assert(smallHit !== real, '注入锚点 88rpx 热区找不到');
assert(
  actionBarProblems(smallHit).some((p) => p.includes('88rpx')),
  '缩小主操作热区必须红'
);

// 5) 购物态分层破坏
const flat = real.replace('flex-direction: column;', 'flex-direction: row;');
assert(flat !== real, '注入锚点购物态分层找不到');
assert(
  actionBarProblems(flat).some((p) => p.includes('flex-direction: column')),
  '把购物车与状态重新混排必须红'
);

// 6) a11y live-region 被删
const noA11y = real.replace('role="status" aria-live="polite"', '');
assert(noA11y !== real, '注入锚点 role=status 找不到');
assert(
  actionBarProblems(noA11y).some((p) => p.includes('live-region')),
  '删除读屏 live-region 必须红'
);

// 7) 裸色值新增
const nakedColor = real.replace('color: var(--text-primary);', 'color: #115e59;');
assert(nakedColor !== real, '注入锚点令牌色找不到');
assert(
  actionBarProblems(nakedColor).some((p) => p.includes('令牌')),
  '新增裸色值必须红'
);

console.log(`${TAG} OK：${checks} 项断言全过（真树绿 / 七种注入红）`);
