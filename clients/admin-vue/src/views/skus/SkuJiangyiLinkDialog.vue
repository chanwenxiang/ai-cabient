<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox, type UploadRequestOptions } from 'element-plus';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { centsToYuanFixed } from '@/utils/display';
import { validateImageFile } from '@/utils/upload-validate';
import { jiangyiStateText } from '@aicabinet/shared-uni/format';
import type { FileAttachmentDto } from '@aicabinet/shared-types';
import { useAuthStore } from '@/stores/auth';
import JiangyiMultiShelfDialog from './JiangyiMultiShelfDialog.vue';

// R3-A20：弹窗内挂接/解挂/删除成功后通知父页刷新「将邑挂接」状态列 ——
// 原先父页只靠列表 items 变化的 watch 拉全量，弹窗路径的状态列永远停留旧值。
const emit = defineEmits<{ changed: [] }>();
const router = useRouter();
const auth = useAuthStore();
const canMultiShelf = computed(
  () => auth.hasPerm('ops:device:list') && auth.hasPerm('ops:device:edit')
);
const multiShelfDialog = ref<InstanceType<typeof JiangyiMultiShelfDialog> | null>(null);

/** 跳转「将邑商品」建档页并带入当前 SKU 已知信息（条码/名称/售价/规格/品牌/主图/分类/形态）。 */
function goCreateProduct() {
  const query: Record<string, string> = {};
  const barcode = skuBarcode.value.trim();
  const name = skuName.value.trim();
  const specs = skuSpec.value.trim();
  const brandName = createForm.value.brandName.trim();
  const salePrice = createForm.value.salePrice.trim();
  if (barcode) query.barCode = barcode;
  if (name) query.name = name;
  if (salePrice) query.salePrice = salePrice;
  if (specs) query.specs = specs;
  if (brandName) query.brandName = brandName;
  const mainImg = createForm.value.mainImg.trim() || skuImageUrl.value.trim();
  if (mainImg) query.imageUrl = mainImg;
  if (createForm.value.catId) query.categoryId = String(createForm.value.catId);
  if (createForm.value.category) query.category = createForm.value.category;
  visible.value = false;
  void router.push({ path: '/jiangyi-products', query });
}

/**
 * 将邑商品库挂接弹窗（CB-023 二期，范围 B）：
 * 平台商品 ↔ 将邑商品（商品维度关联，识别 classId 映射之外的另一半）。
 * 能力：搜索将邑商品库挂接 / 平台商品新增到将邑 / 学习后按条码回填 textName / 解挂。
 * jiangyi_product_id 全局唯一（一个将邑商品至多挂一个平台商品）；barCode 不一致仅提示不阻断
 * （69 码是罐身固有属性，同款不同包装版本条码可不同）。
 */

interface JiangyiLink {
  id: number;
  skuId: string;
  jiangyiProductId: string;
  jiangyiName: string | null;
  jiangyiTextName: string | null;
  barCode: string | null;
  syncStatus: 'BOUND' | 'CREATED' | 'RETIRED';
  syncedAt: string | null;
  /** §7.2 将邑商品状态：READY / NEED_PHONE / REJECTED / REVIEWING / CABINET_PENDING / CABINET_REVIEWING */
  jiangyiState?: string | null;
  nextAction?: string | null;
  rejectCause?: string | null;
}

interface StdSkuView {
  id: number;
  name: string;
  barCode: string | null;
  specs: string | null;
  brandName: string | null;
  category: string | null;
  mainImg: string | null;
  stdSkuCode: string | null;
  linked: boolean;
  barCodeSource: string | null;
  matchLevel: 'EXACT_BARCODE' | 'SAME_SPEC' | 'UNVERIFIED' | 'RELATED' | 'SUSPECT' | 'UNKNOWN';
  mismatchReasons: string[];
  /** 识别名（厂商侧识别资料名；现行特征识别流程不再依赖旧柜机模型类目）。 */
  textName: string | null;
}

interface StdSkuSearchResult {
  items: StdSkuView[];
  total: number;
  hidden: number;
}

interface AutoBindNote {
  deviceId: string;
  status: string;
  classId: number | null;
  reason: string;
  mappingVerified: boolean;
}

interface AutoBindResult {
  textName: string | null;
  bound: number;
  already: number;
  notes: AutoBindNote[];
  pendingManual: number;
  message: string;
}

interface BindResponse {
  link?: JiangyiLink;
  autoBind?: AutoBindResult;
}

/** 将邑待采集条目（§4.3.2）：已新增进将邑、还没采集学习过，商品库搜索搜不到它们 */
interface PendingGatherView {
  productId: number;
  name: string | null;
  brandName: string | null;
  specs: string | null;
  category: string | null;
  mainImg: string | null;
  barCodeSource: string | null;
  productEn: string | null;
  linkedSkuId: string | null;
  linkedSyncStatus: string | null;
}

const visible = ref(false);
const skuId = ref('');
const skuBarcode = ref('');
const skuName = ref('');
const skuSpec = ref('');
const skuImageUrl = ref('');
const links = ref<JiangyiLink[]>([]);
const loading = ref(false);

const searchKeyword = ref('');
const searchResults = ref<StdSkuView[]>([]);
const searching = ref(false);
const searchAttempted = ref(false);
const scored = ref(false);
const includeAll = ref(false);
const searchTotal = ref(0);
const hiddenCount = ref(0);
const binding = ref(false);
const lastAutoBind = ref<AutoBindResult | null>(null);
// 换 SKU/并发请求序号守卫：慢响应不得把上一个 SKU 的数据写进当前弹窗
let loadSeq = 0;
let searchSeq = 0;
let pendingSeq = 0;

