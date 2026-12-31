<template>
  <view class="page">
    <app-nav-bar title="商品库与铺货模板" home-url="/pages/home/home" />
    <app-underline-tabs layout="equal" :items="tabs" :value="tab" @change="onTab" />
    <view class="page-body">
      <view v-if="!meFromServer" class="card">
        <text class="err">网络异常，暂时无法确认权限，请重试</text>
        <app-button size="sm" shape="pill" :block="false" label="重试" @click="init" />
      </view>
      <view v-else-if="!canView" class="card">
        <text class="err">当前账号无商品库查看权限</text>
      </view>
      <template v-else>
        <view class="card toolbar-card">
          <view class="toolbar-main">
            <text class="toolbar-title">{{ tab === 'items' ? '商品库' : '铺货模板' }}</text>
            <text class="meta">平台共享商品只读；商户自有条目可维护。铺货不改现有库存数量。</text>
          </view>
          <view class="toolbar-actions">
            <app-button
              v-if="tab === 'items' && canEdit"
              size="sm"
              shape="pill"
              :block="false"
              label="新建商品"
              @click="openItemForm()"
            />
            <app-button
              v-else-if="tab === 'templates' && canEdit"
              size="sm"
              shape="pill"
              :block="false"
              label="新建模板"
              @click="openTemplateForm()"
            />
            <app-button
              v-if="canExport"
              size="sm"
              variant="ghost"
              shape="pill"
              :block="false"
              :label="tab === 'items' ? '导出商品库' : '导出模板'"
              @click="onExport"
            />
          </view>
        </view>

        <view v-if="error" class="banner-err">
          <text>{{ error }}</text>
          <app-button
            size="sm"
            variant="ghost"
            shape="pill"
            :block="false"
            label="重试"
            @click="load"
          />
        </view>

        <!-- 商品库 -->
        <block v-if="tab === 'items'">
          <view v-if="itemFormVisible" class="card form-card">
            <text class="section-title">{{ itemForm.id ? '编辑商户商品' : '新建商户商品' }}</text>
            <picker
              v-if="merchantOptions.length > 1 && !itemForm.id"
              :range="merchantLabels"
              :value="merchantIndex"
              @change="onMerchantPick"
            >
              <view class="field">
                <text class="field-label">归属商户</text>
                <view class="picker-box">{{ currentMerchantName }}</view>
              </view>
            </picker>
            <view class="field">
              <text class="field-label">平台 SKU</text>
              <input
                v-model="itemForm.skuId"
                class="field-input"
                :disabled="!!itemForm.id"
                placeholder="请输入平台商品 SKU"
              />
            </view>
            <view class="field">
              <text class="field-label">展示名（可选）</text>
              <input
                v-model="itemForm.displayName"
                class="field-input"
                maxlength="128"
                placeholder="为空使用 SKU 名称"
              />
            </view>
            <view class="field">
              <text class="field-label">库内价（元，可选）</text>
              <input
                v-model="itemForm.priceYuan"
                class="field-input"
                type="digit"
                placeholder="为空沿用目录原价"
              />
            </view>
            <view class="field">
              <text class="field-label">默认容量</text>
              <input
                v-model="itemForm.capacity"
                class="field-input"
                type="number"
                placeholder="1~1000"
              />
            </view>
            <picker
              :range="['启用', '停用']"
              :value="itemForm.status === 'ACTIVE' ? 0 : 1"
              @change="onItemStatusPick"
            >
              <view class="field">
                <text class="field-label">条目状态</text>
                <view class="picker-box">{{ itemForm.status === 'ACTIVE' ? '启用' : '停用' }}</view>
              </view>
            </picker>
            <view class="field">
              <text class="field-label">备注（可选）</text>
              <input
                v-model="itemForm.remark"
                class="field-input"
                maxlength="255"
                placeholder="备注"
              />
            </view>
            <view class="form-actions">
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                label="取消"
                @click="itemFormVisible = false"
              />
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                :loading="itemSaving"
                label="保存"
                @click="saveItem"
              />
            </view>
          </view>

          <view v-if="!loading && !items.length" class="card empty-inline">暂无商品库条目</view>
          <view v-else class="card empty-inline"
            >共 {{ itemTotal }} 条，已显示 {{ items.length }} 条</view
          >
          <view v-for="item in items" :key="item.itemId" class="card item-card">
            <view class="row-head">
              <view class="row-main">
                <text class="name">{{ item.displayName || item.skuName }}</text>
                <text class="meta"
                  >{{ item.skuId
                  }}<text v-if="item.ownerMerchantId"> · {{ item.ownerMerchantId }}</text></text
                >
              </view>
              <text class="tag" :class="item.ownerType === 'PLATFORM' ? 'tag-info' : 'tag-ok'">
                {{ item.ownerType === 'PLATFORM' ? '平台共享' : '商户自有' }}
              </text>
            </view>
            <view class="row-meta">
              <text>价格 {{ money(item.priceCents) }}</text>
              <text>容量 {{ item.capacity }}</text>
              <text>状态 {{ item.status === 'ACTIVE' ? '启用' : '停用' }}</text>
            </view>
            <view v-if="canEdit && item.ownerType === 'MERCHANT'" class="row-actions">
              <app-button
                size="sm"
                variant="ghost"
                shape="pill"
                :block="false"
                label="编辑"
                @click="openItemForm(item)"
              />
              <app-button
                size="sm"
                variant="ghost"
                shape="pill"
                :block="false"
                label="删除"
                @click="deleteItem(item)"
              />
            </view>
          </view>
          <view v-if="items.length < itemTotal" class="card load-more-card">
            <app-button
              size="sm"
              shape="pill"
              :block="false"
              :loading="loadingMore"
              :label="`加载更多（已显示 ${items.length} / 共 ${itemTotal} 条）`"
              @click="loadMore"
            />
          </view>
        </block>

        <!-- 铺货模板 -->
        <block v-else>
          <view v-if="templateFormVisible" class="card form-card">
            <text class="section-title">{{
              templateForm.id ? '编辑商户模板' : '新建商户模板'
            }}</text>
            <picker
              v-if="merchantOptions.length > 1 && !templateForm.id"
              :range="merchantLabels"
              :value="merchantIndex"
              @change="onMerchantPick"
            >
              <view class="field">
                <text class="field-label">归属商户</text>
                <view class="picker-box">{{ currentMerchantName }}</view>
              </view>
            </picker>
            <view class="field">
              <text class="field-label">模板名称</text>
              <input
                v-model="templateForm.templateName"
                class="field-input"
                maxlength="64"
                placeholder="模板名称"
              />
            </view>
            <view class="field">
              <text class="field-label">备注（可选）</text>
              <input
                v-model="templateForm.remark"
                class="field-input"
                maxlength="255"
                placeholder="备注"
              />
            </view>
            <view class="form-actions">
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                label="取消"
                @click="templateFormVisible = false"
              />
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                :loading="templateSaving"
                label="保存"
                @click="saveTemplate"
              />
            </view>
          </view>

          <view v-if="!loading && !templates.length" class="card empty-inline">暂无铺货模板</view>
          <view v-else class="card empty-inline"
            >共 {{ templateTotal }} 条，已显示 {{ templates.length }} 条</view
          >
          <view v-for="tpl in templates" :key="tpl.templateId" class="card item-card">
            <view class="row-head">
              <view class="row-main">
                <text class="name">{{ tpl.templateName }}</text>
                <text class="meta"
                  >{{ tpl.itemCount }} 种商品<text v-if="tpl.ownerMerchantId">
                    · {{ tpl.ownerMerchantId }}</text
                  ></text
                >
              </view>
              <text class="tag" :class="tpl.ownerType === 'PLATFORM' ? 'tag-info' : 'tag-ok'">
                {{ tpl.ownerType === 'PLATFORM' ? '平台共享' : '商户自有' }}
              </text>
            </view>
            <view class="row-actions">
              <app-button
                size="sm"
                variant="ghost"
                shape="pill"
                :block="false"
                label="详情"
                @click="openTemplateDetail(tpl.templateId)"
              />
              <app-button
                v-if="canEdit && tpl.ownerType === 'MERCHANT'"
                size="sm"
                variant="ghost"
                shape="pill"
                :block="false"
                label="编辑"
                @click="openTemplateForm(tpl)"
              />
              <app-button
                v-if="canEdit && tpl.ownerType === 'MERCHANT'"
                size="sm"
                variant="ghost"
                shape="pill"
                :block="false"
                label="删除"
                @click="deleteTemplate(tpl)"
              />
              <app-button
                v-if="canDistribute"
                size="sm"
                shape="pill"
                :block="false"
                label="铺货"
                @click="openDistribute(tpl.templateId)"
              />
            </view>

            <view v-if="detailId === tpl.templateId" class="template-detail">
              <view v-if="detailLoading" class="empty-inline">加载中…</view>
              <block v-else>
                <view v-for="row in detail?.items || []" :key="row.itemId" class="template-row">
                  <view class="row-main">
                    <text class="name">{{ row.displayName || row.skuName }}</text>
                    <text class="meta"
                      >生效价 {{ money(row.effectivePriceCents) }} · 生效容量
                      {{ row.effectiveCapacity }}</text
                    >
                  </view>
                  <app-button
                    v-if="canEdit && tpl.ownerType === 'MERCHANT'"
                    size="sm"
                    variant="ghost"
                    shape="pill"
                    :block="false"
                    label="移除"
                    @click="removeTemplateItem(row.itemId)"
                  />
                </view>
                <view v-if="!(detail?.items || []).length" class="empty-inline">暂无模板商品</view>
                <view v-if="canEdit && tpl.ownerType === 'MERCHANT'" class="add-template-item">
                  <picker :range="itemLabels" :value="itemIndex" @change="onItemPick">
                    <view class="picker-box">{{ selectedItemLabel || '选择商品库条目' }}</view>
                  </picker>
                  <input
                    v-model="templateItemPrice"
                    class="field-input"
                    type="digit"
                    placeholder="覆盖价（元，可选）"
                  />
                  <input
                    v-model="templateItemCapacity"
                    class="field-input"
                    type="number"
                    placeholder="覆盖容量（可选）"
                  />
                  <app-button
                    size="sm"
                    shape="pill"
                    :block="false"
                    label="添加商品"
                    @click="addTemplateItem"
                  />
                </view>
              </block>
            </view>
          </view>
          <view v-if="templates.length < templateTotal" class="card load-more-card">
            <app-button
              size="sm"
              shape="pill"
              :block="false"
              :loading="loadingMore"
              :label="`加载更多（已显示 ${templates.length} / 共 ${templateTotal} 条）`"
              @click="loadMore"
            />
          </view>

          <view v-if="distributeVisible" class="card form-card">
            <text class="section-title">铺货到多柜</text>
            <text class="meta"
              >只创建/同步库存行与容量、可选覆盖价；重复点击幂等，绝不改现有库存数量。</text
            >
            <checkbox-group class="device-checks" @change="onDeviceGroupChange">
              <label v-for="d in devices" :key="d.deviceId" class="device-check">
                <checkbox :value="d.deviceId" :checked="selectedDeviceIds.includes(d.deviceId)" />
                <text>{{ d.deviceName || d.deviceId }}（{{ d.deviceId }}）</text>
              </label>
            </checkbox-group>
            <view v-if="distributeResult" class="distribute-result">
              <text
                >新建库存行 {{ distributeResult.createdInventoryRows }} · 同步容量
                {{ distributeResult.updatedCapacityRows }} · 覆盖价
                {{ distributeResult.priceUpserts }}</text
              >
              <text
                v-for="r in distributeResult.results"
                :key="r.deviceId"
                :class="r.ok ? 'ok' : 'err'"
              >
                {{ r.deviceName || r.deviceId }}：{{ r.message }}
              </text>
            </view>
            <view class="form-actions">
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                label="取消"
                @click="distributeVisible = false"
              />
              <app-button
                size="sm"
                shape="pill"
                :block="false"
                :loading="distributeSaving"
                :disabled="!selectedDeviceIds.length"
                label="开始铺货"
                @click="submitDistribute"
              />
            </view>
          </view>
        </block>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { onPullDownRefresh } from '@dcloudio/uni-app';
