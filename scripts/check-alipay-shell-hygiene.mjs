#!/usr/bin/env node
/**
 * 门禁：支付宝壳小程序（clients/alipay-mp-shell，已弃用残留）卫生。
 * 壳不用了（2026-12-29 用户口径），本门禁不是发布前置，而是残留防改活：
 * 文件删除确认前，防死绑定/品牌泄漏/网络面悄悄回来；整目录删除时同步删本门禁。
 *
 * 背景（2026-12-15 审查）：`check-alipay-mp-leak` 只扫 consumer-mp 的 mp-alipay 构建产物，
 * 而 `clients/alipay-mp-shell`（芝麻先享审核载体，独立静态工程）完全没有门禁：
 * ① 文案混入微信品牌字样会被支付宝审核驳回（README 红线）；
 * ② 壳目前是静态占位页（无网络面），README 明示 `mini.project.json urlCheck:false`
 *    仅因无网络请求；若后续接入 `my.request` 等真实接口却仍关闭域名校验，上线即违规。
 *
 * 判据：
 *   R1 结构完整：app.json 可解析、pages 非空，且每页具备 .axml/.js/.json；
 *      mini.project.json 的 app_id 非空；
 *   R2 品牌泄漏：.axml / .json / 去注释后的 .js/.acss 出现「微信/WeChat/支付分/服务号/不做支付宝」判红；
 *   R3 网络面与 urlCheck：任何 .js 出现网络 API（my.request/my.httpRequest/fetch/XHR 等）
 *      时，mini.project.json 的 setting.urlCheck 必须为 true；
 *   R4 防空扫：扫描文件数 / .axml 数低于下限判红（路径改错时不能静默绿）；
 *   R5 死绑定（A3）：.axml 的 onTap/onChange 等事件处理名必须在同页 .js 的
 *      Page({…}) 里有对应方法——客服电话 callService 曾只绑模板无实现，点击无反应。
 *
 *   node scripts/check-alipay-shell-hygiene.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-alipay-shell-hygiene]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SHELL_DIR = 'clients/alipay-mp-shell';

const BRAND_LEAK_RE = /微信|WeChat|wechat|支付分|服务号|不做支付宝/;
const NETWORK_API_RE =
  /\b(?:my|wx|uni)\s*\.\s*(?:request|httpRequest|uploadFile|downloadFile)\s*\(|\bfetch\s*\(|\bXMLHttpRequest\b/;
const MIN_FILES = 8;
const MIN_AXML = 2;

function stripJsComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

function lineOf(text, index) {
  let line = 1;
  for (let i = 0; i < index; i++) if (text[i] === '\n') line++;
  return line;
}

/**
 * 纯判定：files 为 { 相对路径: 文本 }（相对 clients/alipay-mp-shell）。
 * @returns {string[]} 问题列表
 */
