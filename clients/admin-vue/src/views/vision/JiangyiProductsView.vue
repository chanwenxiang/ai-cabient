<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, type UploadRequestOptions } from 'element-plus';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { validateImageFile } from '@/utils/upload-validate';
import HelpTip from '@/components/HelpTip.vue';
import { useAuthStore } from '@/stores/auth';
import type { FileAttachmentDto } from '@aicabinet/shared-types';
import {
  yuanToCents,
  jiangyiStateText,
  jiangyiNextActionText,
  jiangyiCategoryText
} from '@aicabinet/shared-uni/format';

interface ProductState {
  barCode?: string;
  /** 接口返回 JiangyiSkuJiangyiLink 实体：状态/名称/厂商ID 字段名为 jiangyi*（旧值保留兼容） */
  jiangyiState?: string;
  jiangyiProductId?: number | string;
  jiangyiName?: string;
  state?: string;
  // 厂商表外状态时后端保留原始码，UI 用它显示「未知状态（原始值）」
  rawState?: string;
  productId?: number | string;
  name?: string;
  nextAction?: string;
  rejectCause?: string;
}
interface Category {
  // §7.19 /admin/jiangyi/product-categories 回包字段是 id，不是 categoryId
  id: number;
  name: string;
}
interface Policy {
  shotCount: number;
  shotHints: string[];
}
/** 平台商品搜索项（只取搜索需要的三个字段） */
interface SkuOption {
  skuId: string;
  skuName?: string;
  barcode?: string;
}

const queryBarCode = ref('');
const stateLoading = ref(false);
const state = ref<ProductState | null>(null);
/** state 对应的条码：改条码即清旧状态，防旧商品状态挂在新条码下。 */
const stateBarCode = ref('');
const stateQueried = ref(false);

/**
 * 按商品名搜平台商品（2026-11-10 用户反馈：查审核状态必须记 69 码太反人类）。
 * 选中即带出条码并自动查询；手动输入 69 码的入口保留（未进我方商品库的条码仍可直接查）。
 */
const pickedSkuId = ref('');
const skuOptions = ref<SkuOption[]>([]);
const skuSearching = ref(false);
let skuSearchSeq = 0;

async function searchSkus(keyword: string) {
  const kw = keyword.trim();
  const seq = ++skuSearchSeq;
  if (!kw) {
    skuOptions.value = [];
    // R2-A14：清空关键词时也要收掉 loading —— 在途请求因 seq 变了不会再复位它，
    // 否则远程下拉永久转圈。
    skuSearching.value = false;
    return;
  }
  skuSearching.value = true;
  try {
    const q = new URLSearchParams({ page: '0', size: '20', q: kw });
    const res = await api.request<{ items: SkuOption[]; total: number }>(
      AdminEndpoints.skusList(q)
    );
    if (seq !== skuSearchSeq) return;
    // 无条码的行带不出 69 码，筛选掉免得选了空转
    skuOptions.value = (res.items || []).filter((s) => s.barcode);
  } catch (e) {
    if (seq !== skuSearchSeq) return;
    skuOptions.value = [];
    ElMessage.error(errorMessage(e, '搜索商品失败'));
  } finally {
    if (seq === skuSearchSeq) skuSearching.value = false;
  }
}

async function onPickSku(skuId: string) {
  const sku = skuOptions.value.find((s) => s.skuId === skuId);
  if (!sku?.barcode) return;
  queryBarCode.value = sku.barcode;
  await loadState();
}

// R2-A14：手改条码即视为「不再指向已选商品」，否则下拉里还挂着上一个 SKU，
// 而查询用的是新条码（两个来源互相矛盾）。
watch(queryBarCode, (v) => {
  if (state.value && v.trim() !== stateBarCode.value) {
    state.value = null;
    stateBarCode.value = '';
  }
  if (!pickedSkuId.value) return;
  const picked = skuOptions.value.find((s) => s.skuId === pickedSkuId.value);
  if (picked?.barcode && v !== picked.barcode) pickedSkuId.value = '';
});

