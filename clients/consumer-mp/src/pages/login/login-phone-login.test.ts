import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 F1（P0，2026-12-10）回归钉：手机号登录成功路径**不得**再发一次微信登录请求。
 *
 * 背景：原 `bindWeixinIfPossible` 在短信/密码登录后调 `consumerWxLogin(wxCode)`（不带 phoneCode），
 * 后端 `loginOrCreateByOpenId(openId, null)` 会返回该 openid 的账号或新建游客号，
 * `applyTokenSession` 随即覆盖本地会话 ⇒ 用户被静默切号，余额/订单消失。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），`#ifdef` 在这里只是注释，
 * 所以这里用**源码契约**判据：登录页脚本里不得再出现该调用链。
 */
const loginSource = readFileSync(new URL('./login.vue', import.meta.url), 'utf8');
const script = loginSource.slice(
  loginSource.indexOf('<script setup'),
  loginSource.indexOf('</script>')
);

describe('login.vue · 手机号登录不得静默切号（F1）', () => {
  it('登录页不再定义/调用 bindWeixinIfPossible（注释里可留名，代码里不行）', () => {
    expect(script).not.toContain('async function bindWeixinIfPossible');
    expect(script).not.toContain('bindWeixinIfPossible(');
  });

  it('performPhoneLogin 内不再调用任何微信登录接口', () => {
    const start = script.indexOf('async function performPhoneLogin');
    expect(start).toBeGreaterThan(-1);
    const end = script.indexOf('async function onLogin', start);
    expect(end).toBeGreaterThan(start);
    const body = script.slice(start, end);
    expect(body).not.toContain('consumerWxLogin');
    expect(body).not.toContain("provider: 'weixin'");
  });

  it('微信一键登录仍走带 phoneCode 的绑定路径（能力未被误删）', () => {
    expect(script).toContain('consumerWxLogin(wxCode, undefined, detail.code)');
  });
});

describe('login.vue · 短信图形验证码失败后才要求（A5）', () => {
  it('短信模式图形验证码字段按 smsCaptchaRequired 条件渲染，不再无条件强制', () => {
    expect(loginSource).toContain('v-if="smsCaptchaRequired"');
    expect(script).toContain('SMS_CAPTCHA_AFTER_FAILURES = 2');
  });

  it('未点亮时发码不带图形验证码，点亮后才带', () => {
    const start = script.indexOf('async function onSendCode');
    const end = script.indexOf('function focusInput', start);
    const body = script.slice(start, end);
    expect(body).toContain('smsCaptchaRequired.value ? captchaId.value : undefined');
    expect(body).toContain("message.includes('图形验证码')");
  });
});
