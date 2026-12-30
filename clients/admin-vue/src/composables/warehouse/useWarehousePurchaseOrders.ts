import { nextTick, reactive, ref, computed, type ComputedRef, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { yuanToCents, centsToYuanNumber } from '@/utils/display';
import { errorMessage } from '@/utils/error-message';
import { adminDevWarn } from '@/utils/admin-dev-log';
import { useAuthStore } from '@/stores/auth';
import { managerIdsOf } from '@/composables/warehouse/useWarehouseEntityDialogs';
import {
  emitPurchaseOrderReviewed,
  showPurchaseReviewToast,
  formatPurchaseReviewError
} from '@/utils/purchase-order-sync';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { isSelfSubmitted, selfReviewConfirmText } from '@/utils/approval-assignee';
import { canCancelPurchaseOrder } from '@/utils/purchase-order-cancel';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehousePurchaseRow = AdminDynamicRow;

type PurchaseLineFieldErrors = {
  skuId?: boolean;
  batchNo?: boolean;
  expiryDate?: boolean;
  unitCostYuan?: boolean;
};

export type UseWarehousePurchaseOrdersDeps = {
  saving: Ref<boolean>;
  dialogBootLoading: Ref<boolean>;
  tab: Ref<string>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  purchaseOrders: Ref<WarehousePurchaseRow[]>;
  returnablePurchaseOrders: Ref<WarehousePurchaseRow[]>;
  suggestions: Ref<WarehousePurchaseRow[]>;
  skus: Ref<WarehousePurchaseRow[]>;
  filterWarehouseId: Ref<string>;
  suggestionCoverageDays: Ref<number>;
  activeSuppliers: ComputedRef<WarehousePurchaseRow[]>;
  activeWarehouses: ComputedRef<WarehousePurchaseRow[]>;
  pickSelected: <T extends WarehousePurchaseRow>(all: T[]) => T[];
  loadSuppliersSoft: () => Promise<void>;
  loadWarehousesSoft: () => Promise<void>;
  loadPurchase: () => Promise<void>;
  ensureMeta: () => Promise<void>;
};

function localDate() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

/** 未手填外部单号时，创建采购单用时间戳单号。 */
function defaultPurchaseRefNo() {
  const d = new Date();
  const p = (n: number) => String(n).padStart(2, '0');
  return `PO-${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`;
}

/**
 * 🔴 判据看负责人**集合**，不读 `managerUserId`——那是主责人派生列，
 * V412 多人负责人后它只代表「第一位」，集合里有人它才非空（两者此刻等价），
 * 但集合是唯一真相，别再退回派名列。
 */
function hasWarehouseManager(row: WarehousePurchaseRow) {
  return managerIdsOf(row).length > 0;
}

function isManagedWarehouseId(warehouses: WarehousePurchaseRow[], warehouseId: unknown) {
  const id = String(warehouseId || '');
  return !!id && warehouses.some((w) => String(w.warehouseId) === id);
}

/**
 * 采购单写路径：新建 / 建议生成 / 审批 / 取消 / 收货 / 退货。
 * 列表加载与筛选项仍留在 WarehouseView。
 */
export function useWarehousePurchaseOrders(deps: UseWarehousePurchaseOrdersDeps) {
  const purchaseDialog = ref(false);
  const receiveDialog = ref(false);
  const returnDialog = ref(false);

  const purchaseForm = reactive<WarehousePurchaseRow>({
    supplierId: '',
    warehouseId: '',
    refNo: '',
    notes: '',
    lines: []
  });
  const purchaseFieldErrors = reactive<{
    supplierId: boolean;
    lineErrors: PurchaseLineFieldErrors[];
  }>({ supplierId: false, lineErrors: [] });

  const managedPurchaseWarehouses = computed(() =>
    deps.activeWarehouses.value.filter(hasWarehouseManager)
  );

  function preferredPurchaseWarehouseId() {
    const managed = managedPurchaseWarehouses.value;
    const filterId = deps.filterWarehouseId.value;
    if (filterId && managed.some((w) => w.warehouseId === filterId)) {
      return filterId;
    }
    const uid = Number(useAuthStore().userId);
    // 多人负责人：只要自己在集合里就算「我的仓」（第二负责人此前会被漏掉）
    const mine = managed.find((w) => managerIdsOf(w).includes(uid));
    if (mine?.warehouseId) return String(mine.warehouseId);
    return managed[0]?.warehouseId ? String(managed[0].warehouseId) : '';
  }

  const receiveForm = reactive<WarehousePurchaseRow>({
    purchaseOrderId: null,
    notes: '',
    receiveWarehouseId: '',
    lines: []
  });
  const returnForm = reactive<WarehousePurchaseRow>({
    purchaseOrderId: null,
    notes: '',
    // ---- V318 归因字段 ----
    // 🔴 刻意**不给默认值**：空 =「未分类/未认定」，是需治理的状态；
    //   默认填 OTHER 就是假数据，会让「退得最多的是谁」这个问题失去意义。
    reasonCategory: null,
    responsibleParty: null,
    defective: null,
    lines: []
  });
  const returnSources = ref<WarehousePurchaseRow[]>([]);
  // V668 采购退货幂等：同一提交意图（弹窗打开后未改内容）复用同一键，
  // 超时重试回放原退货单，不再二次扣仓/二次冲减应付；内容变更后换新键，
  // 避免同键异载荷被后端 409 误伤正常改单重提。
  let returnIdempotencyKey = '';
  let returnAttemptFingerprint = '';
  function newReturnIdempotencyKey() {
    const rand =
      typeof crypto !== 'undefined' && 'randomUUID' in crypto
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(36).slice(2, 12)}`;
    return `PR-${rand}`.slice(0, 64);
  }

  /** CB-061：采购按「件」下单，收货按 packQty 换算成库存单位；取不到目录时按 1 兜底 */
  function packQtyOf(skuId: unknown): number {
    const sku = deps.skus.value.find((s) => String(s.skuId) === String(skuId ?? ''));
    const p = Number(sku?.packQty);
    return Number.isFinite(p) && p > 0 ? Math.trunc(p) : 1;
  }

  function newLine() {
    return {
      // B8：SKU/单价都不给默认值——默认第一家/1 元是错账源头，改为必选必填
      skuId: '',
      batchNo: '',
      productionDate: localDate(),
      expiryDate: '',
      orderedQty: 1,
      receivedQty: 0,
      unitCostYuan: null as number | null,
      // U-F3：单价所属 SKU 标记（仅前端用，提交时按显式字段组装不外发）；换 SKU 据此判旧价失效
      unitCostSkuId: ''
    };
  }

  /**
   * B8 上次采购价带出：同供应商优先、否则任意供应商最近一张含该 SKU 的采购单行价。
   * 同 SKU 不覆盖运营已手填价；换 SKU 时旧价失效后带入新 SKU 上次价。金额全程整数分。
   */
  function lastPurchaseUnitCostCents(skuId: string): number | null {
    if (!skuId) return null;
    const supplierId = String(purchaseForm.supplierId || '');
    let fallback: number | null = null;
    for (const order of deps.purchaseOrders.value) {
      for (const line of order.lines || []) {
        if (String(line.skuId) !== skuId) continue;
        const cents = Number(line.unitCostCents);
        if (!Number.isInteger(cents) || cents <= 0) continue;
        if (supplierId && String(order.supplierId || '') === supplierId) return cents;
        if (fallback == null) fallback = cents;
      }
    }
    return fallback;
  }

  function applyLastPurchasePrice(index: number) {
    const line = purchaseForm.lines[index];
    if (!line) return;
    const skuId = String(line.skuId || '');
    // U-F3：单价属于其 SKU，换 SKU 后旧价失效（同 SKU 重触发保留手填价）
    if (line.unitCostYuan != null && skuId && String(line.unitCostSkuId || '') === skuId) return;
    line.unitCostYuan = null;
    line.unitCostSkuId = skuId;
    if (!skuId) return;
    // 后端建单以 SKU 目录采购价（每件）为权威快照、客户端单价不采信：优先带目录价，
    // 否则带上次价会让弹窗合计/审批预期与落库应付静默不一致。目录无价才回落上次价提示补录。
    const sku = deps.skus.value.find((s) => String(s.skuId) === skuId);
    const catalogCents = Number(sku?.purchaseCostCents);
    const cents =
      Number.isInteger(catalogCents) && catalogCents > 0
        ? catalogCents
        : lastPurchaseUnitCostCents(skuId);
    if (cents != null) line.unitCostYuan = centsToYuanNumber(cents);
  }

  /** B8 多行优化：复制上一行（同商品不同批次/数量时改一处即可） */
  function duplicatePurchaseLine(index: number) {
    const line = purchaseForm.lines[index];
    if (!line) return;
    purchaseForm.lines.splice(index + 1, 0, { ...line, batchNo: '' });
    purchaseFieldErrors.lineErrors.splice(index + 1, 0, {});
  }

  function resetPurchaseFieldErrors() {
    purchaseFieldErrors.supplierId = false;
    purchaseFieldErrors.lineErrors = (purchaseForm.lines || []).map(() => ({}));
  }

  function clearPurchaseLineError(index: number, field: keyof PurchaseLineFieldErrors) {
    const row = purchaseFieldErrors.lineErrors[index];
    if (row) row[field] = false;
  }

  function validatePurchaseForm(): boolean {
    resetPurchaseFieldErrors();
    let ok = true;
    if (!purchaseForm.supplierId) {
      purchaseFieldErrors.supplierId = true;
      ok = false;
    }
    if (!isManagedWarehouseId(managedPurchaseWarehouses.value, purchaseForm.warehouseId)) {
      ok = false;
    }
    purchaseFieldErrors.lineErrors = purchaseForm.lines.map((line: WarehousePurchaseRow) => {
      const err: PurchaseLineFieldErrors = {};
      if (!line.skuId) {
        err.skuId = true;
        ok = false;
      } else {
        // 件装数取不到时 packQtyOf 兜底 1 会把整件当 1 支收货；目录未加载/商品不在目录须阻断。
        const sku = deps.skus.value.find((s) => String(s.skuId) === String(line.skuId));
        if (!sku || !(Number(sku.packQty) > 0)) {
          err.skuId = true;
          ok = false;
        }
      }
      // P1-1：批次/效期下单选填（预估可填），收货时必填；空批次提交时传 null（后端拒空白串）
      // B8：单价必填且折算后至少 1 分（整数分），不再默认 1 元蒙混
      const cents = yuanToCents(line.unitCostYuan);
      if (cents == null || cents <= 0) {
        err.unitCostYuan = true;
        ok = false;
      }
      if (!Number.isInteger(Number(line.orderedQty)) || Number(line.orderedQty) <= 0) {
        ok = false;
      }
      return err;
    });
    if (!ok) {
      ElMessage.warning(
        '请完整填写供应商、已指定负责人的入库仓库、商品与单价（元/件，必填）；批次/到期日可留空，收货时录入'
      );
      nextTick(() => {
        document
          .querySelector('.purchase-line-card .field-invalid, .form-grid .field-invalid')
          ?.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
      });
    }
    return ok;
  }

  function patchPurchaseOrderRow(updated: WarehousePurchaseRow) {
    if (!updated?.purchaseOrderId) return;
    const idx = deps.purchaseOrders.value.findIndex(
      (p) => String(p.purchaseOrderId) === String(updated.purchaseOrderId)
    );
    if (idx >= 0) {
      deps.purchaseOrders.value[idx] = { ...deps.purchaseOrders.value[idx], ...updated };
      deps.purchaseOrders.value = [...deps.purchaseOrders.value];
    }
  }

  async function openPurchase() {
    Object.assign(purchaseForm, {
      supplierId: '',
      warehouseId: '',
      refNo: defaultPurchaseRefNo(),
      notes: '',
      lines: [newLine()]
    });
    resetPurchaseFieldErrors();
    purchaseDialog.value = true;
    deps.dialogBootLoading.value = true;
    try {
      await Promise.all([deps.loadSuppliersSoft(), deps.loadWarehousesSoft(), deps.ensureMeta()]);
      // B8：供应商必选，不默认第一家（错供应商 = 应付挂错账）
      purchaseForm.supplierId = '';
      purchaseForm.warehouseId = preferredPurchaseWarehouseId();
      if (!purchaseForm.warehouseId) {
        ElMessage.warning('没有已指定负责人的分仓，请先在仓库概览绑定负责人');
      }
    } finally {
      deps.dialogBootLoading.value = false;
    }
  }

  async function openPurchaseFromSuggestions() {
    const rows = deps.pickSelected(deps.suggestions.value);
    if (!rows.length) {
      return ElMessage.warning('当前没有可用的采购建议');
    }
    Object.assign(purchaseForm, {
      supplierId: '',
      warehouseId: deps.filterWarehouseId.value || '',
      refNo: defaultPurchaseRefNo(),
      notes: `由采购建议生成（覆盖 ${deps.suggestionCoverageDays.value} 天）`,
      lines: rows
        .map((r: WarehousePurchaseRow) => {
          const qty = Number(r.suggestQty);
          if (!Number.isFinite(qty) || qty <= 0) return null;
          // CB-061：采购建议按最小单位（支/罐）算，采购单按「件」下单——向上取整到整件，
          // 否则 30 罐会按 30 件下单、收货再 ×24 放大。
          const packQty = packQtyOf(r.skuId);
          return {
            skuId: r.skuId,
            batchNo: '',
            productionDate: localDate(),
            expiryDate: '',
            // 建议量为 0/空时不静默改成 1：过滤掉无效行
            orderedQty: Math.ceil(qty / packQty),
            receivedQty: 0,
            unitCostYuan: null as number | null
          };
        })
        .filter((line): line is NonNullable<typeof line> => !!line)
    });
    if (!purchaseForm.lines.length) {
      return ElMessage.warning('采购建议数量均为 0，无法生成采购单');
    }
    purchaseForm.lines.forEach((_: WarehousePurchaseRow, i: number) => applyLastPurchasePrice(i));
    resetPurchaseFieldErrors();
    purchaseDialog.value = true;
    deps.dialogBootLoading.value = true;
    try {
      await Promise.all([deps.loadSuppliersSoft(), deps.loadWarehousesSoft(), deps.ensureMeta()]);
      // B8：供应商必选，不默认第一家（错供应商 = 应付挂错账）
      purchaseForm.supplierId = '';
      if (!isManagedWarehouseId(managedPurchaseWarehouses.value, purchaseForm.warehouseId)) {
        purchaseForm.warehouseId = preferredPurchaseWarehouseId();
      }
      if (!purchaseForm.warehouseId) {
        ElMessage.warning('没有已指定负责人的分仓，请先在仓库概览绑定负责人');
      }
    } finally {
      deps.dialogBootLoading.value = false;
    }
  }

  function addPurchaseLine() {
    purchaseForm.lines.push(newLine());
  }

  async function removePurchaseLine(index: number) {
    if (purchaseForm.lines.length <= 1) return;
    try {
      await ElMessageBox.confirm('确定删除该采购行吗？', '删除行', {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        appendTo: document.body
      });
    } catch {
      return;
    }
    purchaseForm.lines.splice(index, 1);
  }

  async function savePurchase() {
    if (!validatePurchaseForm()) return;
    deps.saving.value = true;
    try {
      const refNo = String(purchaseForm.refNo || '').trim() || defaultPurchaseRefNo();
      const body = {
        supplierId: purchaseForm.supplierId,
        warehouseId: purchaseForm.warehouseId,
        refNo,
        notes: purchaseForm.notes,
        lines: purchaseForm.lines.map((l: WarehousePurchaseRow) => ({
          skuId: l.skuId,
          batchNo: String(l.batchNo || '').trim() || null,
          productionDate: l.productionDate,
          expiryDate: l.expiryDate,
          orderedQty: l.orderedQty,
          receivedQty: 0,
          unitCostCents: yuanToCents(l.unitCostYuan) ?? 0,
          packQty: packQtyOf(l.skuId)
        }))
      };
      await api.request(AdminEndpoints.purchaseOrders, 'POST', body);
      purchaseDialog.value = false;
      deps.tab.value = 'purchase';
      ElMessage.success('采购单已提交审批');
      deps.loadedTabs.value.delete('purchase');
      await deps.loadTab('purchase', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '创建失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  async function reviewPurchase(row: WarehousePurchaseRow, approve: boolean) {
    const label = row.refNo || row.purchaseOrderId;
    let remark = '';
    try {
      const result = await ElMessageBox.prompt(
        approve ? `确认通过采购单 ${label}？` : `确认驳回采购单 ${label}？`,
        approve ? '审批通过' : '审批驳回',
        {
          type: approve ? 'info' : 'warning',
          appendTo: document.body,
          inputType: 'textarea',
          inputPlaceholder: approve ? '审批备注（选填）' : '驳回备注（必填）',
          inputValidator: (value: string) =>
            approve || (value || '').trim() ? true : '驳回备注必填'
        }
      );
      remark = (result.value || '').trim();
    } catch {
      return;
    }
    // 自审二次确认：行上 submitter 类字段（approvalSubmitterId/submitterId 等）与本人一致
    // 或后端 selfSubmitted 标志命中时，须明示留痕，确认后才带 selfReviewConfirmed=true
    const selfReview = isSelfSubmitted(row, useAuthStore().userId);
    if (selfReview) {
      try {
        await ElMessageBox.confirm(
          selfReviewConfirmText([`采购单 ${label}`], approve),
          '自审确认',
          {
            type: 'warning',
            appendTo: document.body,
            confirmButtonText: '确认自审并继续',
            cancelButtonText: '取消'
          }
        );
      } catch {
        return;
      }
    }
    try {
      const updated = await api.request<WarehousePurchaseRow>(
        AdminEndpoints.purchaseOrderReview(row.purchaseOrderId),
        'POST',
        {
          approve,
          remark: remark || undefined,
          ...(selfReview ? { selfReviewConfirmed: true } : {})
        }
      );
      patchPurchaseOrderRow(updated);
      emitPurchaseOrderReviewed(updated);
      showPurchaseReviewToast(updated, approve);
      deps.loadedTabs.value.delete('purchase');
      await deps.loadTab('purchase', true);
    } catch (e) {
      ElMessage.error(formatPurchaseReviewError(e));
    }
  }

  /**
   * 取消（作废）采购单：仅待审批/已创建未收货，原因必填并留审计。
   * 与审批通过/驳回不同，不要求本人是当前节点处理人（提交人/运营可撤回）。
   */
  async function cancelPurchase(row: WarehousePurchaseRow) {
    if (!canCancelPurchaseOrder(row.status, true)) {
      ElMessage.warning('该采购单当前状态不可取消（已收货采购单请走退货）');
      return;
    }
    const label = row.refNo || row.purchaseOrderId;
    let reason = '';
    try {
      const result = await ElMessageBox.prompt(
        `确认取消采购单 ${label}？取消是作废而非删除：单据与操作记录会保留并可审计；已收货（部分或全部）的采购单不能取消。`,
        '取消采购单',
        {
          type: 'warning',
          appendTo: document.body,
          inputType: 'textarea',
          inputPlaceholder: '取消原因（必填）',
          inputValidator: (value: string) => ((value || '').trim() ? true : '取消原因必填'),
          confirmButtonText: '确认取消',
          cancelButtonText: '暂不取消'
        }
      );
      reason = (result.value || '').trim();
    } catch {
      // 用户关闭/放弃弹窗：静默返回，不报错
      return;
    }
    if (!reason) return;
    try {
      const updated = await api.request<WarehousePurchaseRow>(
        AdminEndpoints.purchaseOrderCancel(row.purchaseOrderId),
        'POST',
        { reason }
      );
      if (updated && typeof updated === 'object') patchPurchaseOrderRow(updated);
      ElMessage.success('采购单已取消');
      deps.loadedTabs.value.delete('purchase');
      await deps.loadTab('purchase', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '取消失败'));
    }
  }

  function openReceive(row: WarehousePurchaseRow) {
    Object.assign(receiveForm, {
      purchaseOrderId: row.purchaseOrderId,
      notes: '',
      receiveWarehouseId: row.warehouseId || '',
      lines: (row.lines || []).map((line: WarehousePurchaseRow) => ({
        ...line,
        minReceived: line.receivedQty || 0,
        receivedQty: line.receivedQty || 0
      }))
    });
    receiveDialog.value = true;
    deps.loadWarehousesSoft();
  }

  /** 采购收货确认（原 saveReceive） */
  async function receivePurchase() {
    // P1-1：本次有新增收货的行必须已录入批次与到期日（下单未填时收货补录；也可覆盖原值）
    const missingLot = (receiveForm.lines || []).some(
      (l: WarehousePurchaseRow) =>
        Number(l.receivedQty || 0) > Number(l.minReceived || 0) &&
        (!String(l.batchNo || '').trim() || !l.expiryDate)
    );
    if (missingLot) {
      ElMessage.warning('本次新增收货的行须录入批次与到期日');
      return;
    }
    // 只提交本次有新增的行：整表提交时未收行累计 0 会被后端按「0 不代全收」拒绝，
    // 多行单无法只收其中一行；已收满行重复提交也只是假成功。
    const increasedLines = (receiveForm.lines || []).filter(
      (l: WarehousePurchaseRow) => Number(l.receivedQty || 0) > Number(l.minReceived || 0)
    );
    if (!increasedLines.length) {
      ElMessage.warning('本次没有新增收货数量，请先调大累计收货');
      return;
    }
    deps.saving.value = true;
    try {
      await ElMessageBox.confirm('确认按累计收货数量入库？', '采购收货', {
        type: 'warning',
        appendTo: document.body
      });
      await api.request(AdminEndpoints.purchaseOrderReceive(receiveForm.purchaseOrderId), 'POST', {
        lines: increasedLines,
        notes: receiveForm.notes,
        receiveWarehouseId: receiveForm.receiveWarehouseId || undefined
      });
      receiveDialog.value = false;
      ElMessage.success('收货完成');
      deps.loadedTabs.value.delete('purchase');
      deps.loadedTabs.value.delete('inventory');
      await deps.loadTab('purchase', true);
    } catch (e: unknown) {
      if (e !== 'cancel' && e !== 'close') ElMessage.error(errorMessage(e, '收货失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  async function openReturn() {
    returnIdempotencyKey = newReturnIdempotencyKey();
    returnAttemptFingerprint = '';
    Object.assign(returnForm, {
      purchaseOrderId: null,
      notes: '',
      // 🔴 V318：归因字段**必须一起重置** —— 漏了会残留上一次填的值，
      // 运营以为在给新单选分类、实际沿用旧的（这种「默认值残留」最难发现）。
      reasonCategory: null,
      responsibleParty: null,
      defective: null,
      lines: []
    });
    returnDialog.value = true;
    deps.dialogBootLoading.value = true;
    try {
      await Promise.all([
        deps.loadPurchase().catch((err) => {
          adminDevWarn('[warehouse] 弹窗启动预载采购单失败', err);
        }),
        deps.loadSuppliersSoft(),
        deps.loadWarehousesSoft(),
        deps.ensureMeta()
      ]);
      const first = deps.returnablePurchaseOrders.value[0];
      returnForm.purchaseOrderId = first?.purchaseOrderId || null;
      returnForm.notes = '';
      returnForm.lines = [];
      // 🔴 同上：预载后**再重置一次**归因字段（Object.assign 已在开头做过，
      //   但这段是预载成功后的兜底赋值，两处都要覆盖才算完整）。
      returnForm.reasonCategory = null;
      returnForm.responsibleParty = null;
      returnForm.defective = null;
      if (first) await onReturnPoChange(first.purchaseOrderId);
    } finally {
      deps.dialogBootLoading.value = false;
    }
  }

  /** 退货来源切换序号：连点两张采购单时旧响应不得覆盖（否则明细与已选采购单不匹配） */
  let returnSourceSeq = 0;
  async function onReturnPoChange(purchaseOrderId: number | string | null) {
    const seq = ++returnSourceSeq;
    returnSources.value = [];
    returnForm.lines = [];
    if (!purchaseOrderId) return;
    try {
      const rows = await api.request(AdminEndpoints.purchaseReturnSources(purchaseOrderId), 'GET');
      if (seq !== returnSourceSeq) return;
      returnSources.value = Array.isArray(rows)
        ? rows
        : (rows as { items?: WarehousePurchaseRow[] }).items || [];
      // 来源 availableQty/receivedQty/returnedQty 是最小单位（支），退货 quantity 是「件」：
      // 按采购行快照 packQty 换算成件展示/限额，货位可用仍是支（弹窗内乘 packQty 比较）。
      // 默认退货量 0：此前每行预填 1 件，运营只想退一行也会被要求给每行选货位或误退多行。
      returnForm.lines = returnSources.value.map((source: WarehousePurchaseRow) => {
        const packQty = Math.max(1, Math.trunc(Number(source.packQty) || 1));
        return {
          purchaseLineId: source.purchaseLineId,
          sourceAllocationId: source.allocationId,
          sourceBinId: null,
          skuId: source.skuId,
          batchNo: source.batchNo,
          expiryDate: source.expiryDate || null,
          warehouseId: source.warehouseId,
          packQty,
          receivedQty: Math.floor(Number(source.receivedQty || 0) / packQty),
          returnedQty: Math.floor(Number(source.returnedQty || 0) / packQty),
          availableQty: Math.floor(Number(source.availableQty || 0) / packQty),
          availablePieces: Number(source.availableQty || 0),
          bins: source.bins || [],
          quantity: 0
        };
      });
    } catch (e) {
      if (seq !== returnSourceSeq) return;
      ElMessage.error(errorMessage(e, '退货来源加载失败'));
    }
  }

  /** 采购退货确认（原 saveReturn） */
  async function returnPurchase() {
    if (!returnForm.purchaseOrderId) {
      return ElMessage.warning('请选择采购单');
    }
    const lines = (returnForm.lines || []).filter(
      (l: WarehousePurchaseRow) => (l.quantity || 0) > 0
    );
    if (!lines.length) {
      return ElMessage.warning('请填写退货数量');
    }
    if (lines.some((l: WarehousePurchaseRow) => !l.sourceBinId)) {
      return ElMessage.warning('请为每条退货明细选择来源货位');
    }
    deps.saving.value = true;
    try {
      await ElMessageBox.confirm('确认退货并扣减仓库库存？', '采购退货', {
        type: 'warning',
        appendTo: document.body
      });
      // 内容与上次尝试不一致（改量/换单/改归因）即新提交意图，换键；
      // 原样重试（超时/网络失败后重.点）复用同键，后端回放原单不双扣。
      const attemptFingerprint = JSON.stringify({
        purchaseOrderId: returnForm.purchaseOrderId,
        notes: returnForm.notes || '',
        reasonCategory: returnForm.reasonCategory || null,
        responsibleParty: returnForm.responsibleParty || null,
        defective: returnForm.defective ?? null,
        lines: lines.map((l: WarehousePurchaseRow) => [
          l.purchaseLineId,
          l.sourceAllocationId,
          l.sourceBinId,
          l.quantity
        ])
      });
      if (!returnIdempotencyKey || attemptFingerprint !== returnAttemptFingerprint) {
        if (returnAttemptFingerprint) returnIdempotencyKey = newReturnIdempotencyKey();
        returnAttemptFingerprint = attemptFingerprint;
      }
      await api.request(AdminEndpoints.purchaseReturns, 'POST', {
        purchaseOrderId: returnForm.purchaseOrderId,
        notes: returnForm.notes,
        idempotencyKey: returnIdempotencyKey,
        // V318 归因字段：null 直传（后端 trimToNull 处理），
        // **不用 `|| undefined`**—— 那会把「明确留空」与「没这个字段」混成一样。
        reasonCategory: returnForm.reasonCategory || undefined,
        responsibleParty: returnForm.responsibleParty || undefined,
        defective: returnForm.defective ?? undefined,
        lines: lines.map((l: WarehousePurchaseRow) => ({
          purchaseLineId: l.purchaseLineId,
          sourceAllocationId: l.sourceAllocationId,
          sourceBinId: l.sourceBinId,
          quantity: l.quantity
        }))
      });
      returnDialog.value = false;
      // 本意图已落单：清键防下一单误复用（openReturn 也会重生成，双保险）
      returnIdempotencyKey = '';
      returnAttemptFingerprint = '';
      ElMessage.success('退货完成');
      deps.loadedTabs.value.delete('returns');
      deps.loadedTabs.value.delete('payables');
      deps.loadedTabs.value.delete('purchase');
      deps.loadedTabs.value.delete('inventory');
      deps.loadedTabs.value.delete('movements');
      deps.tab.value = 'returns';
      await deps.loadTab('returns', true);
    } catch (e: unknown) {
      if (e !== 'cancel' && e !== 'close') ElMessage.error(errorMessage(e, '退货失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  /**
   * 批次2 采购退货作废：仅已完成退货，理由必填；后端逆转已退量与供应商应付。
   * 已作废单不再展示入口（tab 按 COMPLETED 显隐），这里再守一道防直调。
   */
  async function voidPurchaseReturn(row: WarehousePurchaseRow) {
    if (row.status !== 'COMPLETED') {
      ElMessage.warning('仅已完成采购退货可作废');
      return;
    }
    let reason = '';
    try {
      const result = await ElMessageBox.prompt(
        `确认作废采购退货单 ${row.returnId}？作废将回退已退数量并加回供应商应付，单据保留可审计。`,
        '作废采购退货',
        {
          type: 'warning',
          appendTo: document.body,
          inputType: 'textarea',
          inputPlaceholder: '作废理由（必填）',
          inputValidator: (value: string) => ((value || '').trim() ? true : '作废理由必填'),
          confirmButtonText: '确认作废',
          cancelButtonText: '暂不作废'
        }
      );
      reason = (result.value || '').trim();
    } catch {
      return;
    }
    if (!reason) return;
    try {
      await api.request(AdminEndpoints.purchaseReturnVoid(row.returnId), 'POST', { reason });
      ElMessage.success('采购退货已作废，应付已逆转');
      deps.loadedTabs.value.delete('returns');
      deps.loadedTabs.value.delete('purchase');
      deps.loadedTabs.value.delete('payables');
      await deps.loadTab('returns', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '作废失败'));
    }
  }

  // 兼容原 WarehouseView 方法名
  const saveReceive = receivePurchase;
  const saveReturn = returnPurchase;

  return {
    purchaseDialog,
    receiveDialog,
    returnDialog,
    purchaseForm,
    purchaseFieldErrors,
    receiveForm,
    returnForm,
    returnSources,
    managedPurchaseWarehouses,
    clearPurchaseLineError,
    patchPurchaseOrderRow,
    openPurchase,
    openPurchaseFromSuggestions,
    addPurchaseLine,
    duplicatePurchaseLine,
    applyLastPurchasePrice,
    removePurchaseLine,
    savePurchase,
    reviewPurchase,
    cancelPurchase,
    openReceive,
    receivePurchase,
    saveReceive,
    openReturn,
    onReturnPoChange,
    returnPurchase,
    saveReturn,
    voidPurchaseReturn
  };
}