import { centsToYuanDigits, fmtMoney, yuanToCents } from '@aicabinet/shared-uni/format';
import { toQuery } from '@aicabinet/shared-uni/query';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import { MerchantEndpoints } from '@/api/endpoints';
import { useMerchantMe } from '@/composables/useMerchantMe';
import {
  downloadAuthedFile,
  hasPerm,
  merchantApi,
  openExportedFile,
  request
} from '@/utils/merchant-api';
import { showError, showSuccess } from '@/utils/notify';

interface LibraryItem {
  itemId: number;
  ownerType: string;
  ownerMerchantId?: string;
  skuId: string;
  skuName: string;
  displayName?: string;
  priceCents?: number | null;
  capacity: number;
  status: string;
  remark?: string;
}

interface TemplateRow {
  templateId: number;
  templateName: string;
  ownerType: string;
  ownerMerchantId?: string;
  itemCount: number;
  remark?: string;
}

interface TemplateItem {
  itemId: number;
  libraryItemId: number;
  skuId: string;
  skuName: string;
  displayName?: string;
  effectivePriceCents?: number | null;
  effectiveCapacity: number;
}

interface TemplateDetail extends TemplateRow {
  items: TemplateItem[];
}

interface DeviceOption {
  deviceId: string;
  deviceName?: string;
}

