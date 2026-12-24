import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * A5 回归钉：绑手机号入口必须在正式菜单（账号与安全组），不得只剩 dev 区；
 * 已绑显示脱敏号 + 换绑入口。脱敏判据只看 11 位手机号——wechatUser 只表示
 * 有 openid，已绑真实号的微信账号同样为 true，据此隐藏会让已绑用户无入口。
 */
const mineSource = readFileSync(new URL('./mine.vue', import.meta.url), 'utf8');
const template = mineSource.slice(0, mineSource.indexOf('<script setup'));
const script = mineSource.slice(
  mineSource.indexOf('<script setup'),
  mineSource.indexOf('</script>')
);

describe('mine.vue · 绑手机号正式入口（A5）', () => {
  it('正式菜单有账号与安全组：未绑显示绑定手机号、已绑显示脱敏号与换绑', () => {
    const group = template.indexOf('账号与安全');
    const dev = template.indexOf('dev-section');
    expect(group).toBeGreaterThan(-1);
    expect(dev).toBeGreaterThan(group);
    const formal = template.slice(group, dev);
    expect(formal).toContain('绑定手机号');
    expect(formal).toContain('openPhoneBind');
    expect(formal).toContain('更换手机号');
    expect(formal).toContain('{{ maskedPhone }}');
    expect(formal).toContain('openPhoneRebind');
  });

  it('maskedPhone 不再以 wechatUser 一律隐藏真实号', () => {
    const start = script.indexOf('const maskedPhone');
    const end = script.indexOf('});', start);
    const body = script.slice(start, end);
    expect(body).not.toContain('wechatUser');
    expect(body).toContain('/^1\\d{10}$/');
  });

  it('绑号面板走登录态绑号接口（短信 + 本机号码授权码），不跳登录页切号', () => {
    expect(script).toContain('consumerApi.sendPhoneBindCode');
    expect(script).toContain('consumerApi.bindPhone({ phone, code:');
    expect(script).toContain('consumerApi.bindPhone({ wxPhoneCode: detail.code })');
    expect(template).toContain('showPhoneBind');
  });
});