// 将邑待采集（§4.3.2）：这批条目在商品库搜索里根本不出现，缺了它运营会误判「将邑库里没有」
const pending = ref<PendingGatherView[]>([]);
const pendingName = ref('');
const pendingLoading = ref(false);
const pendingError = ref('');
const deletingVendor = ref<number | null>(null);
const unbinding = ref<number | null>(null);

// 挂接前并排核对（平台商品 vs 将邑商品）；无条码一致时不勾选不允许提交
const confirmItem = ref<StdSkuView | null>(null);
const confirmVisible = ref(false);
const confirmedSame = ref(false);

const hasExactBarcodeMatch = computed(() =>
  searchResults.value.some((item) => item.matchLevel === 'EXACT_BARCODE')
);
const suspectCount = computed(() => {
  if (includeAll.value) {
    return searchResults.value.filter((item) => item.matchLevel === 'SUSPECT').length;
  }
  return hiddenCount.value;
});
const confirmBarcodeMismatch = computed(() => {
  const item = confirmItem.value;
  return Boolean(
    item && skuBarcode.value.trim() && item.barCode && skuBarcode.value.trim() !== item.barCode
  );
});
const needsManualConfirm = computed(
  () => Boolean(confirmItem.value) && confirmItem.value?.matchLevel !== 'EXACT_BARCODE'
);
/** 同名但规格比不动（将邑 specs 常是 500hs/1s 这类非规范值）——同名不等于同款。 */
const confirmSpecUnverifiable = computed(() => confirmItem.value?.matchLevel === 'UNVERIFIED');

function emptyCreateForm() {
  return {
    specs: '',
    brandName: '',
    purchasePrice: '',
    salePrice: '',
    mainImg: '',
    color: undefined as number | undefined,
    category: '',
    catId: undefined as number | undefined
  };
}
const createForm = ref(emptyCreateForm());
const creating = ref(false);
const mainImageUploading = ref(false);

/** 当前生效挂接（非 RETIRED）；同一 SKU 只允许一条，存在时隐藏新建档区。 */
const activeLinks = computed(() => links.value.filter((link) => link.syncStatus !== 'RETIRED'));
const hasActiveLink = computed(() => activeLinks.value.length > 0);

/**
 * 现行 V16（2026-10-24）第七章：设备按商品特征识别，识别参数由将邑云端根据补货同步（§7.11）
 * 自动生成并下发（§7.12），不再依赖旧 69 类模型。按厂商状态给运营下一步指引。
 */
function stateNextStep(state: string | null | undefined): string {
  switch (state) {
    case 'READY':
      return '将邑已有识别资料（免采集）：到设备详情「同步上架到将邑」（§7.11）提交该层商品库存，等识别参数下发完成（§7.12）即可识别';
    case 'NEED_PHONE':
      return '需要手机采集：到商户小程序按拍摄提示逐张拍摄实物照并提交审核（§7.7–7.9）';
    case 'REJECTED':
      return '手机图被驳回：到商户小程序按驳回原因重拍提交（§7.7–7.9）';
    case 'REVIEWING':
      return '手机图审核中（§7.10 刷新状态），通过后即可补货上架';
    case 'CABINET_PENDING':
      return '手机图已通过（可补货）：到设备详情「同步上架到将邑」（§7.11）提交该层库存，等识别参数下发就绪（§7.12）；柜内采集为可选增强';
    case 'CABINET_REVIEWING':
      return '柜内图审核中，通过后识别参数自动更新';
    default:
      return '状态尚未同步：先到「将邑商品」按条码查状态；待手机采集则到商户小程序拍摄提交，可补货（免采集）后再到设备详情「同步上架到将邑」（§7.11）提交并等识别参数下发（§7.12）';
  }
}

// 将邑分类（CB-023 §4.1.4）：创建时 catId 必填，拉到列表就用下拉替代手填编号
interface JiangyiCategory {
  id: number;
  name: string;
}
const categories = ref<JiangyiCategory[]>([]);

const syncStatusMeta: Record<string, { label: string; type: 'success' | 'warning' | 'info' }> = {
  BOUND: { label: '已挂接', type: 'success' },
  CREATED: { label: '将邑新建', type: 'warning' },
  RETIRED: { label: '已解挂', type: 'info' }
};

type TagType = 'success' | 'warning' | 'info' | 'primary' | 'danger';

const matchMetaMap: Record<StdSkuView['matchLevel'], { label: string; type: TagType }> = {
  EXACT_BARCODE: { label: '条码一致', type: 'success' },
  SAME_SPEC: { label: '同规格', type: 'primary' },
  UNVERIFIED: { label: '同名待核对', type: 'warning' },
  RELATED: { label: '相关', type: 'info' },
  SUSPECT: { label: '明显不符', type: 'danger' },
  UNKNOWN: { label: '未比对', type: 'info' }
};

function matchMeta(level: StdSkuView['matchLevel']) {
  return matchMetaMap[level] || matchMetaMap.UNKNOWN;
}

function sourceMeta(
  source: string | null,
  barCode?: string | null
): { label: string; type: TagType } {
  if (source === 'app') {
    return { label: '扫码条码', type: 'success' };
  }
  if (source === 'manual') {
    return { label: '手填条码', type: 'warning' };
  }
  if (source) {
    return { label: source, type: 'info' };
  }
  return { label: barCode ? '来源未知' : '无条码', type: 'info' };
}

