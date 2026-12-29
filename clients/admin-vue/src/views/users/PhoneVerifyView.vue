<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">手机验证流水</span>
            <span class="hint">用户手机号验证审计，服务客诉与风控</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:phone-verify:edit']" type="primary" @click="openCreate"
            >登记验证</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词">
        <el-input
          v-model="keyword"
          clearable
          placeholder="记录ID / 用户ID / 商户编号或名称"
          style="width: 280px"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="手机号" class="filter-item-sm">
        <el-input
          v-model="phone"
          clearable
          maxlength="20"
          placeholder="完整号或脱敏号均可"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="渠道" class="filter-item-sm">
        <el-select v-model="channel" clearable placeholder="全部">
          <el-option
            v-for="item in dictOptions('verify_channel')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="logId"
          selectable
          :actions="rowActions"
          :action-width="140"
          actions-testid="phone-verify"
          :empty-text="
            keyword.trim() || phone.trim() ? '无匹配验证记录，请调整筛选' : '暂无验证记录'
          "
          sort-field-label="记录ID"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column
            prop="logId"
            label="记录ID"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="phone"
            label="手机号"
            width="140"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <!-- 展示层统一脱敏：接口已回掩码时幂等，接口若回原文也不明文上屏 -->
            <template #default="{ row }">{{ maskPhoneDisplay(row.phone) || '—' }}</template>
          </el-table-column>
          <el-table-column
            prop="userId"
            label="用户ID"
            width="120"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            prop="channel"
            label="渠道"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ dictLabel('verify_channel', row.channel) }}</template>
          </el-table-column>
          <el-table-column
            prop="merchantId"
            label="商户"
            min-width="160"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ merchantCell(row) }}</template>
          </el-table-column>
          <el-table-column
            label="验证时间"
            width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatVerifiedAt(row.verifiedAt) }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="dlg" :title="editingId ? '编辑手机验证' : '登记手机验证'" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="手机号" :required="!editingId">
          <el-input
            v-model="form.phone"
            maxlength="20"
            :placeholder="
              editingId ? `当前 ${editingMaskedPhone}，留空表示不修改` : '填写完整手机号'
            "
          />
        </el-form-item>
        <el-form-item label="用户ID">
          <el-input v-model="form.userId" maxlength="19" placeholder="可选，正整数" />
        </el-form-item>
        <el-form-item label="渠道">
          <el-select v-model="form.channel" style="width: 100%">
            <el-option
              v-for="item in dictOptions('verify_channel')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="商户编号">
          <el-input v-model="form.merchantId" maxlength="64" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue';
import { useRoute } from 'vue-router';
import { Delete, Edit } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictLabel, dictOptions } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { maskPhoneDisplay } from '@/utils/phone-mask';

// 列表/导出只示脱敏号；row.phone 理论上已是后端掩码，这里再过一层防接口回原文。
// 编辑时绝不把掩码预填进输入框当可编辑值（保存会覆盖库内原值），见 openEdit/save。

interface PhoneVerifyRow {
  logId: number;
  phone?: string;
  userId?: number | null;
  channel?: string;
  merchantId?: string | null;
  merchantName?: string | null;
  verifiedAt?: string;
}

const saving = ref(false);
const route = useRoute();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const phone = ref('');
const channel = ref(typeof route.query.channel === 'string' ? route.query.channel : '');
function resetFilters(): void {
  keyword.value = '';
  phone.value = '';
  channel.value = '';
  search();
}

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<PhoneVerifyRow>({
  rowKey: (r) => r.logId,
  fetchPage: (params) => {
    const q = new URLSearchParams({
      page: String(params.page),
      size: String(params.size)
    });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (phone.value.trim()) q.set('phone', phone.value.trim());
    const ch = (channel.value || '').trim();
    if (ch) q.set('channel', ch);
    return api.request<{ items: PhoneVerifyRow[]; total: number }>(
      AdminEndpoints.phoneVerifyLogsList(q),
      'GET'
    );
  },
  // 记录ID 本地排序：默认升序，方向由壳内「升/降序」按钮切换
  sort: { prop: 'logId', mode: 'local' }
});

