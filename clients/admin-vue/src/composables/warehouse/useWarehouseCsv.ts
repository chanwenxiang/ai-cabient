import { computed, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api, downloadAuthFile } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useListCsv } from '@/composables/useListCsv';
import { csvFileName } from '@/utils/csv';
import { errorMessage } from '@/utils/error-message';
import { dictLabel, displayLabel } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import type { WarehouseFilterRow } from './useWarehouseListFilters';

export type UseWarehouseCsvDeps = {
  tab: Ref<string>;
  selectedKeys: Ref<Array<string | number>>;
  filterWarehouseId: Ref<string>;
  /** 列表关键词：服务端导出接口不接它，导出前需向运营说明口径差。 */
  keyword: Ref<string>;
  /** D28-B5：出库导出跟随状态筛选（'actionable' 是组合口径，导全量）。 */
  filterOutboundStatus: Ref<string>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  warehouses: Ref<WarehouseFilterRow[]>;
  suppliers: Ref<WarehouseFilterRow[]>;
  purchaseOrders: Ref<WarehouseFilterRow[]>;
  purchaseReturns: Ref<WarehouseFilterRow[]>;
  outbounds: Ref<WarehouseFilterRow[]>;
  inventory: Ref<WarehouseFilterRow[]>;
  movements: Ref<WarehouseFilterRow[]>;
  filteredSuppliers: Ref<WarehouseFilterRow[]>;
  filteredPurchaseOrders: Ref<WarehouseFilterRow[]>;
  filteredPurchaseReturns: Ref<WarehouseFilterRow[]>;
  filteredOutbounds: Ref<WarehouseFilterRow[]>;
  filteredInTransit: Ref<WarehouseFilterRow[]>;
  pickSelected: <T extends WarehouseFilterRow>(all: T[]) => T[];
  statusCode: (raw: string | undefined, fallback?: string) => string;
  supplierName: (id: string) => string;
  warehouseName: (id: string) => string;
  deviceName: (id?: string, snapshot?: string | null) => string;
  skuName: (id?: string) => string;
  returnStatusLabel: (status?: string) => string;
  expiryText: (value: string) => string;
  formatAge: (ms: number) => string;
  transitAgeMs: (row: WarehouseFilterRow) => number;
  isTransitOverdue: (row: WarehouseFilterRow) => boolean;
};

/**
 * D28-B8：哪些 tab 的「导出」真的导得出来——服务端全量导出支持的 tab ∪ 只有客户端导出的 tab
 * （`transit`）。页面按这个集合决定显不显示按钮：此前按钮恒显示，点在没有 exporter 的 tab
 * （盘点/货位/建议/应付/调拨/月结/渠道导入）上就是**静默空转**，用户以为导了。
 */
const SERVER_EXPORT_TABS = new Set([
  'warehouses',
  'suppliers',
  'purchase',
  'returns',
  'inventory',
  'outbounds',
  'movements'
]);
export const WAREHOUSE_EXPORTABLE_TABS = new Set([...SERVER_EXPORT_TABS, 'transit']);

/**
 * 仓储 CSV：主数据导入模板、各 Tab 客户端导出、服务端全量导出分流。
 */