interface DistributeResult {
  createdInventoryRows: number;
  updatedCapacityRows: number;
  priceUpserts: number;
  results: Array<{ deviceId: string; deviceName?: string; ok: boolean; message: string }>;
}

const { me, meFromServer, refresh } = useMerchantMe();
const tab = ref('items');
const tabs = [
  { key: 'items', label: '商品库' },
  { key: 'templates', label: '铺货模板' }
];
const canView = computed(() => hasPerm(me.value, 'merchant:product-library:view'));
const canEdit = computed(() => hasPerm(me.value, 'merchant:product-library:edit'));
// 导出是列表超集（不翻页直落盘）：需专用导出码（V682），只持查看码不再能导出
const canExport = computed(() => hasPerm(me.value, 'merchant:product-library:export'));
const canDistribute = computed(
  () =>
    canEdit.value &&
    hasPerm(me.value, 'merchant:devices:edit') &&
    hasPerm(me.value, 'merchant:pricing:edit')
);
const merchantOptions = computed(() => me.value?.merchants || []);
const merchantLabels = computed(() =>
  merchantOptions.value.map((m) => m.merchantName || m.merchantId)
);
const selectedMerchantId = ref('');
const currentMerchantId = computed(
  () => selectedMerchantId.value || merchantOptions.value[0]?.merchantId || ''
);
const currentMerchantName = computed(
  () =>
    merchantOptions.value.find((m) => m.merchantId === currentMerchantId.value)?.merchantName ||
    currentMerchantId.value ||
    '未绑定商户'
);
const merchantIndex = computed(() =>
  Math.max(
    0,
    merchantOptions.value.findIndex((m) => m.merchantId === currentMerchantId.value)
  )
);

