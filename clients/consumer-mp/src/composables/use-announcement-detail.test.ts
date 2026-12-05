import { describe, expect, it, vi } from 'vitest';

// useAnnouncementDetail 成功路径会写已读标记（uni storage）——node 环境先给桩。
// vi.hoisted 保证在模块导入（import 语句被 hoist）之前完成挂载。
vi.hoisted(() => {
  (globalThis as Record<string, unknown>).uni = {
    getStorageSync: () => '',
    setStorageSync: () => {}
  };
});

import { useAnnouncementDetail } from '@aicabinet/shared-uni/announcements';

/**
 * MA-501（P2）：带 id 打开一条服务端不存在的公告时，旧实现一律给「重试」，
 * 而 404 的重试读的还是同一个 id ⇒ 必然再 404，按钮承诺做不到。
 *
 * 本组用例锁 composable 层判据（UI 层两端各自消费 notFound 隐藏重试）：
 * ① 404 ⇒ notFound=true（不可恢复，页面须指路「返回公告列表」，不给重试）；
 * ② 非 404（网络/5xx/无 status 的普通 Error）⇒ notFound=false（瞬时失败，保留重试）；
 * ③ 重载成功后 notFound 必须复位，不能把上一轮失败的状态带进成功页。
 */
function detailFetcher(impl: (id: number) => Promise<unknown>) {
  return useAnnouncementDetail(impl as (id: number) => Promise<never>);
}

describe('useAnnouncementDetail —— 404 与瞬时失败分型（MA-501）', () => {
  it('服务端 404 ⇒ notFound=true，错误文案透出', async () => {
    const { load, notFound, error, item } = detailFetcher(async () => {
      throw Object.assign(new Error('公告不存在'), { status: 404 });
    });
    await load(9900000001);
    expect(notFound.value).toBe(true);
    expect(error.value).toBe('公告不存在');
    expect(item.value).toBeNull();
  });

  it('网络类失败（无 status / 非 404）⇒ notFound=false，保留重试语义', async () => {
    const { load, notFound } = detailFetcher(async () => {
      throw new Error('网络不太稳定，请稍后再试');
    });
    await load(1);
    expect(notFound.value).toBe(false);

    const { load: load2, notFound: nf2 } = detailFetcher(async () => {
      throw Object.assign(new Error('服务异常'), { status: 500 });
    });
    await load2(1);
    expect(nf2.value).toBe(false);
  });

  it('加载成功 ⇒ notFound=false', async () => {
    const { load, notFound, item } = detailFetcher(async (id) => ({
      announceId: id,
      title: 't',
      content: 'c'
    }));
    await load(2);
    expect(notFound.value).toBe(false);
    expect(item.value).not.toBeNull();
  });

  it('先 404 后重载成功 ⇒ notFound 复位（不留上一轮失败状态）', async () => {
    let shouldFail = true;
    const { load, notFound } = detailFetcher(async (id) => {
      if (shouldFail) throw Object.assign(new Error('公告不存在'), { status: 404 });
      return { announceId: id, title: 't', content: 'c' };
    });
    await load(3);
    expect(notFound.value).toBe(true);
    shouldFail = false;
    await load();
    expect(notFound.value).toBe(false);
  });
});
