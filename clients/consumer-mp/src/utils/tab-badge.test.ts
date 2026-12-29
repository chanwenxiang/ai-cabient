import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 消费者端审查 §14（2026-12-10）回归钉：tabBar 角标刷新**并发时必须复用在途结果**。
 *
 * 背景：原先 `if (refreshing) return 0;` —— `mine.vue` 用返回值渲染消息中心未读数，
 * 首页 onShow 刚发起刷新、用户立刻切到「我的」时，第二次调用命中闩直接拿到 0
 * ⇒ 页面未读数显示 0 / 角标消失，而 tabBar 红点由在途那次点亮，两处口径不一致。
 *
 * 本模块 import 了 `consumer-api`（依赖 uni 全局），node 单测里不便直接 import，
 * 故用**源码契约**判据。
 */
const source = readFileSync(new URL('./tab-badge.ts', import.meta.url), 'utf8');

describe('tab-badge.ts · 并发复用（§14 P3）', () => {
  it('不得再出现「并发直接返回 0」的闩', () => {
    expect(source).not.toContain('if (refreshing) return 0;');
    expect(source).not.toContain('refreshing = true');
  });

  it('同账号并发调用返回同一个在途 Promise', () => {
    expect(source).toContain('let inflight: Promise<number> | null = null;');
    expect(source).toContain('if (inflight && inflightUserId === userId) return inflight;');
    expect(source).toContain('inflight = runRefresh().finally(() => {');
  });

  it('换号不复用旧账号在途 Promise/计数', () => {
    expect(source).toContain('let inflightUserId');
    expect(source).toContain('.then(() => refreshMineTabBadge())');
    expect(source).not.toContain('if (getConsumerUserId() !== userId) return lastKnownUnread;');
  });

  it('在途结束后必须清空，否则下一次刷新会被永久短路', () => {
    expect(source).toContain('inflight = null;');
    expect(source).toContain('async function runRefresh(): Promise<number>');
  });

  it('未登录 / 失败仍静默清除红点并返回 0（行为不变）', () => {
    expect(source).toContain('if (!isConsumerLoggedIn())');
    expect(source).toContain('uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });');
    expect(source).toContain('return 0;');
  });
});
