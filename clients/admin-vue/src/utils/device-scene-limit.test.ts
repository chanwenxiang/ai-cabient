import { describe, expect, it } from 'vitest';
import { capacitySceneLimitError, sceneLimitHint, sceneLimitOf } from './device-scene-limit';

const skuWithLimit = {
  unit: '罐',
  sceneLimits: [{ sceneType: 'OFFICE', maxQty: 4 }]
};

describe('sceneLimitOf', () => {
  it('命中当前场景返回限额', () => {
    expect(sceneLimitOf(skuWithLimit, 'OFFICE')).toBe(4);
  });

  it('场景为空/未配置该场景返回 null（不限制）', () => {
    expect(sceneLimitOf(skuWithLimit, '')).toBeNull();
    expect(sceneLimitOf(skuWithLimit, 'CAMPUS')).toBeNull();
    expect(sceneLimitOf(null, 'OFFICE')).toBeNull();
  });
});

describe('capacitySceneLimitError', () => {
  it('容量未超限不报错', () => {
    expect(
      capacitySceneLimitError({
        capacity: 4,
        sceneType: 'OFFICE',
        sceneLabel: '办公室',
        sku: skuWithLimit
      })
    ).toBe('');
  });

  it('容量超过场景限额返回带单位与场景的提示', () => {
    expect(
      capacitySceneLimitError({
        capacity: 5,
        sceneType: 'OFFICE',
        sceneLabel: '办公室',
        sku: skuWithLimit
      })
    ).toBe('容量 5罐 超过本柜场景「办公室」的上架限额 4罐');
  });

  it('容量<=0 或未配置限额不报错', () => {
    expect(capacitySceneLimitError({ capacity: 0, sceneType: 'OFFICE', sku: skuWithLimit })).toBe(
      ''
    );
    expect(capacitySceneLimitError({ capacity: 99, sceneType: 'CAMPUS', sku: skuWithLimit })).toBe(
      ''
    );
    expect(capacitySceneLimitError({ capacity: 99, sceneType: '', sku: skuWithLimit })).toBe('');
  });
});

describe('sceneLimitHint', () => {
  it('有场景限额时返回提示文案', () => {
    expect(sceneLimitHint(skuWithLimit, 'OFFICE', '办公室')).toBe(
      '本柜场景「办公室」上架限额：最多 4罐'
    );
  });

  it('无场景限额时返回空串', () => {
    expect(sceneLimitHint(skuWithLimit, 'CAMPUS', '校园')).toBe('');
    expect(sceneLimitHint(skuWithLimit, '', '')).toBe('');
  });
});
