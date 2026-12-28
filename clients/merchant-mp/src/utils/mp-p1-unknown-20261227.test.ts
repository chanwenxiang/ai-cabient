import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序 P1 回归钉（商户端）：未知态不伪装未绑定/未实名。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const notify = read('../pages/notify/notify.vue');
const realname = read('../pages/realname/realname.vue');
const wallet = read('../components/WalletPage.vue');

describe('通知绑定未知态', () => {
  it('wxBound/officialBound 为三态，失败显状态未知+重试', () => {
    expect(notify).toContain('ref<boolean | null>(null)');
    expect(notify).toContain('状态未知');
    expect(notify).toContain('loadNotifyStatus');
    expect(notify).toContain('绑定状态未知，请重试确认后再操作');
  });
});

describe('实名未知态', () => {
  it('verified 未知不展示核验表单，仅确认未实名可提交', () => {
    expect(realname).toContain('ref<boolean | null>(null)');
    expect(realname).toContain('实名状态未知');
    expect(realname).toContain('verified.value !== false');
    expect(realname).toContain('loadVerifiedStatus');
  });
});

describe('钱包到账假值', () => {
  it('到账走 withdrawNetCents，失败单显未到账', () => {
    expect(wallet).toContain('withdrawNetCents(w.status, w.amountCents, w.feeCents)');
    expect(wallet).toContain('未到账');
    expect(wallet).not.toContain('Number(w.feeCents ?? 0)');
  });
});
