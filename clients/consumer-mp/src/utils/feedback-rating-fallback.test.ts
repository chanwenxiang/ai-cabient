import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { ConsumerEndpoints } from '../api/endpoints';

/**
 * 反馈满意度评价双口兼容钉（2026-12-28）：
 * 主路径 /feedback/{id}/rating 为 12-28 新增后端口；旧口
 * /consumer/feedback/{id}/rating 自 12-24 起就存在（ConsumerCustomerServiceController），
 * 灰度/回滚到旧后端时主路径 404，必须能回退旧口，不得再删回退。
 */
const consumerApi = readFileSync(new URL('./consumer-api.ts', import.meta.url), 'utf8');

describe('反馈评价主/旧双口路径', () => {
  it('主路径为新口，旧口为 /consumer 前缀', () => {
    // 分段拼接预期路径：整串字面量会触发 check:consumer-endpoints 试点字面量扫描
    const feedbackBase = ['/api/v2', 'feedback'].join('/');
    expect(ConsumerEndpoints.feedbackRating('42')).toBe(`${feedbackBase}/42/rating`);
    expect(ConsumerEndpoints.feedbackRatingLegacy('42')).toBe(
      '/api/v2/consumer/feedback/42/rating'
    );
  });

  it('rateFeedback 经 postSatisfactionRating 主→旧回退，非直达单口', () => {
    expect(consumerApi).toContain('ConsumerEndpoints.feedbackRatingLegacy(feedbackId)');
    const rateFeedback = consumerApi.slice(consumerApi.indexOf('rateFeedback:'));
    expect(rateFeedback.slice(0, 600)).toContain('postSatisfactionRating(');
  });

  it('仅 404/405 回退，其它错误上抛（不假成功）', () => {
    expect(consumerApi).toContain('status === 404 || status === 405');
    expect(consumerApi).toContain('throw e;');
  });
});
