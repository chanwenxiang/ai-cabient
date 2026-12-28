import { describe, expect, it } from 'vitest';
import { announcementKnownLabel, parseAnnouncementImportRows } from './announcement-import';

const maps = {
  scopeByLabel: {
    全部用户: 'ALL',
    全部: 'ALL',
    商户: 'MERCHANT',
    消费者: 'CONSUMER',
    ALL: 'ALL',
    MERCHANT: 'MERCHANT',
    CONSUMER: 'CONSUMER'
  },
  priorityByLabel: {
    低: 'LOW',
    普通: 'NORMAL',
    高: 'HIGH',
    紧急: 'URGENT',
    LOW: 'LOW',
    NORMAL: 'NORMAL',
    HIGH: 'HIGH',
    URGENT: 'URGENT'
  },
  statusByLabel: {
    草稿: 'DRAFT',
    已发布: 'PUBLISHED',
    已归档: 'ARCHIVED',
    已删除: 'DELETED',
    DRAFT: 'DRAFT',
    PUBLISHED: 'PUBLISHED',
    ARCHIVED: 'ARCHIVED',
    DELETED: 'DELETED'
  }
};

const row = (over: Record<string, string> = {}) => ({
  标题: '公告一',
  内容: '正文',
  目标: '商户',
  优先级: '高',
  状态: '草稿',
  ...over
});

describe('parseAnnouncementImportRows', () => {
  it('合法行按标签/英文码解析，发布行计数', () => {
    const r = parseAnnouncementImportRows(
      [row(), row({ 标题: '二', 目标: 'consumer', 优先级: 'URGENT', 状态: '已发布' })],
      maps,
      { canPublish: true }
    );
    expect(r.errors).toEqual([]);
    expect(r.valid[0]).toMatchObject({
      rowNo: 2,
      targetScope: 'MERCHANT',
      priority: 'HIGH',
      status: 'DRAFT'
    });
    expect(r.valid[1]).toMatchObject({
      targetScope: 'CONSUMER',
      priority: 'URGENT',
      status: 'PUBLISHED'
    });
    expect(r.draftCount).toBe(1);
    expect(r.publishCount).toBe(1);
  });

  it('未知目标/优先级/状态整行报错跳过，不回落 ALL/NORMAL/草稿', () => {
    const r = parseAnnouncementImportRows(
      [
        row({ 目标: '商戶' }),
        row({ 优先级: '很高' }),
        row({ 状态: '已上架' }),
        row({ 标题: '好行' })
      ],
      maps,
      { canPublish: true }
    );
    expect(r.valid.map((v) => v.title)).toEqual(['好行']);
    expect(r.errors).toHaveLength(3);
    expect(r.errors[0]).toContain('第 2 行');
    expect(r.errors[0]).toContain('未按全部用户处理');
    expect(r.errors[1]).toContain('未按普通处理');
    expect(r.errors[2]).toContain('未按草稿处理');
  });

  it('空白目标/优先级/状态用安全默认值并标记供预览明示', () => {
    const r = parseAnnouncementImportRows([row({ 目标: '', 优先级: '', 状态: '' })], maps, {
      canPublish: false
    });
    expect(r.errors).toEqual([]);
    expect(r.valid[0]).toMatchObject({ targetScope: 'ALL', priority: 'NORMAL', status: 'DRAFT' });
    expect(r.defaultedRowCount).toBe(1);
    expect(r.valid[0].defaultedFields).toHaveLength(3);
  });

  it('标题/内容为空、标题超长、归档/删除状态均跳过并报行号', () => {
    const r = parseAnnouncementImportRows(
      [
        row({ 标题: ' ' }),
        row({ 内容: '' }),
        row({ 标题: 'x'.repeat(257) }),
        row({ 状态: '已归档' })
      ],
      maps,
      { canPublish: true }
    );
    expect(r.valid).toEqual([]);
    expect(r.errors).toHaveLength(4);
    expect(r.errors[3]).toContain('不支持导入');
  });

  it('无发布权限时已发布行跳过、草稿行仍可导入', () => {
    const r = parseAnnouncementImportRows([row({ 状态: '已发布' }), row()], maps, {
      canPublish: false
    });
    expect(r.valid).toHaveLength(1);
    expect(r.publishCount).toBe(0);
    expect(r.errors[0]).toContain('无发布权限');
  });

  it('内容超过 10000 字整行跳过并报行号', () => {
    const r = parseAnnouncementImportRows([row({ 内容: 'x'.repeat(10001) })], maps, {
      canPublish: true
    });
    expect(r.valid).toEqual([]);
    expect(r.errors[0]).toContain('第 2 行');
    expect(r.errors[0]).toContain('10000');
  });

  it('物理行号优先于下标推算：空行/引号内换行后报错与 rowNo 都对齐原文件', () => {
    // 模拟原文件：第4行好行、第7行坏行（中间空行与多行内容已被 CSV 层折叠）
    const r = parseAnnouncementImportRows([row(), row({ 目标: '商戶' })], maps, {
      canPublish: true,
      lineNos: [4, 7]
    });
    expect(r.valid[0].rowNo).toBe(4);
    expect(r.errors[0]).toContain('第 7 行');
    // lineNos 缺失/非法时回落 idx + 2，不报 NaN/第 0 行
    const fallback = parseAnnouncementImportRows([row({ 标题: '' })], maps, {
      canPublish: true,
      lineNos: [0]
    });
    expect(fallback.errors[0]).toContain('第 2 行');
  });

  it('发布时间列不导入时给出警告', () => {
    const r = parseAnnouncementImportRows([row({ 发布时间: '2026-01-01 10:00' })], maps, {
      canPublish: true
    });
    expect(r.warnings[0]).toContain('发布时间');
  });
});

describe('announcementKnownLabel', () => {
  const labels = { NORMAL: '普通', HIGH: '高' };
  it('已知码显标签，未知码显未知不冒充普通，空值用 emptyLabel', () => {
    expect(announcementKnownLabel('HIGH', labels, '普通')).toBe('高');
    expect(announcementKnownLabel('CRITICAL', labels, '普通')).toBe('未知');
    expect(announcementKnownLabel('weird', labels, '普通')).toBe('未知');
    expect(announcementKnownLabel('', labels, '普通')).toBe('普通');
    expect(announcementKnownLabel(null, labels)).toBe('暂无');
  });
});
