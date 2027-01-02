<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >商品库与铺货模板<HelpTip
                content="商品库条目引用平台 SKU 主数据；平台共享商品可按组织关联可见，商户自有条目独立于全局 SKU 状态。模板一键铺货到多柜：缺行建库存（数量 0），已有行只同步容量，不动库存数量。"
                aria-label="商品库与铺货模板说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <template v-if="tab === 'items'">
            <el-button
              v-hasPermi="['ops:product-library:edit']"
              type="primary"
              @click="openItemForm()"
            >
              新建商品库条目
            </el-button>
            <el-button v-hasPermi="['ops:product-library:export']" @click="exportItems">
              导出商品库
            </el-button>
          </template>
          <template v-else>
            <el-button
              v-hasPermi="['ops:product-library:edit']"
              type="primary"
              @click="openTemplateForm()"
            >
              新建铺货模板
            </el-button>
            <el-button v-hasPermi="['ops:product-library:export']" @click="exportTemplates">
              导出模板
            </el-button>
          </template>
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" class="status-tabs" @tab-change="onTabChange">
      <el-tab-pane label="商品库" name="items" />
      <el-tab-pane label="铺货模板" name="templates" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          :placeholder="tab === 'items' ? 'SKU / 商品名 / 条码 / 商户' : '模板名称 / 备注 / 商户'"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="归属" class="filter-item-sm">
        <el-select v-model="ownerType" clearable placeholder="全部归属" @change="search">
          <el-option label="平台共享" value="PLATFORM" />
          <el-option label="商户自有" value="MERCHANT" />
        </el-select>
      </el-form-item>
      <el-form-item label="商户" class="filter-item-sm">
        <el-input v-model="merchantId" clearable placeholder="商户编号" @keyup.enter="search" />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div v-if="tab === 'items'" class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="itemCrud"
          row-key="itemId"
          :actions="itemActions"
          :action-width="180"
          actions-testid="product-library-item"
          :empty-text="
            keyword.trim() || merchantId ? '无匹配商品库条目，请调整筛选' : '暂无商品库条目'
          "
          @action="onItemAction"
        >
          <el-table-column prop="itemId" label="条目 ID" width="90" class-name="col-text" />
          <el-table-column label="归属" width="120" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.ownerType === 'PLATFORM' ? 'info' : 'success'" size="small">
                {{
                  displayLabel(
                    'product_library_owner_type',
                    row.ownerType,
                    row.ownerType === 'PLATFORM' ? '平台共享' : '商户自有'
                  )
                }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="归属商户" min-width="140" class-name="col-text">
            <template #default="{ row }">{{
              row.ownerMerchantName || row.ownerMerchantId || '—'
            }}</template>
          </el-table-column>
          <el-table-column label="商品" min-width="190" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.displayName || row.skuName }}</div>
              <small class="muted"
                >{{ row.skuId }}<span v-if="row.barcode"> · {{ row.barcode }}</span></small
              >
            </template>
          </el-table-column>
          <el-table-column label="价格" width="140" align="center" class-name="col-status">
            <template #default="{ row }">
              <div>{{ yuanText(row.priceCents) }}</div>
              <small class="muted">目录 {{ yuanText(row.catalogPriceCents) }}</small>
            </template>
          </el-table-column>
          <el-table-column
            prop="capacity"
            label="容量"
            width="80"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="状态" width="90" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                {{ statusText(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="关联组织" min-width="170" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.ownerType === 'PLATFORM'">
                {{ row.orgCount ? `已关联 ${row.orgCount} 个组织` : '全平台共享' }}
              </span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <div v-else class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="templateCrud"
          row-key="templateId"
          :actions="templateActions"
          :action-width="180"
          actions-testid="distribution-template"
          :empty-text="keyword.trim() || merchantId ? '无匹配铺货模板，请调整筛选' : '暂无铺货模板'"
          @action="onTemplateAction"
        >
          <el-table-column prop="templateId" label="模板 ID" width="90" class-name="col-text" />
          <el-table-column
            prop="templateName"
            label="模板名称"
            min-width="180"
            class-name="col-text"
          />
          <el-table-column label="归属" width="120" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.ownerType === 'PLATFORM' ? 'info' : 'success'" size="small">
                {{
                  displayLabel(
                    'product_library_owner_type',
                    row.ownerType,
                    row.ownerType === 'PLATFORM' ? '平台共享' : '商户自有'
                  )
                }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="归属商户" min-width="140" class-name="col-text">
            <template #default="{ row }">{{
              row.ownerMerchantName || row.ownerMerchantId || '—'
            }}</template>
          </el-table-column>
          <el-table-column
            prop="itemCount"
            label="商品数"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column prop="remark" label="备注" min-width="180" class-name="col-text" />
        </CrudTable>
      </div>
    </div>

    <!-- 商品库条目编辑 -->
    <el-dialog
      v-model="itemFormVisible"
      :title="itemForm.id ? '编辑商品库条目' : '新建商品库条目'"
      destroy-on-close
      width="620px"
    >
      <el-form label-position="top">
        <el-form-item label="归属类型">
          <el-radio-group v-model="itemForm.ownerType" :disabled="!!itemForm.id">
            <el-radio-button value="PLATFORM">平台共享</el-radio-button>
            <el-radio-button value="MERCHANT">商户自有</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="itemForm.ownerType === 'MERCHANT'" label="归属商户编号">
          <el-input
            v-model="itemForm.ownerMerchantId"
            :disabled="!!itemForm.id"
            placeholder="商户编号（MERCHANT 必填）"
          />
        </el-form-item>
        <el-form-item label="平台 SKU">
          <el-select
            v-model="itemForm.skuId"
            filterable
            remote
            :remote-method="searchSkus"
            :loading="skuLoading"
            :disabled="!!itemForm.id"
            placeholder="输入 SKU / 名称 / 条码搜索平台商品"
            style="width: 100%"
            @focus="searchSkus('')"
          >
            <el-option
              v-for="s in skuOptions"
              :key="s.skuId"
              :label="`${s.skuName}（${s.skuId}）`"
              :value="s.skuId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="展示名（可选，仅覆盖商品库展示）">
          <el-input
            v-model="itemForm.displayName"
            maxlength="128"
            placeholder="为空时使用 SKU 名称"
          />
        </el-form-item>
        <el-form-item label="库内价（元，可选；为空沿用目录原价）">
          <el-input v-model="itemForm.priceYuan" inputmode="decimal" placeholder="例如 3.50" />
        </el-form-item>
        <el-form-item label="默认容量">
          <el-input-number v-model="itemForm.capacity" :min="1" :max="1000" />
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="itemForm.status" placeholder="保持原状态">
            <el-option label="启用" value="ACTIVE" />
            <el-option label="停用" value="INACTIVE" />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="itemForm.remark" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="itemFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="itemSaving" @click="saveItem">保存</el-button>
      </template>
    </el-dialog>

    <!-- 组织关联 -->
    <el-dialog
      v-model="orgVisible"
      title="关联组织（仅平台共享商品）"
      destroy-on-close
      width="560px"
    >
      <InlineNotice
        type="info"
        :closable="false"
        show-icon
        title="清空关联=全平台共享可见；保存后仅列出的商户组织可在商户端看到该商品。"
        class="dialog-notice"
      />
      <el-select
        v-model="orgMerchantIds"
        multiple
        filterable
        remote
        :remote-method="searchMerchants"
        placeholder="输入商户编号 / 名称搜索（服务端搜索，不再只取前 50）"
        style="width: 100%"
        :loading="merchantLoading"
        @focus="searchMerchants('')"
      >
        <el-option
          v-for="m in merchantOptions"
          :key="m.merchantId"
          :label="`${m.merchantName}（${m.merchantId}）`"
          :value="m.merchantId"
        />
      </el-select>
      <template #footer>
        <el-button @click="orgVisible = false">取消</el-button>
        <el-button type="primary" :loading="orgSaving" @click="saveOrgs">保存</el-button>
      </template>
    </el-dialog>

    <!-- 模板编辑 -->
    <el-dialog
      v-model="templateFormVisible"
      :title="templateForm.id ? '编辑铺货模板' : '新建铺货模板'"
      destroy-on-close
      width="560px"
    >
      <el-form label-position="top">
        <el-form-item label="模板名称">
          <el-input v-model="templateForm.templateName" maxlength="64" />
        </el-form-item>
        <el-form-item label="归属类型">
          <el-radio-group v-model="templateForm.ownerType" :disabled="!!templateForm.id">
            <el-radio-button value="PLATFORM">平台共享</el-radio-button>
            <el-radio-button value="MERCHANT">商户自有</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="templateForm.ownerType === 'MERCHANT'" label="归属商户编号">
          <el-input v-model="templateForm.ownerMerchantId" :disabled="!!templateForm.id" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="templateForm.remark" type="textarea" :rows="2" maxlength="255" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="templateFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="templateSaving" @click="saveTemplate">保存</el-button>
      </template>
    </el-dialog>

    <!-- 模板详情 -->
    <el-dialog v-model="templateDetailVisible" title="铺货模板详情" destroy-on-close width="980px">
      <div v-loading="templateDetailLoading">
        <InlineNotice
          v-if="templateDetailError"
          type="error"
          :closable="false"
          show-icon
          :title="templateDetailError"
        />
        <template v-else-if="templateDetail">
          <el-descriptions :column="3" border size="small">
            <el-descriptions-item label="模板"
              >{{ templateDetail.templateName }}（{{
                templateDetail.templateId
              }}）</el-descriptions-item
            >
            <el-descriptions-item label="归属">{{
              displayLabel(
                'product_library_owner_type',
                templateDetail.ownerType,
                templateDetail.ownerType === 'PLATFORM' ? '平台共享' : '商户自有'
              )
            }}</el-descriptions-item>
            <el-descriptions-item label="归属商户">{{
              templateDetail.ownerMerchantName || templateDetail.ownerMerchantId || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="商品数">{{
              templateDetail.itemCount
            }}</el-descriptions-item>
            <el-descriptions-item label="备注" :span="2">{{
              templateDetail.remark || '—'
            }}</el-descriptions-item>
          </el-descriptions>
          <div class="detail-toolbar">
            <span class="muted"
              >生效价=模板覆盖价→条目价→目录原价；生效容量=模板覆盖→条目容量（条目容量缺失时拒绝铺货，不再默认
              8）。</span
            >
            <el-button
              v-hasPermi="['ops:product-library:edit']"
              type="primary"
              plain
              @click="openTemplateItemForm()"
              >添加商品</el-button
            >
          </div>
          <CrudTable :table="templateItemCrud" empty-text="暂无模板商品">
            <el-table-column label="商品" min-width="180" class-name="col-text">
              <template #default="{ row }">
                <div>{{ row.displayName || row.skuName }}</div>
                <small class="muted">{{ row.skuId }}</small>
              </template>
            </el-table-column>
            <el-table-column label="模板覆盖价" width="130" align="center" class-name="col-status">
              <template #default="{ row }">{{ yuanText(row.priceCents) }}</template>
            </el-table-column>
            <el-table-column label="生效价" width="120" align="center" class-name="col-status">
              <template #default="{ row }">{{ yuanText(row.effectivePriceCents) }}</template>
            </el-table-column>
            <el-table-column label="模板容量" width="100" align="center" class-name="col-status">
              <template #default="{ row }">{{ row.capacity ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="生效容量" width="100" align="center" class-name="col-status">
              <template #default="{ row }">{{ row.effectiveCapacity }}</template>
            </el-table-column>
            <el-table-column label="操作" width="140" align="center" class-name="col-status">
              <template #default="{ row }">
                <el-button
                  v-hasPermi="['ops:product-library:edit']"
                  link
                  type="primary"
                  @click="openTemplateItemForm(row)"
                  >编辑</el-button
                >
                <el-button
                  v-hasPermi="['ops:product-library:edit']"
                  link
                  type="danger"
                  @click="removeTemplateItem(row.itemId)"
                  >移除</el-button
                >
              </template>
            </el-table-column>
          </CrudTable>
        </template>
      </div>
      <template #footer>
        <el-button @click="templateDetailVisible = false">关闭</el-button>
        <el-button
          v-if="canDistribute"
          type="primary"
          :disabled="!templateDetail?.items.length"
          @click="openDistribute"
          >一键铺货到多柜</el-button
        >
      </template>
    </el-dialog>

    <!-- 模板商品编辑 -->
    <el-dialog
      v-model="templateItemVisible"
      :title="templateItemForm.id ? '编辑模板商品' : '添加模板商品'"
      destroy-on-close
      width="560px"
    >
      <el-form label-position="top">
        <el-form-item label="商品库条目">
          <el-select
            v-model="templateItemForm.libraryItemId"
            filterable
            remote
            :remote-method="searchLibraryItems"
            :loading="libraryLoading"
            :disabled="!!templateItemForm.id"
            placeholder="搜索商品库条目"
            style="width: 100%"
            @focus="searchLibraryItems('')"
          >
            <el-option
              v-for="i in libraryOptions"
              :key="i.itemId"
              :label="`${i.displayName || i.skuName}（${i.skuId}）`"
              :value="i.itemId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="覆盖价（元，可选；为空回落条目价/目录原价）">
          <el-input v-model="templateItemForm.priceYuan" inputmode="decimal" />
        </el-form-item>
        <el-form-item label="覆盖容量（可选；为空回落条目容量，条目容量缺失时铺货会被拒绝）">
          <el-input
            v-model="templateItemForm.capacity"
            inputmode="numeric"
            placeholder="留空 = 不覆盖，回落条目容量"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="templateItemVisible = false">取消</el-button>
        <el-button type="primary" :loading="templateItemSaving" @click="saveTemplateItem"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- 铺货 -->
    <el-dialog v-model="distributeVisible" title="一键铺货到多柜" destroy-on-close width="640px">
      <InlineNotice
        type="warning"
        :closable="false"
        show-icon
        title="铺货只创建/同步库存行与容量、可选覆盖价，绝不修改现有库存数量；重复点击幂等。目标柜机逐台过数据范围校验。"
        class="dialog-notice"
      />
      <el-select
        v-model="distributeDeviceIds"
        multiple
        filterable
        placeholder="选择要铺货的柜机（最多 50 台）"
        style="width: 100%"
      >
        <el-option
          v-for="d in deviceOptions"
          :key="d.deviceId"
          :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
          :value="d.deviceId"
        />
      </el-select>
      <div v-if="distributeResult" class="distribute-result">
        <div>
          新建库存行 {{ distributeResult.createdInventoryRows }} · 同步容量
          {{ distributeResult.updatedCapacityRows }} · 覆盖价 {{ distributeResult.priceUpserts }}
        </div>
        <div v-for="r in distributeResult.results" :key="r.deviceId" :class="r.ok ? 'ok' : 'err'">
          {{ r.deviceName || r.deviceId }}：{{ r.message }}
        </div>
      </div>
      <template #footer>
        <el-button @click="distributeVisible = false">关闭</el-button>
        <el-button
          type="primary"
          :loading="distributeSaving"
          :disabled="!distributeDeviceIds.length"
          @click="submitDistribute"
          >开始铺货</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Delete, Edit, Link, View } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { displayLabel } from '@aicabinet/shared-dict';
import { api, downloadAuthFile } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useAuthStore } from '@/stores/auth';
import { notifyExportResult } from '@/utils/export-result';
import { csvFileName } from '@/utils/csv';
import { centsToYuanInput, yuanText, yuanToCents } from '@/utils/display';
import { errorMessage } from '@/utils/error-message';

interface ProductLibraryItem {
  itemId: number;
  ownerType: string;
  ownerMerchantId?: string;
  ownerMerchantName?: string;
  skuId: string;
  skuName: string;
  displayName?: string;
  barcode?: string;
  catalogPriceCents?: number | null;
  priceCents?: number | null;
  capacity: number;
  status: string;
  remark?: string;
  orgMerchantIds: string[];
  orgMerchantNames: string[];
  orgCount: number;
}

interface DistributionTemplate {
  templateId: number;
  templateName: string;
  ownerType: string;
  ownerMerchantId?: string;
  ownerMerchantName?: string;
  itemCount: number;
  remark?: string;
}

interface TemplateItem {
  itemId: number;
  libraryItemId: number;
  skuId: string;
  skuName: string;
  displayName?: string;
  priceCents?: number | null;
  capacity?: number | null;
  effectivePriceCents?: number | null;
  effectiveCapacity: number;
}

interface TemplateDetail extends DistributionTemplate {
  items: TemplateItem[];
}

interface MerchantOption {
  merchantId: string;
  merchantName: string;
}

interface SkuOption {
  skuId: string;
  skuName: string;
  barcode?: string;
}

interface DistributeResult {
  createdInventoryRows: number;
  updatedCapacityRows: number;
  priceUpserts: number;
  results: Array<{ deviceId: string; deviceName?: string; ok: boolean; message: string }>;
}

const tab = ref('items');
const keyword = ref('');
const ownerType = ref('');
const merchantId = ref('');
const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const auth = useAuthStore();
const canDistribute = computed(() =>
  ['ops:product-library:edit', 'ops:device:edit', 'ops:pricing:edit'].every((p) => auth.hasPerm(p))
);

function statusText(value: string) {
  return displayLabel('active_inactive_status', value, value === 'ACTIVE' ? '启用' : '停用');
}

function listQuery(page?: number, size?: number) {
  const q = new URLSearchParams();
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (ownerType.value) q.set('ownerType', ownerType.value);
  if (merchantId.value.trim()) q.set('merchantId', merchantId.value.trim());
  if (page != null) q.set('page', String(page));
  if (size != null) q.set('size', String(size));
  return q;
}

const itemCrud = useCrudTable<ProductLibraryItem>({
  rowKey: (row) => row.itemId,
  autoLoad: false,
  errorMessage: '商品库加载失败',
  fetchPage: async (params) => {
    const data = await api.request<{ items: ProductLibraryItem[]; total: number }>(
      AdminEndpoints.productLibraryItemsList(listQuery(params.page, params.size)),
      'GET'
    );
    return { items: data.items || [], total: data.total };
  }
});

const templateCrud = useCrudTable<DistributionTemplate>({
  rowKey: (row) => row.templateId,
  autoLoad: false,
  errorMessage: '铺货模板加载失败',
  fetchPage: async (params) => {
    const data = await api.request<{ items: DistributionTemplate[]; total: number }>(
      AdminEndpoints.distributionTemplatesList(listQuery(params.page, params.size)),
      'GET'
    );
    return { items: data.items || [], total: data.total };
  }
});

function search() {
  if (tab.value === 'items') void itemCrud.load({ resetPage: true });
  else void templateCrud.load({ resetPage: true });
}

function reset() {
  keyword.value = '';
  ownerType.value = '';
  merchantId.value = '';
  search();
}

function onTabChange() {
  search();
}

async function exportItems() {
  notifyExportResult(
    await downloadAuthFile(
      AdminEndpoints.productLibraryItemsExport(listQuery()),
      csvFileName('商品库')
    )
  );
}

async function exportTemplates() {
  notifyExportResult(
    await downloadAuthFile(
      AdminEndpoints.distributionTemplatesExport(listQuery()),
      csvFileName('铺货模板')
    )
  );
}

function itemActions(row: ProductLibraryItem): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (row.ownerType === 'PLATFORM') {
    actions.push({ key: 'orgs', label: '关联组织', icon: Link, perm: 'ops:product-library:edit' });
  }
  actions.push({ key: 'edit', label: '编辑', icon: Edit, perm: 'ops:product-library:edit' });
  actions.push({
    key: 'delete',
    label: '删除',
    icon: Delete,
    type: 'danger',
    perm: 'ops:product-library:edit'
  });
  return actions;
}

function onItemAction({ key, row }: { key: string; row: ProductLibraryItem }) {
  if (key === 'edit') openItemForm(row);
  if (key === 'orgs') void openOrgs(row);
  if (key === 'delete') void deleteItem(row);
}

const itemFormVisible = ref(false);
const itemSaving = ref(false);
const itemForm = reactive({
  id: 0,
  ownerType: 'PLATFORM',
  ownerMerchantId: '',
  skuId: '',
  displayName: '',
  priceYuan: '',
  capacity: 8,
  status: 'ACTIVE',
  remark: ''
});

function openItemForm(row?: ProductLibraryItem) {
  Object.assign(itemForm, {
    id: row?.itemId || 0,
    ownerType: row?.ownerType || 'PLATFORM',
    ownerMerchantId: row?.ownerMerchantId || '',
    skuId: row?.skuId || '',
    displayName: row?.displayName || '',
    priceYuan: centsToYuanInput(row?.priceCents),
    capacity: row?.capacity || 8,
    // 编辑时回填原状态，取不到就不带 status（交给后端保持原值），绝不默认强制 ACTIVE
    status: row ? row.status || '' : 'ACTIVE',
    remark: row?.remark || ''
  });
  itemFormVisible.value = true;
}

async function saveItem() {
  itemSaving.value = true;
  try {
    const body = {
      ownerType: itemForm.ownerType,
      merchantId: itemForm.ownerMerchantId || null,
      skuId: itemForm.skuId,
      displayName: itemForm.displayName || null,
      priceCents: itemForm.priceYuan.trim() ? yuanToCents(itemForm.priceYuan) : null,
      capacity: itemForm.capacity,
      status: itemForm.status || null,
      remark: itemForm.remark || null
    };
    if (itemForm.id) {
      await api.request(AdminEndpoints.productLibraryItem(itemForm.id), 'PUT', body);
      ElMessage.success('商品库条目已更新');
    } else {
      await api.request(AdminEndpoints.productLibraryItemsList(''), 'POST', body);
      ElMessage.success('商品库条目已创建');
    }
    itemFormVisible.value = false;
    await itemCrud.refresh();
  } finally {
    itemSaving.value = false;
  }
}

async function deleteItem(row: ProductLibraryItem) {
  await ElMessageBox.confirm(
    `确认删除商品库条目「${row.displayName || row.skuName}」？模板引用保留但铺货时会跳过。`,
    '删除确认',
    { type: 'warning' }
  );
  await api.request(AdminEndpoints.productLibraryItem(row.itemId), 'DELETE');
  ElMessage.success('已删除');
  await itemCrud.refresh();
}

const orgVisible = ref(false);
const orgSaving = ref(false);
const orgItemId = ref(0);
const orgMerchantIds = ref<string[]>([]);
const merchantOptions = ref<MerchantOption[]>([]);
const merchantLoading = ref(false);

/**
 * 组织商户下拉：服务端 q 搜索（编号/名称）+ 保留已选组织选项，
 * 不再固定只取前 50 家（旧实现 size=50 会把 50 家之后的商户直接从下拉里藏掉）。
 */
async function searchMerchants(query: string) {
  merchantLoading.value = true;
  try {
    const q = new URLSearchParams({ page: '0', size: '20' });
    if (query.trim()) q.set('q', query.trim());
    const data = await api.request<{ items: MerchantOption[]; total?: number }>(
      AdminEndpoints.merchantsList(q),
      'GET'
    );
    const fetched = data.items || [];
    const selected = new Set(orgMerchantIds.value);
    const kept = merchantOptions.value.filter(
      (m) => selected.has(m.merchantId) && !fetched.some((f) => f.merchantId === m.merchantId)
    );
    const missing = [...selected]
      .filter(
        (id) => !fetched.some((f) => f.merchantId === id) && !kept.some((k) => k.merchantId === id)
      )
      .map((id) => ({ merchantId: id, merchantName: id }));
    merchantOptions.value = [...fetched, ...kept, ...missing];
  } finally {
    merchantLoading.value = false;
  }
}

async function openOrgs(row: ProductLibraryItem) {
  orgItemId.value = row.itemId;
  orgMerchantIds.value = await api.request<string[]>(
    AdminEndpoints.productLibraryItemOrgsGet(row.itemId),
    'GET'
  );
  merchantOptions.value = [];
  await searchMerchants('');
  orgVisible.value = true;
}

async function saveOrgs() {
  orgSaving.value = true;
  try {
    await api.request(AdminEndpoints.productLibraryItemOrgs(orgItemId.value), 'PUT', {
      merchantIds: orgMerchantIds.value
    });
    ElMessage.success('组织关联已保存');
    orgVisible.value = false;
    await itemCrud.refresh();
  } finally {
    orgSaving.value = false;
  }
}

const templateFormVisible = ref(false);
const templateSaving = ref(false);
const templateForm = reactive({
  id: 0,
  templateName: '',
  ownerType: 'PLATFORM',
  ownerMerchantId: '',
  remark: ''
});

function openTemplateForm(row?: DistributionTemplate) {
  Object.assign(templateForm, {
    id: row?.templateId || 0,
    templateName: row?.templateName || '',
    ownerType: row?.ownerType || 'PLATFORM',
    ownerMerchantId: row?.ownerMerchantId || '',
    remark: row?.remark || ''
  });
  templateFormVisible.value = true;
}

async function saveTemplate() {
  templateSaving.value = true;
  try {
    const body = {
      templateName: templateForm.templateName,
      ownerType: templateForm.ownerType,
      merchantId: templateForm.ownerMerchantId || null,
      remark: templateForm.remark || null
    };
    if (templateForm.id) {
      await api.request(AdminEndpoints.distributionTemplate(templateForm.id), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.distributionTemplatesList(''), 'POST', body);
    }
    ElMessage.success('铺货模板已保存');
    templateFormVisible.value = false;
    await templateCrud.refresh();
  } finally {
    templateSaving.value = false;
  }
}

function templateActions(row: DistributionTemplate): CrudRowAction[] {
  return [
    { key: 'detail', label: '详情', icon: View, type: 'primary' },
    { key: 'edit', label: '编辑', icon: Edit, perm: 'ops:product-library:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:product-library:edit' }
  ];
}

function onTemplateAction({ key, row }: { key: string; row: DistributionTemplate }) {
  if (key === 'detail') void openTemplateDetail(row.templateId);
  if (key === 'edit') openTemplateForm(row);
  if (key === 'delete') void deleteTemplate(row);
}

async function deleteTemplate(row: DistributionTemplate) {
  await ElMessageBox.confirm(`确认删除铺货模板「${row.templateName}」？`, '删除确认', {
    type: 'warning'
  });
  await api.request(AdminEndpoints.distributionTemplate(row.templateId), 'DELETE');
  ElMessage.success('已删除');
  await templateCrud.refresh();
}

const templateDetailVisible = ref(false);
const templateDetailLoading = ref(false);
const templateDetailError = ref('');
const templateDetail = ref<TemplateDetail | null>(null);
const templateItemCrud = useCrudTable<TemplateItem>({
  rowKey: (row) => row.itemId,
  autoLoad: false,
  errorMessage: '模板商品加载失败',
  fetchPage: async () => ({
    items: templateDetail.value?.items || [],
    total: templateDetail.value?.items.length || 0
  })
});

async function openTemplateDetail(id: number) {
  templateDetailVisible.value = true;
  templateDetailLoading.value = true;
  templateDetailError.value = '';
  try {
    templateDetail.value = await api.request<TemplateDetail>(
      AdminEndpoints.distributionTemplate(id),
      'GET'
    );
    await templateItemCrud.load({ resetPage: true });
  } catch (e) {
    templateDetail.value = null;
    templateDetailError.value = errorMessage(e, '模板详情加载失败');
  } finally {
    templateDetailLoading.value = false;
  }
}

const templateItemVisible = ref(false);
const templateItemSaving = ref(false);
// capacity 用字符串：空串 = 不覆盖（null，回落条目容量）；不再默认写死 8
const templateItemForm = reactive({ id: 0, libraryItemId: 0, priceYuan: '', capacity: '' });
const libraryOptions = ref<ProductLibraryItem[]>([]);
const libraryLoading = ref(false);

function openTemplateItemForm(row?: TemplateItem) {
  Object.assign(templateItemForm, {
    id: row?.itemId || 0,
    libraryItemId: row?.libraryItemId || 0,
    priceYuan: centsToYuanInput(row?.priceCents),
    capacity: row?.capacity != null ? String(row.capacity) : ''
  });
  templateItemVisible.value = true;
}

async function saveTemplateItem() {
  if (!templateDetail.value) return;
  const capacityText = templateItemForm.capacity.trim();
  const capacityValue = capacityText === '' ? null : Number(capacityText);
  if (
    capacityValue != null &&
    (!Number.isInteger(capacityValue) || capacityValue < 1 || capacityValue > 1000)
  ) {
    ElMessage.warning('覆盖容量须为 1~1000 的整数，或留空回落条目容量');
    return;
  }
  templateItemSaving.value = true;
  try {
    const body = {
      libraryItemId: templateItemForm.libraryItemId,
      priceCents: templateItemForm.priceYuan.trim()
        ? yuanToCents(templateItemForm.priceYuan)
        : null,
      capacity: capacityValue
    };
    const id = templateDetail.value.templateId;
    if (templateItemForm.id) {
      await api.request(
        AdminEndpoints.distributionTemplateItem(id, templateItemForm.id),
        'PUT',
        body
      );
    } else {
      await api.request(AdminEndpoints.distributionTemplateItems(id), 'POST', body);
    }
    ElMessage.success('模板商品已保存');
    templateItemVisible.value = false;
    await openTemplateDetail(id);
  } finally {
    templateItemSaving.value = false;
  }
}

async function removeTemplateItem(itemId: number) {
  if (!templateDetail.value) return;
  await ElMessageBox.confirm('确认从模板移除该商品？', '移除确认', { type: 'warning' });
  const id = templateDetail.value.templateId;
  await api.request(AdminEndpoints.distributionTemplateItem(id, itemId), 'DELETE');
  ElMessage.success('已移除');
  await openTemplateDetail(id);
}

const distributeVisible = ref(false);
const distributeSaving = ref(false);
const distributeDeviceIds = ref<string[]>([]);
const distributeResult = ref<DistributeResult | null>(null);

function openDistribute() {
  distributeDeviceIds.value = [];
  distributeResult.value = null;
  distributeVisible.value = true;
}

async function submitDistribute() {
  if (!templateDetail.value) return;
  distributeSaving.value = true;
  try {
    distributeResult.value = await api.request<DistributeResult>(
      AdminEndpoints.distributionTemplateDistribute(templateDetail.value.templateId),
      'POST',
      { deviceIds: distributeDeviceIds.value }
    );
    ElMessage.success('铺货完成');
  } finally {
    distributeSaving.value = false;
  }
}

const skuLoading = ref(false);
const skuOptions = ref<SkuOption[]>([]);

async function searchSkus(query: string) {
  skuLoading.value = true;
  try {
    const q = new URLSearchParams({ page: '0', size: '20' });
    if (query.trim()) q.set('q', query.trim());
    const data = await api.request<{ items: SkuOption[] }>(AdminEndpoints.skusList(q), 'GET');
    skuOptions.value = data.items || [];
  } finally {
    skuLoading.value = false;
  }
}

async function searchLibraryItems(query: string) {
  libraryLoading.value = true;
  try {
    const q = new URLSearchParams({ page: '0', size: '50' });
    if (query.trim()) q.set('keyword', query.trim());
    const data = await api.request<{ items: ProductLibraryItem[] }>(
      AdminEndpoints.productLibraryItemsList(q),
      'GET'
    );
    libraryOptions.value = data.items || [];
  } finally {
    libraryLoading.value = false;
  }
}

onMounted(async () => {
  // 辅助下拉接口失败不得拖死主列表：全部等完（allSettled）后一定加载主表
  await Promise.allSettled([
    loadDeviceOptions(),
    searchMerchants(''),
    searchSkus(''),
    searchLibraryItems('')
  ]);
  search();
});
</script>

<style scoped>
.detail-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: var(--space-3);
  margin-bottom: var(--space-2);
}
.dialog-notice {
  margin-bottom: var(--space-3);
}
.distribute-result {
  margin-top: var(--space-3);
}
.distribute-result .ok {
  color: var(--color-pos);
}
.distribute-result .err {
  color: var(--color-danger);
}
</style>