function onMerchantPick(e: { detail?: { value?: number | string } }) {
  // 保存/铺货在途锁切换，防把 A 商户表单写进 B
  if (itemSaving.value || templateSaving.value || distributeSaving.value) return;
  const next = merchantOptions.value[Number(e.detail?.value || 0)]?.merchantId || '';
  if (!next || next === currentMerchantId.value) return;
  switchMerchant(next);
}

/**
 * 切换归属商户 = 切换上下文（防串户写穿）：同步清空商户专属数据与表单、关闭弹层，
 * 再重拉列表；异步返回前的保存窗口不会把旧商户数据写到新商户名下。
 */
function switchMerchant(next: string) {
  selectedMerchantId.value = next;
  items.value = [];
  templates.value = [];
  itemTotal.value = 0;
  templateTotal.value = 0;
  detail.value = null;
  detailId.value = 0;
  distributeVisible.value = false;
  distributeResult.value = null;
  itemFormVisible.value = false;
  templateFormVisible.value = false;
  itemForm.id = 0;
  itemForm.ownerMerchantId = '';
  itemForm.skuId = '';
  itemForm.displayName = '';
  itemForm.priceYuan = '';
  itemForm.capacity = 8;
  itemForm.status = 'ACTIVE';
  itemForm.remark = '';
  templateForm.id = 0;
  templateForm.ownerMerchantId = '';
  templateForm.templateName = '';
  templateForm.remark = '';
  void load();
}
const items = ref<LibraryItem[]>([]);
const templates = ref<TemplateRow[]>([]);
const itemTotal = ref(0);
const templateTotal = ref(0);
const devices = ref<DeviceOption[]>([]);
const loading = ref(false);
const loadingMore = ref(false);
const error = ref('');
let loadSeq = 0;
let loadMoreSeq = 0;
const PAGE_SIZE = 50;

