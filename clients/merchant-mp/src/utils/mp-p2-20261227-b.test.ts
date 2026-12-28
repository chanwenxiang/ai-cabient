import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序 P1/P2 批（商户端）回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const prep = read('../pages/prep-summary/prep-summary.vue');
const devices = read('../pages/devices/devices.vue');
const order = read('../pages/order-detail/order-detail.vue');
const guide = read('../pages/guide/guide.vue');
const tally = read('../pages/tally-records/tally-records.vue');
const forgot = read('../pages/login/forgot-password.vue');
const video = read('../pages/video/video.vue');
const splits = read('../pages/splits/splits.vue');

describe('备货汇总', () => {
  it('onShow 按当前组织重拉，组织变作废旧汇总与续传', () => {
    expect(prep).toContain('onShow(() => {');
    expect(prep).toContain('reconcileOrgFilter');
    expect(prep).toContain("exportResumeKey = '';");
  });
  it('导出图带组织名与截断警告，续传键纳入组织/柜名/单位/条码/截断', () => {
    expect(prep).toContain('组织：${snap.orgName}');
    expect(prep).toContain('本图只统计最近部分');
    expect(prep).toContain('r.barcode');
    expect(prep).toContain('r.deviceNames.join');
    expect(prep).toContain("summary.value?.truncated ? 'truncated' : 'full'");
  });
});

describe('柜机/订单/理货假零与未知', () => {
  it('今日收入失败显 — + 提示，不伪装 ¥0', () => {
    expect(devices).toContain("revenueState.value = 'failed'");
    expect(devices).toContain('收入暂不可用');
    expect(devices).not.toContain("revenueCentsByDevice[d.deviceId ?? ''] || 0");
  });
  it('订单金额缺失 —、未知分账/策略走字典、数量缺失 —、商品名不裸 skuId', () => {
    expect(order).toContain("displayLabel('split_status'");
    expect(order).toContain("displayLabel('refund_policy'");
    expect(order).toContain("'数量 —'");
    expect(order).toContain("'未知商品'");
    expect(order).not.toContain('line.skuName || line.skuId');
  });
  it('理货数量缺失 —、翻页去重、空名未知商品', () => {
    expect(tally).toMatch(/r\.quantity == null\s*\? '—'/);
    expect(tally).toContain('rows.filter((r) => !(r.lineId > 0 && seen.has(r.lineId)))');
    expect(tally).toContain("'未知商品'");
  });
});

describe('引导/短信/视频/分账', () => {
  it('引导部分失败不覆盖进度缓存，已访绑账号', () => {
    expect(guide).toContain('unknownCount.value === 0');
    expect(guide).toContain('onboardingAccountKey');
  });
  it('忘记密码改号清码重置冷却，成功保持禁用', () => {
    expect(forgot).toContain('codePhone');
    expect(forgot).toContain('resetDone.value = true');
    expect(forgot).toContain('if (!resetDone.value) submitting.value = false');
  });
  it('视频返回 navigateBack 且 metaLine 不裸 ID', () => {
    expect(video).toContain('uni.navigateBack({');
    expect(video).not.toContain('订单 ${orderId.value}');
    expect(video).not.toContain('柜机 ${deviceId.value}');
  });
  it('分账失败原因走映射', () => {
    expect(splits).toContain('splitFailureReasonLabel(s.failureReason)');
  });
});
