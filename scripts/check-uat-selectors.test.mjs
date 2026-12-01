#!/usr/bin/env node
/**
 * `check-uat-selectors.mjs` 的负向夹具（S8③：判据改动必须同批带能红的用例）。
 *
 * 第 3/4 条钉住 2026-12-01 的真实漏判：报修页把联系方式输入框的 placeholder
 * 换成 `:placeholder="contactPlaceholder"`（微信/支付宝分端文案），门禁只认
 * `placeholder="字面量"`，于是 UAT 里的 `fillPlaceholder(page, '手机号或微信，方便回访')`
 * 被报成「源码中不存在」——真值其实在同文件的常量里。
 *
 * 第 4 条同时是**反兜底**判据：只允许「同文件同名声明的右值」命中，
 * 不能退化成「全文件任意字符串都算命中」，否则判据等于失效。
 *
 *   node scripts/check-uat-selectors.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { collectPlaceholderTokens, extractPlaceholders } from './check-uat-selectors.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-uat-selectors.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 静态属性仍然照旧命中
{
  const p = collectPlaceholderTokens('<input placeholder="12 位柜机编号" />');
  assert(p.has('12 位柜机编号'), '静态 placeholder 应命中');
}

// 2) 模板内联三元：括号里的两个字符串都是真值
{
  const p = collectPlaceholderTokens(`<input :placeholder="isAlipay ? '支付宝账号' : '微信号'" />`);
  assert(p.has('支付宝账号') && p.has('微信号'), '内联三元里的两个字面量都应命中');
}

// 3) 绑定到脚本常量（本轮真实形态）
{
  const src = [
    '<input :placeholder="contactPlaceholder" />',
    "const contactPlaceholder = isMpAlipay ? '手机号或支付宝账号，方便回访' : '手机号或微信，方便回访';"
  ].join('\n');
  const p = collectPlaceholderTokens(src);
  assert(p.has('手机号或微信，方便回访'), '常量右值里的微信文案应命中');
  assert(p.has('手机号或支付宝账号，方便回访'), '常量右值里的支付宝文案应命中');
}

// 4) 反兜底：同名声明不存在时，绑定表达式里的文案**不得**命中
//    （若实现退化成「全文件字符串都算」，这条会红）
{
  const src = [
    '<input :placeholder="contactPlaceholder" />',
    "const otherName = '手机号或微信，方便回访';"
  ].join('\n');
  const p = collectPlaceholderTokens(src);
  assert(!p.has('手机号或微信，方便回访'), '不同名声明不得冒充 placeholder 真值');
}

// 5) 对象/配置写法（组件库常见）仍命中
{
  const p = collectPlaceholderTokens("const inputProps = { placeholder: '请输入搜索关键字' };");
  assert(p.has('请输入搜索关键字'), '配置对象里的 placeholder 应命中');
}

// 6) 测试脚本侧抽取：字面量命中，模板插值跳过
{
  const uat = [
    "await fillPlaceholder(page, '手机号或微信，方便回访', 'x');",
    'await page.waitForSelector(`input[placeholder="${placeholder}"]`);',
    'await page.click(\'input[placeholder="请输入搜索关键字"]\');'
  ].join('\n');
  const used = extractPlaceholders(uat);
  assert(used.has('手机号或微信，方便回访'), 'fillPlaceholder 的字面量应被抽取');
  assert(used.has('请输入搜索关键字'), '[placeholder="…"] 选择器应被抽取');
  assert(![...used.keys()].some((k) => k.includes('${')), '模板插值不应被当字面量');
}

// 7) 真实源码回归：报修页两个分端文案都必须在集合里
{
  const vue = readFileSync(
    resolve(ROOT, 'clients/consumer-mp/src/pages/feedback/feedback.vue'),
    'utf8'
  );
  const p = collectPlaceholderTokens(vue);
  assert(p.has('手机号或微信，方便回访'), 'feedback.vue 的微信文案应命中（UAT TC-FB 依赖它）');
  assert(p.has('手机号或支付宝账号，方便回访'), 'feedback.vue 的支付宝文案应命中');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
