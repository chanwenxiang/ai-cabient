import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §21 P3 回归钉：积分兑换页与会员中心页的代际守卫 + 会员折扣文案。
 * ① `redeem.vue` 的 `load()`（`onShow` 与兑换成功后各一次）补代际守卫；
 * ② `member/index.vue` 的 `load()`（`onShow` 与 error-state 重试）补代际守卫；
 * ③ 会员折扣文案：后端 `priceDiscountPct` 语义是「5 → 95 折」，原文案「会员折扣 5%」
 *    易被读成「打 5 折」⇒ 改「立减」。
 */
const redeem = readFileSync(new URL('./redeem.vue', import.meta.url), 'utf8');
const member = readFileSync(new URL('../member/index.vue', import.meta.url), 'utf8');
const redeemScript = redeem.slice(redeem.indexOf('<script setup'), redeem.indexOf('</script>'));
const memberScript = member.slice(member.indexOf('<script setup'), member.indexOf('</script>'));

describe('redeem.vue · §21 代际守卫', () => {
  it('🔴 load() 带代际守卫，loading 只由最新一代收口', () => {
    expect(redeemScript).toContain('let loadSeq = 0;');
    expect(redeemScript).toContain('const seq = ++loadSeq;');
    expect(redeemScript).toContain('if (seq !== loadSeq) return;');
    expect(redeemScript).toContain('if (seq === loadSeq) loading.value = false;');
  });
});

describe('member/index.vue · §21 代际守卫 + 折扣文案', () => {
  it('🔴 load() 带代际守卫（档案 / 券列表 / catch 三处都判）', () => {
    expect(memberScript).toContain('let loadSeq = 0;');
    expect(memberScript).toContain('const seq = ++loadSeq;');
    const guards = memberScript.match(/if \(seq !== loadSeq\) return;/g) || [];
    expect(guards.length).toBeGreaterThanOrEqual(3);
  });

  it('折扣文案改为「立减」，不再写易误读的「会员折扣 X%」', () => {
    expect(member).toContain('会员价立减');
    expect(member).toContain('结算立减');
    expect(member).not.toContain('会员折扣 {{');
    expect(member).not.toContain('结算享 ${discount}% 会员折扣');
  });
});
