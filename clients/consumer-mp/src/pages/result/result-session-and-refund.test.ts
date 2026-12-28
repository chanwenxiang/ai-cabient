import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §22 P3 回归钉：结果页三处修复。
 * ① `loadBySession` 只有「订单还没生成」（后端 404 ORDER_NOT_FOUND）才算「识别中」，
 *    其余错误必须落错误态 —— 原实现把所有错误都当识别中，页面会长期停在「账单生成中」；
 * ② `submitRefund` 带 `clientRefundId`（与订单详情页按行退款同口径），成功才清键；
 * ③ 订阅模板 id 走 `loadConsumerFlags()` 缓存。
 */
const source = readFileSync(new URL('./result.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('result.vue · §22 修复', () => {
  it('🔴 loadBySession：只有 404 才当「识别中」，其余落错误态', () => {
    const start = script.indexOf('async function loadBySession(');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, start + 2000);
    expect(body).toContain('status === 404');
    expect(body).toContain('recognizing.value = true;');
    expect(body).toContain("error.value = e instanceof Error ? e.message : '加载失败';");
    // 不得再出现「无条件把错误当识别中」的老写法
    expect(body).not.toMatch(/catch \{\s*recognizing\.value = true;\s*\}/);
  });

  it('🔴 submitRefund 带 clientRefundId，成功才清键', () => {
    expect(script).toContain('function ensureRefundClientId(');
    expect(script).toContain('clientRefundId: ensureRefundClientId(oid, fingerprint)');
    expect(script).toContain('resolveRefundClientId(');
    expect(script).toContain("refundClientId.value = '';");
    // 幂等键随机源来自 secure-id（断言写成 from 形态，避开门禁 J「死导入」对 import 语句的正则）
    expect(script).toContain("from '@/utils/secure-id'");
  });

  it('🔴 2026-12-28 loading 卡死链：轮询排除 loading、模板不独占、静默刷新自愈清 loading', () => {
    // ① 轮询 canRefresh 必须排除 loading：refreshQuietly ++loadSeq 会让 bootstrap 的
    //    finally 因 seq 过期不清 loading，首屏慢于 3s 轮询周期即整页卡死「加载中」
    const canRefresh = script.slice(script.indexOf('canRefresh: () =>'));
    expect(canRefresh.slice(0, 400)).toContain('!loading.value');
    // ② 模板 loading 只占首屏，已有订单/错误/识别中画面不得被遮住
    expect(source).toContain('v-if="loading && !order && !error && !recognizing"');
    expect(source).not.toContain('<view v-if="loading" class="card">');
    // ③ refreshQuietly（onShow 重进/下拉/回读的唯一路径）finally 自愈清 loading，
    //    且只清自己这一轮（seq 已被更新的加载顶掉时不碰对方的 loading）
    const start = script.indexOf('async function refreshQuietly(');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, start + 4000);
    expect(body).toContain('} finally {');
    expect(body).toContain('if (seq === loadSeq) loading.value = false;');
  });

  it('🔴 2026-12-28 refreshQuietly 不吞 401：有订单快照/会话查询 401 都落登录错误态', () => {
    const start = script.indexOf('async function refreshQuietly(');
    expect(start).toBeGreaterThan(-1);
    const body = script.slice(start, start + 4000);
    // 有快照只保留普通失败；401 必须穿透到错误态（needsLogin ⇒ 去登录 + 停表）
    expect(body).toContain('if (order.value && status !== 401) return;');
    expect(body).not.toContain('if (order.value) return;');
    expect(body).toContain('needsLogin.value = status === 401;');
    // 会话单 404 后补查会话时，补查本身 401 也不得吞成永久「账单生成中」
    expect(body).toContain('catch (sessErr)');
    expect(body).toContain('(sessErr as { status?: number } | null)?.status === 401');
    expect(body).toContain('needsLogin.value = true;');
    // 拉取成功清旧 401 标记，登录回来后轮询能恢复
    const apply = script.slice(script.indexOf('function applyOrderSnapshot('));
    expect(apply.slice(0, 600)).toContain('needsLogin.value = false;');
  });

  it('订阅模板 id 走 loadConsumerFlags() 且与充值页同取新鲜值', () => {
    expect(script).toContain("import { loadConsumerFlags } from '@/utils/feature-flags'");
    expect(script).toContain('await loadConsumerFlags({ force: true })');
    expect(script).not.toContain('consumerApi.consumerPublicConfig(');
  });
});
