import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { teamStatusLabel } from './team-display';
import { computeBatchPricingOutcome } from './pricing-shelf';

/** 2026-12-27 小程序深扫（商户端）回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const compare = read('../pages/cabinet-compare/cabinet-compare.vue');
const detail = read('../pages/settlement-detail/settlement-detail.vue');
const team = read('../pages/team/team.vue');
const notify = read('../pages/notify/notify.vue');
const tax = read('../pages/tax/tax.vue');
const wallet = read('../components/WalletPage.vue');
const pricing = read('../pages/pricing/pricing.vue');

describe('柜间对比/结算明细', () => {
  it('数据周期与所选周期分离，金额缺失不假 0，降级标记重置', () => {
    expect(compare).toContain('dataDays');
    expect(compare).toContain('revenueCents: r.revenueCents ?? null');
    expect(compare).toContain('legacyDevicesFailed.value = false');
    expect(compare).not.toContain('fmtMoney(cents ?? 0)');
  });
  it('截断文案按实际返回条数，返回页面刷新', () => {
    expect(detail).toContain('rows.length');
    expect(detail).not.toContain('FEE_LIMIT');
    expect(detail).toContain('shownOnce');
  });
});

describe('团队/通知/税号', () => {
  it('未知状态不冒充启用中', () => {
    expect(teamStatusLabel('ACTIVE')).toBe('启用中');
    expect(teamStatusLabel('INACTIVE')).toBe('已停用');
    expect(teamStatusLabel('PENDING')).toBe('状态未知');
    expect(teamStatusLabel(undefined)).toBe('状态未知');
  });
  it('密码首尾空格明示拒绝，邀请失败对账', () => {
    expect(team).toContain('临时密码不能以空格开头或结尾');
    expect(team).toContain('isTeamInviteReconciledSuccess({');
  });
  it('通知未保存偏好不被覆盖且可重试加载', () => {
    expect(notify).toContain('prefsDirty');
    expect(notify).toContain('重试加载偏好');
    expect(notify).toContain('if (notifyBusy.value) return;');
  });
  it('税号绑定商户变化作废旧表单', () => {
    expect(tax).toContain('merchantOptions.value.some((m) => m.id === taxMerchantId.value)');
  });
});

describe('钱包/定价', () => {
  it('撤回确认期占位，确认收款门闩保持到微信回调', () => {
    expect(wallet).toContain('if (!launched) confirmingId.value = null');
    expect(wallet).toContain('确认框期间先占位');
  });
  it('批量未回结果按失败计，批量期禁切柜', () => {
    // V677 起汇总下沉 computeBatchPricingOutcome：未回结果仍按失败计，但已下架 skipped 行不计失败
    expect(pricing).toContain('computeBatchPricingOutcome(result, targets.length)');
    expect(
      computeBatchPricingOutcome({ results: [{ success: true, pricing: {} }], failureCount: 0 }, 3)
        .failureCount
    ).toBe(2);
    expect(pricing).toContain('批量调价进行中');
  });
});