export function useWarehouseCsv(deps: UseWarehouseCsvDeps) {
  const {
    onExport: exportWarehouses,
    importing: importingWarehouses,
    importInput: warehouseImportInput,
    onDownloadTemplate: downloadWarehouseTemplate,
    triggerImport: triggerWarehouseImport,
    onImportFile: onWarehouseImportFile
  } = useListCsv({
    filePrefix: '仓库概览',
    headers: ['仓库名称', '仓库编号', '地址', '状态'],
    toRows: () =>
      deps
        .pickSelected(deps.warehouses.value)
        .map((row) => [
          row.warehouseName || row.warehouseId,
          row.warehouseId,
          row.address || '',
          dictLabel('warehouse_status', row.status || 'ACTIVE')
        ]),
    onImportRows: async (rows, lineNos) => {
      // 2026-12-15 审查 P2：逐行隔离 —— 原来第一行报错就整体抛出，前面已写入的行留在库里，
      // 列表却因为异常没刷新，运营只看到一句「导入失败」。
      let ok = 0;
      const errors: string[] = [];
      for (const [index, row] of rows.entries()) {
        const warehouseId = (row['仓库编号'] || row.warehouseId || '').trim() || 'new';
        const warehouseName = (row['仓库名称'] || row.warehouseName || '').trim();
        if (!warehouseName) {
          errors.push(`第 ${lineNos[index] ?? index + 2} 行：缺少仓库名称`);
          continue;
        }
        try {
          await api.request(AdminEndpoints.warehouseItem(warehouseId), 'PUT', {
            warehouseName,
            address: (row['地址'] || row.address || '').trim(),
            status: deps.statusCode(row['状态'] || row.status)
          });
          ok++;
        } catch (e) {
          errors.push(
            `第 ${lineNos[index] ?? index + 2} 行（${warehouseName}）：${errorMessage(e)}`
          );
        }
      }
      deps.loadedTabs.value.delete('warehouses');
      try {
        await deps.loadTab('warehouses', true);
      } catch (e) {
        errors.push(`导入后刷新列表失败：${errorMessage(e)}`);
      }
      return { ok, failed: errors.length, errors };
    }
  });

  const {
    onExport: exportSuppliers,
    importing: importingSuppliers,
    importInput: supplierImportInput,
    onDownloadTemplate: downloadSupplierTemplate,
    triggerImport: triggerSupplierImport,
    onImportFile: onSupplierImportFile
  } = useListCsv({
    filePrefix: '供应商',
    headers: ['供应商', '供应商编号', '联系人', '联系电话', '状态'],
    toRows: () =>
      deps
        .pickSelected(deps.filteredSuppliers.value)
        .map((row) => [
          row.supplierName || row.supplierId,
          row.supplierId,
          row.contactName || '',
          row.contactPhone || '',
          dictLabel('supplier_status', row.status)
        ]),
    onImportRows: async (rows, lineNos) => {
      // 2026-12-15 审查 P2：逐行隔离 + 失败明细（同仓库导入口径）。
      let ok = 0;
      const errors: string[] = [];
      for (const [index, row] of rows.entries()) {
        const supplierId = (row['供应商编号'] || row.supplierId || '').trim() || 'new';
        const supplierName = (row['供应商'] || row.supplierName || '').trim();
        if (!supplierName) {
          errors.push(`第 ${lineNos[index] ?? index + 2} 行：缺少供应商名称`);
          continue;
        }
        try {
          // 空联系人/电话表示导入未提供：传 undefined 保留存量，传空串会清空已有联系方式。
          const contactName = (row['联系人'] || row.contactName || '').trim();
          const contactPhone = (row['联系电话'] || row.contactPhone || '').trim();
          await api.request(AdminEndpoints.supplier(supplierId), 'PUT', {
            supplierId,
            supplierName,
            contactName: contactName || undefined,
            contactPhone: contactPhone || undefined,
            status: deps.statusCode(row['状态'] || row.status)
          });
          ok++;
        } catch (e) {
          errors.push(
            `第 ${lineNos[index] ?? index + 2} 行（${supplierName}）：${errorMessage(e)}`
          );
        }
      }
      deps.loadedTabs.value.delete('suppliers');
      try {
        await deps.loadTab('suppliers', true);
      } catch (e) {
        errors.push(`导入后刷新列表失败：${errorMessage(e)}`);
      }
      return { ok, failed: errors.length, errors };
    }
  });

  const importing = computed(() => importingWarehouses.value || importingSuppliers.value);

  function onDownloadImportTemplate() {
    if (deps.tab.value === 'warehouses') {
      downloadWarehouseTemplate([
        '示例中心仓',
        '', // 留空：导入时系统发 12 位编号
        '', // 地址用运营 AddressPicker/导入填写，勿写死城市
        displayLabel('warehouse_status', 'ACTIVE')
      ]);
    } else if (deps.tab.value === 'suppliers') {
      downloadSupplierTemplate([
        '示例饮品供应商',
        '', // 留空：导入时系统发号
        '',
        '',
        displayLabel('supplier_status', 'ACTIVE')
      ]);
    }
  }

  function triggerImport() {
    if (deps.tab.value === 'warehouses') triggerWarehouseImport();
    else if (deps.tab.value === 'suppliers') triggerSupplierImport();
  }

  const { onExport: exportPurchase } = useListCsv({
    filePrefix: '采购单',
    headers: ['采购单', '外部单号', '供应商', '入库仓库', '状态'],
    toRows: () =>
      deps
        .pickSelected(deps.filteredPurchaseOrders.value)
        .map((row) => [
          row.purchaseOrderId,
          row.refNo || '未填写',
          deps.supplierName(row.supplierId),
          deps.warehouseName(row.warehouseId),
          dictLabel('purchase_order_status', row.status)
        ])
  });

  const { onExport: exportReturns } = useListCsv({
    filePrefix: '采购退货',
    headers: ['退货单', '采购单', '供应商', '仓库', '状态', '创建时间'],
    toRows: () =>
      deps
        .pickSelected(deps.filteredPurchaseReturns.value)
        .map((row) => [
          row.returnId,
          row.purchaseOrderId,
          deps.supplierName(row.supplierId),
          deps.warehouseName(row.warehouseId),
          deps.returnStatusLabel(row.status),
          formatDateTime(row.createdAt)
        ])
  });

  const { onExport: exportOutbounds } = useListCsv({
    filePrefix: '出库单',
    headers: ['出库单', '路线', '出库仓库', '状态', '创建时间'],
    toRows: () =>
      deps
        .pickSelected(deps.filteredOutbounds.value)
        .map((row) => [
          row.outboundId,
          row.routeId || '',
          deps.warehouseName(row.warehouseId),
          dictLabel('warehouse_outbound_status', row.status),
          formatDateTime(row.createdAt)
        ])
  });

  const { onExport: exportTransit } = useListCsv({
    filePrefix: '已领未上柜',
    headers: [
      '出库单',
      '目标设备',
      '商品',
      '批次',
      '数量',
      '状态',
      '未上柜时长',
      '是否超时',
      '领货时间'
    ],
    toRows: () =>
      deps
        .pickSelected(deps.filteredInTransit.value)
        .map((row) => [
          row.outboundId,
          deps.deviceName(row.deviceId, row.deviceName),
          deps.skuName(row.skuId),
          row.batchNo || '',
          row.quantity,
          dictLabel('in_transit_status', row.status),
          deps.formatAge(deps.transitAgeMs(row)),
          deps.isTransitOverdue(row) ? '是' : '否',
          formatDateTime(row.createdAt)
        ])
  });

  const { onExport: exportInventory } = useListCsv({
    filePrefix: '批次库存',
    headers: ['仓库', '商品', '批次', '生产日期', '到期日期', '库存', '效期'],
    toRows: () =>
      deps
        .pickSelected(deps.inventory.value)
        .map((row) => [
          deps.warehouseName(row.warehouseId),
          deps.skuName(row.skuId),
          row.batchNo || '',
          row.productionDate || '',
          row.expiryDate || '',
          row.quantity,
          deps.expiryText(row.expiryDate)
        ])
  });

  const { onExport: exportMovements } = useListCsv({
    filePrefix: '库存流水',
    headers: ['流水', '类型', '商品', '批次', '变动', '关联业务', '关联单号', '时间'],
    toRows: () =>
      deps
        .pickSelected(deps.movements.value)
        .map((row) => [
          row.movementId,
          dictLabel('warehouse_movement_type', row.movementType),
          deps.skuName(row.skuId),
          row.batchNo || '',
          row.deltaQty,
          dictLabel('business_reference_type', row.refType),
          row.refId || '',
          formatDateTime(row.createdAt)
        ])
  });

  const exporters: Record<string, () => void> = {
    warehouses: exportWarehouses,
    suppliers: exportSuppliers,
    purchase: exportPurchase,
    returns: exportReturns,
    outbounds: exportOutbounds,
    transit: exportTransit,
    inventory: exportInventory,
    movements: exportMovements
  };

  /**
   * D28-B3：服务端导出现在跟随页面筛选——inventory/movements 带 warehouseId（这两个 tab 已强制
   * 选仓）、outbounds 带真实 status。后端 `/warehouse/export` 相应新增了可选参数；
   * 未选仓/「待处理」组合口径时退回旧行为（默认仓 / 全量）。
   */
  function serverExportParams(): { warehouseId?: string; status?: string } {
    const opts: { warehouseId?: string; status?: string } = {};
    if (deps.tab.value === 'inventory' || deps.tab.value === 'movements') {
      const wh = deps.filterWarehouseId.value.trim();
      if (wh) opts.warehouseId = wh;
    } else if (deps.tab.value === 'outbounds') {
      const st = deps.filterOutboundStatus.value.trim();
      if (st && st !== 'actionable') opts.status = st;
    }
    return opts;
  }

  async function onExport() {
    const currentRows = (() => {
      switch (deps.tab.value) {
        case 'warehouses':
          return deps.warehouses.value;
        case 'suppliers':
          return deps.suppliers.value;
        case 'purchase':
          return deps.purchaseOrders.value;
        case 'returns':
          return deps.purchaseReturns.value;
        case 'inventory':
          return deps.inventory.value;
        case 'outbounds':
          return deps.outbounds.value;
        // 🔴 缺这一支时勾选库存流水行会落 default:[] ⇒ partial 恒 false ⇒
        // 页头写「导出选中 (N)」却走服务端全量导出
        case 'movements':
          return deps.movements.value;
        default:
          return [];
      }
    })();
    const partial =
      deps.selectedKeys.value.length > 0 && deps.selectedKeys.value.length < currentRows.length;
    if (partial || !SERVER_EXPORT_TABS.has(deps.tab.value)) {
      exporters[deps.tab.value]?.();
      return;
    }
    // 🔴 服务端导出只带 warehouseId/status：关键词（以及采购/退货的仓库口径、隐藏测试单）都不参与
    const kw = deps.keyword.value.trim();
    if (kw) {
      try {
        await ElMessageBox.confirm(
          `导出接口不支持关键词筛选：本次导出的是该页签的全量数据（当前列表已按「${kw}」筛选）。确认继续？`,
          '导出口径提示',
          { type: 'warning', confirmButtonText: '仍然导出', cancelButtonText: '取消' }
        );
      } catch {
        return;
      }
    }
    const labels: Record<string, string> = {
      warehouses: '仓库',
      suppliers: '供应商',
      purchase: '采购单',
      returns: '采购退货',
      inventory: '仓库库存',
      outbounds: '出库单',
      movements: '库存流水'
    };
    try {
      await downloadAuthFile(
        AdminEndpoints.warehouseExport(deps.tab.value, serverExportParams()),
        csvFileName(labels[deps.tab.value] || '仓库')
      );
      ElMessage.success('已导出');
    } catch (e) {
      ElMessage.error(errorMessage(e, '导出失败'));
    }
  }

  return {
    importing,
    warehouseImportInput,
    supplierImportInput,
    onWarehouseImportFile,
    onSupplierImportFile,
    onDownloadImportTemplate,
    triggerImport,
    onExport
  };
}