export function evaluateHygiene(files) {
  const problems = [];
  const rels = Object.keys(files).sort();
  if (rels.length < MIN_FILES) {
    problems.push(`只扫到 ${rels.length} 个文件（< ${MIN_FILES}）——壳目录残缺或路径改错`);
  }

  // R1 app.json + 页面文件完整
  let appJson = null;
  if (!files['app.json']) {
    problems.push('缺少 app.json');
  } else {
    try {
      appJson = JSON.parse(files['app.json']);
    } catch (e) {
      problems.push(`app.json 不是合法 JSON：${e.message}`);
    }
  }
  const pages = Array.isArray(appJson?.pages) ? appJson.pages : [];
  if (appJson && pages.length === 0) problems.push('app.json 未声明任何页面');
  for (const page of pages) {
    for (const suffix of ['.axml', '.js', '.json']) {
      if (!files[`${page}${suffix}`]) problems.push(`页面 ${page} 缺少 ${suffix} 文件`);
    }
  }
  let projectJson = null;
  if (!files['mini.project.json']) {
    problems.push('缺少 mini.project.json');
  } else {
    try {
      projectJson = JSON.parse(files['mini.project.json']);
    } catch (e) {
      problems.push(`mini.project.json 不是合法 JSON：${e.message}`);
    }
  }
  if (projectJson && !String(projectJson.app_id || '').trim()) {
    problems.push('mini.project.json 的 app_id 为空（需填入支付宝分配的小程序 APPID）');
  }

  // R2 品牌泄漏（README 不扫；.js/.acss 先去注释避免说明性注释误伤）
  for (const rel of rels) {
    if (rel.endsWith('.md')) continue;
    if (!/\.(axml|json|js|acss)$/.test(rel)) continue;
    const raw = files[rel];
    const text = rel.endsWith('.js') || rel.endsWith('.acss') ? stripJsComments(raw) : raw;
    const m = BRAND_LEAK_RE.exec(text);
    if (m) {
      problems.push(
        `${rel}:${lineOf(text, m.index)} 出现禁用的微信竞品/历史字样「${m[0]}」——` +
          '支付宝审核载体只能用支付宝/芝麻信用口径'
      );
    }
  }

  // R3 网络面与 urlCheck
  const networkHits = [];
  for (const rel of rels) {
    if (!rel.endsWith('.js')) continue;
    const text = stripJsComments(files[rel]);
    const m = NETWORK_API_RE.exec(text);
    if (m) networkHits.push(`${rel}:${lineOf(text, m.index)} (${m[0]})`);
  }
  if (networkHits.length && projectJson?.setting?.urlCheck !== true) {
    problems.push(
      `检测到网络请求面（${networkHits.join(' / ')}），但 mini.project.json setting.urlCheck 不是 true` +
        '——上线前必须开启域名校验（README 已明示当前 false 仅限无网络静态壳）'
    );
  }

  // R5 死绑定：axml 事件处理名须在同页 js 有方法实现
  for (const rel of rels) {
    if (!rel.endsWith('.axml')) continue;
    const jsRel = rel.replace(/\.axml$/, '.js');
    const jsText = files[jsRel] ? stripJsComments(files[jsRel]) : '';
    const handlerRe =
      /\bon(?:Tap|Change|Input|Submit|Focus|Blur|Confirm|Cancel)="([A-Za-z_$][\w$]*)"/g;
    let hm;
    while ((hm = handlerRe.exec(files[rel])) !== null) {
      const name = hm[1];
      const implRe = new RegExp(
        `\\b${name}\\s*(?:\\([^)]*\\)\\s*\\{|:\\s*(?:async\\s*)?(?:function|\\())`
      );
      if (!implRe.test(jsText)) {
        problems.push(
          `${rel}:${lineOf(files[rel], hm.index)} 事件处理「${name}」在 ${jsRel} 无实现（死绑定，点击无反应）`
        );
      }
    }
  }

  const axmlCount = rels.filter((r) => r.endsWith('.axml')).length;
  if (axmlCount < MIN_AXML) {
    problems.push(`只扫到 ${axmlCount} 个 .axml（< ${MIN_AXML}）——防空扫阈值不达标`);
  }
  return problems;
}

function walk(dir, base = dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) {
      if (['node_modules', 'dist'].includes(ent.name)) continue;
      walk(p, base, out);
    } else {
      out.push(relative(base, p).replace(/\\/g, '/'));
    }
  }
  return out;
}

function run() {
  const base = join(ROOT, SHELL_DIR);
  if (!existsSync(base)) {
    console.error(`${TAG} FAIL：找不到 ${SHELL_DIR}`);
    process.exit(1);
  }
  const files = {};
  for (const rel of walk(base)) {
    files[rel] = readFileSync(join(base, rel), 'utf8');
  }
  const problems = evaluateHygiene(files);
  if (problems.length) {
    console.error(`${TAG} FAIL：支付宝壳卫生检查未通过（${problems.length} 项）：`);
    for (const p of problems) console.error(`  ✗ ${p}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：支付宝壳 ${Object.keys(files).length} 个文件、` +
      `${Object.keys(files).filter((r) => r.endsWith('.axml')).length} 个 .axml，无品牌泄漏且网络面/urlCheck 一致`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
