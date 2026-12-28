import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §7 P3（2026-12-10）回归钉：会员页不得为算「7 天内到期」全量拉券。
 *
 * 背景：原 `load()` 与档案同批 `myCoupons()`（无状态过滤 ⇒ 已用/已过期一起拉回），
 * 只为算一个到期数。改为：先取档案 + 可用券数；可用券为 0 ⇒ 不发券列表请求；
 * > 0 ⇒ 只拉 `UNUSED`（服务端按状态过滤并剔除已过期）。
 *
 * vitest 跑在 `environment: 'node'`（无组件测试），这里用**源码契约**判据。
 */
const source = readFileSync(new URL('./index.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('member/index.vue · 券列表不再全量拉（§7 P3）', () => {
  it('不得再出现无状态过滤的 myCoupons() 调用', () => {
    expect(script).not.toContain('consumerApi.myCoupons()');
    expect(script).toContain("consumerApi.myCoupons('UNUSED')");
  });

  it('券列表请求被可用券数门控（0 张可用 ⇒ 不发请求）', () => {
    // 2026-12-25：couponCount 改 number | null（未知不假 0）后门控等价写为 ?? 0
    expect(script).toContain('if ((couponCount.value ?? 0) > 0)');
    // 门控之前必须先把到期数归零，避免上一轮的旧值残留
    const guardAt = script.indexOf('if ((couponCount.value ?? 0) > 0)');
    const resetAt = script.indexOf('expireSoonCoupons.value = 0;');
    expect(resetAt).toBeGreaterThan(-1);
    expect(resetAt).toBeLessThan(guardAt);
  });

  it('档案与可用券数仍然并行取（不为一处优化把首屏串行化）', () => {
    const start = script.indexOf('async function load()');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, script.indexOf('\n}\n', start));
    expect(body).toContain('consumerApi.memberProfile()');
    expect(body).toContain('consumerApi.couponCount()');
    expect(body).toContain('await Promise.allSettled([');
  });

  it('券列表失败仍走 softFallback（回落 null 未知态，不得静默空列表/假 0 到期）', () => {
    expect(script).toContain("softFallback(consumerApi.myCoupons('UNUSED'), null, '优惠券')");
    expect(script).toContain('expireSoonUnknown.value = coupons === null;');
  });

  it('到期数判据未放宽：仍只数 UNUSED 且 7 天内到期', () => {
    expect(script).toContain("String(c.status || '').toUpperCase() !== 'UNUSED'");
    expect(script).toContain('7 * 24 * 60 * 60 * 1000');
  });
});