function open(row: {
  skuId: string;
  barcode?: string | null;
  skuName?: string | null;
  spec?: string | null;
  brand?: string | null;
  imageUrl?: string | null;
  priceCents?: number | null;
  purchaseCostCents?: number | null;
}) {
  skuId.value = row.skuId;
  skuBarcode.value = row.barcode || '';
  skuName.value = row.skuName || '';
  skuSpec.value = row.spec || '';
  skuImageUrl.value = row.imageUrl || '';
  searchKeyword.value = (row.brand || '').trim();
  searchResults.value = [];
  searchTotal.value = 0;
  hiddenCount.value = 0;
  searchAttempted.value = false;
  scored.value = false;
  includeAll.value = false;
  confirmItem.value = null;
  confirmVisible.value = false;
  confirmedSame.value = false;
  pendingName.value = '';
  links.value = [];
  pending.value = [];
  pendingError.value = '';
  lastAutoBind.value = null;
  loadSeq++;
  searchSeq++;
  pendingSeq++;
  // 换 SKU 必须整表重置：分类/识别形态沿用上一个商品会写错将邑档案
  createForm.value = emptyCreateForm();
  // 建档表单尽量按平台商品预填，运营只核改不重输（条码/名称另从 skuBarcode/skuName 提交）。
  // 规格/品牌留空时后端分别兜底「标准」「通用」；售价必填且 >0，取我方现价。
  // 主图默认取平台商品主图并随请求提交：§7.6 虽标可选，但将邑标准库没有该条码时厂商会拒绝
  // 建档并报「请先上传或选择商品主图」；弹窗内可上传更换或清空。
  createForm.value.specs = row.spec || '';
  createForm.value.brandName = (row.brand || '').trim();
  createForm.value.salePrice = row.priceCents != null ? centsToYuanFixed(row.priceCents) : '';
  createForm.value.purchasePrice =
    row.purchaseCostCents != null ? centsToYuanFixed(row.purchaseCostCents) : '';
  createForm.value.mainImg = (row.imageUrl || '').trim();
  visible.value = true;
  void load();
  void loadCategories();
  void loadPending();
  // 有品牌就先用品牌搜一轮：名称搜全称往往一条都匹配不到，品牌能直接看到同款候选
  if (searchKeyword.value) {
    void search();
  }
}

async function loadCategories() {
  try {
    categories.value = await api.request<JiangyiCategory[]>(
      AdminEndpoints.jiangyiProductCategories,
      'GET'
    );
  } catch (e) {
    // 拉取失败降级为手填编号（模板按 categories 为空切换），但必须明说，不能静默
    categories.value = [];
    ElMessage.warning(errorMessage(e, '将邑分类加载失败，可手填分类编号'));
  }
}

