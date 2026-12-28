import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序 P1/P2 批（消费端）回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const login = read('./login/login.vue');
const feedback = read('./feedback/feedback.vue');
const points = read('./points/points.vue');
const invoices = read('./invoices/invoices.vue');
const auth = read('./payout-authorization/authorization.vue');
const ann = read('./announcements/announcements.vue');

describe('登录 demo 门控与短信绑号', () => {
  it('VITE_DEMO_* 只在可静态折叠的 dev 常量下读取（发布包死代码消除）', () => {
    expect(login).toMatch(/isDevBuildStatic\s*\?\s*String\(import\.meta\.env\.VITE_DEMO_PHONE/);
    expect(login).toMatch(/isDevBuildStatic\s*\?\s*String\(import\.meta\.env\.VITE_DEMO_PASSWORD/);
    expect(login).not.toContain('const demoPhone = String(import.meta.env.VITE_DEMO_PHONE');
  });
  it('改号清码重置冷却', () => {
    expect(login).toContain('codePhone');
    expect(login).toContain('手机号已变更，请重新获取验证码');
  });
});

describe('反馈/积分/发票/授权/公告', () => {
  it('反馈草稿按账号落盘 + 幂等键复用 + 评价失败对账', () => {
    expect(feedback).toContain('feedbackDraftKey(getConsumerUserId())');
    expect(feedback).toContain('resolveFeedbackIdempotencyKey');
    expect(feedback).toContain('extractSatisfactionRating(fresh)');
  });
  it('积分独立落数，未知等级不伪装普通会员', () => {
    expect(points).toContain('Promise.allSettled');
    expect(points).toContain("'等级未知'");
    expect(points).not.toContain("'普通会员'");
  });
  it('发票旧列表刷新失败横幅，撤回未知先对账', () => {
    expect(invoices).toContain('刷新失败，当前显示的是上次数据');
    expect(invoices).toMatch(
      /String\(fresh\.status \|\| ''\)\s*\.trim\(\)\s*\.toUpperCase\(\) === 'WITHDRAWN'/
    );
  });
  it('授权已开通禁用，待确认不洗成功', () => {
    expect(auth).toContain("authState.value === 'authorized'");
    expect(auth).toContain("authState.value = 'pending'");
  });
  it('公告未知类型走字典', () => {
    expect(ann).toContain("displayLabel('announcement_type'");
    expect(ann).not.toContain('return t ? String(t)');
  });
});
