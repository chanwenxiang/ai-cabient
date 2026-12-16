<script setup lang="ts">
import { computed, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { centsToYuanFixed } from '@/utils/display';

// R3-A20：弹窗内挂接/解挂/删除成功后通知父页刷新「将邑挂接」状态列 ——
// 原先父页只靠列表 items 变化的 watch 拉全量，弹窗路径的状态列永远停留旧值。
const emit = defineEmits<{ changed: [] }>();

/**
 * 将邑商品库挂接弹窗（CB-023 二期，范围 B）：
 * 我方 SKU ↔ 将邑商品（商品维度关联，识别 classId 映射之外的另一半）。
 * 能力：搜索将邑商品库挂接 / 我方商品新增到将邑 / 学习后按条码回填 textName / 解挂。
 * jiangyi_product_id 全局唯一（一个将邑商品至多挂一个我方 SKU）；barCode 不一致仅提示不阻断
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
  /** 识别类目名（柜机模型 classes.txt 行原文）。空 = 没训练进模型，挂了也识别不到。 */
  textName: string | null;
  /** 该识别名是否落在当前已绑定柜机的模型类目里（后端同判据）；旧 jar 无此字段时为 null。 */
  inDeviceModel?: boolean | null;
}

interface StdSkuSearchResult {
  items: StdSkuView[];
  total: number;
  hidden: number;
}

/** 挂接成功后各柜机映射的自动补齐结果（后端 BindResult.autoBind）。 */
interface AutoBindNote {
  deviceId: string;
  status: 'BOUND' | 'ALREADY' | 'SKIPPED';
  classId: number | null;
  reason: string;
  /** 该柜是否已过 V400 复核。false = 映射行挂上也不能结算，须去识别映射页确认。 */
  mappingVerified?: boolean;
}

interface AutoBindResult {
  textName: string | null;
  bound: number;
  already: number;
  pendingManual: number;
  message: string;
  notes: AutoBindNote[];
}

interface BindResponse {
  link?: unknown;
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
const pulling = ref(false);

// 将邑待采集（§4.3.2）：这批条目在商品库搜索里根本不出现，缺了它运营会误判「将邑库里没有」
const pending = ref<PendingGatherView[]>([]);
const pendingName = ref('');
const pendingLoading = ref(false);
const pendingError = ref('');
const deletingVendor = ref<number | null>(null);
/** V1.13 §4.1.7 同步主图中 */
const syncingImage = ref<number | null>(null);

// 挂接即生效（2026-11-20）：挂接成功后后端会按识别名把各柜机的「识别编号→SKU」映射补齐，
// 这里回显结果——运营不必再去「识别映射」页逐行挂 SKU，但要能看到哪些柜机没自动挂上。
const autoBind = ref<AutoBindResult | null>(null);

const autoBindTagMeta: Record<AutoBindNote['status'], { label: string; type: TagType }> = {
  BOUND: { label: '已挂上', type: 'success' },
  ALREADY: { label: '原本已生效', type: 'info' },
  SKIPPED: { label: '需人工处理', type: 'warning' }
};

/**
 * 解析挂接响应：新后端回 { link, autoBind }，旧 jar 直接回挂接行（过渡期后端未重建）。
 * 旧结构没有 autoBind 时清空提示，不误报「已同步」。
 */
function applyBindResponse(response: BindResponse | null | undefined) {
  autoBind.value = response?.autoBind ?? null;
}

// 挂接前并排核对（我方 SKU vs 将邑商品）；无条码一致时不勾选不允许提交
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
  // 上一次挂接的柜机结果不能带到下一个商品
  autoBind.value = null;
  // 换 SKU 必须整表重置：分类/识别形态沿用上一个商品会写错将邑档案
  createForm.value = emptyCreateForm();
  // 建档表单尽量按我方 SKU 预填，运营只核改不重输（条码/名称另从 skuBarcode/skuName 提交）。
  // 规格/品牌留空时后端分别兜底「标准」「通用」；售价必填且 >0，取我方现价。
  createForm.value.specs = row.spec || '';
  createForm.value.brandName = (row.brand || '').trim();
  createForm.value.salePrice = row.priceCents != null ? centsToYuanFixed(row.priceCents) : '';
  createForm.value.purchasePrice =
    row.purchaseCostCents != null ? centsToYuanFixed(row.purchaseCostCents) : '';
  // 主图默认取我方商品图（将邑侧必填；后端也会按 SKU 主图兜底，这里预填可核对/可改）
  createForm.value.mainImg = row.imageUrl || '';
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
  } catch {
    // 拉取失败降级为手填编号（模板按 categories 为空切换），不阻断弹窗
    categories.value = [];
  }
}

