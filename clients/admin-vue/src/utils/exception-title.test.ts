import { describe, expect, it } from 'vitest';
import { normalizeExceptionTitle } from '@/utils/exception-title';

describe('normalizeExceptionTitle', () => {
  it('标题里的 DEAD 状态枚举译为中文死信，不裸露英文', () => {
    expect(normalizeExceptionTitle('通知发送失败 DEAD')).toBe('通知发送失败 死信（重试超限）');
    expect(normalizeExceptionTitle('DEAD')).toBe('死信（重试超限）');
  });

  it('完整死信类型码按 exception_type 字典文案渲染', () => {
    expect(normalizeExceptionTitle('NOTIFICATION_DEAD')).toBe('通知重试达上限未送达');
    expect(normalizeExceptionTitle('DEVICE_EVENT_OUTBOX_DEAD 待处置')).toBe(
      '设备事件投递死信 待处置'
    );
  });

  it('其余 *_DEAD 复合码收敛为死信', () => {
    expect(normalizeExceptionTitle('OUTBOX_DEAD 积压')).toBe('死信 积压');
  });

  it('同类状态枚举一并中文化', () => {
    expect(normalizeExceptionTitle('结算 FAILED 待重试')).toBe('结算 失败 待重试');
    expect(normalizeExceptionTitle('通知 PENDING')).toBe('通知 待处理');
    expect(normalizeExceptionTitle('通知 SENT')).toBe('通知 已投递');
  });

  it('OPEN/CLOSED/OFFLINE/ONLINE 通用词不改写正常标题', () => {
    expect(normalizeExceptionTitle('OPEN API 超时')).toBe('OPEN API 超时');
    expect(normalizeExceptionTitle('CLOSED beta 渠道异常')).toBe('CLOSED beta 渠道异常');
    expect(normalizeExceptionTitle('OFFLINE 模式同步失败')).toBe('OFFLINE 模式同步失败');
    expect(normalizeExceptionTitle('ONLINE 支付通道异常')).toBe('ONLINE 支付通道异常');
  });

  it('正常中文标题与 SKU/SLA 缩写原样保留', () => {
    expect(normalizeExceptionTitle('设备事件投递失败（重试达上限）')).toBe(
      '设备事件投递失败（重试达上限）'
    );
    expect(normalizeExceptionTitle('SKU 识别 SLA 超时')).toBe('SKU 识别 SLA 超时');
  });

  it('空标题回落 fallback', () => {
    expect(normalizeExceptionTitle('')).toBe('暂无');
    expect(normalizeExceptionTitle(null, '消费争议')).toBe('消费争议');
    expect(normalizeExceptionTitle(undefined)).toBe('暂无');
  });
});
