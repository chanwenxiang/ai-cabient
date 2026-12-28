/**
 * 公告 CSV 导入校验（2026-12-27）：此前未知目标/优先级静默回落 ALL/NORMAL、
 * 未知状态静默变草稿——笔误可能把公告发给错误受众或意外启用/未启用且无任何提示。
 * 本模块只做纯校验：未知非空值整行报错跳过；空白才用安全默认值
 * （全部用户/普通/草稿），且逐行标记 defaultedFields 供导入前预览明示。
 */

export type AnnouncementImportValidRow = {
  /** CSV 物理行号（原文件行首所在行；空行/引号内换行会使之大于下标 + 2） */
  rowNo: number;
  title: string;
  content: string;
  targetScope: string;
  priority: string;
  status: 'DRAFT' | 'PUBLISHED';
  /** 因空白而套用默认值的字段中文名，预览时明示，不静默 */
  defaultedFields: string[];
};

export type AnnouncementImportParseResult = {
  valid: AnnouncementImportValidRow[];
  /** 整行跳过的错误明细（行号 + 原因），按行序 */
  errors: string[];
  draftCount: number;
  publishCount: number;
  /** 套用了默认值的行数 */
  defaultedRowCount: number;
  /** 非阻断提示（如发布时间列不导入） */
  warnings: string[];
};

export type AnnouncementImportCodeMaps = {
  /** 中文标签或英文码 -> 目标受众码 */
  scopeByLabel: Record<string, string>;
  priorityByLabel: Record<string, string>;
  statusByLabel: Record<string, string>;
};

function lookupCode(map: Record<string, string>, raw: string): string | undefined {
  return map[raw] ?? map[raw.toUpperCase()];
}

/** opts.lineNos 为与 rows 对齐的 CSV 物理行号；缺省按无空行推算。 */
export function parseAnnouncementImportRows(
  rows: Record<string, string>[],
  maps: AnnouncementImportCodeMaps,
  opts: { canPublish: boolean; lineNos?: readonly number[] }
): AnnouncementImportParseResult {
  const valid: AnnouncementImportValidRow[] = [];
  const errors: string[] = [];
  const warnings: string[] = [];
  let publishAtIgnored = 0;

  rows.forEach((row, idx) => {
    const physical = opts.lineNos?.[idx];
    const rowNo =
      typeof physical === 'number' && Number.isInteger(physical) && physical > 0
        ? physical
        : idx + 2;
    const fail = (reason: string) => errors.push(`第 ${rowNo} 行：${reason}`);
    const title = (row['标题'] || row.title || '').trim();
    const content = (row['内容'] || row.content || '').trim();
    if (!title) return fail('标题为空，已跳过');
    if (title.length > 256) return fail(`标题超过 256 字（${title.length} 字），已跳过`);
    if (!content) return fail('内容为空，已跳过');
    if (content.length > 10000) return fail(`内容超过 10000 字（${content.length} 字），已跳过`);

    const defaultedFields: string[] = [];

    const scopeRaw = (row['目标'] || row.targetScope || '').trim();
    let targetScope = 'ALL';
    if (!scopeRaw) {
      defaultedFields.push('目标=全部用户');
    } else {
      const code = lookupCode(maps.scopeByLabel, scopeRaw);
      if (!code) return fail(`目标「${scopeRaw}」无法识别，已跳过（未按全部用户处理）`);
      targetScope = code;
    }

    const priorityRaw = (row['优先级'] || row.priority || '').trim();
    let priority = 'NORMAL';
    if (!priorityRaw) {
      defaultedFields.push('优先级=普通');
    } else {
      const code = lookupCode(maps.priorityByLabel, priorityRaw);
      if (!code) return fail(`优先级「${priorityRaw}」无法识别，已跳过（未按普通处理）`);
      priority = code;
    }

    const statusRaw = (row['状态'] || row.status || '').trim();
    let status: 'DRAFT' | 'PUBLISHED' = 'DRAFT';
    if (!statusRaw) {
      defaultedFields.push('状态=草稿');
    } else {
      const code = lookupCode(maps.statusByLabel, statusRaw);
      if (!code) return fail(`状态「${statusRaw}」无法识别，已跳过（未按草稿处理）`);
      if (code !== 'DRAFT' && code !== 'PUBLISHED') {
        return fail(
          `状态「${statusRaw}」不支持导入，已跳过（仅支持草稿/已发布，归档/删除请导入草稿后手动处理）`
        );
      }
      status = code;
    }
    if (status === 'PUBLISHED' && !opts.canPublish) {
      return fail('状态为已发布但当前账号无发布权限（ops:announcement:publish），已跳过');
    }
    if ((row['发布时间'] || row.publishAt || '').trim()) publishAtIgnored++;

    valid.push({ rowNo, title, content, targetScope, priority, status, defaultedFields });
  });

  if (publishAtIgnored > 0) {
    warnings.push(`${publishAtIgnored} 行带「发布时间」：该列不导入，已发布行以导入时刻为发布时间`);
  }
  return {
    valid,
    errors,
    draftCount: valid.filter((r) => r.status === 'DRAFT').length,
    publishCount: valid.filter((r) => r.status === 'PUBLISHED').length,
    defaultedRowCount: valid.filter((r) => r.defaultedFields.length > 0).length,
    warnings
  };
}

/**
 * 已知码才显中文标签；未知非空码显「未知」，不裸显英文码、也不冒充普通/全部。
 * emptyLabel 仅用于空值（优先级空值按后端默认 NORMAL 显「普通」）。
 */
export function announcementKnownLabel(
  code: string | null | undefined,
  labelByCode: Record<string, string>,
  emptyLabel = '暂无'
): string {
  const raw = (code || '').trim();
  if (!raw) return emptyLabel;
  return labelByCode[raw] ?? labelByCode[raw.toUpperCase()] ?? '未知';
}
