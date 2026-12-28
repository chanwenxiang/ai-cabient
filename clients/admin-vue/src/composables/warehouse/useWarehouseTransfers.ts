import { reactive, ref, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { displayLabel } from '@aicabinet/shared-dict';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehouseTransferRow = AdminDynamicRow;

/** V314：收货登记的一行（实收/ 损耗/ 原因）。 */
export interface ReceiveLineInput {
  lineId: string | number;
  receivedQty: number;
  lossQty: number;
  returnedQty?: number;
  lossReason?: string;
  lossNote?: string;
  toBinId?: string | number | null;
}

export type UseWarehouseTransfersDeps = {
  saving: Ref<boolean>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  warehouses: Ref<WarehouseTransferRow[]>;
  loadWarehousesSoft: () => Promise<void>;
};

/**
 * 仓间调拨写路径：新建 / 发运 / 收货 / 取消。
 * 列表加载与筛选项仍留在 WarehouseView。
 */
export interface TransferLineInput {
  skuId: string;
  batchNo: string;
  expiryDate: string;
  fromBinId: string | number | null;
  quantity: number;
  /** 带入时该货位可用量（仅前端提示/校验，后端发运时原子扣减为准） */
  availableQty?: number | null;
}

export function useWarehouseTransfers(deps: UseWarehouseTransfersDeps) {
  const transferDialog = ref(false);
  /** 调出仓货位库存（选择器数据源：SKU/批次/效期/货位/可用量一并带出，不再手输） */
  const fromStockRows = ref<WarehouseTransferRow[]>([]);
  const fromStockLoading = ref(false);
  let fromBinsSeq = 0;
  /** 兼容旧命名：此前 fromBinOptions 是按单行 SKU+批次过滤的货位 */
  const fromBinOptions = fromStockRows;
  const transferForm = reactive({
    fromWarehouseId: '',
    toWarehouseId: '',
    notes: '',
    lines: [] as TransferLineInput[]
  });

  function emptyLine(): TransferLineInput {
    return {
      skuId: '',
      batchNo: '',
      expiryDate: '',
      fromBinId: null,
      quantity: 1,
      availableQty: null
    };
  }

  function lineFromStock(row: WarehouseTransferRow): TransferLineInput {
    const qty = Number(row.quantity) || 0;
    return {
      skuId: String(row.skuId || ''),
      batchNo: String(row.batchNo || ''),
      expiryDate: String(row.expiryDate || '').slice(0, 10),
      fromBinId: (row.binId as string | number | undefined) ?? null,
      quantity: qty > 0 ? qty : 1,
      availableQty: qty > 0 ? qty : null
    };
  }

  function addTransferLine() {
    transferForm.lines.push(emptyLine());
  }

  function removeTransferLine(index: number) {
    transferForm.lines.splice(index, 1);
    if (!transferForm.lines.length) transferForm.lines.push(emptyLine());
  }

  /** 库存勾选带入：同 SKU+批次+货位合并数量，不重复出行 */
  function addStockRowsToTransfer(rows: WarehouseTransferRow[]) {
    for (const row of rows) {
      if (!row.skuId || Number(row.quantity) <= 0) continue;
      const line = lineFromStock(row);
      const existing = transferForm.lines.find(
        (l) =>
          l.skuId === line.skuId &&
          l.batchNo === line.batchNo &&
          String(l.fromBinId ?? '') === String(line.fromBinId ?? '')
      );
      if (existing) {
        existing.quantity = Math.min(
          (existing.availableQty ?? existing.quantity) || existing.quantity,
          existing.quantity + line.quantity
        );
      } else if (
        transferForm.lines.length === 1 &&
        !transferForm.lines[0].skuId &&
        !transferForm.lines[0].fromBinId
      ) {
        transferForm.lines[0] = line;
      } else {
        transferForm.lines.push(line);
      }
    }
  }

  /**
   * 打开新建调拨。prefillRows = 批次库存页勾选行（须同仓，调用方已校验）：
   * SKU/批次/效期直接带入，货位在库存加载后按 SKU+批次唯一匹配自动补。
   */
  async function openTransferCreate(prefillRows?: WarehouseTransferRow[]) {
    const prefill = (prefillRows || []).filter((r) => r.skuId && Number(r.quantity) > 0);
    Object.assign(transferForm, {
      fromWarehouseId:
        (prefill[0]?.warehouseId as string) || deps.warehouses.value[0]?.warehouseId || '',
      toWarehouseId: '',
      notes: '',
      lines: [emptyLine()]
    });
    if (prefill.length) addStockRowsToTransfer(prefill);
    await deps.loadWarehousesSoft();
    if (!transferForm.fromWarehouseId) {
      transferForm.fromWarehouseId = deps.warehouses.value[0]?.warehouseId || '';
    }
    // 调入仓不默认猜第一家之外的仓：留空必选，避免调错仓
    transferDialog.value = true;
    await loadFromBins();
    // 预填行补货位：SKU+批次在调出仓只有一个货位时自动带出，多个则留给运营选
    for (const line of transferForm.lines) {
      if (line.fromBinId || !line.skuId) continue;
      const matches = fromStockRows.value.filter(
        (r) => String(r.skuId) === line.skuId && String(r.batchNo || '') === line.batchNo
      );
      if (matches.length === 1) {
        line.fromBinId = (matches[0].binId as string | number | undefined) ?? null;
        line.availableQty = Number(matches[0].quantity) || null;
        if (!line.expiryDate) line.expiryDate = String(matches[0].expiryDate || '').slice(0, 10);
      }
    }
  }

  /** 拉调出仓全部货位库存（分页拉全，上限 1000 行）供多行选择器带出 */
  async function loadFromBins() {
    const seq = ++fromBinsSeq;
    const warehouseId = transferForm.fromWarehouseId;
    fromStockRows.value = [];
    if (!warehouseId) return;
    fromStockLoading.value = true;
    try {
      const rows: WarehouseTransferRow[] = [];
      for (let pageNo = 0; pageNo < 10; pageNo += 1) {
        const query = new URLSearchParams({
          warehouseId,
          page: String(pageNo),
          size: '100'
        });
        const response = await api.request(AdminEndpoints.warehouseBinsStock(query), 'GET');
        const items = Array.isArray(response)
          ? response
          : (response as { items?: WarehouseTransferRow[] }).items || [];
        rows.push(...items);
        if (items.length < 100) break;
      }
      // 快速切换调出仓时旧仓响应不得覆盖新仓库存（会带出旧仓货位建单）
      if (seq !== fromBinsSeq) return;
      fromStockRows.value = rows.filter((row) => Number(row.quantity) > 0 && row.skuId);
    } catch (e) {
      if (seq === fromBinsSeq) ElMessage.error(errorMessage(e, '加载调出仓库存失败'));
    } finally {
      if (seq === fromBinsSeq) fromStockLoading.value = false;
    }
  }

  /** 调出仓变更：已选行属于旧仓库存，整表重置（防跨仓串行） */
  async function onFromWarehouseChange() {
    transferForm.lines = [emptyLine()];
    await loadFromBins();
  }

  async function saveTransfer() {
    if (deps.saving.value) return;
    if (!transferForm.fromWarehouseId || !transferForm.toWarehouseId) {
      ElMessage.warning('请选择调出仓与调入仓');
      return;
    }
    if (transferForm.fromWarehouseId === transferForm.toWarehouseId) {
      ElMessage.warning('调出仓与调入仓不能相同');
      return;
    }
    const lines = transferForm.lines.filter((l) => l.skuId || l.fromBinId);
    if (!lines.length) {
      ElMessage.warning('请至少添加一行调拨明细（从库存勾选带入或选择货位库存）');
      return;
    }
    // 同货位+SKU+批次多行合并校验可用量，防拆行绕过单行上限
    const byKey = new Map<string, number>();
    for (const [index, line] of lines.entries()) {
      const label = `第 ${index + 1} 行`;
      if (!line.skuId.trim() || !line.batchNo.trim()) {
        ElMessage.warning(`${label}缺少 SKU/批次，请从库存选择带出`);
        return;
      }
      if (!line.fromBinId) {
        ElMessage.warning(`${label}请选择来源货位`);
        return;
      }
      if (!line.expiryDate) {
        ElMessage.warning(`${label}缺少有效期，请从库存选择带出`);
        return;
      }
      if (!Number.isInteger(line.quantity) || line.quantity <= 0) {
        ElMessage.warning(`${label}调拨数量必须为正整数`);
        return;
      }
      const key = `${line.fromBinId}|${line.skuId}|${line.batchNo}`;
      const total = (byKey.get(key) || 0) + line.quantity;
      byKey.set(key, total);
      if (line.availableQty != null && total > line.availableQty) {
        ElMessage.warning(
          `${label}数量超过货位可用量 ${line.availableQty}（同货位多行合计 ${total}）`
        );
        return;
      }
    }
    deps.saving.value = true;
    try {
      // 后端 CreateWarehouseTransferRequest.lines[] 已支持多行一单（核实于 DTO）
      await api.request(AdminEndpoints.warehouseTransfers(), 'POST', {
        fromWarehouseId: transferForm.fromWarehouseId,
        toWarehouseId: transferForm.toWarehouseId,
        notes: transferForm.notes,
        lines: lines.map((l) => ({
          skuId: l.skuId.trim(),
          batchNo: l.batchNo.trim(),
          expiryDate: l.expiryDate,
          fromBinId: l.fromBinId,
          quantity: l.quantity
        }))
      });
      transferDialog.value = false;
      ElMessage.success(`调拨单已创建（${lines.length} 行）`);
      deps.loadedTabs.value.delete('transfers');
      await deps.loadTab('transfers', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '创建失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  /**
   * 动库存动作的二次确认（R2-A5）：发运扣调出仓、收货加调入仓，一点即发风险太高。
   * 用 then/catch 收口，避免 MessageBox 的 reject('cancel') 冒泡到 PageErrorBoundary。
   */
  async function confirmWrite(content: string, title: string): Promise<boolean> {
    return ElMessageBox.confirm(content, title, {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    })
      .then(() => true)
      .catch(() => false);
  }

  async function shipTransfer(row: WarehouseTransferRow) {
    if (deps.saving.value) return; // R4-A25：在途防连点
    // 确认框阶段就占位：只在确认后置位时双击能开两个确认框、重复发运
    deps.saving.value = true;
    if (
      !(await confirmWrite(`确认发运调拨单 ${row.transferId}？发运即扣减调出仓库存。`, '确认发运'))
    ) {
      deps.saving.value = false;
      return;
    }
    try {
      await api.request(AdminEndpoints.warehouseTransferShip(row.transferId), 'POST');
      ElMessage.success('已发运');
      deps.loadedTabs.value.delete('transfers');
      await deps.loadTab('transfers', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '发运失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  /**
   * V314 真正收货（带损耗登记）。
   *
   * @param lines 各行实收/损耗；**缺省 = 全部按「全部到齐」**（旧的「只点收货」流程不受影响）
   */
  async function receiveTransfer(row: WarehouseTransferRow, lines?: ReceiveLineInput[]) {
    if (deps.saving.value) return; // R4-A25：在途防连点
    // 带明细的表单提交由表单自身承担确认；只有「一键全部到齐」需要二次确认
    const hasLines = Boolean(lines && lines.length);
    if (!hasLines) {
      // 后端必须逐行登记（缺行 400），不存在一键全部到齐；走收货登记弹窗
      ElMessage.warning('请在收货登记中逐行确认实收数量');
      return;
    }
    deps.saving.value = true;
    if (
      !hasLines &&
      !(await confirmWrite(
        `确认按「全部到齐」收货入库？收货即增加调入仓库存（有损耗请走明细登记）。`,
        '确认收货'
      ))
    ) {
      deps.saving.value = false;
      return;
    }
    try {
      await api.request(
        AdminEndpoints.warehouseTransferReceive(row.transferId),
        'POST',
        hasLines ? { lines } : undefined
      );
      ElMessage.success('已收货入库');
      deps.loadedTabs.value.delete('transfers');
      await deps.loadTab('transfers', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '收货失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  async function cancelTransfer(row: WarehouseTransferRow) {
    if (deps.saving.value) return; // R4-A25：在途防连点
    deps.saving.value = true;
    if (!(await confirmWrite(`确认取消调拨单 ${row.transferId}？取消后不可恢复。`, '取消调拨单'))) {
      deps.saving.value = false;
      return;
    }
    try {
      await api.request(AdminEndpoints.warehouseTransferCancel(row.transferId), 'POST');
      ElMessage.success(displayLabel('order_status', 'CANCELLED'));
      deps.loadedTabs.value.delete('transfers');
      await deps.loadTab('transfers', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '取消失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  return {
    transferDialog,
    transferForm,
    fromBinOptions,
    fromStockRows,
    fromStockLoading,
    openTransferCreate,
    loadFromBins,
    onFromWarehouseChange,
    addTransferLine,
    removeTransferLine,
    addStockRowsToTransfer,
    saveTransfer,
    shipTransfer,
    receiveTransfer,
    cancelTransfer
  };
}
