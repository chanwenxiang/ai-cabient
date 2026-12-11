import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §9 P3（2026-12-10）回归钉：服务号绑定页在支付宝端不得带微信状态调用。
 *
 * 背景：本页入口（消息中心卡片 + `onOfficialBind`）都有 `isMpWeixin` 门控，支付宝端不可达；
 * 但原先无条件 import 并调用 `consumerApi.wechatOfficialStatus()`，调用会被打进支付宝包
 * （与 P3-1 同类，只是不可达）。现用 `#ifdef MP-WEIXIN` 连 import 一起裁掉。
 *
 * vitest 跑在 `environment: 'node'`（`#ifdef` 在这里只是注释），所以用**源码契约**判据：
 * 把 `// #ifdef MP-WEIXIN … // #endif` 块整段剥掉后，剩下的代码里不得再出现微信端点调用。
 */
const source = readFileSync(new URL('./official-account-bind.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

/** 剥掉所有 `// #ifdef MP-WEIXIN … // #endif` 块（模拟支付宝端编译后的形态）。 */
function stripWeixinBlocks(text: string) {
  return text.replace(/\/\/ #ifdef MP-WEIXIN[\s\S]*?\/\/ #endif/g, '');
}

describe('official-account-bind.vue · 支付宝端不带微信状态调用（§9 P3）', () => {
  it('条件编译块确实存在（不是只靠运行时判断）', () => {
    expect(script).toContain('// #ifdef MP-WEIXIN');
    expect(script).toContain('// #endif');
  });

  it('剥掉微信块后：不再 import consumer-api，也不再调 wechatOfficialStatus', () => {
    const alipaySide = stripWeixinBlocks(script);
    expect(alipaySide).not.toContain('wechatOfficialStatus');
    expect(alipaySide).not.toContain("from '@/utils/consumer-api'");
  });

  it('微信端能力保留（授权回调后仍查权威状态并自动返回）', () => {
    expect(script).toContain('wechatOfficialStatus()');
    expect(script).toContain('服务号通知已绑定');
  });

  it('web-view 地址白名单与错误态不受影响', () => {
    expect(script).toContain('https://open.weixin.qq.com/');
    expect(source).toContain('绑定地址无效');
  });
});