async function load() {
  const seq = ++loadSeq;
  const targetSku = skuId.value;
  loading.value = true;
  try {
    const rows = await api.request<JiangyiLink[]>(AdminEndpoints.skuJiangyiLink(targetSku), 'GET');
    if (seq !== loadSeq || targetSku !== skuId.value) return;
    links.value = rows;
  } catch (e) {
    if (seq !== loadSeq) return;
    links.value = [];
    ElMessage.error(errorMessage(e, '加载挂接信息失败'));
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 待采集列表拉取失败只就地提示：弹窗其余能力（搜索/挂接）仍可用，不该被它打断 */
async function loadPending() {
  const seq = ++pendingSeq;
  pendingLoading.value = true;
  pendingError.value = '';
  try {
    const rows = await api.request<PendingGatherView[]>(
      AdminEndpoints.jiangyiPendingGather(pendingName.value.trim() || undefined),
      'GET'
    );
    if (seq !== pendingSeq) return;
    pending.value = rows;
  } catch (e) {
    if (seq !== pendingSeq) return;
    pending.value = [];
    pendingError.value = errorMessage(e, '加载待采集列表失败');
  } finally {
    if (seq === pendingSeq) pendingLoading.value = false;
  }
}

async function search() {
  const seq = ++searchSeq;
  const targetSku = skuId.value;
  searching.value = true;
  try {
    const query = new URLSearchParams();
    const name = searchKeyword.value.trim();
    // 名称优先：将邑 name+barCode 是 AND，叠加平台条码会把「库里有、条码不同」的商品全部滤掉
    if (name) {
      query.set('name', name);
    } else if (skuBarcode.value.trim()) {
      query.set('barCode', skuBarcode.value.trim());
    }
    if (skuId.value) {
      query.set('skuId', skuId.value);
    }
    if (includeAll.value) {
      query.set('includeAll', 'true');
    }
    // 旧 jar 仍返回裸数组（nginx 挂新前端、trade-service 未重建的过渡期），归一到新结构
    const response = await api.request<StdSkuSearchResult | StdSkuView[]>(
      AdminEndpoints.jiangyiStdSkus(query),
      'GET'
    );
    if (seq !== searchSeq || targetSku !== skuId.value) return;
    const rawItems = Array.isArray(response) ? response : response.items || [];
    searchResults.value = rawItems.map((item) => ({
      ...item,
      barCodeSource: item.barCodeSource ?? null,
      matchLevel: item.matchLevel ?? 'UNKNOWN',
      mismatchReasons: item.mismatchReasons ?? [],
      // 旧 jar 不带该字段；没有就按「无识别名」显示，不要伪造成有
      textName: item.textName ?? null
    }));
    scored.value = !Array.isArray(response);
    searchTotal.value = Array.isArray(response)
      ? searchResults.value.length
      : (response.total ?? searchResults.value.length);
    hiddenCount.value = Array.isArray(response) ? 0 : (response.hidden ?? 0);
    searchAttempted.value = true;
  } catch (e) {
    if (seq !== searchSeq) return;
    ElMessage.error(errorMessage(e, '搜索将邑商品库失败'));
  } finally {
    if (seq === searchSeq) searching.value = false;
  }
}

function toggleIncludeAll() {
  includeAll.value = !includeAll.value;
  void search();
}

function openBindConfirm(item: StdSkuView) {
  confirmItem.value = item;
  confirmedSame.value = false;
  confirmVisible.value = true;
}

async function confirmBind() {
  const item = confirmItem.value;
  if (!item || binding.value) {
    return;
  }
  binding.value = true;
  try {
    const response = await api.request<BindResponse>(
      AdminEndpoints.skuJiangyiLink(skuId.value),
      'PUT',
      {
        jiangyiProductId: item.id,
        jiangyiName: item.name,
        barCode: item.barCode || undefined
      }
    );
    const state = response?.link?.jiangyiState;
    lastAutoBind.value = response?.autoBind ?? null;
    const pendingManual = response?.autoBind?.pendingManual ?? 0;
    const autoMsg = response?.autoBind?.message ? `自动挂接：${response.autoBind.message}。` : '';
    if (pendingManual > 0) {
      ElMessage.warning({
        message: `已挂接，但有 ${pendingManual} 台柜机需人工处理（明细见弹窗上方）。${autoMsg}${stateNextStep(state)}`,
        duration: 10000
      });
    } else {
      ElMessage.success({
        message: `已挂接。${autoMsg}${stateNextStep(state)}`,
        duration: 8000
      });
    }
    confirmVisible.value = false;
    emit('changed');
    await Promise.all([load(), search()]);
  } catch (e) {
    ElMessage.error(errorMessage(e, '挂接失败'));
  } finally {
    binding.value = false;
  }
}

async function onMainImageUpload(options: UploadRequestOptions) {
  const file = options.file as File;
  if (!file) return;
  const check = validateImageFile(file);
  if (!check.ok) {
    ElMessage.warning(check.message);
    options.onError?.(new Error(check.message) as never);
    return;
  }
  mainImageUploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const formData = new FormData();
    formData.append('file', file);
    const res = await authFetch(`${base}${AdminEndpoints.skusImage}`, {
      method: 'POST',
      body: formData
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const uploaded = json.data as FileAttachmentDto;
    if (!uploaded?.url) {
      throw new Error('上传成功但未返回图片地址');
    }
    createForm.value.mainImg = uploaded.url;
    ElMessage.success('商品主图已上传');
    options.onSuccess?.(uploaded as never);
  } catch (e) {
    const msg = e instanceof Error ? e.message : '上传失败';
    ElMessage.error(msg);
    options.onError?.(e as never);
  } finally {
    mainImageUploading.value = false;
  }
}

function goMapping(note: AutoBindNote) {
  visible.value = false;
  void router.push({
    path: '/vision-mappings',
    query: {
      deviceId: note.deviceId,
      keyword:
        note.classId != null ? String(note.classId) : lastAutoBind.value?.textName || undefined
    }
  });
}

function openMultiShelf() {
  multiShelfDialog.value?.open({ skuId: skuId.value, skuName: skuName.value });
}

async function createInJiangyi() {
  if (creating.value) return;
  const salePrice = Number(createForm.value.salePrice.trim());
  if (!createForm.value.salePrice.trim() || !Number.isFinite(salePrice) || salePrice <= 0) {
    ElMessage.warning('售价必填且须大于 0（不能以 0 元建档）');
    return;
  }
  if (!createForm.value.catId) {
    ElMessage.warning('请选择将邑分类（列表加载失败时可手填编号）');
    return;
  }
  if (!createForm.value.category) {
    ElMessage.warning('请选择识别形态（将邑要求必填）');
    return;
  }
  try {
    await ElMessageBox.confirm(
      '将在将邑商品库新建该商品（名称/条码取自平台商品），成功后自动挂接。确认？',
      '新增到将邑确认',
      { type: 'warning', confirmButtonText: '新增', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  creating.value = true;
  try {
    const response = await api.request<BindResponse>(
      AdminEndpoints.skuJiangyiLinkCreate(skuId.value),
      'POST',
      {
        name: skuName.value,
        specs: createForm.value.specs.trim() || '标准',
        catId: createForm.value.catId,
        brandName: createForm.value.brandName.trim() || '通用',
        purchasePrice: createForm.value.purchasePrice.trim() || '0',
        salePrice: createForm.value.salePrice.trim(),
        mainImg: createForm.value.mainImg.trim() || undefined,
        color: createForm.value.color,
        category: createForm.value.category,
        barCode: skuBarcode.value.trim() || undefined
      }
    );
    const state = response?.link?.jiangyiState;
    lastAutoBind.value = response?.autoBind ?? null;
    const pendingManual = response?.autoBind?.pendingManual ?? 0;
    const autoMsg = response?.autoBind?.message ? `自动挂接：${response.autoBind.message}。` : '';
    if (pendingManual > 0) {
      ElMessage.warning({
        message: `已在将邑建档并挂接，但有 ${pendingManual} 台柜机需人工处理（明细见弹窗上方）。${autoMsg}${stateNextStep(state)}`,
        duration: 10000
      });
    } else {
      ElMessage.success({
        message: `已在将邑建档并挂接。${autoMsg}${stateNextStep(state)}`,
        duration: 8000
      });
    }
    emit('changed'); // R5-A2：该路径同样产生挂接关系，父页状态列必须刷新
    await load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '新增到将邑失败'));
  } finally {
    creating.value = false;
  }
}

async function unbind(link: JiangyiLink) {
  if (unbinding.value != null) return;
  try {
    await ElMessageBox.confirm(
      '解挂只断开商品挂接（记录留痕可复活）；各柜机已生效的识别映射不会自动停用，仍可按映射结算。如需停用请到「识别映射」页逐柜停用。确认解挂？',
      '解挂确认',
      { type: 'warning', confirmButtonText: '解挂', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  unbinding.value = link.id;
  try {
    await api.request(`${AdminEndpoints.skuJiangyiLink(skuId.value)}/${link.id}`, 'DELETE');
    ElMessage.success('已解挂（各柜识别映射未自动停用）');
    emit('changed');
    await load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '解挂失败'));
  } finally {
    unbinding.value = null;
  }
}

/** 只对我方新建（CREATED）的行开：BOUND 是标准库共享条目，删它会波及别的商户 */
async function deleteInJiangyi(link: JiangyiLink) {
  try {
    await ElMessageBox.confirm(
      `将在将邑商品库删除商品 ${link.jiangyiProductId}（${link.jiangyiName || '未登记名称'}）。` +
        '将邑侧不可恢复，挂接记录同时置为已解挂；名称/规格填错需要返工时用这个，删完重新新增。确认？',
      '从将邑删除确认',
      { type: 'error', confirmButtonText: '从将邑删除', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  deletingVendor.value = link.id;
  try {
    await api.request(AdminEndpoints.skuJiangyiLinkVendorProduct(skuId.value, link.id), 'DELETE');
    ElMessage.success('已从将邑删除，挂接记录留痕为已解挂');
    emit('changed');
    await Promise.all([load(), loadPending()]);
  } catch (e) {
    ElMessage.error(errorMessage(e, '从将邑删除失败'));
  } finally {
    deletingVendor.value = null;
  }
}

defineExpose({ open });
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`将邑商品库挂接 — ${skuName}（编号 ${skuId}）`"
    class="dialog-wide"
  >
    <div v-loading="loading">
      <div class="jy-link-section">
        <div class="jy-link-label">当前挂接</div>
        <div v-if="links.length === 0" class="jy-link-empty">未挂接任何将邑商品</div>
        <div v-for="link in links" :key="link.id" class="jy-link-card">
          <div class="jy-link-card-main">
            <div class="jy-link-card-title">
              <span class="jy-link-mono">{{ link.jiangyiProductId }}</span>
              <el-tag size="small" :type="syncStatusMeta[link.syncStatus]?.type || 'info'">
                {{ syncStatusMeta[link.syncStatus]?.label || link.syncStatus }}
              </el-tag>
            </div>
            <div class="jy-link-card-line">{{ link.jiangyiName || '—' }}</div>
            <div class="jy-link-card-sub">
              识别名称：{{ link.jiangyiTextName || '未回填' }}
              <template v-if="link.barCode">｜条码：{{ link.barCode }}</template>
            </div>
            <div v-if="link.syncStatus !== 'RETIRED' && link.jiangyiState" class="jy-link-card-sub">
              将邑状态：<el-tag size="small" type="info">{{
                jiangyiStateText(link.jiangyiState)
              }}</el-tag>
              {{ stateNextStep(link.jiangyiState) }}
              <template v-if="link.rejectCause">｜驳回原因：{{ link.rejectCause }}</template>
            </div>
          </div>
          <div v-if="link.syncStatus !== 'RETIRED'" class="jy-link-card-actions">
            <el-button
              v-if="
                canMultiShelf &&
                (link.jiangyiState === 'READY' || link.jiangyiState === 'CABINET_PENDING')
              "
              link
              type="primary"
              size="small"
              @click="openMultiShelf()"
            >
              同步上架到其他柜机
            </el-button>
            <el-tooltip
              v-if="link.syncStatus === 'CREATED'"
              content="仅在将邑侧名称/规格填错需要返工时使用；常规流程请用「解挂」或重新挂接"
              placement="top"
            >
              <el-button
                link
                type="danger"
                size="small"
                plain
                :loading="deletingVendor === link.id"
                @click="deleteInJiangyi(link)"
              >
                从将邑删除（仅填错返工）
              </el-button>
            </el-tooltip>
            <el-button
              link
              type="danger"
              size="small"
              :loading="unbinding === link.id"
              @click="unbind(link)"
              >解挂</el-button
            >
          </div>
        </div>
      </div>

      <div v-if="lastAutoBind" class="jy-auto-bind">
        <div class="jy-auto-bind-head">
          <span class="jy-auto-bind-title">自动挂接结果</span>
          <span
            class="jy-auto-bind-summary"
            :class="{ 'jy-auto-bind-summary--warn': lastAutoBind.pendingManual > 0 }"
          >
            {{ lastAutoBind.message }}
          </span>
        </div>
        <div v-if="lastAutoBind.textName" class="jy-auto-bind-hint">
          识别名：{{ lastAutoBind.textName }}；挂上映射行不等于能结算，未复核柜机仍会 fail-closed。
        </div>
        <div
          v-for="note in lastAutoBind.notes"
          :key="note.deviceId + note.status"
          class="jy-auto-bind-row"
        >
          <span>{{ note.deviceId }}</span>
          <span v-if="note.classId != null" class="jy-auto-bind-class"
            >编号 {{ note.classId }}</span
          >
          <el-tag size="small" :type="note.mappingVerified ? 'success' : 'warning'">
            {{ note.mappingVerified ? '映射已复核' : '映射待复核' }}
          </el-tag>
          <span class="jy-auto-bind-reason">{{ note.reason }}</span>
          <el-button
            v-if="note.status !== 'BOUND' && note.status !== 'ALREADY'"
            link
            type="primary"
            size="small"
            @click="goMapping(note)"
          >
            去识别映射处理
          </el-button>
        </div>
      </div>

      <div class="jy-link-section">
        <div class="jy-link-label">我方挂接中待采集（已挂接、采集未完成）</div>
        <div class="jy-link-hint">
          这里只列我方已挂接且状态为待采集/审核中/被驳回的商品，未挂接的将邑条目不在此列。手机图采集请到商户小程序按拍摄提示逐张拍摄实物照提交（§7.7–7.9），审核通过后即可补货上架（§7.11）。
        </div>
        <div class="jy-link-row">
          <el-input
            v-model="pendingName"
            placeholder="按名称筛选（留空看全部）"
            clearable
            style="flex: 1"
            @keyup.enter="loadPending"
          />
          <el-button :loading="pendingLoading" @click="loadPending">刷新</el-button>
        </div>
        <div v-if="pendingError" class="jy-link-card-warn">{{ pendingError }}</div>
        <div v-else-if="pending.length === 0" class="jy-link-empty">我方挂接中暂无待采集商品</div>
        <div v-for="item in pending" :key="item.productId" class="jy-link-card">
          <el-image v-if="item.mainImg" :src="item.mainImg" fit="cover" class="jy-link-thumb">
            <template #error><span class="jy-link-thumb-empty-text">无图</span></template>
          </el-image>
          <div v-else class="jy-link-thumb jy-link-thumb-empty">无图</div>
          <div class="jy-link-card-main">
            <div class="jy-link-card-title">
              <span class="jy-link-mono">编号 {{ item.productId }}</span>
              <el-tag v-if="item.linkedSkuId" size="small" type="warning">
                平台商品 {{ item.linkedSkuId }}
                {{ item.linkedSyncStatus === 'CREATED' ? '新建' : '挂接' }}
              </el-tag>
              <el-tag v-else size="small" type="info">未挂接条目</el-tag>
            </div>
            <div class="jy-link-card-line">{{ item.name || '—' }}</div>
            <div class="jy-link-card-sub">
              规格：{{ item.specs || '—' }}｜品牌：{{ item.brandName || '—' }}
            </div>
          </div>
        </div>
      </div>

      <div class="jy-link-section">
        <div class="jy-link-label">搜索将邑商品库挂接</div>
        <div class="jy-link-hint">
          请以条码/实物包装为准判断同款后再挂接。现行 V16
          为商品特征识别：挂接后到设备详情「同步上架到将邑」（§7.11）同步该层商品库存，厂商云端会自动生成并下发识别参数（§7.12），无需等待旧柜机模型重训。
        </div>
        <div class="jy-link-jump">
          <span>将邑库里搜不到同款？</span>
          <el-button link type="primary" size="small" @click="goCreateProduct"
            >去「将邑商品」建档页（自动带入当前 SKU 信息）</el-button
          >
        </div>
        <div class="jy-link-row">
          <el-input
            v-model="searchKeyword"
            placeholder="商品名称（可空）"
            clearable
            style="flex: 1"
            @keyup.enter="search"
          />
          <el-button type="primary" :loading="searching" @click="search">搜索</el-button>
        </div>
        <div v-if="searchAttempted" class="jy-link-summary">
          共 {{ searchTotal }} 条<template v-if="suspectCount > 0"
            >，{{
              includeAll ? `其中 ${suspectCount} 条明显不符` : `已隐藏 ${suspectCount} 条明显不符`
            }}</template
          >
          <el-button
            v-if="suspectCount > 0"
            link
            type="primary"
            size="small"
            :loading="searching"
            @click="toggleIncludeAll"
          >
            {{ includeAll ? '收起不符项' : `显示全部 ${searchTotal} 条` }}
          </el-button>
        </div>
        <el-alert
          v-if="scored && searchAttempted && searchResults.length > 0 && !hasExactBarcodeMatch"
          type="warning"
          :closable="false"
          show-icon
          class="jy-link-alert"
          :title="
            skuBarcode.trim()
              ? `将邑库中没有与平台条码 ${skuBarcode} 完全一致的商品，请按图片/名称/规格核对后再挂接`
              : '平台商品未登记条码，无法按条码校验，请按图片/名称/规格核对后再挂接'
          "
        />
        <div v-if="searchResults.length === 0" class="jy-link-empty">
          {{
            searchAttempted
              ? '没有匹配的将邑商品（可换关键词或显示全部）'
              : '输入名称搜索；名称留空时按平台条码搜索'
          }}
        </div>
        <div
          v-for="item in searchResults"
          :key="item.id"
          class="jy-link-card"
          :class="{ 'jy-link-card-suspect': item.matchLevel === 'SUSPECT' }"
        >
          <el-image v-if="item.mainImg" :src="item.mainImg" fit="cover" class="jy-link-thumb">
            <template #error><span class="jy-link-thumb-empty-text">无图</span></template>
          </el-image>
          <div v-else class="jy-link-thumb jy-link-thumb-empty">无图</div>
          <div class="jy-link-card-main">
            <div class="jy-link-card-title">
              <span class="jy-link-mono">编号 {{ item.id }}</span>
              <el-tag size="small" :type="matchMeta(item.matchLevel).type">
                {{ matchMeta(item.matchLevel).label }}
              </el-tag>
              <el-tag v-if="item.linked" size="small" type="info">已挂接</el-tag>
              <el-tag size="small" :type="sourceMeta(item.barCodeSource, item.barCode).type">
                {{ sourceMeta(item.barCodeSource, item.barCode).label }}
              </el-tag>
            </div>
            <div class="jy-link-card-line">{{ item.name }}</div>
            <div class="jy-link-card-sub">
              条码：{{ item.barCode || '—' }}｜规格：{{ item.specs || '—' }}｜识别名：
              <span v-if="item.textName" class="jy-link-mono">{{ item.textName }}</span>
              <span v-else class="jy-link-card-note-miss">—</span>
            </div>
            <div v-if="item.mismatchReasons.length" class="jy-link-card-warn">
              {{ item.mismatchReasons.join('；') }}
            </div>
          </div>
          <div class="jy-link-card-actions">
            <el-button
              v-if="!item.linked"
              link
              type="primary"
              size="small"
              @click="openBindConfirm(item)"
            >
              挂接
            </el-button>
          </div>
        </div>
      </div>

      <div v-if="hasActiveLink" class="jy-link-section">
        <div class="jy-link-label">将邑库里搜不到？新建档并挂接</div>
        <div class="jy-link-hint">
          该 SKU 已有生效挂接（商品
          {{
            activeLinks.map((link) => link.jiangyiProductId).join('、')
          }}）。要重新建档请先在「当前挂接」解挂，避免同一 SKU 出现两条生效挂接。
        </div>
      </div>
      <div v-else class="jy-link-section">
        <div class="jy-link-label">将邑库里搜不到？新建档并挂接</div>
        <div class="jy-link-hint">
          与上方「搜索将邑商品库挂接」是两条路径：上面是挂接厂商已有商品，这里是先在将邑建档（§7.6）、再自动挂接。
          条码、名称、规格、品牌、价格已按平台商品预填，核对后可改；「分类」「识别形态」是将邑必填项，需手工选择。
          商品主图已预填平台商品主图，可上传更换或清空：将邑标准库已有该条码时可留空自动带出，
          将邑没有的商品必须提供主图，否则将邑会报「请先上传或选择商品主图」。注意：只到「将邑商品」页建档不会建立平台商品挂接，
          需回到本弹窗完成挂接。
        </div>
        <el-form label-width="auto">
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="规格">
                <el-input
                  v-model="createForm.specs"
                  placeholder="留空将按「标准」提交（已按平台商品预填）"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="品牌">
                <el-input
                  v-model="createForm.brandName"
                  placeholder="留空将按「通用」提交（已按平台商品预填）"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="进货价(元)">
                <el-input v-model="createForm.purchasePrice" placeholder="选填，如 1.50" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="售价(元)">
                <el-input v-model="createForm.salePrice" placeholder="必填，且须大于 0" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="分类">
                <el-select
                  v-if="categories.length > 0"
                  v-model="createForm.catId"
                  placeholder="选择将邑分类"
                  style="width: 100%"
                >
                  <el-option
                    v-for="cat in categories"
                    :key="cat.id"
                    :label="`${cat.name}（${cat.id}）`"
                    :value="cat.id"
                  />
                </el-select>
                <el-input-number
                  v-else
                  v-model="createForm.catId"
                  :min="1"
                  :controls="false"
                  placeholder="将邑分类编号"
                  style="width: 100%"
                />
                <div class="jy-link-hint">必选：将邑侧商品归类，不影响端侧识别</div>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="识别形态">
                <el-select
                  v-model="createForm.category"
                  clearable
                  placeholder="请选择包装类型"
                  style="width: 100%"
                >
                  <el-option label="瓶装" value="bottle" />
                  <el-option label="盒装" value="box" />
                  <el-option label="袋装" value="bag" />
                  <el-option label="碗装" value="bowl" />
                  <el-option label="蛋类" value="egg" />
                </el-select>
                <div class="jy-link-hint">
                  必选；用于将邑侧商品归类，不影响端侧识别。将邑仅支持这五种，无「罐装」——罐装饮品请选「瓶装」
                </div>
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="商品主图">
                <div class="jy-link-img-row">
                  <el-input
                    v-model="createForm.mainImg"
                    placeholder="默认取平台商品主图；将邑没有的新品必填，可上传或填写公网图片地址"
                    clearable
                  />
                  <el-upload
                    :show-file-list="false"
                    accept="image/jpeg,image/png,image/webp,image/gif,.jpg,.jpeg,.png,.webp,.gif"
                    :http-request="onMainImageUpload"
                    :disabled="mainImageUploading"
                  >
                    <el-button :loading="mainImageUploading" plain>上传主图</el-button>
                  </el-upload>
                  <img
                    v-if="createForm.mainImg.trim()"
                    :src="createForm.mainImg.trim()"
                    class="jy-link-img-preview"
                    alt="主图预览"
                    referrerpolicy="no-referrer"
                  />
                </div>
                <div class="jy-link-hint">
                  仅用于将邑建档，不改平台商品主图。将邑标准库已有该条码时可留空自动带出；将邑没有的商品必须提供主图，否则将邑会拒绝建档
                </div>
              </el-form-item>
            </el-col>
          </el-row>
        </el-form>
        <el-button type="primary" :loading="creating" @click="createInJiangyi"
          >在将邑建档并挂接</el-button
        >
      </div>
    </div>
  </el-dialog>

  <el-dialog v-model="confirmVisible" title="核对并挂接" width="720px" append-to-body>
    <div v-if="confirmItem" class="jy-compare">
      <div class="jy-compare-col">
        <div class="jy-compare-title">平台商品</div>
        <div class="jy-compare-img-box">
          <el-image v-if="skuImageUrl" :src="skuImageUrl" fit="cover" class="jy-compare-img">
            <template #error><span class="jy-link-thumb-empty-text">无图</span></template>
          </el-image>
          <div v-else class="jy-link-thumb-empty">无图</div>
        </div>
        <div class="jy-compare-name">{{ skuName || '—' }}</div>
        <div class="jy-compare-row">规格：{{ skuSpec || '—' }}</div>
        <div class="jy-compare-row" :class="{ 'jy-compare-diff': confirmBarcodeMismatch }">
          条码：{{ skuBarcode || '—' }}
        </div>
      </div>
      <div class="jy-compare-col">
        <div class="jy-compare-title">将邑商品（编号 {{ confirmItem.id }}）</div>
        <div class="jy-compare-img-box">
          <el-image
            v-if="confirmItem.mainImg"
            :src="confirmItem.mainImg"
            fit="cover"
            class="jy-compare-img"
          >
            <template #error><span class="jy-link-thumb-empty-text">无图</span></template>
          </el-image>
          <div v-else class="jy-link-thumb-empty">无图</div>
        </div>
        <div class="jy-compare-name">{{ confirmItem.name }}</div>
        <div class="jy-compare-row">规格：{{ confirmItem.specs || '—' }}</div>
        <div class="jy-compare-row" :class="{ 'jy-compare-diff': confirmBarcodeMismatch }">
          条码：{{ confirmItem.barCode || '—' }}
          <el-tag
            size="small"
            :type="sourceMeta(confirmItem.barCodeSource, confirmItem.barCode).type"
          >
            {{ sourceMeta(confirmItem.barCodeSource, confirmItem.barCode).label }}
          </el-tag>
        </div>
        <div class="jy-compare-row">
          识别名：
          <span v-if="confirmItem.textName" class="jy-link-mono">{{ confirmItem.textName }}</span>
          <span v-else class="jy-link-card-note-miss">—</span>
        </div>
      </div>
    </div>
    <el-alert
      v-if="needsManualConfirm"
      type="warning"
      :closable="false"
      show-icon
      class="jy-link-alert"
      title="双方条码不一致或无法校验。69 码随包装版本不同，条码不同不阻断挂接，但请确认图片/名称/规格指向同一实物。"
    />
    <el-alert
      v-if="confirmSpecUnverifiable"
      type="error"
      :closable="false"
      show-icon
      class="jy-link-alert"
      :title="`名称与平台商品完全一致，但规格比不动（将邑侧填的是「${confirmItem?.specs || '空'}」，平台「${skuSpec || '空'}」）——同名不等于同款，请核对实物包装上的毫升数`"
    />
    <ul v-if="confirmItem && confirmItem.mismatchReasons.length" class="jy-compare-reasons">
      <li v-for="reason in confirmItem.mismatchReasons" :key="reason">{{ reason }}</li>
    </ul>
    <el-checkbox v-if="needsManualConfirm" v-model="confirmedSame" class="jy-compare-check">
      已核对为同一实物
    </el-checkbox>
    <template #footer>
      <el-button @click="confirmVisible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="binding"
        :disabled="needsManualConfirm && !confirmedSame"
        @click="confirmBind"
      >
        挂接
      </el-button>
    </template>
  </el-dialog>

  <JiangyiMultiShelfDialog ref="multiShelfDialog" />
</template>

<style scoped>
.jy-auto-bind {
  border: 1px solid var(--color-border);
  border-left: 3px solid var(--el-color-success);
  border-radius: 6px;
  padding: 10px var(--space-3);
  margin-bottom: 14px;
  background: var(--el-fill-color-lighter, #fafafa);
}
.jy-auto-bind-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.jy-auto-bind-title {
  font-size: 13px;
  font-weight: 600;
}
.jy-auto-bind-summary {
  font-size: 12px;
  color: var(--el-color-success);
}
.jy-auto-bind-summary--warn {
  color: var(--el-color-warning);
}
.jy-auto-bind-hint {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-top: var(--space-1);
  line-height: 1.5;
}
.jy-auto-bind-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  font-size: 12px;
  margin-top: 6px;
}
.jy-auto-bind-class {
  color: var(--color-text-secondary);
}
.jy-auto-bind-reason {
  color: var(--color-text-tertiary);
}
.jy-link-section {
  margin-bottom: var(--space-4);
}
.jy-link-label {
  font-size: 13px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
}
.jy-link-row {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  margin-bottom: var(--space-2);
  flex-wrap: wrap;
}
.jy-link-jump {
  display: flex;
  align-items: center;
  gap: var(--space-1);
  flex-wrap: wrap;
  margin-bottom: var(--space-2);
  font-size: 12px;
  color: var(--color-text-secondary);
}
.jy-link-mono {
  font-family: var(--font-mono);
  font-size: 12px;
}
.jy-link-empty {
  font-size: 12px;
  color: var(--color-text-tertiary);
  padding: var(--space-2) 0;
}
.jy-link-summary {
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.jy-link-alert {
  margin-bottom: var(--space-2);
}
.jy-link-thumb {
  width: 56px;
  height: 56px;
  border-radius: 4px;
  border: 1px solid var(--color-border);
  flex-shrink: 0;
}
.jy-link-thumb-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  color: var(--color-text-tertiary);
  background: var(--el-fill-color-lighter, #f5f7fa);
}
.jy-link-thumb-empty-text {
  font-size: 11px;
  color: var(--color-text-tertiary);
}
.jy-link-card-suspect {
  border-color: var(--el-color-danger);
  background: color-mix(in srgb, var(--el-color-danger) 4%, transparent);
}
.jy-link-card-warn {
  font-size: 12px;
  color: var(--el-color-danger);
  margin-top: 2px;
}
.jy-link-card {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2) 10px;
  border: 1px solid var(--color-border);
  border-radius: 6px;
  margin-bottom: var(--space-2);
}
.jy-link-card-main {
  min-width: 0;
  flex: 1;
}
.jy-link-card-title {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.jy-link-card-line {
  font-size: 13px;
  margin-top: 2px;
}
.jy-link-card-sub {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-top: 2px;
}
/* 无识别名是「挂了也不生效」的硬信息，不能混在灰字里 */
.jy-link-card-note-miss {
  color: var(--el-color-danger);
}
.jy-model-tag {
  margin-left: 6px;
}
.jy-link-model-warn {
  margin-bottom: var(--space-2);
  line-height: 1.5;
}
.jy-link-card-actions {
  flex-shrink: 0;
  white-space: nowrap;
}
.jy-link-hint {
  font-size: 12px;
  color: var(--color-text-tertiary);
}
.jy-link-img-row {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  width: 100%;
}
.jy-link-img-preview {
  width: 40px;
  height: 40px;
  object-fit: cover;
  border-radius: 4px;
  border: 1px solid var(--color-border);
  flex-shrink: 0;
}
.jy-compare {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--space-4);
}
.jy-compare-col {
  min-width: 0;
}
.jy-compare-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: var(--space-2);
}
.jy-compare-img-box {
  width: 100%;
  height: 180px;
  border: 1px solid var(--color-border);
  border-radius: 6px;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
}
.jy-compare-img {
  width: 100%;
  height: 100%;
}
.jy-compare-name {
  font-size: 14px;
  margin: var(--space-2) 0 var(--space-1);
  word-break: break-all;
}
.jy-compare-row {
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-top: var(--space-1);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.jy-compare-diff {
  color: var(--el-color-danger);
  font-weight: 600;
}
.jy-compare-reasons {
  margin: var(--space-1) 0 0 18px;
  padding: 0;
  font-size: 12px;
  color: var(--el-color-danger);
}
.jy-compare-check {
  margin-top: 10px;
}
</style>
