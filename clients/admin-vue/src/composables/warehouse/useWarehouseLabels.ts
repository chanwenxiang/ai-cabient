import { type Ref } from 'vue';
import type { Router } from 'vue-router';
import { displayLabel } from '@aicabinet/shared-dict';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehouseLabelRow = AdminDynamicRow;

export type UseWarehouseLabelsDeps = {
  suppliers: Ref<WarehouseLabelRow[]>;
  warehouses: Ref<WarehouseLabelRow[]>;
  devices: Ref<WarehouseLabelRow[]>;
  skus: Ref<WarehouseLabelRow[]>;
  router: Router;
};

/**
 * 仓储列表展示文案：供应商/仓库/设备/SKU 名、状态标签、效期。
 *
 * 🔴 D28-B10：金额**不在这里**。此前的 `money()` 是第 4 套分→元实现（纯数字），
 * 拼进模板的 `¥${money(x)}` 后负数渲染成 `¥-5.00`（规范 `yuanText` 出 `-¥5.00`）。
 * 金额格式化器一律由组件自己 `import { yuanText } from '@/utils/display'` ——
 * 经 props 注入的格式化器，`check:money-yuan-prefix` 看不到它带不带 ¥。
 */
export function useWarehouseLabels(deps: UseWarehouseLabelsDeps) {
  function returnStatusLabel(status?: string) {
    const code = (status || 'COMPLETED').toUpperCase();
    if (code === 'COMPLETED') return displayLabel('order_status', 'COMPLETED');
    if (code === 'CANCELLED') return displayLabel('order_status', 'CANCELLED');
    // L-08：采购退货作废写入 VOIDED，order_status 族无此码（那是消费者订单族），
    // 此前回落裸码「VOIDED」；退货状态全集即 COMPLETED/CANCELLED/VOIDED。
    if (code === 'VOIDED') return '已作废';
    return status || displayLabel('order_status', 'COMPLETED');
  }

  function supplierName(id: string) {
    return deps.suppliers.value.find((s) => s.supplierId === id)?.supplierName || id || '无';
  }

  function warehouseName(id: string) {
    return deps.warehouses.value.find((w) => w.warehouseId === id)?.warehouseName || id || '无';
  }

  function transferStatusLabel(status?: string) {
    if (!status) return '';
    // H-03（V647）：专用族 warehouse_transfer_status，含 PARTIALLY_RECEIVED 部分收货；
    // 此前借别族标签且部分收货显示裸码。
    return displayLabel('warehouse_transfer_status', String(status).toUpperCase(), status);
  }

  function deviceName(id?: string, snapshot?: string | null) {
    const snap = snapshot != null ? String(snapshot).trim() : '';
    if (snap) return snap;
    const deviceId = id != null ? String(id) : '';
    if (!deviceId) return '无';
    return deps.devices.value.find((d) => d.deviceId === deviceId)?.deviceName || deviceId;
  }

  function skuName(id?: string) {
    const skuId = id != null ? String(id) : '';
    if (!skuId) return '无';
    return deps.skus.value.find((s) => s.skuId === skuId)?.skuName || skuId;
  }

  function suggestionReasonText(code: string) {
    return displayLabel('purchase_suggestion_reason', code, '暂无');
  }

  function payableStatusText(code: string) {
    return displayLabel('supplier_payable_status', code, '暂无');
  }

  function payableStatusType(code: string) {
    const map: Record<string, string> = {
      UNPAID: 'warning',
      PARTIAL: 'primary',
      PAID: 'success',
      CLOSED: 'info'
    };
    return map[code] || 'info';
  }

  function stocktakeModeText(mode: string) {
    return displayLabel('stocktake_mode', mode, '未知');
  }

  function stocktakeStatusText(code: string) {
    return displayLabel('stocktake_status', code, '暂无');
  }

  function stocktakeStatusType(code: string) {
    const map: Record<string, string> = {
      DRAFT: 'info',
      IN_PROGRESS: 'warning',
      COMPLETED: 'success',
      ADJUSTED: 'primary',
      CANCELLED: 'info'
    };
    return map[code] || 'info';
  }

  function stocktakeLineStatusText(code: string) {
    return displayLabel('stocktake_line_status', code, '暂无');
  }

  function stocktakeLineStatusType(code: string) {
    const map: Record<string, string> = {
      PENDING: 'info',
      MATCHED: 'success',
      DIFF: 'danger',
      ADJUSTED: 'primary'
    };
    return map[code] || 'info';
  }

  function openPrint(type: string, query: Record<string, string | number>) {
    const url = deps.router.resolve({ name: 'print', query: { type, ...query } }).href;
    globalThis.open(url, '_blank', 'noopener,noreferrer');
  }

  /** 剩余天数按 Asia/Shanghai 自然日（与后端效期口径一致）；未登记/非法日期返回 null，不假装安全。 */
  function expiryDays(value?: string | null): number | null {
    if (!value) return null;
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(String(value).trim());
    if (!m) return null;
    const expiryUtc = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
    const todayParts = new Intl.DateTimeFormat('en-CA', {
      timeZone: 'Asia/Shanghai',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit'
    }).formatToParts(new Date());
    const part = (t: string) => Number(todayParts.find((p) => p.type === t)?.value);
    const todayUtc = Date.UTC(part('year'), part('month') - 1, part('day'));
    if (!Number.isFinite(expiryUtc) || !Number.isFinite(todayUtc)) return null;
    return Math.round((expiryUtc - todayUtc) / 86400000);
  }

  function expiryText(value?: string | null) {
    const days = expiryDays(value);
    if (days == null) return '未登记到期日';
    if (days < 0) return '已过期';
    if (days === 0) return '今日到期';
    if (days <= 7) return '临期';
    return `${days} 天`;
  }

  function expiryType(value?: string | null) {
    const days = expiryDays(value);
    if (days == null) return 'info';
    if (days < 0) return 'danger';
    if (days <= 7) return 'warning';
    if (days <= 30) return 'primary';
    return 'success';
  }

  return {
    returnStatusLabel,
    supplierName,
    warehouseName,
    transferStatusLabel,
    deviceName,
    skuName,
    suggestionReasonText,
    payableStatusText,
    payableStatusType,
    stocktakeModeText,
    stocktakeStatusText,
    stocktakeStatusType,
    stocktakeLineStatusText,
    stocktakeLineStatusType,
    openPrint,
    expiryDays,
    expiryText,
    expiryType
  };
}
