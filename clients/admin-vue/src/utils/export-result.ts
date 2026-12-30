import { ElMessage } from 'element-plus';
import type { ExportDownloadResult } from '@/api/client';

/**
 * 服务端导出结果提示（高危18）：downloadAuthFile 返回的 rows/truncated
 * 此前被多处调用方丢弃，截断导出与全量导出长得一模一样，运营拿着少了
 * 一截的 CSV 对账。所有全量导出统一走这里明示范围。
 */
export function notifyExportResult(result: ExportDownloadResult, label = '已导出'): void {
  if (result.truncated) {
    ElMessage.warning(
      `${label} ${result.rows ?? ''} 条（已达导出上限，其余未导出，请缩小筛选范围后分批导出）`
    );
  } else if (result.rows != null) {
    ElMessage.success(`${label}全部 ${result.rows} 条`);
  } else {
    ElMessage.success(label);
  }
}
