import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 支付宝审查修复【前端门控文案分享】回归钉（源码契约，vitest 无条件编译预处理）：
 * ① requestOpenSubscribe 仅 MP-WEIXIN 执行；② verify/mine/result 免密口径与平台守卫；
 * ③ 微信专属 open-type 条件编译隔离不进 axml；scroll-view 微信属性（enable-flex/
 *    enhanced）起始标签内放不了条件编译注释（prettier 解析失败），改 :isMpWeixin
 *    平台门控——axml 仍带该属性=false，支付宝忽略未知属性，非条件编译隔离；
 * ④ onShareAppMessage 支付宝端恢复（商品/活动卡片图保留），朋友圈仍微信专属。
 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const index = read('./index/index.vue');
const marketing = read('./marketing/index.vue');
const login = read('./login/login.vue');
const mine = read('./mine/mine.vue');
const verify = read('./verify/verify.vue');
const result = read('./result/result.vue');

/** 取 `<!-- #ifdef MP-WEIXIN -->` 模板块拼接文本。 */
function weixinTemplateBlocks(src: string) {
  return [...src.matchAll(/<!-- #ifdef MP-WEIXIN -->([\s\S]*?)<!-- #endif -->/g)]
    .map((m) => m[1])
    .join('\n');
}

describe('支付宝门控文案分享', () => {
  it('requestOpenSubscribe 平台硬门控：函数体整段在 MP-WEIXIN 条件编译内', () => {
    const start = index.indexOf('function requestOpenSubscribe()');
    const end = index.indexOf('async function startShoppingFlow', start);
    const body = index.slice(start, end);
    expect(body.indexOf('// #ifdef MP-WEIXIN')).toBeGreaterThan(-1);
    expect(body.indexOf('// #ifdef MP-WEIXIN')).toBeLessThan(
      body.indexOf('requestOrderSubscribe(')
    );
    expect(body.lastIndexOf('// #endif')).toBeGreaterThan(
      body.lastIndexOf('requestOrderSubscribe(')
    );
  });

  it('verify 支付宝端标题与正文同口径（免密暂未开通），mine 免密收款入口仅微信，result 注记改词', () => {
    expect(verify).toContain('title="支付宝免密暂未开通"');
    expect(verify).toContain('支付宝免密（芝麻先享）暂未开通，暂无法签约');
    expect(weixinTemplateBlocks(mine)).toContain('开通免密收款');
    // 支付宝包禁「微信」字样（竞品品牌泄漏），非微信端提示走中性文案
    expect(mine).toContain('免密收款仅支持在对应应用中开通');
    expect(result).toContain('实际扣款以支付宝账单为准');
    expect(result).not.toContain('免密支付以支付宝账单为准');
  });

  it('open-type 平台隔离：login 手机号按钮微信专属，index 分享按钮双端，scroll-view 属性微信专属', () => {
    expect(weixinTemplateBlocks(login)).toContain(
      'open-type="getPhoneNumber|agreePrivacyAuthorization"'
    );
    expect(login).not.toContain('v-if="isMpWeixin"\n          class="btn-wx');
    expect(index).toContain('<!-- #ifdef MP-WEIXIN || MP-ALIPAY -->');
    expect(index).toContain('open-type="share"');
    const scrollAt = index.indexOf('class="product-scroll"');
    const scrollTag = index.slice(scrollAt, index.indexOf('\n      >', scrollAt));
    expect(scrollTag).toContain(':enable-flex="isMpWeixin"');
    expect(scrollTag).toContain(':enhanced="isMpWeixin"');
  });

  it('分享恢复支付宝端：onShareAppMessage 不再被 MP-ALIPAY 裁掉，卡片图保留，朋友圈微信专属', () => {
    for (const src of [index, marketing]) {
      expect(src).not.toContain('// #ifndef MP-ALIPAY\nonShareAppMessage');
      expect(src).toContain('onShareAppMessage(() =>');
      expect(src).toContain('imageUrl');
      expect(src).toContain('// #ifdef MP-WEIXIN\nonShareTimeline');
    }
    expect(index).toContain('productThumb(detailProduct.value)');
    expect(marketing).toContain("'/static/share-card.jpg'");
  });
});
