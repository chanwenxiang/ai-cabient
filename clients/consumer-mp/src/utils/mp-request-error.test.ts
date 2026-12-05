import { describe, expect, it } from 'vitest';
import { formatMpRequestError } from '@aicabinet/shared-uni/request';
import { ConsumerEndpoints } from '../api/endpoints';

/**
 * 2026-12-05 实测：支付宝 IDE 里订单页、公告页全部「加载失败 / 网络不太稳定」，
 * 真因是 `my.request` 被域名白名单拦下（平台原文：域名白名单中不包含 "cabinet.easygovm.com"，
 * 无权访问域名），请求根本没发出——服务端零访问日志、Network 面板空白。
 *
 * 本组用例锁两件事：
 * ① 白名单类失败必须给出域名 + 两条具体修法，不能再被笼统显示成「网络不太稳定」；
 * ② 普通传输层失败与超时的既有文案不得被这次改动带偏。
 */
describe('formatMpRequestError —— 域名白名单拦截', () => {
  const WHITELIST_MSG =
    '[API `my.request` 未配置域名白名单] 域名白名单中不包含 "cabinet.easygovm.com"。无权访问域名';
  const BASE = 'https://cabinet.easygovm.com';

  it('dev 构建：指出具体域名，并给出后台与 IDE 两条修法', () => {
    const msg = formatMpRequestError(WHITELIST_MSG, ConsumerEndpoints.orders(1, 10), true, BASE);
    expect(msg).toContain('域名白名单');
    expect(msg).toContain('cabinet.easygovm.com');
    expect(msg).toContain('服务器域名');
    expect(msg).toContain('忽略 HTTP 请求域名合法性检查');
    expect(msg).not.toContain('网络不太稳定');
  });

  it('release 构建：降级为「服务暂时不可用」，不把配置故障说成网络抖动', () => {
    expect(formatMpRequestError(WHITELIST_MSG, ConsumerEndpoints.orders(1, 10), false, BASE)).toBe(
      '服务暂时不可用，请稍后重试'
    );
  });

  it('回归：普通 request:fail 在 release 下仍是「网络不太稳定」', () => {
    expect(formatMpRequestError('request:fail', ConsumerEndpoints.orders(1, 10), false, BASE)).toBe(
      '网络不太稳定，请稍后再试'
    );
  });

  it('回归：timeout 走自己的文案', () => {
    // 注意：`request:fail timeout` 会先命中 request:fail 分支（既有语义，本次不改），
    // 这里只锁纯 timeout 的文案不被白名单分支影响。
    expect(formatMpRequestError('timeout', ConsumerEndpoints.orders(1, 10), false, BASE)).toBe(
      '请求超时，请稍后重试'
    );
  });

  it('回归：服务端消息原样透出，不被白名单分支吞掉', () => {
    const msg = formatMpRequestError('库存不足', ConsumerEndpoints.orders(1, 10), true, BASE);
    expect(msg).toContain('库存不足');
  });
});
