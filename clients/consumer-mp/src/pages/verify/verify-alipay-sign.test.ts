import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §14（2026-12-10）回归钉：芝麻先享（支付宝免密）**尚未开通** ⇒
 * 支付宝小程序端不得暴露签约按钮。
 *
 * 背景：后端在支付宝 OpenAPI 未配置时直接抛「支付宝代扣未启用」，按钮点下去只得一句生硬错误；
 * 即便将来配置了，MP 端也没有提交 `signFormHtml` 的路径（只有 H5 分支能提交）。
 * 故 MP-ALIPAY 只给一行如实说明，H5 保留原按钮（开发/演示用）。
 *
 * vitest 跑在 `environment: 'node'`（`#ifdef` 在这里只是注释），所以用**源码契约**判据：
 * 把 `<!-- #ifdef H5 -->` 块整段剥掉后，模板里不得再有支付宝签约按钮。
 */
const source = readFileSync(new URL('./verify.vue', import.meta.url), 'utf8');
const template = source.slice(0, source.indexOf('<script setup'));
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

/** 剥掉 `<!-- #ifdef H5 -->` 块（模拟小程序端编译后的形态）。 */
function stripH5(text: string) {
  return text.replace(/<!-- #ifdef H5 -->[\s\S]*?<!-- #endif -->/g, '');
}

function h5Blocks(text: string) {
  return [...text.matchAll(/<!-- #ifdef H5 -->([\s\S]*?)<!-- #endif -->/g)].map((m) => m[1]);
}

function alipayBlocks(text: string) {
  return [...text.matchAll(/<!-- #ifdef MP-ALIPAY -->([\s\S]*?)<!-- #endif -->/g)]
    .map((m) => m[1])
    .join('\n');
}

describe('verify.vue · 支付宝端不暴露签约按钮（§14 P2，芝麻先享未开通）', () => {
  it('小程序端（剥掉 H5 块后）不得渲染支付宝签约按钮', () => {
    const mp = stripH5(template);
    expect(mp).not.toContain('@click="onSignAlipay"');
    expect(mp).not.toContain("'开通支付宝免密'");
  });

  it('H5 仍保留签约按钮（开发/演示能力未被误删）', () => {
    expect(h5Blocks(template).join('\n')).toContain('@click="onSignAlipay"');
  });

  it('支付宝端给的是如实说明，不是死胡同', () => {
    const alipay = alipayBlocks(template);
    expect(alipay).toContain('支付宝免密（芝麻先享）暂未开通');
    expect(alipay).toContain('充值余额');
  });

  it('微信端不得出现支付宝签约入口（2026-12-09 F5 不回归）', () => {
    // 注意：模板注释里会提到 `onSignAlipay`（说明只有 H5 分支能提交表单），所以判据用
    // 「按钮绑定 / 按钮文案」而不是标识符本身。
    const mp = stripH5(template);
    expect(mp).not.toContain('@click="onSignAlipay"');
    expect(mp).not.toContain("'开通支付宝免密'");
  });

  it('公开配置改走 flags 缓存，不再每次 onShow 直打（§14 P3）', () => {
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
    expect(script).toContain("import { loadConsumerFlags } from '@/utils/feature-flags'");
    expect(script).toContain('loadConsumerFlags()');
    expect(script).not.toContain('softFallback(');
  });

  it('A-10：pages.json 支付宝端 verify 标题与页内标题同为暂未开通', () => {
    const pagesJson = readFileSync(new URL('../../pages.json', import.meta.url), 'utf8');
    const alipayBlock = pagesJson.match(
      /\/\/ #ifdef MP-ALIPAY[\s\S]*?pages\/verify\/verify[\s\S]*?\/\/ #endif/
    )?.[0];
    expect(alipayBlock).toContain('"navigationBarTitleText": "支付宝免密暂未开通"');
    expect(alipayBlock).not.toContain('开通支付');
    const nonAlipayBlock = pagesJson.match(
      /\/\/ #ifndef MP-ALIPAY[\s\S]*?pages\/verify\/verify[\s\S]*?\/\/ #endif/
    )?.[0];
    expect(nonAlipayBlock).toContain('"navigationBarTitleText": "开通免密支付"');
    expect(template).toContain('title="支付宝免密暂未开通"');
  });

  it('pending 兜底文案与「未开通」事实一致', () => {
    expect(script).toContain('支付宝免密暂未开通');
    expect(script).not.toContain('支付宝免密暂未开放');
  });
});
