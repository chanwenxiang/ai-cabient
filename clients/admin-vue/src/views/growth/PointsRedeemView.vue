<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >积分兑换管理<HelpTip content="积分兑换优惠券商品。" aria-label="积分兑换说明"
            /></span>
            <span class="hint">兑换后自动发券并扣积分</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:points:edit']"
            type="success"
            :loading="batchLoading === 'enable'"
            @click="batchToggle('ACTIVE')"
          >
            批量上架 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:points:edit']"
            type="warning"
            :loading="batchLoading === 'disable'"
            @click="batchToggle('INACTIVE')"
          >
            批量下架 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button v-hasPermi="['ops:points:edit']" type="primary" @click="openCreate"
            >新建兑换项</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="兑换项ID / 商品名 / 券名"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="itemId"
          selectable
          :actions="rowActions"
          :action-width="120"
          actions-testid="points-redeem"
          :empty-text="keyword.trim() ? '无匹配兑换项，请调整关键词' : '暂无兑换项'"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="itemId" label="ID" width="80" class-name="col-text" />
          <el-table-column
            label="兑换项"
            min-width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-emoji">{{ row.coverEmoji || '🎁' }}</span>
              <span class="cell-name">{{ row.title }}</span>
              <span v-if="row.subtitle" class="cell-sub">{{ row.subtitle }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="pointsCost"
            label="所需积分"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="couponName"
            label="兑换优惠券"
            min-width="130"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="券定义"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="row.couponDefId" class="cell-id">{{ row.couponDefId }}</span>
              <span v-else class="muted">暂无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="库存 / 已兑"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }"
              >{{ row.stockTotal ?? '暂无' }} / {{ row.redeemedCount ?? '暂无' }}</template
            >
          </el-table-column>
          <el-table-column
            label="可兑"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.availableStock ?? '暂无' }}</template>
          </el-table-column>
          <el-table-column label="每人限兑" width="90" align="center" class-name="col-status">
            <template #default="{ row }">
              {{
                row.perUserLimit == null
                  ? '默认 3 次'
                  : row.perUserLimit === 0
                    ? '不限'
                    : `${row.perUserLimit} 次`
              }}
            </template>
          </el-table-column>
          <el-table-column
            prop="sortOrder"
            label="排序"
            width="70"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="状态"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="statusTagType(row.status)">{{ statusLabel(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="创建时间"
            width="150"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              row.createdAt ? formatDateTime(row.createdAt) : '暂无'
            }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="editing ? '编辑兑换项' : '新建兑换项'"
      class="dialog-wide"
      destroy-on-close
    >
      <el-form :model="form" label-width="auto">
        <div class="form-group-title">展示信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="标题" required>
              <el-input v-model="form.title" placeholder="如：满 20 减 5 券" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="副标题">
              <el-input v-model="form.subtitle" placeholder="选填，展示在标题下方" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label>
                图标
                <HelpTip content="用表情符号作为列表图标。" aria-label="图标说明" />
              </template>
              <el-input v-model="form.coverEmoji" placeholder="表情符号，如 🎁" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="所需积分" required>
              <el-input-number
                v-model="form.pointsCost"
                :min="1"
                :precision="0"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">兑换配置</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="兑换优惠券" required>
              <el-select v-model="form.couponDefId" filterable style="width: 100%">
                <!-- 当前券模板已停用/不在目录时补一项如实展示，避免下拉空白以为没选 -->
                <el-option
                  v-if="editingCouponOption"
                  :label="editingCouponOption.label"
                  :value="editingCouponOption.value"
                />
                <el-option
                  v-for="c in couponDefs"
                  :key="c.couponDefId"
                  :label="`${c.couponName}（${centsToYuanFixed(c.denominationCents)}元）`"
                  :value="c.couponDefId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="库存总量" required>
              <!-- 下限=已兑数：改到已兑以下后端 400 拒绝，前端先拦并说明（如需停兑请下架） -->
              <el-input-number
                v-model="form.stockTotal"
                :min="editingRedeemedCount"
                :precision="0"
                style="width: 100%"
              />
              <div v-if="editing && editingRedeemedCount > 0" class="field-hint">
                已兑换 {{ editingRedeemedCount }} 次，库存总量不能低于已兑数；如需停兑请下架。
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="每人限兑(次)">
              <el-input-number
                v-model="form.perUserLimit"
                :min="0"
                :max="9999"
                :precision="0"
                clearable
                placeholder="留空 = 默认 3 次"
                style="width: 100%"
              />
              <div class="field-hint">
                历史累计兑换次数上限；留空保留「默认 3 次」（null），0 =
                不限。编辑时清空不会变成不限。
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="排序">
              <el-input-number
                v-model="form.sortOrder"
                :min="0"
                :precision="0"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="状态">
              <el-switch v-model="form.status" active-value="ACTIVE" inactive-value="INACTIVE" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { centsToYuanFixed } from '@/utils/display';
import { computed, onMounted, reactive, ref } from 'vue';
import { EditPen, SwitchButton } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';

type RedeemItem = {
  itemId: number;
  title: string;
  subtitle?: string;
  coverEmoji: string;
  pointsCost: number;
  couponDefId: number;
  couponName?: string;
  stockTotal: number;
  redeemedCount: number;
  perUserLimit?: number | null;
  sortOrder: number;
  status: string;
  createdAt?: string;
  availableStock?: number;
};

type CouponDef = {
  couponDefId: number;
  couponName: string;
  denominationCents: number;
};

/** 未知/存量小写状态如实展示，不把非 ACTIVE 一律假报「停用」。 */
function statusLabel(status?: string) {
  const s = String(status || '')
    .trim()
    .toUpperCase();
  if (s === 'ACTIVE' || s === 'INACTIVE') return displayLabel('enable_status', s);
  return status ? `未知状态(${status})` : '暂无';
}
function statusTagType(status?: string) {
  const s = String(status || '')
    .trim()
    .toUpperCase();
  return s === 'ACTIVE' ? 'success' : s === 'INACTIVE' ? 'info' : 'warning';
}

const saving = ref(false);
const batchLoading = ref<'enable' | 'disable' | ''>('');
const couponDefs = ref<CouponDef[]>([]);
const dialogVisible = ref(false);
const editing = ref(false);
/** 编辑项已兑数（库存下限，不随表单提交）。 */
const editingRedeemedCount = ref(0);
const editingCouponName = ref('');
const keyword = ref('');

/** 关键词为纯前端过滤（接口无该参数）：过滤前移到取数处，与原 displayList 行为一致 */
function filterByKeyword(rows: RedeemItem[]): RedeemItem[] {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter(
    (row) =>
      String(row.itemId).includes(kw) ||
      String(row.title || '')
        .toLowerCase()
        .includes(kw) ||
      String(row.couponName || '')
        .toLowerCase()
        .includes(kw) ||
      String(row.subtitle || '')
        .toLowerCase()
        .includes(kw)
  );
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 / 导出 全部内建
const crud = useCrudTable<RedeemItem>({
  rowKey: (r) => r.itemId,
  // 跨页保留勾选：批量上下架按 selectedRows 全量作用，不再只处理当前页
  reserveSelection: true,
  fetchPage: async (params) => {
    // 接口无分页参数：整表拉取后前端过滤 + 前端切片
    const list = filterByKeyword(
      await api.request<RedeemItem[]>(AdminEndpoints.growthPointsRedeem)
    );
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '积分兑换管理',
  exportPerm: 'ops:points:export',
  headers: [
    'ID',
    '标题',
    '副标题',
    '所需积分',
    '兑换优惠券',
    '库存',
    '已兑',
    '每人限兑',
    '排序',
    '状态'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.itemId,
      r.title,
      r.subtitle || '',
      r.pointsCost,
      r.couponName || '',
      r.stockTotal,
      r.redeemedCount,
      r.perUserLimit == null ? '默认3次' : r.perUserLimit === 0 ? '不限' : r.perUserLimit,
      r.sortOrder,
      statusLabel(r.status)
    ])
};

const form = reactive({
  itemId: 0 as number | null,
  title: '',
  subtitle: '',
  coverEmoji: '🎁',
  pointsCost: 100,
  couponDefId: undefined as number | undefined,
  stockTotal: 100,
  perUserLimit: 3 as number | null,
  sortOrder: 0,
  status: 'ACTIVE'
});

const editingCouponOption = computed(() =>
  editing.value &&
  form.couponDefId &&
  !couponDefs.value.some((c) => c.couponDefId === form.couponDefId)
    ? {
        value: form.couponDefId,
        label: `${editingCouponName.value || '当前优惠券'}（已停用/不在目录，ID ${form.couponDefId}）`
      }
    : null
);

onMounted(() => {
  // 列表首查由 useCrudTable(autoLoad) 挂载时自动发起；这里补充加载优惠券定义下拉
  void loadCouponDefs();
});

function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  void crud.search();
}

function rowActions(row: RedeemItem): CrudRowAction[] {
  return [
    // 编辑与上下架同为写操作（后端 PUT 要求 ops:points:edit）：此前编辑无 perm 门，
    // 只读 list 角色能打开编辑弹窗、填完保存才 403。
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:points:edit' },
    {
      key: 'toggle',
      label: displayLabel('enable_status', row.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'),
      icon: SwitchButton,
      type: row.status === 'ACTIVE' ? 'danger' : 'success',
      perm: 'ops:points:edit'
    }
  ];
}

function onAction({ key, row }: { key: string; row: RedeemItem }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'toggle') void toggleStatus(row);
}

async function loadCouponDefs() {
  try {
    couponDefs.value =
      (await api.request<{ items: CouponDef[] }>(AdminEndpoints.couponDefinitionsCatalog, 'GET'))
        .items || [];
  } catch (e) {
    couponDefs.value = [];
    ElMessage.error(
      e instanceof Error ? `优惠券列表加载失败：${e.message}` : '优惠券列表加载失败，请刷新重试'
    );
  }
}

function openCreate() {
  if (!couponDefs.value.length) void loadCouponDefs();
  editing.value = false;
  editingRedeemedCount.value = 0;
  Object.assign(form, {
    itemId: null,
    title: '',
    subtitle: '',
    coverEmoji: '🎁',
    pointsCost: 100,
    couponDefId: undefined,
    stockTotal: 100,
    perUserLimit: 3,
    sortOrder: 0,
    status: 'ACTIVE'
  });
  dialogVisible.value = true;
}

function openEdit(row: RedeemItem) {
  if (!couponDefs.value.length) void loadCouponDefs();
  editing.value = true;
  editingRedeemedCount.value = Number(row.redeemedCount || 0);
  editingCouponName.value = row.couponName || '';
  Object.assign(form, {
    itemId: row.itemId,
    title: row.title,
    subtitle: row.subtitle || '',
    coverEmoji: row.coverEmoji || '🎁',
    pointsCost: row.pointsCost,
    couponDefId: row.couponDefId,
    stockTotal: row.stockTotal,
    // null = 默认 3 次，必须原样保留；旧 ?? 0 把它改成 0=不限，保存即放开限兑
    perUserLimit: row.perUserLimit ?? null,
    sortOrder: row.sortOrder,
    status: row.status
  });
  dialogVisible.value = true;
}

async function save() {
  if (!form.title.trim() || !form.couponDefId || !form.pointsCost) {
    ElMessage.warning('请填写标题、优惠券与所需积分');
    return;
  }
  if (form.stockTotal == null || Number(form.stockTotal) < 0 || form.sortOrder == null) {
    ElMessage.warning('请填写库存总量与排序（库存不能为负）');
    return;
  }
  if (editing.value && Number(form.stockTotal) < editingRedeemedCount.value) {
    ElMessage.warning(
      '库存总量不能低于已兑换数 ' + editingRedeemedCount.value + '；如需停兑请下架'
    );
    return;
  }
  saving.value = true;
  try {
    await api.request<RedeemItem>(AdminEndpoints.growthPointsRedeem, 'PUT', {
      ...form,
      itemId: form.itemId ?? undefined
    });
    ElMessage.success('已保存');
    dialogVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function toggleStatus(row: RedeemItem) {
  const next = row.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
  try {
    await api.request<RedeemItem>(AdminEndpoints.growthPointsRedeemStatus(row.itemId), 'POST', {
      status: next
    });
    ElMessage.success(next === 'ACTIVE' ? '已启用' : '已停用');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function batchToggle(status: 'ACTIVE' | 'INACTIVE') {
  // selectedRows 含跨页勾选快照（reserveSelection）；旧 pickSelected(crud.items) 只作用当前页，
  // 运营跨页勾选后批量上下架会静默漏掉别页。状态按快照过滤，服务端状态变更以接口结果为准。
  const targets = crud.selectedRows.filter((r) =>
    status === 'ACTIVE' ? r.status !== 'ACTIVE' : r.status === 'ACTIVE'
  );
  if (!targets.length) {
    ElMessage.warning(status === 'ACTIVE' ? '请先勾选停用的兑换项' : '请先勾选启用的兑换项');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认批量${status === 'ACTIVE' ? '上架' : '下架'}选中的 ${targets.length} 个兑换项？`,
      `批量${status === 'ACTIVE' ? '上架' : '下架'}`,
      { type: 'warning' }
    );
  } catch {
    return;
  }
  batchLoading.value = status === 'ACTIVE' ? 'enable' : 'disable';
  const results = await Promise.allSettled(
    targets.map((row) =>
      api.request(AdminEndpoints.growthPointsRedeemStatus(row.itemId), 'POST', {
        status
      })
    )
  );
  batchLoading.value = '';
  const ok = results.filter((r) => r.status === 'fulfilled').length;
  const msg = `批量${status === 'ACTIVE' ? '上架' : '下架'}完成：成功 ${ok}，失败 ${targets.length - ok}`;
  if (ok < targets.length) ElMessage.warning(msg);
  else {
    ElMessage.success(msg);
    crud.clearSelection();
  }
  await crud.load();
}
</script>

<style scoped>
.form-group-title {
  margin: var(--space-1) 0 var(--space-3);
  font-weight: 600;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.form-group-title:not(:first-child) {
  margin-top: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--el-border-color-lighter);
}
.field-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.5;
  margin-top: var(--space-1);
}
.cell-emoji {
  margin-right: 6px;
  font-size: var(--admin-font-size-display-sm);
}
.cell-name {
  font-weight: 600;
}
.cell-sub {
  display: block;
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  color: #8a968e;
}
</style>
