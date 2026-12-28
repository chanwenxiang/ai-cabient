import { computed, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { csvFileName, decodeCsvBytes, downloadCsv, parseCsvObjects } from '@/utils/csv';

/** 第19轮C面：导入封顶——此前任意大小文件全量读入并逐行发请求，超大文件挂浏览器/打爆接口。 */
const IMPORT_MAX_BYTES = 5 * 1024 * 1024;
const IMPORT_MAX_ROWS = 5000;

/** 导出范围：用于在「只导当前页」时明确告知真实总量，避免静默截断（P2-3/P2-4）。 */
export type CsvExportScope = {
  /** 服务端总条数（未知传 0/缺省） */
  total?: number;
  /** 是否"导出勾选项"模式（勾选优先时不提示） */
  selected?: boolean;
};

/**
 * 逐行导入的结果（2026-12-15 审查 P2）：原先只能回「成功 N 条」，
 * 中途失败时前几行已落库却只弹一句「导入失败」，运营无从知道写了哪几行、哪行报错。
 */
export type CsvImportResult = {
  ok: number;
  failed: number;
  /** 失败明细（行号 + 原因），按行序 */
  errors: string[];
};

/** Shared list CSV export / import with timestamped filenames. */
export function useListCsv(opts: {
  filePrefix: string;
  headers: string[];
  toRows: () => Array<Array<unknown>>;
  /** lineNos 与 rows 对齐，为 CSV 物理行号；报错定位用它，不要按下标推算 */
  onImportRows?: (
    rows: Record<string, string>[],
    lineNos: number[]
  ) => Promise<number | CsvImportResult>;
  scope?: () => CsvExportScope;
}) {
  const importing = ref(false);
  const importInput = ref<HTMLInputElement | null>(null);
  const canImport = computed(() => typeof opts.onImportRows === 'function');

  async function onExport() {
    const rows = opts.toRows();
    if (!rows.length) {
      ElMessage.warning('暂无数据可导出');
      return;
    }
    const scope = opts.scope?.();
    const total = Number(scope?.total) || 0;
    // 只有「未勾选 + 服务端还有更多」才提示：勾选导出是明确的局部意图，不打扰
    if (scope && !scope.selected && total > rows.length) {
      try {
        await ElMessageBox.confirm(
          `内置导出只包含当前页 ${rows.length} 条，服务端共 ${total} 条。` +
            `需要完整数据请使用页面顶部的「全量导出」按钮（如有）。`,
          '导出范围确认',
          { confirmButtonText: '仅导出当前页', cancelButtonText: '取消', type: 'warning' }
        );
      } catch {
        return;
      }
    }
    downloadCsv(csvFileName(opts.filePrefix), opts.headers, rows);
    ElMessage.success(
      total > rows.length
        ? `已导出当前页 ${rows.length} 条（共 ${total} 条）`
        : `已导出 ${rows.length} 条`
    );
  }

  function onDownloadTemplate(sampleRow?: Array<unknown>) {
    downloadCsv(
      csvFileName(`${opts.filePrefix}导入模板`),
      opts.headers,
      sampleRow ? [sampleRow] : []
    );
  }

  function triggerImport() {
    importInput.value?.click();
  }

  async function onImportFile(ev: Event) {
    const input = ev.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    if (!opts.onImportRows) {
      ElMessage.info('当前页面暂不支持导入');
      return;
    }
    importing.value = true;
    try {
      if (file.size > IMPORT_MAX_BYTES) {
        ElMessage.warning('CSV 文件不能超过 5MB，请拆分后导入');
        return;
      }
      const text = decodeCsvBytes(await file.arrayBuffer());
      const { rows: objects, lineNos } = parseCsvObjects(text);
      if (objects.length > IMPORT_MAX_ROWS) {
        ElMessage.warning(`CSV 数据行超过 ${IMPORT_MAX_ROWS} 行上限，请拆分后导入`);
        return;
      }
      if (!objects.length) {
        ElMessage.warning('CSV 无有效数据行');
        return;
      }
      const result = await opts.onImportRows(objects, lineNos);
      if (typeof result === 'number') {
        ElMessage.success(`导入成功 ${result} 条`);
      } else if (result.failed > 0) {
        // 部分成功：先说清成功/失败条数，再列出明细（最多 10 条），不让运营猜哪几行没进去
        ElMessage.warning(`导入完成：成功 ${result.ok} 条，失败 ${result.failed} 条`);
        await ElMessageBox.alert(
          result.errors.slice(0, 10).join('\n') +
            (result.errors.length > 10 ? `\n……其余 ${result.errors.length - 10} 条已省略` : ''),
          `导入失败明细（共 ${result.failed} 条）`,
          { type: 'warning', confirmButtonText: '知道了' }
        );
      } else {
        ElMessage.success(`导入成功 ${result.ok} 条`);
      }
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '导入失败');
    } finally {
      importing.value = false;
    }
  }

  return {
    importing,
    importInput,
    canImport,
    onExport,
    onDownloadTemplate,
    triggerImport,
    onImportFile
  };
}
