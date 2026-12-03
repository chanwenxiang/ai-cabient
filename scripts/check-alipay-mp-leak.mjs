#!/usr/bin/env node
/**
 * 门禁：消费者**支付宝小程序编译产物**（mp-alipay）不得泄漏微信品牌/竞品字样。
 *
 * 背景（2026-12-03）：consumer-mp 是 uni-app 一套代码多端编译，微信与支付宝共享同一
 * 源码。历史决策「不做支付宝小程序」留下的死文案 + 多处 `#ifdef MP-WEIXIN` 分流遗漏，
 * 导致支付宝编译产物里残留「微信/支付分/服务号/不做支付宝」字样——支付宝机审会扫
 * app.json 标题与页面模板（axml），这类竞品字样的暴露是**审核驳回红线**。
 *
 * 为什么扫**产物**而非源码：源码里 `#ifdef MP-WEIXIN` / `#ifndef MP-ALIPAY` 包裹的
 * 微信端专属文案是合法的（微信端要用），从源码判「支付宝端泄漏」必须理解条件编译语义，
 * 极易误报。而 mp-alipay 编译产物的 `.axml`（页面模板）与 `app.json`（标题）就是
 * **支付宝端最终会展示/被机审扫描的内容**，直接扫产物零误报、零漏报。
 *
 * 为什么只扫 .axml + app.json，不扫 .js：.js 里的「微信」几乎全是三元/if 分支的
 * **死字符串**（如 `isMpAlipay ? 支付宝文案 : 微信文案`，微信文案在支付宝端运行时永不
 * 执行），机审基于页面截图/标题扫描，不扫 .js 文本；全清会破坏双端代码。故只钉
 * 「用户可见/机审可见」的 .axml 模板与 app.json 标题。
 *
 * 判据：
 *   1. .axml 里出现「微信 | 支付分 | 服务号」——支付宝端模板泄漏微信竞品字样；
 *   2. app.json 的 navigationBarTitleText / 页面标题出现同样字样——机审标题扫描；
 *   3. 「不做支付宝」——历史死文案回归（2026-12-03 已修为「暂未开放」）。
 *   4. 防空扫：有产物但扫描到的 .axml 数 < 8 ⇒ 红（产物被清空/路径改错时静默绿 = 假死）。
 *
 * 用法：
 *   node scripts/check-alipay-mp-leak.mjs
 *     - 无产物（CI 干净检出，不构建小程序）：跳过并 exit 0（对齐 check-mp-release-bundle
 *       的「聚合链无产物就跳过」——CI 不构建，硬红会把「没产物」误报成「有泄漏」）；
 *     - 有产物：逐 .axml + app.json 判红。
 *   node scripts/check-alipay-mp-leak.mjs <distDir>
 *     - 显式传产物路径：目录缺失即红（构建脚本内联调用，严格档）。
 *
 * 负向验证：scripts/devops/verify-alipay-mp-leak.mjs（三态：基线绿→注入红→还原绿+md5）。
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-alipay-mp-leak]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const DEFAULT_DIST = join(ROOT, 'clients', 'consumer-mp', 'dist', 'build', 'mp-alipay');

// 竞品/历史死文案：支付宝端模板与标题一律禁止
const LEAK_RE = /微信|支付分|服务号|不做支付宝/;

// 防空扫阈值：正常 mp-alipay 产物有几十个 .axml，少于 8 视为产物残缺
const MIN_AXML = 8;

/**
 * 递归收集目录下指定扩展名文件。
 */
export function walk(dir, ext, out = []) {
  if (!existsSync(dir)) return out;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'node_modules') continue;
      walk(full, ext, out);
      continue;
    }
    if (ext.test(entry.name)) out.push(full);
  }
  return out;
}

function lineOf(text, index) {
  let line = 1;
  for (let i = 0; i < index; i += 1) if (text[i] === '\n') line += 1;
  return line;
}

/**
 * 纯判定：给已收集的 axml 内容数组 + app.json 文本，返回问题清单（空数组=绿）。
 * 抽纯函数供负向验证喂夹具，不起仓库文件。
 * @param {{axmls: {rel:string, text:string}[], appJson: string|null, hasDist: boolean}} input
 * @returns {string[]}
 */
export function checkLeak(input) {
  const problems = [];
  const { axmls, appJson, hasDist } = input;

  if (!hasDist) {
    // 无产物：聚合链里跳过（调用方决定是否记绿），纯函数返回空即可。
    return [];
  }

  if (axmls.length < MIN_AXML) {
    problems.push(
      `扫描到 ${axmls.length} 个 .axml（< ${MIN_AXML}）——产物残缺/路径改错时门禁必须红而不是静默绿`
    );
  }

  for (const { rel, text } of axmls) {
    const m = LEAK_RE.exec(text);
    if (m) {
      problems.push(
        `${rel}:${lineOf(text, m.index)} 支付宝端模板泄漏微信竞品字样「${m[0]}」——须用条件编译排除或按端分流`
      );
    }
  }

  if (appJson != null) {
    const m = LEAK_RE.exec(appJson);
    if (m) {
      problems.push(
        `app.json:${lineOf(appJson, m.index)} 标题/页面注册泄漏竞品字样「${m[0]}」——机审会扫 app.json 标题`
      );
    }
  }

  return problems;
}

function main() {
  const arg = process.argv[2];
  const distDir = arg ? resolve(arg) : DEFAULT_DIST;
  const hasDist = existsSync(join(distDir, 'app.json'));

  if (arg && !hasDist) {
    console.error(`${TAG} FAIL: 显式传入的产物目录不存在 app.json：${distDir}`);
    process.exit(1);
  }
  if (!arg && !hasDist) {
    console.log(`${TAG} SKIP：无 mp-alipay 产物（CI 不构建小程序，跳过；本地构建后此门禁才生效）`);
    return;
  }

  const axmlFiles = walk(distDir, /\.axml$/).map((p) => ({
    rel: relative(ROOT, p).replaceAll('\\', '/'),
    text: readFileSync(p, 'utf8')
  }));
  const appJsonPath = join(distDir, 'app.json');
  const appJson = existsSync(appJsonPath) ? readFileSync(appJsonPath, 'utf8') : null;

  const problems = checkLeak({ axmls: axmlFiles, appJson, hasDist: true });
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  ${problems.join('\n  ')}\n`);
    process.exit(1);
  }
  console.log(`${TAG} OK：mp-alipay 产物 ${axmlFiles.length} 个 .axml + app.json 零竞品字样泄漏`);
}

// 被测试 import 时不执行主流程
if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
