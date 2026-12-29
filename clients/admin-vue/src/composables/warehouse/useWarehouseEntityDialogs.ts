import { computed, reactive, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { yuanToCents, centsToYuanNumber, yuanText } from '@/utils/display';
import { errorMessage } from '@/utils/error-message';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import type { PageResult } from '@aicabinet/shared-types';

/** 仓储动态行（D15：禁止散落 Record<string, any>） */
export type WarehouseEntityRow = AdminDynamicRow;

/** 负责人集合条目（对应后端 `WarehouseManagerDto`）。 */
export type WarehouseManagerRow = { userId?: number; name?: string; phoneNumber?: string };

/** 带负责人集合的仓行（列表行 / 表单行都可能是动态行，故只取需要的两个字段）。 */
type ManagerAwareRow = {
  managerUserId?: number | string | null;
  managers?: WarehouseManagerRow[] | null;
};

/**
 * 负责人编号集合（**顺序 = 主责人优先**）。
 *
 * 🔴 判「这个仓有没有负责人」一律看 `managers` 集合，不要读 `managerUserId`
 * —— 那是主责人派生列，V412 多人负责人后它只代表「第一位」。
 * 老数据（迁移前、或集合未回填）仍可能只有派生列，故这里做一次兜底。
 */
export function managerIdsOf(row?: ManagerAwareRow | null): number[] {
  const fromSet = (row?.managers || [])
    .map((m) => Number(m?.userId))
    .filter((id) => Number.isFinite(id) && id > 0);
  if (fromSet.length > 0) return fromSet;
  const legacy = Number(row?.managerUserId);
  return Number.isFinite(legacy) && legacy > 0 ? [legacy] : [];
}

export type UseWarehouseEntityDialogsDeps = {
  saving: Ref<boolean>;
  dialogBootLoading: Ref<boolean>;
  tab: Ref<string>;
  loadedTabs: Ref<Set<string>>;
  loadTab: (name: string, force?: boolean) => Promise<void>;
  filterWarehouseId: Ref<string>;
  activeWarehouses: ComputedRef<WarehouseEntityRow[]>;
  skus: Ref<WarehouseEntityRow[]>;
  loadWarehousesSoft: () => Promise<void>;
  ensureMeta: () => Promise<void>;
};

function localDate() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

function localDateTime() {
  const now = new Date();
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
}

/**
 * 主数据与杂项写路径：仓库 / 供应商 CRUD、应付付款、其他入库。
 * 列表加载与筛选项仍留在 WarehouseView。
 */
export function useWarehouseEntityDialogs(deps: UseWarehouseEntityDialogsDeps) {
  const warehouseDialog = ref(false);
  const supplierDialog = ref(false);
  const paymentDialog = ref(false);
  const inboundDialog = ref(false);
  let inboundRequestId = '';

  const warehouseForm = reactive({
    editing: false,
    warehouseId: '',
    warehouseName: '',
    address: '',
    status: 'ACTIVE',
    // V412：负责人是集合，顺序即主责人（第一位同步进派名列）
    managerUserIds: [] as number[],
    // V658 经营模式：''=未配置 / DIRECT=直营（绑线长）/ NON_DIRECT=非自营（绑商户）
    operationMode: '',
    merchantId: '',
    lineLeaderUserId: null as number | null
  });
  const managerOptions = ref<
    { userId: number; name?: string; phoneNumber?: string; status?: string }[]
  >([]);
  const managerLoading = ref(false);
  // 非自营归属商户：远程搜索下拉（不再手填编号，错填会把盘亏记到不存在/错商户）
  const merchantOptions = ref<{ merchantId: string; label: string }[]>([]);
  const merchantLoading = ref(false);
  const merchantSearchFailed = ref(false);
  // 直营线长：线长档案池（只取已绑 userId 的线长，后端按 userId 校验承担人）；
  // 档案加载失败才回退运营账号池并明示，不再默认拿补货员池冒充线长池
  const lineLeaderOptions = ref<{ userId: number; label: string }[]>([]);
  const lineLeaderLoading = ref(false);
  const lineLeaderPoolFallback = ref(false);
  const lineLeaderNoBindable = ref(false);
  const supplierForm = reactive({
    editing: false,
    supplierId: '',
    supplierName: '',
    contactName: '',
    contactPhone: '',
    paymentTermsDays: 30,
    creditLimitYuan: 0,
    status: 'ACTIVE',
    businessLicenseNo: '',
    foodBusinessLicenseNo: '',
    licenseValidUntil: '',
    licenseImageUrl: ''
  });
  const paymentForm = reactive<WarehouseEntityRow>({
    payableId: null,
    amountYuan: 0,
    payeeId: null,
    payeeAccountId: null,
    voucherNo: '',
    paidAt: '',
    notes: ''
  });
  const payTarget = ref<WarehouseEntityRow>({});
  const paymentIdempotencyKey = ref('');
  const inboundForm = reactive<WarehouseEntityRow>({
    warehouseId: '',
    refNo: '',
    notes: '',
    lines: []
  });

  const payMaxYuan = computed(() => centsToYuanNumber(payTarget.value.balanceCents || 0));

  function managerOptionLabel(op: { userId: number; name?: string; phoneNumber?: string }) {
    const name = (op.name || '').trim() || '未命名';
    const phone = (op.phoneNumber || '').trim();
    return phone ? `${name}（${phone}）` : `${name}（${op.userId}）`;
  }

  /** 单个负责人编号 → 可读串；下拉没加载出来时退化成「用户 N」，绝不回空。 */
  function warehouseManagerName(userId?: number | string | null) {
    if (userId == null || userId === '') return '';
    const id = Number(userId);
    if (!Number.isFinite(id) || id <= 0) return '';
    const op = managerOptions.value.find((item) => item.userId === id);
    if (op) return managerOptionLabel(op);
    return `用户 ${id}`;
  }

  /**
   * 列表「负责人」列：多人时顿号分隔，无人显示「未绑定」。
   *
   * <p>优先直接用行里自带的 `managers`（后端已按绑定先后排序并掩码手机号，
   * 不依赖前端下拉名单是否加载完）；老数据只有派名列时再退化成下拉查名。</p>
   */
  function warehouseManagerLabel(row?: ManagerAwareRow | null) {
    const set = (row?.managers || []).filter((m) => Number(m?.userId) > 0);
    if (set.length > 0) {
      return set
        .map((m) => {
          const name = (m.name || '').trim() || `用户 ${m.userId}`;
          const phone = (m.phoneNumber || '').trim();
          return phone ? `${name}（${phone}）` : name;
        })
        .join('、');
    }
    const ids = managerIdsOf(row);
    if (ids.length === 0) return '未绑定';
    return ids.map((id) => warehouseManagerName(id) || `用户 ${id}`).join('、');
  }

  async function loadManagerOptions() {
    if (managerLoading.value) return;
    managerLoading.value = true;
    try {
      const data = await api.request<
        PageResult<{ userId: number; name?: string; phoneNumber?: string; status?: string }>
      >(AdminEndpoints.rbacOperatorsPage(0, 200), 'GET');
      managerOptions.value = (data.items || []).filter(
        (item) => !item.status || item.status === 'ACTIVE'
      );
    } catch {
      /* 下拉空则仍可手看编号；保存不依赖名单 */
    } finally {
      managerLoading.value = false;
    }
  }

  void loadManagerOptions();

  /** 商户远程搜索：服务端 q 模糊匹配编号/名称，目录超 100 家靠关键字补全。 */
  async function searchMerchantOptions(keyword = '') {
    merchantLoading.value = true;
    try {
      const extra: Record<string, string | number> = { size: 100 };
      if (keyword.trim()) extra.q = keyword.trim();
      const data = await api.request<PageResult<{ merchantId: string; merchantName?: string }>>(
        AdminEndpoints.merchantsCatalogPage(extra),
        'GET'
      );
      const options = (data.items || [])
        .filter((m) => m.merchantId)
        .map((m) => ({
          merchantId: String(m.merchantId),
          label: m.merchantName ? `${m.merchantName}（${m.merchantId}）` : String(m.merchantId)
        }));
      // 已绑商户不在搜索结果里时注入合成选项，避免编辑回显丢失被误清
      const bound = warehouseForm.merchantId.trim();
      if (bound && !options.some((o) => o.merchantId === bound)) {
        options.unshift({ merchantId: bound, label: `当前绑定商户（${bound}）` });
      }
      merchantOptions.value = options;
      merchantSearchFailed.value = false;
    } catch {
      // 加载失败保留手填入口并明示，不能静默空下拉把人堵死
      merchantSearchFailed.value = true;
    } finally {
      merchantLoading.value = false;
    }
  }

  /** 线长档案池：只取已绑 userId 的线长（后端 lineLeaderUserId 按用户校验承担人）。 */
  async function loadLineLeaderOptions() {
    if (lineLeaderLoading.value) return;
    lineLeaderLoading.value = true;
    try {
      const q = new URLSearchParams({ page: '0', size: '200' });
      const data = await api.request<
        PageResult<{
          managerId?: string | number;
          managerName?: string;
          phone?: string;
          userId?: number;
          status?: string;
        }>
      >(AdminEndpoints.lineManagersList(q), 'GET');
      const rows = data.items || [];
      lineLeaderOptions.value = rows
        .filter((m) => Number(m.userId) > 0 && (!m.status || m.status === 'ACTIVE'))
        .map((m) => ({
          userId: Number(m.userId),
          label: `${m.managerName || '未命名线长'}${m.phone ? `（${m.phone}）` : ''} · 用户 ${m.userId}`
        }));
      lineLeaderNoBindable.value = lineLeaderOptions.value.length === 0;
      lineLeaderPoolFallback.value = false;
      // 已绑线长不在档案池（档案被停用/未绑）时注入合成选项，避免回显丢失
      const bound = Number(warehouseForm.lineLeaderUserId) || 0;
      if (bound > 0 && !lineLeaderOptions.value.some((o) => o.userId === bound)) {
        lineLeaderOptions.value.unshift({ userId: bound, label: `当前绑定线长（用户 ${bound}）` });
        lineLeaderNoBindable.value = false;
      }
    } catch {
      // 无线长档案权限/加载失败：回退运营账号池并在 UI 明示（后端只校验 ACTIVE 用户，角色口径待后端补）
      lineLeaderPoolFallback.value = true;
      void loadManagerOptions();
    } finally {
      lineLeaderLoading.value = false;
    }
  }

  function newInboundLine() {
    return {
      skuId: deps.skus.value[0]?.skuId || '',
      batchNo: '',
      productionDate: localDate(),
      expiryDate: '',
      quantity: 1
    };
  }

  function addInboundLine() {
    inboundForm.lines.push(newInboundLine());
  }

  function openWarehouse(row?: WarehouseEntityRow) {
    Object.assign(warehouseForm, {
      editing: !!row,
      warehouseId: row?.warehouseId || '',
      warehouseName: row?.warehouseName || '',
      address: row?.address || '',
      status: row?.status || 'ACTIVE',
      // 整表替换（不 splice）：否则上一行的负责人会残留到这一行
      managerUserIds: managerIdsOf(row),
      operationMode: row?.operationMode || '',
      merchantId: row?.merchantId || '',
      lineLeaderUserId: Number(row?.lineLeaderUserId) > 0 ? Number(row?.lineLeaderUserId) : null
    });
    warehouseDialog.value = true;
    void loadManagerOptions();
    void searchMerchantOptions();
    void loadLineLeaderOptions();
  }

  async function saveWarehouse() {
    if (!warehouseForm.warehouseName.trim()) {
      return ElMessage.warning('请填写仓库名称');
    }
    if (warehouseForm.editing && !warehouseForm.warehouseId.trim()) {
      return ElMessage.warning('缺少仓库编号');
    }
    if (warehouseForm.operationMode === 'DIRECT' && !warehouseForm.lineLeaderUserId) {
      return ElMessage.warning('直营仓必须选择线长（盘亏由线长承担）');
    }
    if (warehouseForm.operationMode === 'NON_DIRECT' && !warehouseForm.merchantId.trim()) {
      return ElMessage.warning('非自营仓必须填写归属商户编号（盘亏由商户承担）');
    }
    deps.saving.value = true;
    try {
      const idPath = warehouseForm.editing ? warehouseForm.warehouseId.trim() : 'new';
      await api.request(AdminEndpoints.warehouseItem(idPath), 'PUT', {
        warehouseName: warehouseForm.warehouseName.trim(),
        address: warehouseForm.address,
        status: warehouseForm.status,
        // 🔴 传集合而不是派名列：后端按「非 null 即覆盖」处理，空数组 = 清空负责人。
        // 不传 managerUserId——它只是兼容字段，两个都给会以集合为准，容易看错。
        managerUserIds: warehouseForm.managerUserIds.map((id) => Number(id)).filter((id) => id > 0),
        // V658 经营模式整表发送（''/0 = 清空）：与模式不匹配的绑定一并清空，
        // 后端互斥校验兜底（直营无商户、非自营无线长）
        operationMode: warehouseForm.operationMode || '',
        merchantId:
          warehouseForm.operationMode === 'NON_DIRECT' ? warehouseForm.merchantId.trim() : '',
        lineLeaderUserId:
          warehouseForm.operationMode === 'DIRECT' ? Number(warehouseForm.lineLeaderUserId) || 0 : 0
      });
      warehouseDialog.value = false;
      ElMessage.success(warehouseForm.editing ? '仓库已保存' : '仓库已创建（编号由系统分配）');
      deps.loadedTabs.value.delete('warehouses');
      await deps.loadTab('warehouses', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '保存失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  function openSupplier(row?: WarehouseEntityRow) {
    Object.assign(supplierForm, {
      editing: !!row,
      supplierId: row?.supplierId || '',
      supplierName: row?.supplierName || '',
      contactName: row?.contactName || '',
      contactPhone: row?.contactPhone || '',
      paymentTermsDays: row?.paymentTermsDays ?? 30,
      creditLimitYuan: row?.creditLimitCents == null ? 0 : centsToYuanNumber(row.creditLimitCents),
      status: row?.status || 'ACTIVE',
      businessLicenseNo: row?.businessLicenseNo || '',
      foodBusinessLicenseNo: row?.foodBusinessLicenseNo || '',
      licenseValidUntil: row?.licenseValidUntil || '',
      licenseImageUrl: row?.licenseImageUrl || ''
    });
    supplierDialog.value = true;
  }

  async function saveSupplier() {
    if (!supplierForm.supplierName.trim()) {
      return ElMessage.warning('请填写供应商名称');
    }
    if (supplierForm.editing && !supplierForm.supplierId.trim()) {
      return ElMessage.warning('缺少供应商编号');
    }
    deps.saving.value = true;
    try {
      const idPath = supplierForm.editing ? supplierForm.supplierId.trim() : 'new';
      await api.request(AdminEndpoints.supplier(idPath), 'PUT', {
        supplierId: idPath,
        supplierName: supplierForm.supplierName.trim(),
        contactName: supplierForm.contactName,
        contactPhone: supplierForm.contactPhone,
        paymentTermsDays: Number.isFinite(Number(supplierForm.paymentTermsDays))
          ? Number(supplierForm.paymentTermsDays)
          : 30,
        creditLimitCents: yuanToCents(supplierForm.creditLimitYuan) ?? 0,
        status: supplierForm.status,
        businessLicenseNo: supplierForm.businessLicenseNo.trim(),
        foodBusinessLicenseNo: supplierForm.foodBusinessLicenseNo.trim(),
        licenseValidUntil: supplierForm.licenseValidUntil || null,
        licenseImageUrl: supplierForm.licenseImageUrl.trim()
      });
      supplierDialog.value = false;
      ElMessage.success(supplierForm.editing ? '供应商已保存' : '供应商已创建（编号由系统分配）');
      deps.loadedTabs.value.delete('suppliers');
      await deps.loadTab('suppliers', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '保存失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  function openPay(row: WarehouseEntityRow) {
    // P2：整行替换而非合并——Object.assign 会残留上一行字段造成串显
    payTarget.value = { ...row };
    paymentForm.payableId = row.payableId;
    paymentForm.amountYuan = centsToYuanNumber(row.balanceCents || 0);
    paymentForm.payeeId = null;
    paymentForm.payeeAccountId = null;
    paymentForm.voucherNo = '';
    paymentForm.paidAt = localDateTime();
    paymentForm.notes = '';
    const uuid =
      typeof crypto !== 'undefined' && crypto.randomUUID
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
    paymentIdempotencyKey.value = `supplier-pay-${uuid}`;
    paymentDialog.value = true;
  }

  async function savePayment() {
    if (!paymentForm.payableId) return;
    const amountCents = yuanToCents(paymentForm.amountYuan);
    if (amountCents == null || amountCents <= 0) return ElMessage.warning('请输入付款金额');
    if (amountCents > Number(payTarget.value.balanceCents || 0)) {
      return ElMessage.warning('付款金额不能超过未付余额');
    }
    if (!paymentForm.payeeId || !paymentForm.payeeAccountId) {
      return ElMessage.warning('请选择收款方与收款账户');
    }
    if (!paymentForm.voucherNo?.trim()) return ElMessage.warning('请填写付款凭证号');
    if (!paymentForm.paidAt) return ElMessage.warning('请选择实际付款时间');
    // 🔴 付款登记是资金动作：同仓其它动账动作（退货/发运/月结处置）都复述后果，这里补齐
    try {
      await ElMessageBox.confirm(
        `确认登记付款：收款方 #${paymentForm.payeeId}／账户 #${paymentForm.payeeAccountId}｜` +
          `金额 ${yuanText(amountCents)}｜凭证号 ${paymentForm.voucherNo.trim()}？`,
        '确认付款登记',
        { type: 'warning', confirmButtonText: '确认付款', cancelButtonText: '取消' }
      );
    } catch {
      return;
    }
    deps.saving.value = true;
    try {
      await api.request(AdminEndpoints.suppliersPayablePay(paymentForm.payableId), 'POST', {
        amountCents,
        notes: paymentForm.notes,
        idempotencyKey: paymentIdempotencyKey.value,
        payeeId: Number(paymentForm.payeeId),
        payeeAccountId: Number(paymentForm.payeeAccountId),
        voucherNo: paymentForm.voucherNo.trim(),
        paidAt: new Date(paymentForm.paidAt).toISOString()
      });
      paymentDialog.value = false;
      ElMessage.success('付款登记成功');
      deps.loadedTabs.value.delete('payables');
      await deps.loadTab('payables', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '付款登记失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  async function removeInboundLine(index: number) {
    if (inboundForm.lines.length <= 1) return;
    try {
      await ElMessageBox.confirm('确定删除该入库行吗？', '删除行', {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        appendTo: document.body
      });
    } catch {
      return;
    }
    inboundForm.lines.splice(index, 1);
  }

  async function openInbound() {
    const uuid =
      typeof crypto !== 'undefined' && crypto.randomUUID
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
    inboundRequestId = `warehouse-inbound-${uuid}`;
    Object.assign(inboundForm, {
      warehouseId: deps.filterWarehouseId.value || '',
      refNo: '',
      notes: '',
      lines: [newInboundLine()]
    });
    inboundDialog.value = true;
    deps.dialogBootLoading.value = true;
    try {
      await Promise.all([deps.loadWarehousesSoft(), deps.ensureMeta()]);
      if (!inboundForm.warehouseId) {
        inboundForm.warehouseId = deps.activeWarehouses.value[0]?.warehouseId || '';
      }
    } finally {
      deps.dialogBootLoading.value = false;
    }
  }

  async function saveInbound() {
    if (
      !inboundForm.warehouseId ||
      inboundForm.lines.some(
        (l: WarehouseEntityRow) => !l.skuId || !l.batchNo || !l.expiryDate || !l.quantity
      )
    ) {
      return ElMessage.warning('请完整填写仓库、商品、批次、到期日和数量');
    }
    deps.saving.value = true;
    try {
      const created = await api.request<{ docNo?: string }>(
        AdminEndpoints.warehouseInbound,
        'POST',
        {
          warehouseId: inboundForm.warehouseId,
          refNo: inboundForm.refNo,
          notes: inboundForm.notes,
          lines: inboundForm.lines,
          requestId: inboundRequestId
        }
      );
      inboundDialog.value = false;
      ElMessage.success(
        created?.docNo
          ? `已提交入库审批（单号 ${created.docNo}），审批通过后入账`
          : '已提交入库审批'
      );
      deps.loadedTabs.value.delete('inventory');
      deps.loadedTabs.value.delete('movements');
      deps.tab.value = 'inventory';
      await deps.loadTab('inventory', true);
    } catch (e) {
      ElMessage.error(errorMessage(e, '入库失败'));
    } finally {
      deps.saving.value = false;
    }
  }

  return {
    warehouseDialog,
    supplierDialog,
    paymentDialog,
    inboundDialog,
    warehouseForm,
    managerOptions,
    managerLoading,
    merchantOptions,
    merchantLoading,
    merchantSearchFailed,
    searchMerchantOptions,
    lineLeaderOptions,
    lineLeaderLoading,
    lineLeaderPoolFallback,
    lineLeaderNoBindable,
    managerOptionLabel,
    warehouseManagerName,
    warehouseManagerLabel,
    supplierForm,
    paymentForm,
    payTarget,
    inboundForm,
    payMaxYuan,
    openWarehouse,
    saveWarehouse,
    openSupplier,
    saveSupplier,
    openPay,
    savePayment,
    addInboundLine,
    removeInboundLine,
    openInbound,
    saveInbound
  };
}
