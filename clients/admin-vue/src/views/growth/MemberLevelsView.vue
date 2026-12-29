<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >会员等级规则<HelpTip
                content="判级看累计消费区间或累计净充值（储值门槛不在本页维护）取高；区间为 [最低, 最高)，最高留空为不设上限。积分倍率影响消费返分，积分门槛仅供 C 端「距下一档」进度展示。"
                aria-label="会员等级规则说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:member-level:edit']"
            type="success"
            :loading="batchLoading === 'ACTIVE'"
            :disabled="!!batchLoading"
            @click="batchSetStatus('ACTIVE')"
          >
            批量启用 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:member-level:edit']"
            type="warning"
            :loading="batchLoading === 'INACTIVE'"
            :disabled="!!batchLoading"
            @click="batchSetStatus('INACTIVE')"
          >
            批量停用 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button v-hasPermi="['ops:member-level:edit']" type="primary" @click="openCreate"
            >新建等级</el-button
          >
        </div>
      </div>
    </template>

    <!-- 一致性巡检深链 ?memberId=：本页是等级规则表、后台无会员积分记录页，
         不能假装已定位到该会员；明示编号与处置去向，可清除后看规则全量。 -->
    <InlineNotice
      v-if="focusMemberId"
      type="warning"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      data-testid="member-level-focus-member"
    >
      <template #title>
        巡检定位：会员编号 {{ focusMemberId }} 积分不一致。本页只有等级规则、没有该会员的积分记录，
        请回「数据一致性」对该条记录处置/复检，不要把下方规则列表当成该会员记录。
        <el-button link type="primary" @click="clearFocusMember">清除定位提示</el-button>
      </template>
    </InlineNotice>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          selectable
          :actions="rowActions"
          :action-width="150"
          actions-testid="member-level"
          :empty-text="keyword.trim() ? '无匹配等级规则，请调整关键词' : '暂无等级规则'"
          @action="onAction"
        >
          <template #toolbar>
            <el-input
              v-model="keyword"
              clearable
              placeholder="等级编码 / 等级名称 / 状态"
              style="width: 280px"
              @keyup.enter="crud.search()"
              @clear="crud.search()"
            />
            <el-button type="primary" @click="crud.search()">查询</el-button>
            <el-button @click="resetFilters">重置</el-button>
          </template>
          <el-table-column label="等级编码" width="120" class-name="col-text">
            <template #default="{ row }">
              {{ levelCodeLabel(row.levelCode, row.levelName) }}
            </template>
          </el-table-column>
          <el-table-column
            prop="levelName"
            label="等级名称"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="累计消费区间(元)"
            width="180"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }"
              >{{ yuanOfYuan(row.minSpent) }} ~
              {{ row.maxSpent != null ? yuanOfYuan(row.maxSpent) : '+' }}</template
            >
          </el-table-column>
          <el-table-column
            label="下一档积分门槛"
            width="150"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.minPoints ?? '暂无' }}</template>
          </el-table-column>
          <el-table-column
            label="积分倍率"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.pointsRate ?? '暂无' }}</template>
          </el-table-column>
          <el-table-column
            label="会员折扣"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="row.priceDiscountPct != null && Number(row.priceDiscountPct) > 0">
                {{ row.priceDiscountPct }}%
              </span>
              <span v-else class="muted">无</span>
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
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="editing ? '编辑等级' : '新建等级'"
      class="dialog-wide"
      destroy-on-close
    >
      <el-form :model="form" label-width="auto">
        <div class="form-group-title">等级信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="等级编码" required>
              <el-input
                v-model="form.levelCode"
                :disabled="editing"
                placeholder="大写字母，如 GOLD"
                style="text-transform: uppercase"
              />
              <div v-if="form.levelCode" class="form-hint">
                展示名：{{ levelCodeLabel(form.levelCode, form.levelName) }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="等级名称" required>
              <el-input v-model="form.levelName" placeholder="如 金卡会员" />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">升级门槛</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="最低累计消费(元)">
              <el-input-number
                v-model="form.minSpent"
                :min="0"
                :precision="2"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="最高累计消费(元)">
              <el-input-number
                v-model="form.maxSpent"
                :min="0"
                :precision="2"
                :controls="false"
                placeholder="留空表示不设上限"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label>
                下一档积分门槛
                <HelpTip
                  content="仅用于 C 端「距下一档还差多少分」，判级不读积分。"
                  aria-label="下一档积分门槛说明"
                />
              </template>
              <el-input-number
                v-model="form.minPoints"
                :min="0"
                :precision="0"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">权益与展示</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="积分倍率">
              <el-input-number
                v-model="form.pointsRate"
                :min="0"
                :max="10"
                :precision="2"
                :step="0.1"
                style="width: 100%"
              />
              <div class="form-hint">上限 10 倍；如 1.5 表示消费返分 ×1.5（勿填百分比）</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="会员折扣减免(%)">
              <el-input-number
                v-model="form.priceDiscountPct"
                :min="0"
                :max="90"
                :precision="2"
                :step="1"
                style="width: 100%"
              />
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
import { onActivated, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { EditPen, SwitchButton } from '@element-plus/icons-vue';
import { displayLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';

import InlineNotice from '@/components/InlineNotice.vue';
type LevelRule = {
  id?: number;
  levelCode: string;
  levelName: string;
  minSpent?: number;
  maxSpent?: number | null;
  minPoints?: number;
  pointsRate?: number;
  priceDiscountPct?: number;
  sortOrder: number;
  status: string;
};

const route = useRoute();
const router = useRouter();
const focusMemberId = ref('');
function applyFocusMemberFromRoute() {
  focusMemberId.value = typeof route.query.memberId === 'string' ? route.query.memberId.trim() : '';
}
function clearFocusMember() {
  focusMemberId.value = '';
  const query = { ...route.query };
  delete query.memberId;
  void router.replace({ query });
}
applyFocusMemberFromRoute();
watch(() => route.query.memberId, applyFocusMemberFromRoute);
onActivated(applyFocusMemberFromRoute);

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

const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
function resetFilters(): void {
  keyword.value = '';
  crud.search();
}
const saving = ref(false);
const batchLoading = ref<'ACTIVE' | 'INACTIVE' | ''>('');
const dialogVisible = ref(false);
const editing = ref(false);

// 列表状态机统一交给 CrudTable：分页（接口无分页，前端切片）/ 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<LevelRule>({
  rowKey: (r) => r.id ?? r.levelCode,
  // 跨页保留勾选：批量启停按 selectedRows 全量作用（与积分兑换页同口径）
  reserveSelection: true,
  fetchPage: async (params) => {
    const all = await api.request<LevelRule[]>(AdminEndpoints.growthMemberLevels);
    const kw = keyword.value.trim().toLowerCase();
    const list = !kw
      ? all
      : all.filter((r) =>
          [
            r.levelCode,
            r.levelName,
            r.status,
            statusLabel(r.status),
            levelCodeLabel(r.levelCode, r.levelName)
          ].some((v) =>
            String(v || '')
              .toLowerCase()
              .includes(kw)
          )
        );
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  }
});

function levelCodeLabel(code?: string, fallbackName?: string) {
  if (!code) return fallbackName || '—';
  const label = displayLabel('member_level', code, '');
  if (label && label !== code) return label;
  return fallbackName || code;
}

function rowActions(row: LevelRule): CrudRowAction[] {
  const active = row.status === 'ACTIVE';
  return [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:member-level:edit' },
    {
      key: 'toggle',
      label: displayLabel('enable_status', active ? 'INACTIVE' : 'ACTIVE'),
      icon: SwitchButton,
      type: active ? 'danger' : 'success',
      perm: 'ops:member-level:edit'
    }
  ];
}

function onAction({ key, row }: { key: string; row: LevelRule }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'toggle') void toggleStatus(row);
}