async function load() {
  loading.value = true;
  try {
    links.value = await api.request<JiangyiLink[]>(
      AdminEndpoints.skuJiangyiLink(skuId.value),
      'GET'
    );
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载挂接信息失败'));
  } finally {
    loading.value = false;
  }
}

/** 待采集列表拉取失败只就地提示：弹窗其余能力（搜索/挂接）仍可用，不该被它打断 */
async function loadPending() {
  pendingLoading.value = true;
  pendingError.value = '';
  try {
    pending.value = await api.request<PendingGatherView[]>(
      AdminEndpoints.jiangyiPendingGather(pendingName.value.trim() || undefined),
      'GET'
    );
  } catch (e) {
    pending.value = [];
    pendingError.value = errorMessage(e, '加载将邑待采集列表失败');
  } finally {
    pendingLoading.value = false;
  }
}

async function search() {
  searching.value = true;
  try {
    const query = new URLSearchParams();
    const name = searchKeyword.value.trim();
    // 名称优先：将邑 name+barCode 是 AND，叠加我方条码会把「库里有、条码不同」的商品全部滤掉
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
    const rawItems = Array.isArray(response) ? response : response.items || [];
    searchResults.value = rawItems.map((item) => ({
      ...item,
      barCodeSource: item.barCodeSource ?? null,
      matchLevel: item.matchLevel ?? 'UNKNOWN',
      mismatchReasons: item.mismatchReasons ?? [],
      // 旧 jar 不带该字段；没有就按「无识别名」显示，不要伪造成有
      textName: item.textName ?? null,
      // 旧 jar 不判定模型归属 -> 保持 null（不显示标签），不能伪造成「不在模型」
      inDeviceModel: typeof item.inDeviceModel === 'boolean' ? item.inDeviceModel : null
    }));
    scored.value = !Array.isArray(response);
    searchTotal.value = Array.isArray(response)
      ? searchResults.value.length
      : (response.total ?? searchResults.value.length);
    hiddenCount.value = Array.isArray(response) ? 0 : (response.hidden ?? 0);
    searchAttempted.value = true;
  } catch (e) {
    ElMessage.error(errorMessage(e, '搜索将邑商品库失败'));
  } finally {
    searching.value = false;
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
  if (!item) {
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
    applyBindResponse(response);
    const synced = autoBind.value;
    // 🔴 一行都没挂上时不能说「已挂接」就完事：那是「挂接关系已存、柜机侧一行没动」，
    // 运营会以为识别结算已通。分级提示把后端给的原因原样带出来。
    if (synced && (synced.bound > 0 || synced.already > 0)) {
      ElMessage.success(`已挂接；${synced.message}`);
    } else if (synced && synced.message) {
      ElMessage.warning(`挂接已保存，但柜机映射未同步：${synced.message}`);
    } else {
      ElMessage.success('已挂接');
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

async function createInJiangyi() {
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
      '将在将邑商品库新建该商品（名称/条码取自我方 SKU），成功后自动挂接。确认？',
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
        salePrice: createForm.value.salePrice.trim() || '0',
        mainImg: createForm.value.mainImg.trim() || '',
        color: createForm.value.color,
        category: createForm.value.category,
        barCode: skuBarcode.value.trim() || undefined
      }
    );
    applyBindResponse(response);
    const synced = autoBind.value;
    if (synced && (synced.bound > 0 || synced.already > 0)) {
      ElMessage.success(`已在将邑新建商品并挂接；${synced.message}`);
    } else if (synced && synced.message) {
      ElMessage.warning(`已在将邑新建商品并挂接，但柜机映射未同步：${synced.message}`);
    } else {
      ElMessage.success('已在将邑新建商品并挂接');
    }
    emit('changed'); // R5-A2：该路径同样产生挂接关系，父页状态列必须刷新
    await load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '新增到将邑失败'));
  } finally {
    creating.value = false;
  }
}

async function pullTextName() {
  pulling.value = true;
  try {
    const n = await api.request<number>(
      AdminEndpoints.skuJiangyiLinkPullTextName(skuId.value),
      'POST'
    );
    ElMessage.success(`已按条码回填 ${n} 行 textName（学习完成后 classes 键）`);
    await load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '回填 textName 失败'));
  } finally {
    pulling.value = false;
  }
}