const auth = useAuthStore();
/** 建档 / 批量刷新是写操作（后端 ops:sku:edit）；本页本身按 ops:sku:list 进得来 */
const canEdit = computed(() => auth.hasPerm('ops:sku:edit'));
const NEED_EDIT_HINT = '当前账号无商品编辑权限';

const route = useRoute();
const createForm = reactive({
  barCode: '',
  name: '',
  salePriceYuan: '',
  specs: '',
  brandName: '',
  mainImg: '',
  categoryId: undefined as number | undefined,
  category: 'bottle'
});

/** 从「商品管理 → 将邑挂接」弹窗带入当前 SKU 信息；只覆盖已知字段，类目等需人工补充。 */
function applyPrefillFromRoute() {
  if (route.path !== '/jiangyi-products') return;
  const q = route.query;
  const str = (v: unknown) => (typeof v === 'string' ? v : '');
  const barCode = str(q.barCode);
  const name = str(q.name);
  if (!barCode && !name) return;
  createForm.barCode = barCode;
  createForm.name = name;
  createForm.salePriceYuan = str(q.salePrice);
  createForm.specs = str(q.specs);
  createForm.brandName = str(q.brandName);
  createForm.mainImg = str(q.imageUrl);
  const category = str(q.category);
  if (category) createForm.category = category;
  const catId = Number(str(q.categoryId));
  if (Number.isFinite(catId) && catId > 0) createForm.categoryId = catId;
  if (barCode) {
    queryBarCode.value = barCode;
    // 微任务延后：watch immediate 在 setup 中途触发，loadState 依赖的序号变量尚未初始化
    if (canEdit.value) void Promise.resolve().then(() => loadState());
  }
}
watch(() => route.query, applyPrefillFromRoute, { immediate: true });
const createLoading = ref(false);
const mainImageUploading = ref(false);
const categories = ref<Category[]>([]);
const categoriesError = ref('');
const policy = ref<Policy | null>(null);
const policyError = ref('');

const refreshText = ref('');
const refreshLoading = ref(false);

/** R2-A14：连选两个商品时旧响应晚到会把新商品的审核状态/驳回原因盖回旧的 */
let stateSeq = 0;

/**
 * 建档成功提示最多停留 4 秒后强制关闭：Element Plus 消息默认在鼠标悬停时暂停倒计时，
 * 长文案容易长期挂在顶部遮挡操作栏。
 */
function showSuccessToast(message: string, ms = 4000) {
  const handler = ElMessage.success({ message, duration: 0, showClose: true });
  window.setTimeout(() => handler.close(), ms);
}

