import { computed, reactive, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehouseBinRow = AdminDynamicRow;

export type UseWarehouseBinsDeps = {
  saving: Ref<boolean>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  bins: Ref<WarehouseBinRow[]>;
  binStock: Ref<WarehouseBinRow[]>;
  skus: Ref<WarehouseBinRow[]>;
  filterWarehouseId: Ref<string>;
  activeWarehouses: ComputedRef<WarehouseBinRow[]>;
  loadWarehousesSoft: () => Promise<void>;
  ensureMeta: () => Promise<void>;
};

function localDate() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

/** S-06：货位入库幂等键——每次打开弹窗生成一次，失败重试复用同键，成功后随下次打开换新键。 */
function newBinInboundRequestId(): string {
  return `bin-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

/**
 * 货位写路径：档案增改 / 入库到货位 / 货位移库。
 * 列表加载与筛选项仍留在 WarehouseView。
 */
export function useWarehouseBins(deps: UseWarehouseBinsDeps) {
  const binDialog = ref(false);
  const binInboundDialog = ref(false);
  const binMoveDialog = ref(false);

  const binForm = reactive<WarehouseBinRow>({
    editing: false,
    warehouseId: '',
    binCode: '',
    binName: '',
    status: 'ACTIVE'
  });
  const binInboundForm = reactive<WarehouseBinRow>({
    warehouseId: '',
    binCode: '',
    skuId: '',
    batchNo: '',
    productionDate: localDate(),
    expiryDate: '',
    quantity: 1,
    requestId: ''
  });
  const binMoveForm = reactive<WarehouseBinRow>({
    fromBinId: null,
    toBinId: null,
    skuId: '',
    batchNo: '',
    quantity: 1
  });

  const allBins = computed(() => deps.bins.value);
  const sourceBinSkus = computed(() => {
    const rows = deps.binStock.value.filter((r) => r.binId === binMoveForm.fromBinId);
    const map = new Map<string, WarehouseBinRow>();
    for (const r of rows) {
      if (!map.has(r.skuId)) {
        map.set(r.skuId, { skuId: r.skuId, skuName: r.skuName });
      }
    }
    return [...map.values()];
  });
  // 移库按单个批次：最大值只算该批次，不汇总同 SKU 全部批次（此前高估可移量）
  const sourceBinMaxQty = computed(() =>
    deps.binStock.value
      .filter(
        (r) =>
          r.binId === binMoveForm.fromBinId &&
          r.skuId === binMoveForm.skuId &&
          (!binMoveForm.batchNo || r.batchNo === String(binMoveForm.batchNo).trim())
      )
      .reduce((s, r) => s + (Number(r.quantity) || 0), 0)
  );

  function activeBinsFor(warehouseId: string) {
    return deps.bins.value.filter((b) => b.warehouseId === warehouseId && b.status === 'ACTIVE');
  }

  function binLabel(b: WarehouseBinRow) {
    const base = b.binName ? `${b.binCode} · ${b.binName}` : b.binCode;
    const wh = b.warehouseName || b.warehouseId;
    const status = b.status && b.status !== 'ACTIVE' ? '（停用）' : '';
    return `${wh ? `${wh} / ` : ''}${base}${status}`;
  }

  function openBinDialog(row?: WarehouseBinRow) {
    Object.assign(binForm, {
      editing: !!row,
      warehouseId: row?.warehouseId || deps.activeWarehouses.value[0]?.warehouseId || '',
      binCode: row?.binCode || '',
      binName: row?.binName || '',
      status: row?.status || 'ACTIVE'
    });
    binDialog.value = true;
  }

  async function saveBin() {
    if (!binForm.warehouseId || !binForm.binCode.trim()) {
      return ElMessage.warning('请填写仓库和货位编码');
    }
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.warehouseBins, 'PUT', {
        warehouseId: binForm.warehouseId,
        binCode: binForm.binCode.trim(),
        binName: binForm.binName,
        status: binForm.status
      });
      binDialog.value = false;
      ElMessage.success('货位已保存');
      deps.loadedTabs.value.delete('bins');
      await deps.loadTab('bins', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '保存失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  function onBinInboundWarehouse() {
    const first = activeBinsFor(binInboundForm.warehouseId)[0];
    binInboundForm.binCode = first?.binCode || '';
  }

  async function openBinInbound() {
    Object.assign(binInboundForm, {
      warehouseId:
        deps.filterWarehouseId.value || deps.activeWarehouses.value[0]?.warehouseId || '',
      binCode: '',
      skuId: deps.skus.value[0]?.skuId || '',
      batchNo: '',
      productionDate: localDate(),
      expiryDate: '',
      quantity: 1,
      requestId: newBinInboundRequestId()
    });
    binInboundDialog.value = true;
    try {
      await Promise.all([deps.loadWarehousesSoft(), deps.ensureMeta()]);
    } catch {
      /* 保留旧值 */
    }
    // 用户已选货位时不被异步加载覆盖
    if (!binInboundForm.binCode) onBinInboundWarehouse();
  }

  async function saveBinInbound() {
    if (
      !binInboundForm.warehouseId ||
      !binInboundForm.binCode ||
      !binInboundForm.skuId ||
      !binInboundForm.batchNo.trim() ||
      !binInboundForm.expiryDate
    ) {
      return ElMessage.warning('请完整填写仓库、货位、商品、批次和到期日');
    }
    // P2：入库数量必须为正整数（原 `Number(...) || 0` 可提交 0）
    if (
      !Number.isInteger(Number(binInboundForm.quantity)) ||
      Number(binInboundForm.quantity) <= 0
    ) {
      return ElMessage.warning('入库数量必须为正整数');
    }
    const today = localDate();
    if (String(binInboundForm.expiryDate) < today) {
      return ElMessage.warning('到期日已过期，已过期批次不能入库到货位');
    }
    if (binInboundForm.productionDate && String(binInboundForm.productionDate) > today) {
      return ElMessage.warning('生产日期不能晚于今天');
    }
    if (
      binInboundForm.productionDate &&
      String(binInboundForm.productionDate) > String(binInboundForm.expiryDate)
    ) {
      return ElMessage.warning('生产日期不能晚于到期日');
    }
    deps.saving.value = true;
    try {
      const requestId = String(binInboundForm.requestId || '') || newBinInboundRequestId();
      binInboundForm.requestId = requestId;
      const created = await api.request<{ docNo?: string }>(
        AdminEndpoints.warehouseBinsStockInbound,
        'POST',
        {
          warehouseId: binInboundForm.warehouseId,
          binCode: binInboundForm.binCode,
          skuId: binInboundForm.skuId,
          batchNo: binInboundForm.batchNo.trim(),
          productionDate: binInboundForm.productionDate,
          expiryDate: binInboundForm.expiryDate,
          quantity: Number(binInboundForm.quantity) || 0,
          requestId
        }
      );
      binInboundForm.requestId = '';
      binInboundDialog.value = false;
      ElMessage.success(
        created?.docNo
          ? `已提交货位入库审批（单号 ${created.docNo}），审批通过后入账`
          : '已提交货位入库审批'
      );
      deps.loadedTabs.value.delete('bins');
      await deps.loadTab('bins', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '入库失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  function onBinMoveSource() {
    const first = sourceBinSkus.value[0];
    binMoveForm.skuId = first?.skuId || '';
    const firstBatch = deps.binStock.value.find(
      (r) => r.binId === binMoveForm.fromBinId && r.skuId === binMoveForm.skuId
    );
    binMoveForm.batchNo = firstBatch?.batchNo || '';
    binMoveForm.quantity = 1;
    // 目标默认同仓启用货位（跨仓/停用目标后端必拒，不让用户选完才报错）
    const from = deps.bins.value.find((b) => b.binId === binMoveForm.fromBinId);
    const target = deps.bins.value.find(
      (b) =>
        b.binId !== binMoveForm.fromBinId &&
        b.warehouseId === from?.warehouseId &&
        b.status === 'ACTIVE'
    );
    binMoveForm.toBinId = target?.binId ?? null;
  }

  async function openBinMove() {
    const firstWithStock = deps.bins.value.find((b) =>
      deps.binStock.value.some((r) => r.binId === b.binId)
    );
    Object.assign(binMoveForm, {
      fromBinId: firstWithStock?.binId ?? allBins.value[0]?.binId ?? null,
      toBinId: null,
      skuId: '',
      batchNo: '',
      quantity: 1
    });
    binMoveDialog.value = true;
    onBinMoveSource();
  }

  async function saveBinMove() {
    if (
      binMoveForm.fromBinId == null ||
      binMoveForm.toBinId == null ||
      !binMoveForm.skuId ||
      !binMoveForm.batchNo.trim()
    ) {
      return ElMessage.warning('请完整填写源/目标货位、商品和批次');
    }
    // P2：数量正整数 + 源/目标货位不得相同
    if (!Number.isInteger(Number(binMoveForm.quantity)) || Number(binMoveForm.quantity) <= 0) {
      return ElMessage.warning('移库数量必须为正整数');
    }
    if (binMoveForm.fromBinId === binMoveForm.toBinId) {
      return ElMessage.warning('源货位与目标货位不能相同');
    }
    const from = deps.bins.value.find((b) => b.binId === binMoveForm.fromBinId);
    const to = deps.bins.value.find((b) => b.binId === binMoveForm.toBinId);
    if (from && to && from.warehouseId !== to.warehouseId) {
      return ElMessage.warning('目标货位必须与源货位在同一仓库');
    }
    if (to && to.status !== 'ACTIVE') {
      return ElMessage.warning('目标货位已停用，不能移入');
    }
    if (sourceBinMaxQty.value <= 0) {
      return ElMessage.warning('源货位没有该商品该批次的库存，请核对批次');
    }
    if (Number(binMoveForm.quantity) > sourceBinMaxQty.value) {
      return ElMessage.warning(`移库数量不能超过该批次库存 ${sourceBinMaxQty.value}`);
    }
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.warehouseBinsStockMove, 'POST', {
        fromBinId: binMoveForm.fromBinId,
        toBinId: binMoveForm.toBinId,
        skuId: binMoveForm.skuId,
        batchNo: binMoveForm.batchNo.trim(),
        quantity: Number(binMoveForm.quantity) || 0
      });
      binMoveDialog.value = false;
      ElMessage.success('移库完成');
      deps.loadedTabs.value.delete('bins');
      await deps.loadTab('bins', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '移库失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  return {
    binDialog,
    binInboundDialog,
    binMoveDialog,
    binForm,
    binInboundForm,
    binMoveForm,
    allBins,
    sourceBinSkus,
    sourceBinMaxQty,
    activeBinsFor,
    binLabel,
    openBinDialog,
    saveBin,
    onBinInboundWarehouse,
    openBinInbound,
    saveBinInbound,
    onBinMoveSource,
    openBinMove,
    saveBinMove
  };
}
