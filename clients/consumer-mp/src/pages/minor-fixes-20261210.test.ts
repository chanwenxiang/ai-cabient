import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §21 / §22 轻微项修复的回归钉（源码契约）。
 *
 * 覆盖：redeem「已兑完」提示形态、coupons/messages 的死状态与无效深链参数、
 * open-prep-drawer 支付分短轮询可取消、authorization 的 busy 由 JSAPI 回调复位、
 * recharge 余额口径统一 + 退余额列表有界 + amounts 死字段、orders「支付中…」按单区分、
 * mine 退出清未读数 / goVerify 死参数 / 昵称长度校验、index 结果页跳转守卫 / goReport 空参数 / CSS 去重。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），故用源码契约判据。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const scriptOf = (src: string) => src.slice(src.indexOf('<script setup'), src.indexOf('</script>'));

const redeem = read('./points/redeem.vue');
const coupons = read('./coupons/coupons.vue');
const messages = read('./messages/messages.vue');
const drawer = read('../components/open-prep-drawer.vue');
const authorization = read('./payout-authorization/authorization.vue');
const recharge = read('./recharge/recharge.vue');
const orders = read('./orders/orders.vue');
const mine = read('./mine/mine.vue');
const index = read('./index/index.vue');

describe('§21 轻微项', () => {
  it('redeem：「已兑完」不再用成功态图标', () => {
    expect(redeem).toContain("uni.showToast({ title: '已兑完', icon: 'none' })");
    expect(redeem).not.toContain("showSuccess('已兑完')");
  });

  it('coupons / messages：死状态 fromMsg 与无效深链参数已删', () => {
    expect(scriptOf(coupons)).not.toContain('const fromMsg = ref(false);');
    expect(scriptOf(coupons)).not.toContain('fromMsg.value');
    expect(messages).not.toContain('fromMsg=1');
  });

  it('authorization：busy 由 JSAPI 回调复位，不再在 finally 立刻复位', () => {
    const s = scriptOf(authorization);
    expect(s).toMatch(/success: \(r\) => \{\s*busy\.value = false;/);
    expect(s).toMatch(/fail: \(r\) => \{\s*busy\.value = false;/);
    expect(s).not.toMatch(/\} finally \{\s*busy\.value = false;/);
  });
});

describe('§22 轻微项', () => {
  it('open-prep-drawer：支付分短轮询可被卸载取消', () => {
    const s = scriptOf(drawer);
    expect(s).toContain('let payScorePollToken = 0;');
    expect(s).toContain('if (token !== payScorePollToken) return;');
    expect(s).toContain('onBeforeUnmount(');
  });

  it('recharge：余额口径统一为可用余额 + 冻结行；退余额列表有界并明示；amounts 无死字段', () => {
    const s = scriptOf(recharge);
    expect(recharge).toContain('可用余额');
    expect(recharge).toContain('冻结 {{ frozenYuan }}');
    expect(s).toContain('fmtMoney(availableCents(acc))');
    expect(s).toContain('const REFUND_LIST_CAP = 50;');
    expect(recharge).toContain('v-for="r in visibleRefundRequests"');
    expect(recharge).toContain('仅显示最近 {{ REFUND_LIST_CAP }} 条退余额申请');
    expect(s).not.toContain("text: '10'");
  });

  it('orders：「支付中…」按 orderId 区分（不再所有待支付卡一起变）', () => {
    expect(orders).toContain("payingOrderId === o.orderId ? '支付中…' : '去支付'");
    expect(scriptOf(orders)).toContain("const payingOrderId = ref('');");
  });

  it('mine：退出清未读数、goVerify 无死参数、昵称长度前端校验', () => {
    const s = scriptOf(mine);
    expect(s).toContain('unreadCount.value = 0;');
    expect(s).toContain('function goVerify() {');
    expect(s).not.toContain("function goVerify(channel?: 'WECHAT' | 'ALIPAY')");
    expect(s).toContain('if (nickname.length > 20)');
    expect(s).toContain('昵称需为 1-20 个字符');
  });

  it('index：结果页跳转加「仍在首页」守卫；goReport 不带空参数；::after 去重', () => {
    const s = scriptOf(index);
    expect(s).toContain("!cur.route.includes('pages/index/index')");
    expect(s).toContain('url: id ? `/pages/report/report?deviceId=${encodeURIComponent(id)}`');
    expect((index.match(/\.category-chip::after \{/g) || []).length).toBe(1);
  });
});