async function loadState() {
  if (!canEdit.value) {
    // §7.5 查询有厂商侧写副作用（首次查询建采集任务），后端已要求编辑权限
    ElMessage.info('查状态会触发将邑侧建采集任务，需商品编辑权限');
    return;
  }
  const code = queryBarCode.value.trim();
  if (!code) {
    ElMessage.warning('请输入条码');
    return;
  }
  const seq = ++stateSeq;
  stateLoading.value = true;
  try {
    const data = await api.request<ProductState>(AdminEndpoints.jiangyiProductState(code), 'GET');
    if (seq !== stateSeq || code !== queryBarCode.value.trim()) return;
    state.value = data;
    stateBarCode.value = code;
    stateQueried.value = true;
  } catch (e) {
    if (seq !== stateSeq || code !== queryBarCode.value.trim()) return;
    state.value = null;
    stateBarCode.value = '';
    ElMessage.error(errorMessage(e, '查询状态失败'));
  } finally {
    if (seq === stateSeq) stateLoading.value = false;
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
    createForm.mainImg = uploaded.url;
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

async function doCreate() {
  if (createLoading.value) return;
  if (!createForm.barCode.trim() || !createForm.name.trim()) {
    ElMessage.warning('条码与名称必填');
    return;
  }
  const cents = yuanToCents(createForm.salePriceYuan);
  if (cents == null || cents <= 0) {
    ElMessage.warning('零售价须大于 0（元）');
    return;
  }
  createLoading.value = true;
  try {
    const res = await api.request<ProductState | null>(
      AdminEndpoints.jiangyiProductCreate,
      'POST',
      {
        barCode: createForm.barCode.trim(),
        name: createForm.name.trim(),
        salePriceCents: cents,
        specs: createForm.specs.trim() || undefined,
        brandName: createForm.brandName.trim() || undefined,
        mainImg: createForm.mainImg.trim() || undefined,
        categoryId: createForm.categoryId,
        category: createForm.category
      }
    );
    state.value = res ?? null;
    stateBarCode.value = res ? createForm.barCode.trim() : '';
    queryBarCode.value = createForm.barCode.trim();
    if (!res) {
      // 后端只在条码已挂接平台商品时返回状态快照；未挂接的新条码返回 null，不能解引用
      showSuccessToast(
        '建档成功：该条码尚未挂接平台商品（暂无状态快照）。请到「商品管理 → 将邑挂接」搜索或输入该条码完成挂接，再按状态推进（待手机采集则到商户小程序「商品采集」页拍照提交）'
      );
      return;
    }
    const resState = res.jiangyiState || res.state;
    const stateText = jiangyiStateText(resState);
    showSuccessToast(
      resState === 'READY'
        ? `建档成功（${stateText}）：该商品已有识别资料，可免采集；请到「商品管理 → 将邑挂接」把该条码挂接到平台商品后再上架`
        : `建档成功（${stateText}）：请到「商品管理 → 将邑挂接」把该条码挂接到平台商品；待手机采集或已驳回的到商户小程序「商品采集」页拍照提交`
    );
  } catch (e) {
    ElMessage.error(errorMessage(e, '建档失败'));
  } finally {
    createLoading.value = false;
  }
}

async function doRefresh() {
  if (refreshLoading.value) return;
  const codes = [
    ...new Set(
      refreshText.value
        .split(/[\s,，;；]+/)
        .map((s) => s.trim())
        .filter(Boolean)
    )
  ];
  if (!codes.length) {
    ElMessage.warning('请输入至少一个条码');
    return;
  }
  if (codes.length > 100) {
    ElMessage.warning(`单次最多刷新 100 个条码（去重后 ${codes.length} 个），请分批提交`);
    return;
  }
  refreshLoading.value = true;
  try {
    const n = await api.request<number>(AdminEndpoints.jiangyiProductStateRefresh, 'POST', {
      barCodes: codes
    });
    ElMessage.success(`已刷新 ${n} 条状态`);
    if (queryBarCode.value.trim()) await loadState();
  } catch (e) {
    ElMessage.error(errorMessage(e, '刷新失败'));
  } finally {
    refreshLoading.value = false;
  }
}

onMounted(async () => {
  // 类目/策略分别加载：一个失败不连累另一个，失败显式提示而非静默空下拉/无说明
  try {
    categories.value = await api.request<Category[]>(
      AdminEndpoints.jiangyiProductCategories,
      'GET'
    );
  } catch (e) {
    categories.value = [];
    categoriesError.value = errorMessage(e, '类目列表加载失败，建档类目暂不可选');
  }
  try {
    policy.value = await api.request<Policy>(AdminEndpoints.jiangyiCapturePolicy, 'GET');
  } catch (e) {
    policy.value = null;
    policyError.value = errorMessage(e, '采集策略加载失败，拍摄张数以商户小程序提示为准');
  }
});
</script>

<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >将邑商品<HelpTip
                content="本页负责建档、查状态、批量刷新与看驳回原因。本页建档只建将邑商品，不会建立平台商品挂接：新条码建档后请到「商品管理 → 将邑挂接」把条码挂接到平台商品。已有识别资料（可补货/免采集）可直接到设备详情补货上架；待手机采集或已驳回的到商户小程序「商品采集」页拍照提交；手机图审核中等待结果；审核通过（可补货）后到设备详情同步上架。拍照采集须现场实物拍摄，按提示逐张拍、背景统一干净、平视居中。"
                aria-label="采集与建档口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button @click="loadState">刷新状态</el-button>
        </div>
      </div>
    </template>

    <div class="jy-products-note">
      本页建档只建将邑商品，不会建立平台商品挂接；新条码建档后请到「商品管理 →
      将邑挂接」把该条码挂接到平台商品。状态指引：可补货（免采集）=
      已有识别资料，可直接到设备详情同步上架；待手机采集 / 已驳回 =
      到商户小程序「商品采集」页拍照提交；手机图审核中 = 等待将邑审图；审核通过、可补货 =
      到设备详情同步上架，柜内采集为可选增强。
    </div>

    <el-row :gutter="16" style="margin-top: 16px">
      <el-col :span="12">
        <el-card header="查厂商状态（按商品名或 69 码）">
          <!-- remote-show-suffix：remote+filterable 默认无下拉箭头，用户会以为是纯输入框（同月结单那处） -->
          <el-select
            v-model="pickedSkuId"
            filterable
            remote
            remote-show-suffix
            clearable
            reserve-keyword
            :remote-method="searchSkus"
            :loading="skuSearching"
            placeholder="按商品名称搜平台商品（免记 69 码），如：冰红茶"
            style="width: 100%; margin-bottom: var(--space-2)"
            @change="onPickSku"
          >
            <el-option
              v-for="s in skuOptions"
              :key="s.skuId"
              :value="s.skuId"
              :label="`${s.skuName || s.skuId}（${s.barcode}）`"
            />
          </el-select>
          <el-input
            v-model="queryBarCode"
            placeholder="或直接输入 69 条码"
            clearable
            @keyup.enter="loadState"
          >
            <template #append>
              <el-button :loading="stateLoading" @click="loadState">查询</el-button>
            </template>
          </el-input>
          <el-descriptions v-if="state" :column="1" border style="margin-top: var(--space-3)">
            <el-descriptions-item label="条码">{{
              state.barCode || queryBarCode
            }}</el-descriptions-item>
            <el-descriptions-item label="名称">{{
              state.jiangyiName || state.name || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="厂商商品 ID">{{
              state.jiangyiProductId || state.productId || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag>{{
                jiangyiStateText(state.jiangyiState || state.rawState || state.state) ||
                state.jiangyiState ||
                '—'
              }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="下一步">{{
              jiangyiNextActionText(state.nextAction)
            }}</el-descriptions-item>
            <el-descriptions-item label="驳回原因">
              <span :class="{ 'reject-cause': !!state.rejectCause }">{{
                state.rejectCause ||
                ((state.jiangyiState || state.state) === 'REJECTED'
                  ? '厂商未返回驳回原因，请按拍摄提示重拍或联系将邑确认'
                  : '无')
              }}</span>
            </el-descriptions-item>
          </el-descriptions>
          <el-empty
            v-else
            :description="
              stateQueried
                ? '未查到我方挂接快照：该条码可能尚未建档，或已建档但未挂接到平台商品（请先建档/挂接后再查）'
                : '搜商品名或输入 69 码后查询'
            "
            :image-size="60"
          />
        </el-card>

        <el-card header="批量刷新状态（不触发厂商采集任务）" style="margin-top: var(--space-4)">
          <el-input
            v-model="refreshText"
            type="textarea"
            :rows="3"
            placeholder="多个条码用逗号 / 空格 / 换行分隔（单次 ≤100）"
          />
          <el-button
            type="primary"
            :loading="refreshLoading"
            style="margin-top: var(--space-2)"
            @click="canEdit ? doRefresh() : ElMessage.info(NEED_EDIT_HINT)"
            >刷新</el-button
          >
        </el-card>
      </el-col>

      <el-col :span="12">
        <el-card header="新条码建档">
          <el-form label-width="90px">
            <el-form-item label="条码" required
              ><el-input v-model="createForm.barCode" placeholder="69 条码"
            /></el-form-item>
            <el-form-item label="名称" required
              ><el-input v-model="createForm.name" placeholder="商品名称"
            /></el-form-item>
            <el-form-item label="零售价(元)" required
              ><el-input v-model="createForm.salePriceYuan" placeholder="如 3.5"
            /></el-form-item>
            <el-form-item label="规格"
              ><el-input v-model="createForm.specs" placeholder="如 330ml"
            /></el-form-item>
            <el-form-item label="品牌"><el-input v-model="createForm.brandName" /></el-form-item>
            <el-form-item label="类目">
              <InlineNotice
                v-if="categoriesError"
                type="error"
                :closable="false"
                show-icon
                :title="categoriesError"
              />
              <el-select v-model="createForm.categoryId" placeholder="选择类目" clearable>
                <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
              </el-select>
            </el-form-item>
            <el-form-item label="形态">
              <el-select v-model="createForm.category">
                <el-option
                  v-for="k in ['bottle', 'box', 'bag', 'bowl', 'egg']"
                  :key="k"
                  :label="jiangyiCategoryText(k)"
                  :value="k"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="主图">
              <div class="jy-create-img-row">
                <el-input
                  v-model="createForm.mainImg"
                  placeholder="将邑没有的新品必填，可上传或填写公网图片地址"
                  clearable
                />
                <el-upload
                  :show-file-list="false"
                  accept="image/jpeg,image/png,image/webp,image/gif,.jpg,.jpeg,.png,.webp,.gif"
                  :http-request="onMainImageUpload"
                  :disabled="!canEdit || mainImageUploading"
                >
                  <el-button :loading="mainImageUploading" plain>上传主图</el-button>
                </el-upload>
              </div>
              <img
                v-if="createForm.mainImg.trim()"
                :src="createForm.mainImg.trim()"
                alt="主图预览"
                class="jy-create-img-preview"
                referrerpolicy="no-referrer"
              />
              <div class="rules-hint">
                将邑标准库已有该条码时可留空自动带出；将邑没有的商品必须提供主图，否则将邑会拒绝建档
              </div>
            </el-form-item>
            <el-form-item>
              <el-button
                type="primary"
                :loading="createLoading"
                @click="canEdit ? doCreate() : ElMessage.info(NEED_EDIT_HINT)"
                >建档</el-button
              >
            </el-form-item>
          </el-form>
          <div v-if="policy" class="rules-hint">
            手机采集需 {{ policy.shotCount }} 张：{{ policy.shotHints.join('、') }}
          </div>
          <InlineNotice
            v-else-if="policyError"
            type="warning"
            :closable="false"
            show-icon
            :title="policyError"
          />
        </el-card>
      </el-col>
    </el-row>
  </el-card>
</template>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.page-card-head__title .title {
  font-size: 16px;
  font-weight: 600;
}
.page-card-head__title .hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
}
.jy-products-note {
  margin-top: var(--space-3);
  padding: var(--space-2) var(--space-3);
  font-size: 13px;
  line-height: 20px;
  color: var(--el-text-color-regular);
  background: var(--el-color-info-light-9);
  border: 1px solid var(--el-color-info-light-7);
  border-radius: 4px;
}
.rules-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
  margin-top: var(--space-2);
}
.jy-create-img-row {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  width: 100%;
}
.jy-create-img-preview {
  width: 64px;
  height: 64px;
  object-fit: cover;
  border-radius: 4px;
  border: 1px solid var(--color-border);
  margin-top: var(--space-2);
}
.reject-cause {
  color: var(--el-color-danger);
}
</style>
