import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-28 A 面审查回归钉：待支付入口接线、假售空、预授权 0、终态误报识别中。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const index = read('./index.vue');
const landing = read('../../components/HomeLanding.vue');
const result = read('../result/result.vue');
const verify = read('../verify/verify.vue');
const drawer = read('../../components/open-prep-drawer.vue');

describe('A 面 · 首页/开门', () => {
  it('HomeLanding 声明并渲染待支付去支付入口', () => {
    expect(landing).toContain('pendingPayment?: boolean');
    expect(landing).toContain('payPending: []');
    expect(landing).toContain("$emit('payPending')");
    expect(index).toContain('@pay-pending="payPendingAndReopen"');
  });
  it('商品加载失败不渲染售空，预授权 0 不被吞', () => {
    expect(index).toContain('catalogLoadFailed');
    expect(index).toContain('商品加载失败');
    expect(index).toContain('devicePreauthCents.value = parsePreauthCents(s.preauthCents)');
    expect(index).not.toContain('pre > 0 ? pre : null');
  });
  it('芝麻先享未开通不展示优享标语', () => {
    expect(landing).not.toContain('芝麻先享 | 550分及以上优享');
  });
});

describe('A 面 · 结果/开通', () => {
  it('会话 FAILED/CANCELLED 不误报账单生成中，申诉防重复提交', () => {
    expect(result).toContain("sessState === 'FAILED' || sessState === 'CANCELLED'");
    expect(result).toContain('if (disputeLoading.value || refundLoading.value) return;');
  });
  it('verify 按本端渠道判就绪，支付宝签约防重复', () => {
    expect(verify).toContain('platformChannel || pendingChannel.value');
    expect(verify).toContain('if (!account.value || signingAlipay.value) return;');
  });
  it('抽屉充值复用幂等键且忙时不可取消', () => {
    expect(drawer).toContain('rechargeKey(');
    expect(drawer).toContain("if (busy.value) return;\n  emit('cancel');");
  });
});