async function unbind(link: JiangyiLink) {
  try {
    await ElMessageBox.confirm(
      '解挂后识别映射不再推荐此关联（记录留痕可复活）。确认解挂？',
      '解挂确认',
      { type: 'warning', confirmButtonText: '解挂', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(`${AdminEndpoints.skuJiangyiLink(skuId.value)}/${link.id}`, 'DELETE');
    ElMessage.success('已解挂');
    emit('changed');
    await load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '解挂失败'));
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

/**
 * V1.13 §4.1.7：把我方 SKU 已登记的图片同步为将邑该商品的主图（不必删了重建）。
 * 只对 CREATED 开放——BOUND 是标准库共享条目，改图会波及别的商户。
 */
async function syncMainImage(link: JiangyiLink) {
  try {
    await ElMessageBox.confirm(
      `将把商品管理里该 SKU 的图片同步为将邑商品 ${link.jiangyiProductId} 的主图（厂商侧立即生效）。确认？`,
      '同步主图确认',
      { type: 'warning', confirmButtonText: '同步', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  syncingImage.value = link.id;
  try {
    await api.request(AdminEndpoints.skuJiangyiLinkMainImage(skuId.value, link.id), 'POST');
    ElMessage.success('已同步主图到将邑');
  } catch (e) {
    ElMessage.error(errorMessage(e, '同步主图失败'));
  } finally {
    syncingImage.value = null;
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
      <div v-if="autoBind" class="jy-auto-bind">
        <div class="jy-auto-bind-head">
          <span class="jy-auto-bind-title">柜机识别挂接</span>
          <span
            class="jy-auto-bind-summary"
            :class="{ 'jy-auto-bind-summary--warn': !autoBind.bound }"
          >
            {{ autoBind.message }}
          </span>
        </div>
        <div v-if="autoBind.textName" class="jy-auto-bind-hint">
          按识别名
          <span class="jy-link-mono">{{ autoBind.textName }}</span>
          在各柜机当前模型里对位，对位成功即挂好该编号（结算仍以「识别映射 → 复核」通过为前提）。
        </div>
        <div v-else class="jy-auto-bind-hint">
          没有识别名可对位，柜机侧这一次一行都没动：挂接关系已保存，但柜机的补货表里仍不会有这个编号。
        </div>
        <div class="jy-auto-bind-hint">
          请先确认该 SKU 已上架在售：未上架的商品不会进柜机补货表（设备拿不到编号），但 classId
          兜底仍可能按 SKU 价结算——运营口径是「先上架，再挂接」。
        </div>
        <div
          v-for="note in autoBind.notes"
          :key="`${note.deviceId}-${note.classId ?? 'x'}`"
          class="jy-auto-bind-row"
        >
          <span class="jy-link-mono">{{ note.deviceId }}</span>
          <el-tag size="small" :type="autoBindTagMeta[note.status].type">
            {{ autoBindTagMeta[note.status].label }}
          </el-tag>
          <el-tag
            v-if="
              (note.status === 'BOUND' || note.status === 'ALREADY') &&
              note.mappingVerified === false
            "
            size="small"
            type="danger"
          >
            待复核
          </el-tag>
          <span v-if="note.classId !== null" class="jy-auto-bind-class"
            >识别编号 {{ note.classId }}</span
          >
          <span class="jy-auto-bind-reason">{{ note.reason }}</span>
        </div>
      </div>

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
          </div>
          <div v-if="link.syncStatus !== 'RETIRED'" class="jy-link-card-actions">
            <el-button link type="primary" size="small" :loading="pulling" @click="pullTextName">
              回填识别名称
            </el-button>
            <el-button
              v-if="link.syncStatus === 'CREATED'"
              link
              type="primary"
              size="small"
              :loading="syncingImage === link.id"
              @click="syncMainImage(link)"
            >
              同步主图
            </el-button>
            <el-button
              v-if="link.syncStatus === 'CREATED'"
              link
              type="danger"
              size="small"
              :loading="deletingVendor === link.id"
              @click="deleteInJiangyi(link)"
            >
              从将邑删除
            </el-button>
            <el-button link type="danger" size="small" @click="unbind(link)">解挂</el-button>
          </div>
        </div>
      </div>

      <div class="jy-link-section">
        <div class="jy-link-label">将邑待采集（已新增进将邑、还没采集学习）</div>
        <div class="jy-link-hint">
          这批条目在下面的商品库搜索里搜不到——「搜不到」不等于「将邑库里没有」。采集拍照由柜机自身摄像头完成，
          采集向导尚未接入后台，当前仍需在将邑侧操作后回来刷新这里。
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
        <div v-else-if="pending.length === 0" class="jy-link-empty">将邑侧没有待采集商品</div>
        <div v-for="item in pending" :key="item.productId" class="jy-link-card">
          <el-image v-if="item.mainImg" :src="item.mainImg" fit="cover" class="jy-link-thumb">
            <template #error><span class="jy-link-thumb-empty-text">无图</span></template>
          </el-image>
          <div v-else class="jy-link-thumb jy-link-thumb-empty">无图</div>
          <div class="jy-link-card-main">
            <div class="jy-link-card-title">
              <span class="jy-link-mono">编号 {{ item.productId }}</span>
              <el-tag v-if="item.linkedSkuId" size="small" type="warning">
                我方 {{ item.linkedSkuId }}
                {{ item.linkedSyncStatus === 'CREATED' ? '新建' : '挂接' }}
              </el-tag>
              <el-tag v-else size="small" type="info">非我方条目</el-tag>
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
          「在模型里」只表示该识别名已训练进当前柜机模型、挂接能生效，不代表同款——请始终以条码/实物包装为准先判断同款，再看它是否在模型里。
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
              ? `将邑库中没有与我方条码 ${skuBarcode} 完全一致的商品，请按图片/名称/规格核对后再挂接`
              : '我方 SKU 未登记条码，无法按条码校验，请按图片/名称/规格核对后再挂接'
          "
        />
        <div v-if="searchResults.length === 0" class="jy-link-empty">
          {{
            searchAttempted
              ? '没有匹配的将邑商品（可换关键词或显示全部）'
              : '输入名称搜索；名称留空时按我方条码搜索'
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
              <template v-if="item.textName">
                <span class="jy-link-mono">{{ item.textName }}</span>
                <el-tag
                  v-if="item.inDeviceModel === true"
                  size="small"
                  type="success"
                  class="jy-model-tag"
                  title="该识别名在已绑定柜机的当前模型里，挂接可自动生效"
                >
                  在模型里
                </el-tag>
                <el-tag
                  v-else-if="item.inDeviceModel === false"
                  size="small"
                  type="danger"
                  class="jy-model-tag"
                  title="该识别名不在已绑定柜机的当前模型里，挂接后柜机不会生效"
                >
                  不在模型
                </el-tag>
              </template>
              <span v-else class="jy-link-card-note-miss">无（未训练进模型，挂了也认不出）</span>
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

      <div class="jy-link-section">
        <div class="jy-link-label">将邑库里搜不到？新建档并挂接</div>
        <div class="jy-link-hint">
          与上方「搜索将邑商品库挂接」是两条路径：上面是挂接厂商已有商品，这里是先在将邑建档、再自动挂接。
          同一 SKU
          已有挂接时请先解挂，避免两条生效挂接。条码、名称、规格、品牌、价格、主图已按我方商品
          预填，核对后可改；「分类」「识别形态」是将邑必填项，需手工选择。
        </div>
        <el-form label-width="auto">
          <el-row :gutter="16">
            <el-col :span="12">
              <el-form-item label="规格">
                <el-input
                  v-model="createForm.specs"
                  placeholder="留空将按「标准」提交（已按我方商品预填）"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="品牌">
                <el-input
                  v-model="createForm.brandName"
                  placeholder="留空将按「通用」提交（已按我方商品预填）"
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
                    placeholder="默认取我方商品主图，可改为公网可访问的图片地址"
                    clearable
                  />
                  <img
                    v-if="createForm.mainImg.trim()"
                    :src="createForm.mainImg.trim()"
                    class="jy-link-img-preview"
                    alt="主图预览"
                  />
                </div>
                <div class="jy-link-hint">
                  将邑要求必填；已预填我方商品主图，留空时后端也会回退我方商品主图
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
        <div class="jy-compare-title">我方 SKU</div>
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
          <template v-if="confirmItem.textName">
            <span class="jy-link-mono">{{ confirmItem.textName }}</span>
            <el-tag v-if="confirmItem.inDeviceModel === true" size="small" type="success">
              在模型里
            </el-tag>
            <el-tag v-else-if="confirmItem.inDeviceModel === false" size="small" type="danger">
              不在模型
            </el-tag>
          </template>
          <span v-else class="jy-link-card-note-miss">无（未训练进模型，挂了也认不出）</span>
        </div>
      </div>
    </div>
    <div
      v-if="confirmItem && confirmItem.textName && confirmItem.inDeviceModel === false"
      class="jy-link-card-warn jy-link-model-warn"
    >
      识别名
      {{ confirmItem.textName }}
      不在柜机当前模型里，挂接后柜机映射不会生效——请改挂标「在模型里」的同款条目，或让厂商重新训练模型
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
      :title="`名称与我方完全一致，但规格比不动（将邑侧填的是「${confirmItem?.specs || '空'}」，我方「${skuSpec || '空'}」）——同名不等于同款，请核对实物包装上的毫升数`"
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
