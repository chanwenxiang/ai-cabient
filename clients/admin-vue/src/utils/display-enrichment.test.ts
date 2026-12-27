import { describe, expect, it } from 'vitest';
import {
  enrichedActorDisplay,
  enrichedNameDisplay,
  enrichedNameText,
  enrichedSkuDisplay,
  enrichedUserDisplay
} from '@/utils/display-enrichment';

/**
 * enrichment 展示字段消费判据：名称为主、脱敏手机/id 为次，
 * 旧响应缺字段回落快照/id，全缺显「暂无」不假 0、不编造姓名。
 */
describe('display-enrichment', () => {
  it('用户：姓名为主、脱敏手机为次', () => {
    expect(enrichedUserDisplay({ userName: '张三', userPhone: '138****6077', userId: 7 })).toEqual({
      primary: '张三',
      secondary: '138****6077'
    });
  });

  it('用户：无手机时次行退回 ID，缺姓名回落「用户{id}」', () => {
    expect(enrichedUserDisplay({ userName: '张三', userId: 7 })).toEqual({
      primary: '张三',
      secondary: 'ID 7'
    });
    expect(enrichedUserDisplay({ userId: 7 })).toEqual({ primary: '用户7', secondary: '' });
  });

  it('用户：全缺显暂无，不假 0', () => {
    expect(enrichedUserDisplay({})).toEqual({ primary: '暂无', secondary: '' });
    expect(enrichedUserDisplay({ userName: '  ', userId: null })).toEqual({
      primary: '暂无',
      secondary: ''
    });
  });

  it('设备/商户：展示名优先于快照名与 id，id 保留为次行', () => {
    expect(enrichedNameDisplay('一号柜', '快照柜', 'DEV-1')).toEqual({
      primary: '一号柜',
      secondary: 'DEV-1'
    });
    expect(enrichedNameDisplay(null, '快照柜', 'DEV-1')).toEqual({
      primary: '快照柜',
      secondary: 'DEV-1'
    });
    expect(enrichedNameDisplay(null, null, 'DEV-1')).toEqual({
      primary: 'DEV-1',
      secondary: ''
    });
    expect(enrichedNameDisplay(null, null, null)).toEqual({ primary: '暂无', secondary: '' });
  });

  it('处理人：姓名为主，未指派保留调用方空态文案', () => {
    expect(enrichedActorDisplay('仓管员', 8)).toEqual({
      primary: '仓管员',
      secondary: 'ID 8'
    });
    expect(enrichedActorDisplay(null, 8)).toEqual({ primary: '用户8', secondary: '' });
    expect(enrichedActorDisplay(null, null, '未领取')).toEqual({
      primary: '未领取',
      secondary: ''
    });
  });

  it('商品：skuName 为主、skuId/单位为次，缺名回落目录名再回落 skuId', () => {
    expect(enrichedSkuDisplay({ skuName: '东鹏特饮250ml', skuId: 'SKU-1', unit: '罐' })).toEqual({
      primary: '东鹏特饮250ml',
      secondary: 'SKU-1 · 单位 罐'
    });
    expect(enrichedSkuDisplay({ skuId: 'SKU-1' }, '目录名')).toEqual({
      primary: '目录名',
      secondary: 'SKU-1'
    });
    expect(enrichedSkuDisplay({ skuId: 'SKU-1' })).toEqual({
      primary: 'SKU-1',
      secondary: ''
    });
    expect(enrichedSkuDisplay({})).toEqual({ primary: '暂无', secondary: '' });
  });

  it('enrichedNameText：跳过空白候选', () => {
    expect(enrichedNameText('', '  ', null, '中心仓')).toBe('中心仓');
    expect(enrichedNameText()).toBe('暂无');
  });
});
