#!/usr/bin/env node
/**
 * 门禁：购物态底部动作条——单行平分形态。
 *
 * 2026-11-27 #54：两行结构（第一行购物车、第二行状态+主次按钮）。
 * 2026-12-08 用户拍板（覆盖 #54）：刷新/求助按钮删除（轮询自动刷新兜底、
 * 帮助在订单页/客服），关门提示与购物车合并单行（.shopping-single-row）。
 * 判据含反向钉死：删除的按钮与遗留选择器不得回加。
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const CART_BAR_FILE = join(ROOT, 'clients/consumer-mp/src/components/HomeCartBar.vue');
const TAG = '[check-shopping-action-bar]';

export function actionBarProblems(raw) {
  const src = raw.replace(/<!--[\s\S]*?-->/g, '').replace(/\/\*[\s\S]*?\*\//g, '');
  const block = (selector) => new RegExp(`\\${selector}\\s*\\{([^}]*)\\}`).exec(src);
  const problems = [];
  const shopping = block('.cart-bar--shopping');
  const singleRow = block('.shopping-single-row');
  const mainAction = block('.cart-shop-main');
  if (!shopping || !/flex-direction:\s*column/.test(shopping[1])) {
    problems.push('购物态必须按行分层（.cart-bar--shopping 使用 flex-direction: column）');
  }
  if (!src.includes('class="shopping-main-row"') || !src.includes('class="door-status"')) {
    problems.push('缺少购物车主行或独立状态区，不能把状态 chip 与按钮混排');
  }
  // 2026-12-08 用户拍板 + CB-097 竞品对标：live-cart 生产方未接（恒 ¥0.00 死显示），
  // live 购物态隐藏购物车段只留居中状态条；刷新/求助按钮同批删除（轮询兜底）。
  // 反向判据钉死：按钮与遗留选择器不得回加；live 购物车必须受 mockEnabled 闸。
  if (!src.includes('v-if="!mockEnabled"')) {
    problems.push(
      'live 购物车段必须受 mockEnabled 闸（v-if="!mockEnabled"）——live-cart 生产方未接前不得对消费者展示'
    );
  }
  if (!src.includes('door-status--standalone')) {
    problems.push('live 态必须使用居中独立状态条（door-status--standalone）');
  }
  if (!singleRow || !/justify-content:\s*space-between/.test(singleRow[1])) {
    problems.push('mock 购物态必须单行平分（.shopping-single-row 使用 space-between）');
  }
  if (!src.includes('请关门')) problems.push('缺少关门状态文案「请关门」');
  for (const label of ['刷新状态', '未出账单？']) {
    if (src.includes(label)) problems.push(`「${label}」按钮已按用户拍板删除——不得回加`);
  }
  for (const legacy of ['.door-action-buttons', '.live-door-actions', '.shopping-guidance']) {
    if (src.includes(legacy)) problems.push(`遗留选择器 ${legacy} 已废弃——须彻底移除`);
  }
  if (!mainAction || !/min-height:\s*88rpx/.test(mainAction[1])) {
    problems.push('购物车主操作热区必须显式 min-height: 88rpx（mock 演示流程）');
  }
  if (/text-decoration:\s*underline/.test(src)) {
    problems.push('次操作使用按钮而非下划线文字链，避免与状态文案混排');
  }
  if (!src.includes('role="status"') || !src.includes('aria-live="polite"')) {
    problems.push('关门状态必须提供读屏 live-region');
  }
  if (!src.includes('aria-label="查看购物车"')) {
    problems.push('购物车入口缺少明确 a11y 名称');
  }
  const style = src.match(/<style scoped>[\s\S]*?<\/style>/)?.[0] || '';
  if (/#[0-9a-fA-F]{3,8}\b|rgba?\(/i.test(style)) {
    problems.push('HomeCartBar 样式必须全部使用项目令牌，禁止新增裸色值');
  }
  return problems;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const problems = actionBarProblems(readFileSync(CART_BAR_FILE, 'utf8'));
  if (problems.length) {
    console.error(`${TAG} FAIL:`);
    for (const p of problems) console.error(`  - ${p}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：live 状态条居中/购物车受闸、按钮已删（反向钉死）、88rpx 热区与 a11y 齐备`
  );
}
