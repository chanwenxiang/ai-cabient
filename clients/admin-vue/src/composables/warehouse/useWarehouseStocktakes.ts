import { reactive, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { AdminEndpoints } from '@/api/endpoints';
import { api } from '@/api/client';
import { errorMessage } from '@/utils/error-message';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehouseStocktakeRow = AdminDynamicRow;

export type UseWarehouseStocktakesDeps = {
  saving: Ref<boolean>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  activeWarehouses: ComputedRef<WarehouseStocktakeRow[]>;
  loadWarehousesSoft: () => Promise<void>;
};

/**
 * 盘点写路径：新建 / 详情实盘 / 拍照识别 / 完成 / 取消 / 复盘调整。
 * 列表加载与筛选项仍留在 WarehouseView。
 */
export function useWarehouseStocktakes(deps: UseWarehouseStocktakesDeps) {
  const stocktakeDialog = ref(false);
  const stocktakeDetailDialog = ref(false);
  const stocktakeForm = reactive<WarehouseStocktakeRow>({
    warehouseId: '',
    mode: 'OPEN',
    notes: ''
  });
  const stocktakeDetail = ref<WarehouseStocktakeRow>({});

  async function openStocktakeCreate(presetWarehouseId?: string) {
    Object.assign(stocktakeForm, {
      warehouseId: presetWarehouseId ? String(presetWarehouseId) : '',
      mode: 'OPEN',
      notes: ''
    });
    stocktakeDialog.value = true;
    try {
      await deps.loadWarehousesSoft();
      // 用户已快速选仓（含当前仓带入）时不覆盖其选择
      if (!stocktakeForm.warehouseId) {
        stocktakeForm.warehouseId = deps.activeWarehouses.value[0]?.warehouseId || '';
      }
    } catch {
      /* 保留空值由用户选择 */
    }
  }

  async function saveStocktake() {
    if (!stocktakeForm.warehouseId) return ElMessage.warning('请选择仓库');
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.warehouseStocktakesCreate, 'POST', {
        warehouseId: stocktakeForm.warehouseId,
        mode: stocktakeForm.mode,
        notes: stocktakeForm.notes
      });
      stocktakeDialog.value = false;
      ElMessage.success('盘点单已创建');
      deps.loadedTabs.value.delete('stocktakes');
      await deps.loadTab('stocktakes', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '创建失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  /** R4-A24：打开弹窗时的行底稿 —— persist 只回写与底稿不同的行，不覆盖他人并发保存值 */
  let stocktakeBaseline = new Map<number, string>();
  const lineBaselineKey = (l: {
    countedQty?: number | null;
    notes?: string | null;
    diffReason?: string | null;
  }) => `${l.countedQty ?? ''}|${l.notes ?? ''}|${l.diffReason ?? ''}`;

  async function openStocktakeDetail(row: WarehouseStocktakeRow) {
    try {
      stocktakeDetail.value = await api.request<WarehouseStocktakeRow>(
        AdminEndpoints.warehouseStocktake(row.stocktakeId),
        'GET'
      );
      stocktakeBaseline = new Map(
        (
          (stocktakeDetail.value.lines || []) as {
            lineId: number;
            countedQty?: number | null;
            notes?: string | null;
            diffReason?: string | null;
          }[]
        ).map((l) => [l.lineId, lineBaselineKey(l)])
      );
      stocktakeDetailDialog.value = true;
    } catch (e) {
      ElMessage.error(errorMessage(e, '加载失败，请重试'));
    }
  }

  async function reloadStocktakeDetail() {
    const id = stocktakeDetail.value.stocktakeId;
    if (!id) return;
    stocktakeDetail.value = await api.request<WarehouseStocktakeRow>(
      AdminEndpoints.warehouseStocktake(id),
      'GET'
    );
    stocktakeBaseline = new Map(
      (
        (stocktakeDetail.value.lines || []) as {
          lineId: number;
          countedQty?: number | null;
          notes?: string | null;
          diffReason?: string | null;
        }[]
      ).map((l) => [l.lineId, lineBaselineKey(l)])
    );
    deps.loadedTabs.value.delete('stocktakes');
    await deps.loadTab('stocktakes', true);
  }

  /**
   * 把弹窗里录入的实盘数量真正落库。
   * R2-A6：完成/完成并过账此前只 POST，不带行数据 —— 运营改了实盘没点「保存实盘」就点完成，
   * 后端按**上次保存值**过账（或首次录入直接 400 all lines must be counted）。
   * 现在两个完成动作都先过这道闸。
   */
  async function persistStocktakeLines(): Promise<boolean> {
    const id = stocktakeDetail.value.stocktakeId;
    const lines: WarehouseStocktakeRow[] = stocktakeDetail.value.lines || [];
    // R4-A24：只回写「与打开弹窗时的底稿不同」的行。清空实盘（null）与只改备注/原因
    // 同样是变更——此前 countedQty!=null 把它们滤掉却提示已保存（假成功）。
    const pending = lines.filter((l) => stocktakeBaseline.get(l.lineId) !== lineBaselineKey(l));
    if (!pending.length) return true;
    const results = await Promise.allSettled(
      pending.map((l) =>
        api.request(AdminEndpoints.warehouseStocktakeLine(id, l.lineId), 'PUT', {
          countedQty: l.countedQty ?? null,
          notes: l.notes ?? null,
          diffReason: l.countedQty == null ? null : (l.diffReason ?? null)
        })
      )
    );
    let firstError: unknown = null;
    results.forEach((r, i) => {
      if (r.status === 'fulfilled') {
        // 已落库行更新底稿，重试只重发失败行
        stocktakeBaseline.set(pending[i].lineId, lineBaselineKey(pending[i]));
      } else if (firstError == null) {
        firstError = r.reason;
      }
    });
    if (firstError != null) {
      ElMessage.error(errorMessage(firstError, '实盘数量保存失败，请检查后再完成盘点'));
      return false;
    }
    return true;
  }

  /** 完成类动作的前置闸：缺行实盘数量时给出中文提示（后端此处的 400 文案是英文）。 */
  function assertAllLinesCounted(): boolean {
    const lines: WarehouseStocktakeRow[] = stocktakeDetail.value.lines || [];
    const missing = lines.filter((l) => l.countedQty == null).length;
    if (missing > 0) {
      ElMessage.warning(`还有 ${missing} 行未录入实盘数量，录完再完成盘点`);
      return false;
    }
    return true;
  }

  /**
   * R2-A12：写成功后的刷新失败不能算写失败 —— 否则先弹「已完成」再弹「完成失败」两条相反提示，
   * 运营重试还会撞 409。刷新单独兜住。
   */
  async function reloadStocktakeDetailSafely() {
    try {
      await reloadStocktakeDetail();
    } catch (e) {
      ElMessage.warning(errorMessage(e, '列表刷新失败，请点刷新重试'));
    }
  }

  async function saveStocktakeLines() {
    deps.saving.value = true;
    try {
      if (!(await persistStocktakeLines())) return;
      ElMessage.success('实盘数据已保存');
      // R10-A23：与完成类四动作对齐——刷新失败不得在「已保存」后再弹「保存失败」双提示
      await reloadStocktakeDetailSafely();
    } finally {
      deps.saving.value = false;
    }
  }

  /**
   * 盘点写动作二次确认（2026-11-10 审计 §7#6）：完成/过账/复盘/取消都动库存台账，
   * 此前按钮直发请求无确认。用户点「取消」返回 false，不当错误处理。
   */
  async function confirmStocktakeWrite(content: string, title: string): Promise<boolean> {
    return ElMessageBox.confirm(content, title, {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    })
      .then(() => true)
      .catch(() => false);
  }

  async function completeStocktakeAction() {
    const id = stocktakeDetail.value.stocktakeId;
    if (
      !(await confirmStocktakeWrite(
        '确认完成该盘点单？只完成、不过账；差异可稍后复盘调整。',
        '完成盘点'
      ))
    )
      return;
    if (!assertAllLinesCounted()) return;
    deps.saving.value = true;
    try {
      if (!(await persistStocktakeLines())) return;
      await api.request(AdminEndpoints.warehouseStocktakeComplete(id), 'POST');
    } catch (e) {
      ElMessage.error(errorMessage(e, '完成失败'));
      return;
    } finally {
      deps.saving.value = false;
    }
    // P1-29：完成 ≠ 过账。差异落库存必须换人，提示里说清楚下一步找谁做。
    ElMessage.success('盘点已完成，可「复盘调整」过账（大额差异需先审批）');
    await reloadStocktakeDetailSafely();
  }

  async function adjustStocktakeAction(responsibleParty?: string, lossDiffReason?: string) {
    const id = stocktakeDetail.value.stocktakeId;
    const diffLines = Number(stocktakeDetail.value.diffLineCount ?? 0);
    if (
      !(await confirmStocktakeWrite(
        `确认复盘调整？将按实盘差异调整库存${
          diffLines > 0 ? `（当前 ${diffLines} 行差异）` : ''
        }。大额差异会先转审批，批准后再点一次复盘调整过账。`,
        '复盘调整'
      ))
    )
      return;
    deps.saving.value = true;
    try {
      // 后端契约：大额差异未批准时 409 并说明已发起审批（错误提示即转审批告知），
      // 成功返回 StocktakeDto；此前期待 pendingApproval 字段永远拿不到。
      // 后端契约字段名是 lossResponsibleParty/lossDiffReason（此前发 responsibleParty
      // 后端收不到、责任方恒 UNDETERMINED）。已配置经营模式的仓后端自动判定，
      // 此处申报值与自动判定一致才过，冲突后端 400。
      await api.request(AdminEndpoints.warehouseStocktakeAdjust(id), 'POST', {
        lossResponsibleParty: responsibleParty,
        lossDiffReason
      });
    } catch (e) {
      ElMessage.error(errorMessage(e, '调整失败'));
      return;
    } finally {
      deps.saving.value = false;
    }
    ElMessage.success('差异已调整入库');
    await reloadStocktakeDetailSafely();
  }

  async function cancelStocktakeAction() {
    const id = stocktakeDetail.value.stocktakeId;
    if (!(await confirmStocktakeWrite('确认取消该盘点单？', '取消盘点'))) return;
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.warehouseStocktakeCancel(id), 'POST');
    } catch (e) {
      ElMessage.error(errorMessage(e, '取消失败'));
      return;
    } finally {
      deps.saving.value = false;
    }
    ElMessage.success('盘点单已取消');
    await reloadStocktakeDetailSafely();
  }

  // ── 盘盈加行（账外实物，空仓建单后入口） ──
  const surplusDialogVisible = ref(false);
  const surplusBinsLoading = ref(false);
  const surplusBins = ref<WarehouseStocktakeRow[]>([]);
  const surplusForm = reactive<WarehouseStocktakeRow>({
    skuId: '',
    batchNo: '',
    binId: null,
    countedQty: 1,
    productionDate: '',
    expiryDate: '',
    diffReason: '',
    notes: ''
  });

  async function openSurplusLineDialog(warehouseId?: string) {
    const wh = String(warehouseId || '');
    Object.assign(surplusForm, {
      skuId: '',
      batchNo: '',
      binId: null,
      countedQty: 1,
      productionDate: '',
      expiryDate: '',
      diffReason: '',
      notes: ''
    });
    surplusDialogVisible.value = true;
    surplusBins.value = [];
    if (!wh) return;
    surplusBinsLoading.value = true;
    try {
      const rows = await api.request<WarehouseStocktakeRow[]>(AdminEndpoints.warehouseBins, 'GET');
      surplusBins.value = (rows || []).filter(
        (b) =>
          String(b.warehouseId || '') === wh &&
          (b.status == null || String(b.status).toUpperCase() === 'ACTIVE')
      );
    } catch (e) {
      ElMessage.error(errorMessage(e, '加载货位失败，请先在货位页维护该仓货位'));
    } finally {
      surplusBinsLoading.value = false;
    }
  }

  async function saveSurplusLine() {
    const id = stocktakeDetail.value.stocktakeId;
    if (!id) return;
    const f = surplusForm;
    const blindActive =
      String(stocktakeDetail.value.mode || '') === 'BLIND' &&
      ['DRAFT', 'IN_PROGRESS'].includes(String(stocktakeDetail.value.status || ''));
    if (
      !f.skuId ||
      !String(f.batchNo || '').trim() ||
      !f.binId ||
      !f.countedQty ||
      Number(f.countedQty) <= 0 ||
      !f.expiryDate
    ) {
      ElMessage.warning('盘盈行须填写商品、批次号、货位、实盘数量与到期日期');
      return;
    }
    if (!blindActive && !f.diffReason) {
      ElMessage.warning('盘盈行须选择盘盈类差异原因');
      return;
    }
    if (f.productionDate && f.productionDate > f.expiryDate) {
      ElMessage.warning('生产日期不得晚于到期日期');
      return;
    }
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.warehouseStocktakeSurplusLine(id), 'POST', {
        skuId: f.skuId,
        batchNo: String(f.batchNo || '').trim(),
        binId: f.binId,
        countedQty: Number(f.countedQty),
        productionDate: f.productionDate || null,
        expiryDate: f.expiryDate,
        diffReason: blindActive ? null : f.diffReason,
        notes: f.notes || null
      });
      ElMessage.success('盘盈行已添加');
      surplusDialogVisible.value = false;
      await reloadStocktakeDetailSafely();
    } catch (e) {
      ElMessage.error(errorMessage(e, '添加盘盈行失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  return {
    stocktakeDialog,
    stocktakeDetailDialog,
    stocktakeForm,
    stocktakeDetail,
    openStocktakeCreate,
    saveStocktake,
    openStocktakeDetail,
    saveStocktakeLines,
    completeStocktakeAction,
    adjustStocktakeAction,
    cancelStocktakeAction,
    surplusDialogVisible,
    surplusBins,
    surplusBinsLoading,
    surplusForm,
    openSurplusLineDialog,
    saveSurplusLine
  };
}
