#!/usr/bin/env node
/**
 * 清理支付宝端小程序产物里「微信专属、支付宝端不引用」的静态资源，减包体。
 *
 * 背景（2026-12-10 消费者端审查收口）：
 *   `src/static/payscore/` 下三个 logo 仅被 `pay-score-tag.vue` 的 `#ifdef MP-WEIXIN`
 *   块引用——微信端必须保留，支付宝端通过条件编译渲染空、产物代码零引用。但 uni-app
 *   默认把 `src/static/` 全量拷贝到各端产物，导致支付宝包里仍带着这三个 logo（≈13.7KB）。
 *   本脚本在支付宝构建链末尾删除它们；**源文件不动**（微信端仍要）。
 *
 * 幂等：目标不存在即跳过，不报错。
 *
 * 新增排除项前，必须先 grep 对应端产物代码确认该资源路径零引用（删了不 404）。
 * 2026-12-22 审查 F-13 核查：menu/* 两端共用、bg-* / icon-cart / tab/* 首页与底栏共用，
 * 仅 static/payscore 为微信专属引用。
 * 2026-12-28 mp-alipay 差异面审查：static/share-card.jpg 已是双端共用——首页与活动页
 * 的 onShareAppMessage 在支付宝端同样返回该图作分享兜底图，删掉会让支付宝分享卡图 404/
 * 回落默认图，故不得再列入排除项（check-alipay-mp-wiring 有判据钉住）。
 *
 * 用法：node scripts/clean-alipay-mp-static-excludes.mjs <distDir>
 *   distDir 形如 `dist/build/mp-alipay`（相对当前包目录）。
 */
import { existsSync, rmSync, statSync } from 'node:fs';
import { basename, join, resolve, sep } from 'node:path';

const TAG = '[clean-alipay-mp-static-excludes]';
const distDir = process.argv[2];

if (!distDir) {
  console.error(`${TAG} 用法：node scripts/clean-alipay-mp-static-excludes.mjs <distDir>`);
  process.exit(2);
}

const root = resolve(process.cwd(), distDir);
// 本脚本会递归删除：只允许支付宝产物目录。传错 dist/build/mp-weixin 会删微信端
// payscore，传 src 路径会删源文件——两者都必须在删除前拒绝。
if (basename(root) !== 'mp-alipay' || !root.split(sep).includes('dist')) {
  console.error(`${TAG} 拒绝清理非支付宝产物目录：${root}（须为 dist/**/mp-alipay）`);
  process.exit(2);
}

// 只列「支付宝端确定不引用」的微信专属资源。新增项需先验证产物代码零引用。
// share-card.jpg 双端分享共用（见文件头 2026-12-28 说明），严禁加入本表。
const EXCLUDES = ['static/payscore'];

let removed = 0;
for (const rel of EXCLUDES) {
  const target = join(root, rel);
  if (existsSync(target)) {
    const isDir = statSync(target).isDirectory();
    rmSync(target, { recursive: true, force: true });
    removed++;
    console.log(`${TAG} removed ${rel} (${isDir ? 'dir' : 'file'})`);
  }
}
if (removed === 0) {
  console.log(`${TAG} nothing to remove under ${root}（已干净或无产物）`);
}