const form = reactive({
  id: undefined as number | undefined,
  levelCode: '',
  levelName: '',
  minSpent: 0,
  maxSpent: null as number | null,
  minPoints: 0,
  pointsRate: 1,
  priceDiscountPct: 0,
  sortOrder: 0,
  status: 'ACTIVE'
});

function openCreate() {
  editing.value = false;
  Object.assign(form, {
    id: undefined,
    levelCode: '',
    levelName: '',
    minSpent: 0,
    maxSpent: null,
    minPoints: 0,
    pointsRate: 1,
    priceDiscountPct: 0,
    sortOrder: 0,
    status: 'ACTIVE'
  });
  dialogVisible.value = true;
}

function openEdit(row: LevelRule) {
  editing.value = true;
  Object.assign(form, {
    id: row.id,
    levelCode: row.levelCode,
    levelName: row.levelName,
    minSpent: row.minSpent ?? 0,
    maxSpent: row.maxSpent ?? null,
    minPoints: row.minPoints ?? 0,
    pointsRate: row.pointsRate ?? 1,
    priceDiscountPct: row.priceDiscountPct ?? 0,
    sortOrder: row.sortOrder,
    status: row.status
  });
  dialogVisible.value = true;
}

async function save() {
  if (!form.levelCode.trim() || !form.levelName.trim()) {
    ElMessage.warning('请填写等级编码与名称');
    return;
  }
  if (editing.value && form.id == null) {
    ElMessage.error('该等级规则缺少 ID，无法编辑保存');
    return;
  }
  if (form.minSpent == null || form.minPoints == null || form.pointsRate == null) {
    ElMessage.warning('请填写最低累计消费、积分门槛与积分倍率');
    return;
  }
  if (form.maxSpent != null && Number(form.maxSpent) <= Number(form.minSpent)) {
    ElMessage.warning('最高累计消费必须大于最低累计消费（区间为 [最低, 最高)）');
    return;
  }
  saving.value = true;
  try {
    const body = {
      ...form,
      levelCode: form.levelCode.trim().toUpperCase(),
      levelName: form.levelName.trim(),
      // 清空最高消费 = 不设上限：传 undefined 后端按 null 全量替换并显式清列
      maxSpent: form.maxSpent == null ? undefined : form.maxSpent
    };
    if (editing.value && form.id != null) {
      await api.request<LevelRule>(AdminEndpoints.growthMemberLevels, 'PUT', body);
    } else {
      await api.request<LevelRule>(AdminEndpoints.growthMemberLevels, 'POST', {
        ...body,
        id: undefined
      });
    }
    ElMessage.success('已保存');
    dialogVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function toggleStatus(row: LevelRule) {
  if (row.id == null) {
    ElMessage.error('该等级规则缺少 ID，无法操作');
    return;
  }
  const next = row.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
  try {
    await api.request<LevelRule>(AdminEndpoints.growthMemberLevelStatus(row.id), 'POST', {
      status: next
    });
    ElMessage.success(next === 'ACTIVE' ? '已启用' : '已停用');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function batchSetStatus(next: 'ACTIVE' | 'INACTIVE') {
  const targets = crud.selectedRows.filter(
    (r): r is LevelRule & { id: number } =>
      String(r.status || '')
        .trim()
        .toUpperCase() !== next && r.id != null
  );
  if (!targets.length) {
    ElMessage.info(next === 'ACTIVE' ? '选中项均已启用' : '选中项均已停用');
    return;
  }
  const action = displayLabel('enable_status', next);
  try {
    await ElMessageBox.confirm(
      `确认批量${action}选中的 ${targets.length} 条等级规则？`,
      `批量${action}`,
      {
        type: 'warning'
      }
    );
  } catch {
    return;
  }
  // 此前串行 for+await：中途一条失败就抛错，后面的不再执行、已成功的也不报数。
  // 与其它批量页同口径 allSettled 报成功/失败数。
  batchLoading.value = next;
  const results = await Promise.allSettled(
    targets.map((row) =>
      api.request<LevelRule>(AdminEndpoints.growthMemberLevelStatus(row.id), 'POST', {
        status: next
      })
    )
  );
  batchLoading.value = '';
  const okCount = results.filter((r) => r.status === 'fulfilled').length;
  const failCount = targets.length - okCount;
  if (failCount === 0) {
    ElMessage.success('已批量' + action + ' ' + okCount + ' 条');
    crud.clearSelection();
  } else {
    ElMessage.warning('批量' + action + '完成：成功 ' + okCount + ' 条，失败 ' + failCount + ' 条');
  }
  await crud.load();
}

/**
 * 🔴 入参<b>已经是元</b>（会员域 `min_spent`/`max_spent` 是 DECIMAL(12,2) 元，不是分），
 * 所以这里只加 ¥ 符号，**绝对不要再 ÷100**。
 * 名字刻意区别于全站那批「入参分」的 `yuan()`／`yuanText()`：
 * 那些换成这里、或这里被"统一"过去，都会静默 100 倍阈值。
 */
function yuanOfYuan(v?: number) {
  return v == null ? '暂无' : `¥${Number(v).toFixed(2)}`;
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
.form-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
</style>
