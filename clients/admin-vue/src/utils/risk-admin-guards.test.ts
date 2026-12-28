import { describe, expect, it } from 'vitest';
import {
  blacklistSourceLabel,
  canDisposeRiskEvent,
  dispositionLabel,
  normalizeDispositionNote,
  parseMaxDisputes,
  RISK_BLACKLIST_EXPORT_HEADERS,
  RISK_EVENT_EXPORT_HEADERS,
  riskBlacklistExportRow,
  riskEventExportRow,
  riskExportButtonLabel,
  riskExportUsesSelection,
  validDispositionNote
} from './risk-admin-guards';
import type { OpenApiRiskEventDto, OpenApiUserBlacklistDto } from '@aicabinet/shared-types';

describe('risk admin guards', () => {
  it('仅 OPEN 的 INFO/WARN/BLOCK 可人工处置', () => {
    for (const severity of ['INFO', 'WARN', 'BLOCK']) {
      expect(canDisposeRiskEvent({ dispositionStatus: 'OPEN', severity })).toBe(true);
    }
    expect(canDisposeRiskEvent({ dispositionStatus: 'ACKED', severity: 'WARN' })).toBe(false);
    expect(canDisposeRiskEvent({ dispositionStatus: 'AUTO_CLEARED', severity: 'INFO' })).toBe(
      false
    );
    expect(canDisposeRiskEvent({ dispositionStatus: 'OPEN', severity: 'CRITICAL' })).toBe(false);
  });

  it('备注去空白且必填、最长 256', () => {
    expect(normalizeDispositionNote('  已复核  ')).toBe('已复核');
    expect(validDispositionNote('   ')).toBe(false);
    expect(validDispositionNote('已复核')).toBe(true);
    expect(validDispositionNote('x'.repeat(256))).toBe(true);
    expect(validDispositionNote('x'.repeat(257))).toBe(false);
  });

  it('运行阈值只接受正整数文本', () => {
    expect(parseMaxDisputes(' 3 ')).toBe(3);
    for (const value of ['', '0', '-1', '1.5', 'abc', '9007199254740992']) {
      expect(parseMaxDisputes(value)).toBeNull();
    }
    expect(parseMaxDisputes(3)).toBe(3);
    expect(parseMaxDisputes(0)).toBeNull();
  });

  it('导出范围：有勾选（含勾满当前页）只导勾选，无勾选才全量且文案明示上限', () => {
    expect(riskExportUsesSelection(0)).toBe(false);
    expect(riskExportUsesSelection(1)).toBe(true);
    // 勾满当前页 20 条不得悄悄改走后端全量 5000 条
    expect(riskExportUsesSelection(20)).toBe(true);
    expect(riskExportButtonLabel(0)).toBe('全量导出（上限5000条）');
    expect(riskExportButtonLabel(20)).toBe('导出选中 (20)');
  });

  it('处置/来源标签：已知码中文，未知码不裸显英文', () => {
    expect(dispositionLabel('OPEN')).toBe('待处置');
    expect(dispositionLabel('AUTO_CLEARED')).toBe('自动结清');
    expect(dispositionLabel('ACKED')).toBe('已确认');
    expect(dispositionLabel('SOME_NEW_STATE')).toBe('未知');
    expect(dispositionLabel(undefined)).toBe('待处置');
    expect(blacklistSourceLabel('MANUAL')).toBe('人工');
    expect(blacklistSourceLabel('AUTO')).toBe('自动');
    expect(blacklistSourceLabel('IMPORTED')).toBe('未知');
    expect(blacklistSourceLabel(undefined)).toBe('暂无');
  });

  it('事件选中导出行与表头同列集（含设备/详情/处置），缺失不假填', () => {
    const row = {
      eventId: 7,
      userId: 42,
      deviceId: 'DEV-1',
      eventType: 'HIGH_FREQUENCY',
      severity: 'WARN',
      detail: '{"count":3}',
      createdAt: '2026-12-27T00:00:00Z',
      dispositionStatus: 'ACKED',
      dispositionAt: '2026-12-27T01:00:00Z',
      dispositionNote: '已复核',
      dispositionOperatorId: undefined
    } as unknown as OpenApiRiskEventDto;
    const cells = riskEventExportRow(row, {
      eventTypeLabel: () => '高频开门',
      severityLabel: () => '警告',
      detailText: () => '次数：3',
      formatDateTime: (v) => `T(${v})`
    });
    expect(cells).toHaveLength(RISK_EVENT_EXPORT_HEADERS.length);
    expect(cells).toEqual([
      7,
      42,
      'DEV-1',
      '高频开门',
      '警告',
      '次数：3',
      '已确认',
      '已复核',
      'T(2026-12-27T01:00:00Z)',
      '系统',
      'T(2026-12-27T00:00:00Z)'
    ]);
  });

  it('黑名单选中导出行含来源/到期，到期为空显永久', () => {
    const row = {
      userId: 42,
      reason: '多次异常',
      source: 'AUTO',
      expiresAt: undefined,
      createdAt: '2026-12-27T00:00:00Z'
    } as unknown as OpenApiUserBlacklistDto;
    const cells = riskBlacklistExportRow(row, (v) => `T(${v})`);
    expect(cells).toHaveLength(RISK_BLACKLIST_EXPORT_HEADERS.length);
    expect(cells).toEqual([42, '多次异常', '自动', '永久', 'T(2026-12-27T00:00:00Z)']);
  });
});