function money(cents?: number | null) {
  return fmtMoney(cents);
}

function messageOf(e: unknown, fallback: string) {
  return e instanceof Error && e.message ? e.message : fallback;
}

function confirmAction(title: string, content: string): Promise<boolean> {
  return new Promise((resolve) => {
    uni.showModal({
      title,
      content,
      success: (r) => resolve(!!r.confirm),
      fail: () => resolve(false)
    });
  });
}

// mp 运行时无 URLSearchParams（铁律 40）：统一走 shared-uni 的 toQuery
function listQuery(page = 0, size = PAGE_SIZE) {
  return toQuery({ page, size });
}

/** 导出只带筛选口径（不传 page/size）：后端整表导出，超 5000 行显式拒绝，不再截断前 50 条冒充全量 */
function exportQuery() {
  return toQuery({});
}

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  error.value = '';
  try {
    const [itemPage, templatePage] = await Promise.all([
      request<{ items: LibraryItem[]; total: number }>(
        MerchantEndpoints.productLibraryList(listQuery(0)),
        'GET'
      ),
      request<{ items: TemplateRow[]; total: number }>(
        MerchantEndpoints.distributionTemplatesList(listQuery(0)),
        'GET'
      )
    ]);
    if (seq !== loadSeq) return;
    items.value = itemPage.items || [];
    itemTotal.value = itemPage.total ?? items.value.length;
    templates.value = templatePage.items || [];
    templateTotal.value = templatePage.total ?? templates.value.length;
  } catch (e) {
    if (seq === loadSeq) error.value = messageOf(e, '商品库加载失败');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 翻页追加：带 loadSeq/loadMoreSeq 双守卫，迟到旧页不污染新上下文 */
async function loadMore() {
  if (loading.value || loadingMore.value) return;
  const seq = loadSeq;
  const moreSeq = ++loadMoreSeq;
  const isItems = tab.value === 'items';
  const loaded = isItems ? items.value.length : templates.value.length;
  const total = isItems ? itemTotal.value : templateTotal.value;
  if (loaded >= total) return;
  loadingMore.value = true;
  try {
    const page = Math.floor(loaded / PAGE_SIZE);
    if (isItems) {
      const res = await request<{ items: LibraryItem[]; total: number }>(
        MerchantEndpoints.productLibraryList(listQuery(page)),
        'GET'
      );
      if (seq !== loadSeq || moreSeq !== loadMoreSeq) return;
      items.value = [...items.value, ...(res.items || [])];
      itemTotal.value = res.total ?? itemTotal.value;
    } else {
      const res = await request<{ items: TemplateRow[]; total: number }>(
        MerchantEndpoints.distributionTemplatesList(listQuery(page)),
        'GET'
      );
      if (seq !== loadSeq || moreSeq !== loadMoreSeq) return;
      templates.value = [...templates.value, ...(res.items || [])];
      templateTotal.value = res.total ?? templateTotal.value;
    }
  } catch (e) {
    showError(messageOf(e, '加载更多失败'));
  } finally {
    loadingMore.value = false;
  }
}

async function init() {
  await refresh();
  if (!canView.value) return;
  if (!selectedMerchantId.value)
    selectedMerchantId.value = merchantOptions.value[0]?.merchantId || '';
  await Promise.all([load(), loadDevices()]);
}

function onTab(key: string | number) {
  tab.value = String(key);
}

const itemFormVisible = ref(false);
const itemSaving = ref(false);
const itemForm = reactive({
  id: 0,
  ownerMerchantId: '',
  skuId: '',
  displayName: '',
  priceYuan: '',
  capacity: 8,
  status: 'ACTIVE',
  remark: ''
});

function openItemForm(row?: LibraryItem) {
  if (!canEdit.value) return;
  if (row && row.ownerType !== 'MERCHANT') return;
  if (row?.ownerMerchantId && row.ownerMerchantId !== currentMerchantId.value) {
    // 编辑归属已定的条目：上下文归位到条目归属商户，绝不按另一个商户保存（串户）
    selectedMerchantId.value = row.ownerMerchantId;
  }
  Object.assign(itemForm, {
    id: row?.itemId || 0,
    ownerMerchantId: row?.ownerMerchantId || '',
    skuId: row?.skuId || '',
    displayName: row?.displayName || '',
    priceYuan: centsToYuanDigits(row?.priceCents, ''),
    capacity: row?.capacity || 8,
    // 编辑回填原状态；取不到就不带 status（后端保持原值），绝不默认强制 ACTIVE
    status: row ? row.status || '' : 'ACTIVE',
    remark: row?.remark || ''
  });
  itemFormVisible.value = true;
}

function onItemStatusPick(e: { detail?: { value?: number | string } }) {
  const raw = e.detail?.value;
  if (raw === undefined || raw === null || raw === '') return;
  itemForm.status = String(raw) === '0' ? 'ACTIVE' : 'INACTIVE';
}

async function saveItem() {
  if (!canEdit.value) return;
  itemSaving.value = true;
  try {
    const body = {
      ownerType: 'MERCHANT',
      merchantId: itemForm.id
        ? itemForm.ownerMerchantId || currentMerchantId.value || null
        : currentMerchantId.value || null,
      skuId: itemForm.skuId.trim(),
      displayName: itemForm.displayName.trim() || null,
      priceCents: itemForm.priceYuan.trim() ? yuanToCents(itemForm.priceYuan) : null,
      capacity: Number(itemForm.capacity) || 8,
      status: itemForm.status || null,
      remark: itemForm.remark.trim() || null
    };
    if (itemForm.id) {
      await request(MerchantEndpoints.productLibraryItem(itemForm.id), 'PUT', body);
    } else {
      await request(MerchantEndpoints.productLibrary, 'POST', body);
    }
    showSuccess('商品已保存');
    itemFormVisible.value = false;
    await load();
  } catch (e) {
    showError(messageOf(e, '保存失败'));
  } finally {
    itemSaving.value = false;
  }
}

async function deleteItem(row: LibraryItem) {
  if (!canEdit.value || row.ownerType !== 'MERCHANT') return;
  if (!(await confirmAction('删除商品', `确认删除「${row.displayName || row.skuName}」？`))) return;
  try {
    await request(MerchantEndpoints.productLibraryItem(row.itemId), 'DELETE');
    showSuccess('已删除');
    await load();
  } catch (e) {
    showError(messageOf(e, '删除失败'));
  }
}

const templateFormVisible = ref(false);
const templateSaving = ref(false);
const templateForm = reactive({ id: 0, ownerMerchantId: '', templateName: '', remark: '' });

function openTemplateForm(row?: TemplateRow) {
  if (!canEdit.value || (row && row.ownerType !== 'MERCHANT')) return;
  if (row?.ownerMerchantId && row.ownerMerchantId !== currentMerchantId.value) {
    selectedMerchantId.value = row.ownerMerchantId;
  }
  Object.assign(templateForm, {
    id: row?.templateId || 0,
    ownerMerchantId: row?.ownerMerchantId || '',
    templateName: row?.templateName || '',
    remark: row?.remark || ''
  });
  templateFormVisible.value = true;
}

async function saveTemplate() {
  if (!canEdit.value) return;
  templateSaving.value = true;
  try {
    const body = {
      templateName: templateForm.templateName.trim(),
      ownerType: 'MERCHANT',
      merchantId: templateForm.id
        ? templateForm.ownerMerchantId || currentMerchantId.value || null
        : currentMerchantId.value || null,
      remark: templateForm.remark.trim() || null
    };
    if (templateForm.id) {
      await request(MerchantEndpoints.distributionTemplate(templateForm.id), 'PUT', body);
    } else {
      await request(MerchantEndpoints.distributionTemplates, 'POST', body);
    }
    showSuccess('模板已保存');
    templateFormVisible.value = false;
    await load();
  } catch (e) {
    showError(messageOf(e, '保存失败'));
  } finally {
    templateSaving.value = false;
  }
}

async function deleteTemplate(row: TemplateRow) {
  if (!canEdit.value || row.ownerType !== 'MERCHANT') return;
  if (!(await confirmAction('删除模板', `确认删除「${row.templateName}」？`))) return;
  try {
    await request(MerchantEndpoints.distributionTemplate(row.templateId), 'DELETE');
    showSuccess('已删除');
    await load();
  } catch (e) {
    showError(messageOf(e, '删除失败'));
  }
}

const detailId = ref(0);
const detailLoading = ref(false);
const detail = ref<TemplateDetail | null>(null);

async function openTemplateDetail(id: number) {
  detailId.value = id;
  detailLoading.value = true;
  try {
    detail.value = await request<TemplateDetail>(MerchantEndpoints.distributionTemplate(id), 'GET');
  } catch (e) {
    showError(messageOf(e, '模板详情加载失败'));
  } finally {
    detailLoading.value = false;
  }
}

const itemLabels = computed(() =>
  items.value.map((i) => `${i.displayName || i.skuName}（${i.skuId}）`)
);
const selectedItemLabel = computed(() => itemLabels.value[itemIndex.value] || '');
const itemIndex = ref(0);
const templateItemPrice = ref('');
const templateItemCapacity = ref('');

function onItemPick(e: { detail?: { value?: number | string } }) {
  itemIndex.value = Number(e.detail?.value || 0);
}

async function addTemplateItem() {
  if (!canEdit.value || !detail.value) return;
  const library = items.value[itemIndex.value];
  if (!library) {
    showError('请选择商品库条目');
    return;
  }
  try {
    await request(MerchantEndpoints.distributionTemplateItems(detail.value.templateId), 'POST', {
      libraryItemId: library.itemId,
      priceCents: templateItemPrice.value.trim() ? yuanToCents(templateItemPrice.value) : null,
      capacity: templateItemCapacity.value.trim() ? Number(templateItemCapacity.value) : null
    });
    templateItemPrice.value = '';
    templateItemCapacity.value = '';
    showSuccess('已添加');
    await openTemplateDetail(detail.value.templateId);
  } catch (e) {
    showError(messageOf(e, '添加失败'));
  }
}

async function removeTemplateItem(itemId: number) {
  if (!canEdit.value || !detail.value) return;
  if (!(await confirmAction('移除商品', '确认从模板移除该商品？'))) return;
  try {
    await request(
      MerchantEndpoints.distributionTemplateItem(detail.value.templateId, itemId),
      'DELETE'
    );
    showSuccess('已移除');
    await openTemplateDetail(detail.value.templateId);
  } catch (e) {
    showError(messageOf(e, '移除失败'));
  }
}

const distributeVisible = ref(false);
const distributeSaving = ref(false);
const distributeTemplateId = ref(0);
const selectedDeviceIds = ref<string[]>([]);
const distributeResult = ref<DistributeResult | null>(null);

async function loadDevices() {
  try {
    const rows = (await merchantApi.devices()) || [];
    devices.value = rows
      .filter((d) => !!d.deviceId)
      .map((d) => ({ deviceId: d.deviceId as string, deviceName: d.deviceName || undefined }));
  } catch (e) {
    showError(messageOf(e, '柜机列表加载失败'));
  }
}

function openDistribute(id: number) {
  if (!canDistribute.value) return;
  distributeTemplateId.value = id;
  selectedDeviceIds.value = [];
  distributeResult.value = null;
  distributeVisible.value = true;
}

function onDeviceGroupChange(e: { detail?: { value?: string[] } }) {
  selectedDeviceIds.value = e.detail?.value || [];
}

async function submitDistribute() {
  if (!canDistribute.value || !selectedDeviceIds.value.length) return;
  distributeSaving.value = true;
  try {
    distributeResult.value = await request<DistributeResult>(
      MerchantEndpoints.distributionTemplateDistribute(distributeTemplateId.value),
      'POST',
      { deviceIds: selectedDeviceIds.value }
    );
    showSuccess('铺货完成');
  } catch (e) {
    showError(messageOf(e, '铺货失败'));
  } finally {
    distributeSaving.value = false;
  }
}

async function onExport() {
  if (!canExport.value) return;
  try {
    const url =
      tab.value === 'items'
        ? merchantApi.productLibraryItemsExportUrl(exportQuery())
        : merchantApi.distributionTemplatesExportUrl(exportQuery());
    const file = await downloadAuthedFile(url);
    await openExportedFile(
      file,
      tab.value === 'items' ? 'product-library.csv' : 'distribution-templates.csv'
    );
    showSuccess('导出成功');
  } catch (e) {
    showError(messageOf(e, '导出失败'));
  }
}

onMounted(init);
onPullDownRefresh(async () => {
  await load();
  uni.stopPullDownRefresh();
});
</script>

<style scoped>
.page {
  min-height: 100%;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  background: var(--page-bg);
}
.page-body {
  padding: var(--gap-md);
}
.toolbar-card,
.form-card,
.item-card {
  margin-bottom: var(--gap-md);
}
.toolbar-main,
.row-main {
  flex: 1;
  min-width: 0;
}
.toolbar-actions,
.row-actions,
.form-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-xs);
  margin-top: var(--gap-sm);
}
.toolbar-title,
.section-title,
.name {
  font-weight: 600;
  color: var(--text-primary);
}
.meta,
.field-label {
  color: var(--text-secondary);
}
.row-head {
  display: flex;
  align-items: flex-start;
  gap: var(--gap-sm);
}
.row-meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-md);
  margin-top: var(--gap-sm);
  color: var(--text-secondary);
}
.tag {
  padding: var(--gap-xs) var(--gap-sm);
  border-radius: var(--radius-tag);
  font-size: 22rpx;
}
.tag-info {
  color: var(--brand);
  background: var(--brand-soft);
}
.tag-ok {
  color: var(--color-pos);
  background: var(--surface-muted);
}
.field {
  margin-top: var(--gap-md);
}
.field-input,
.picker-box {
  margin-top: var(--gap-xs);
  padding: var(--gap-sm);
  border: 1rpx solid var(--border-color);
  border-radius: var(--radius-tag);
  background: var(--card-bg);
  color: var(--text-primary);
}
.empty-inline {
  padding: var(--gap-lg);
  text-align: center;
  color: var(--text-secondary);
}
.template-detail {
  margin-top: var(--gap-md);
  border-top: 1rpx solid var(--border-color);
}
.template-row,
.add-template-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-bottom: 1rpx solid var(--border-color);
}
.device-checks {
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
  margin-top: var(--gap-md);
}
.device-check {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  min-height: 88rpx;
}
.distribute-result {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  margin-top: var(--gap-md);
}
.ok {
  color: var(--color-pos);
}
.err {
  color: var(--color-danger);
}
</style>