// 导出移入 CrudTable 内建工具条；勾选行时仅导出选中（原 pickSelected 语义）
const csvOptions: CrudCsvOptions = {
  filePrefix: '手机验证流水',
  exportPerm: 'ops:phone-verify:export',
  headers: ['记录ID', '手机号', '用户ID', '渠道', '商户', '验证时间'],
  toRows: (rows) =>
    rows.map((row) => [
      row.logId,
      maskPhoneDisplay(row.phone),
      row.userId ?? '',
      dictLabel('verify_channel', row.channel),
      merchantCell(row),
      formatVerifiedAt(row.verifiedAt)
    ])
};

function rowActions(_row: PhoneVerifyRow): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: Edit, type: 'primary', perm: 'ops:phone-verify:edit' },
    // P3-76（2026-12-04）：删除走 ops:phone-verify:delete（后端 OpsGapFeaturesController:315），
    // 与编辑的 :edit 不是同一个权限码 —— 原实现漏了 perm ⇒ 无删除权限者仍能看到并点击，
    // 点了才拿 403，会被误读成「系统坏了」。
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:phone-verify:delete' }
  ];
}

function onAction({ key, row }: { key: string; row: PhoneVerifyRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') void removeRow(row);
}

const dlg = ref(false);
const editingId = ref<number | null>(null);
/** 编辑行当前脱敏号：仅作占位提示与「未改号」回传标记，不进输入框。 */
const editingMaskedPhone = ref('');
const form = reactive({ phone: '', userId: '', channel: 'SMS', merchantId: '' });

function merchantCell(row: PhoneVerifyRow) {
  if (!row.merchantId) return '—';
  return row.merchantName ? `${row.merchantName}（${row.merchantId}）` : row.merchantId;
}

function formatVerifiedAt(t: string) {
  return formatDateTimeMinute(t);
}

function search() {
  void crud.search();
}

function openCreate() {
  editingId.value = null;
  editingMaskedPhone.value = '';
  form.phone = '';
  form.userId = '';
  form.channel = 'SMS';
  form.merchantId = '';
  dlg.value = true;
}

function openEdit(row: PhoneVerifyRow) {
  editingId.value = row.logId;
  // 不预填掩码（更不预填原文）：输入框留空=不改号，占位符示当前脱敏号。
  editingMaskedPhone.value = maskPhoneDisplay(row.phone);
  form.phone = '';
  form.userId = row.userId == null ? '' : String(row.userId);
  form.channel = row.channel || 'SMS';
  form.merchantId = row.merchantId || '';
  dlg.value = true;
}

async function save() {
  if (saving.value) return;
  const typedPhone = form.phone
    .trim()
    .replace(/[\s-]/g, '')
    .replace(/^\+?86(?=1\d{10}$)/, '');
  if (typedPhone.includes('*')) {
    ElMessage.error('手机号不能是脱敏值，如需更换请填写完整手机号');
    return;
  }
  if (!editingId.value && !typedPhone) {
    ElMessage.error('请填写完整手机号');
    return;
  }
  if (typedPhone && !/^1\d{10}$/.test(typedPhone)) {
    ElMessage.error('手机号须为 11 位完整手机号');
    return;
  }
  const typedUserId = form.userId.trim();
  // 非数字原先 Number() 得 NaN，JSON 序列化成 null 静默清掉用户绑定
  if (typedUserId && !/^[1-9]\d*$/.test(typedUserId)) {
    ElMessage.error('用户ID须为正整数，或留空');
    return;
  }
  if (!form.channel) {
    ElMessage.error('请选择渠道');
    return;
  }
  saving.value = true;
  try {
    const body = {
      // 编辑留空 ⇒ 回传当前掩码作「未改号」标记，后端识别后保留库内原文，不覆盖。
      phone: typedPhone || editingMaskedPhone.value,
      userId: typedUserId ? Number(typedUserId) : null,
      channel: form.channel,
      merchantId: form.merchantId.trim() || null
    };
    if (editingId.value) {
      await api.request(AdminEndpoints.phoneVerifyLog(editingId.value), 'PUT', body);
      ElMessage.success('已更新');
    } else {
      await api.request(AdminEndpoints.phoneVerifyLogs, 'POST', body);
      ElMessage.success('已登记');
    }
    dlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeRow(row: PhoneVerifyRow) {
  try {
    await ElMessageBox.confirm(`确认删除验证记录 ${row.logId}？`, '删除记录', {
      type: 'warning'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.phoneVerifyLog(row.logId), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}
</script>
