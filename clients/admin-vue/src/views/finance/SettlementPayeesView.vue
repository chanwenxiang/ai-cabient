<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Edit, Plus } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { SettlementPayeeEndpoints } from '@/api/settlement-payee-endpoints';
import { errorMessage } from '@/utils/error-message';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { isMaskedDisplayValue, maskPhoneDisplay } from '@/utils/phone-mask';
import type {
  SettlementPayee,
  SettlementPayeeAccount
} from '@/components/SettlementPayeePicker.vue';

const auth = useAuthStore();
const canEdit = computed(() => auth.hasPerm('ops:settlement:edit'));
const route = useRoute();
const category = ref('');
const status = ref('');
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
function resetFilters(): void {
  category.value = '';
  status.value = '';
  keyword.value = '';
  void crud.load({ resetPage: true });
}
const saving = ref(false);

const crud = useCrudTable<SettlementPayee>({
  rowKey: (row) => row.payeeId,
  sort: { prop: 'payeeId', mode: 'server', defaultDir: 'desc' },
  fetchPage: async (params) => {
    const query = new URLSearchParams();
    if (category.value) query.set('category', category.value);
    if (status.value) query.set('status', status.value);
    if (keyword.value.trim()) query.set('keyword', keyword.value.trim());
    query.set('page', String(params.page));
    query.set('size', String(params.size));
    if (params.sortDir) query.set('sortDir', params.sortDir);
    const r = await api.request<{ items: SettlementPayee[]; total: number }>(
      SettlementPayeeEndpoints.list(query),
      'GET'
    );
    return { items: r.items || [], total: r.total ?? 0 };
  },
  errorMessage: '收款方加载失败，请重试'
});

// 第三方收款方导出：列序对齐界面；默认账户压成一行「渠道 账号掩码」。
const csvOptions: CrudCsvOptions = {
  filePrefix: '第三方收款方',
  exportPerm: 'ops:finance:export',
  headers: [
    '账户编号',
    '收款方名称',
    '类型',
    '类别',
    '联系人',
    '联系电话',
    '默认账户',
    '状态',
    '备注'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.payeeId,
      r.payeeName || '',
      typeLabel(r.payeeType),
      categoryLabel(r.category),
      r.contactName || '',
      maskPhoneDisplay(r.contactPhone),
      (r.accounts || [])
        .filter((a: SettlementPayeeAccount) => a.isDefault && a.status === 'ACTIVE')
        .map((a: SettlementPayeeAccount) => `${channelLabel(a.channel)} ${a.accountNoMask}`)
        .join('; ') || '未配置默认账户',
      statusLabel(r.status),
      r.remark || ''
    ])
};

const payeeDialog = ref(false);
const accountDialog = ref(false);
const editingPayeeId = ref<number | null>(null);
const accountPayeeId = ref<number | null>(null);
const payeeForm = reactive({
  payeeType: 'COMPANY',
  category: 'SUPPLIER',
  payeeName: '',
  supplierId: '',
  siteContractId: null as number | null,
  deviceId: '',
  contactName: '',
  contactPhone: '',
  status: 'ACTIVE',
  remark: ''
});
const supplierOptions = ref<{ supplierId: string; supplierName: string }[]>([]);
const contractOptions = ref<{ contractId: number; siteName: string; deviceId: string }[]>([]);
const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const bindingLoading = ref(false);
const accountForm = reactive({
  channel: 'BANK',
  accountType: 'COMPANY',
  accountName: '',
  accountNo: '',
  bankName: '',
  bankProvince: '',
  bankCity: '',
  bankBranch: '',
  bankCode: '',
  asDefault: true
});

const categoryText: Record<string, string> = {
  SUPPLIER: '供应商',
  SITE: '点位/场地方',
  OPERATOR: '运营商',
  OTHER: '其他'
};
const typeText: Record<string, string> = { COMPANY: '对公', PERSONAL: '对私' };
const channelText: Record<string, string> = { ALIPAY: '支付宝', BANK: '银行卡' };
const statusText: Record<string, string> = { ACTIVE: '启用', DISABLED: '停用' };

function categoryLabel(value: string) {
  return categoryText[value] || value;
}
function typeLabel(value: string) {
  return typeText[value] || value;
}
function channelLabel(value: string) {
  return channelText[value] || value;
}
function statusLabel(value: string) {
  return statusText[value] || value;
}
function bindingLabel(row: SettlementPayee) {
  if (row.category === 'SUPPLIER') return row.supplierId ? `供应商 ${row.supplierId}` : '未绑定';
  if (row.category === 'SITE')
    return row.siteContractId != null ? `场地合同 ${row.siteContractId}` : '未绑定';
  if (row.category === 'OPERATOR') return row.deviceId ? `柜机 ${row.deviceId}` : '未绑定';
  return '—';
}

function rowActions(row: SettlementPayee): CrudRowAction[] {
  if (!canEdit.value) return [];
  const actions: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: Edit, perm: 'ops:settlement:edit' }
  ];
  // 已停用收款方后端拒绝新增账户，前端不展示注定失败的入口。
  if (row.status === 'ACTIVE') {
    actions.push({ key: 'account', label: '加账户', icon: Plus, perm: 'ops:settlement:edit' });
  }
  return actions;
}

function resetBinding() {
  payeeForm.supplierId = '';
  payeeForm.siteContractId = null;
  payeeForm.deviceId = '';
}

async function loadBindingOptions() {
  bindingLoading.value = true;
  try {
    const [suppliers, contracts, devices] = await Promise.all([
      api.request<{ items: { supplierId: string; supplierName: string }[] }>(
        AdminEndpoints.suppliersListAll,
        'GET'
      ),
      api.request<{ items: { contractId: number; siteName: string; deviceId: string }[] }>(
        AdminEndpoints.siteContractsList(new URLSearchParams({ page: '0', size: '200' })),
        'GET'
      ),
      api.request<
        | { deviceId: string; deviceName?: string }[]
        | { items: { deviceId: string; deviceName?: string }[] }
      >(AdminEndpoints.devicesOptions, 'GET')
    ]);
    supplierOptions.value = suppliers.items || [];
    contractOptions.value = contracts.items || [];
    deviceOptions.value = Array.isArray(devices) ? devices : devices.items || [];
  } catch {
    supplierOptions.value = [];
    contractOptions.value = [];
    deviceOptions.value = [];
    ElMessage.warning('主体参照加载失败，请检查供应商、合同或设备查看权限');
  } finally {
    bindingLoading.value = false;
  }
}

function openCreate() {
  editingPayeeId.value = null;
  Object.assign(payeeForm, {
    payeeType: 'COMPANY',
    category: 'SUPPLIER',
    payeeName: '',
    supplierId: '',
    siteContractId: null,
    deviceId: '',
    contactName: '',
    contactPhone: '',
    status: 'ACTIVE',
    remark: ''
  });
  payeeDialog.value = true;
  void loadBindingOptions();
}

function openEdit(row: SettlementPayee) {
  editingPayeeId.value = row.payeeId;
  Object.assign(payeeForm, {
    payeeType: row.payeeType,
    category: row.category,
    payeeName: row.payeeName,
    supplierId: row.supplierId || '',
    siteContractId: row.siteContractId ?? null,
    deviceId: row.deviceId || '',
    contactName: row.contactName || '',
    contactPhone: row.contactPhone || '',
    status: row.status,
    remark: row.remark || ''
  });
  payeeDialog.value = true;
  void loadBindingOptions();
}

function openAccount(row: SettlementPayee) {
  accountPayeeId.value = row.payeeId;
  Object.assign(accountForm, {
    channel: 'BANK',
    accountType: row.payeeType,
    accountName: row.payeeName,
    accountNo: '',
    bankName: '',
    bankProvince: '',
    bankCity: '',
    bankBranch: '',
    bankCode: '',
    asDefault: !row.accounts.some((item) => item.status === 'ACTIVE')
  });
  accountDialog.value = true;
}

async function savePayee() {
  // 后端若回掩码联系电话，禁止把掩码写回覆盖原号码：须重填完整号码（或清空）再保存。
  if (isMaskedDisplayValue(payeeForm.contactPhone)) {
    return ElMessage.warning('联系电话为脱敏值，请重新填写完整号码（或清空）后再保存');
  }
  if (!payeeForm.payeeName.trim()) return ElMessage.warning('请填写收款方名称');
  if (payeeForm.category === 'SUPPLIER' && !payeeForm.supplierId) {
    return ElMessage.warning('请选择绑定的供应商');
  }
  if (payeeForm.category === 'SITE' && payeeForm.siteContractId == null) {
    return ElMessage.warning('请选择绑定的场地合同');
  }
  if (payeeForm.category === 'OPERATOR' && !payeeForm.deviceId) {
    return ElMessage.warning('请选择绑定的柜机');
  }
  saving.value = true;
  try {
    const endpoint = editingPayeeId.value
      ? SettlementPayeeEndpoints.detail(editingPayeeId.value)
      : SettlementPayeeEndpoints.list();
    await api.request(endpoint, editingPayeeId.value ? 'PUT' : 'POST', {
      ...payeeForm,
      payeeName: payeeForm.payeeName.trim(),
      supplierId: payeeForm.category === 'SUPPLIER' ? payeeForm.supplierId : null,
      siteContractId: payeeForm.category === 'SITE' ? payeeForm.siteContractId : null,
      deviceId: payeeForm.category === 'OPERATOR' ? payeeForm.deviceId : null,
      contactName: payeeForm.contactName.trim() || null,
      contactPhone: payeeForm.contactPhone.trim() || null,
      remark: payeeForm.remark.trim() || null
    });
    ElMessage.success(editingPayeeId.value ? '收款方已更新' : '收款方已创建');
    payeeDialog.value = false;
    await crud.load();
  } catch (error) {
    ElMessage.error(errorMessage(error, '保存收款方失败'));
  } finally {
    saving.value = false;
  }
}

async function saveAccount() {
  if (!accountPayeeId.value) return;
  if (!accountForm.accountName.trim() || !accountForm.accountNo.trim()) {
    return ElMessage.warning('请填写户名与账号');
  }
  if (accountForm.channel === 'BANK' && !accountForm.bankName.trim()) {
    return ElMessage.warning('银行卡账户请填写开户行');
  }
  if (accountForm.asDefault) {
    try {
      await ElMessageBox.confirm(
        '该账户保存后将成为默认收款账户，此后该收款方的打款将打到该账户。确认继续？',
        '设为默认账户',
        { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '返回修改' }
      );
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(SettlementPayeeEndpoints.accounts(accountPayeeId.value), 'POST', {
      payeeId: accountPayeeId.value,
      ...accountForm,
      accountName: accountForm.accountName.trim(),
      accountNo: accountForm.accountNo.trim(),
      bankName: accountForm.bankName.trim() || null,
      bankProvince: accountForm.bankProvince.trim() || null,
      bankCity: accountForm.bankCity.trim() || null,
      bankBranch: accountForm.bankBranch.trim() || null,
      bankCode: accountForm.bankCode.trim() || null
    });
    ElMessage.success('收款账户已保存，账号仅显示掩码');
    accountDialog.value = false;
    await crud.load();
  } catch (error) {
    ElMessage.error(errorMessage(error, '保存收款账户失败'));
  } finally {
    saving.value = false;
  }
}

async function onRowAction(payload: { key: string; row: SettlementPayee }) {
  if (payload.key === 'edit') return openEdit(payload.row);
  if (payload.key === 'account') return openAccount(payload.row);
}

async function setDefault(row: SettlementPayee, account: SettlementPayeeAccount) {
  try {
    // §12 #96：「设默认」决定「钱打到哪个账户」，可它单击即生效，而同页「停用」反而有确认——
    // 改收款账户比停用一个账户更不可逆（错打出去的钱要靠人工追回），必须二次确认。
    await ElMessageBox.confirm(
      `确认把「${row.payeeName}（${row.payeeId}）」的默认收款账户改为 ${channelLabel(account.channel)} · ${account.accountNoMask}？此后该收款方的分账/账单打款将默认打到该账户（已提交的在途打款不受影响）。`,
      '设默认收款账户',
      { type: 'warning', confirmButtonText: '确认设置', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  if (saving.value) return;
  saving.value = true;
  try {
    await api.request(
      SettlementPayeeEndpoints.accountDefault(row.payeeId, account.accountId),
      'POST'
    );
    ElMessage.success('已设为默认账户');
    await crud.load();
  } catch (error) {
    ElMessage.error(errorMessage(error, '设置默认账户失败'));
  } finally {
    saving.value = false;
  }
}

async function disableAccount(row: SettlementPayee, account: SettlementPayeeAccount) {
  try {
    await ElMessageBox.confirm(
      account.isDefault
        ? `确认停用默认账户 ${account.accountNoMask}？停用后该收款方将无默认账户，付款会被拦截，须先设新默认账户。`
        : `确认停用账户 ${account.accountNoMask}？`,
      '停用账户',
      {
        type: 'warning',
        confirmButtonText: '确认停用',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await api.request(
      SettlementPayeeEndpoints.accountDisable(row.payeeId, account.accountId),
      'POST'
    );
    ElMessage.success('账户已停用');
    await crud.load();
  } catch (error) {
    ElMessage.error(errorMessage(error, '停用账户失败'));
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >第三方收款方<HelpTip
                content="用于供应商、点位和运营商线下付款登记；账号加密存储，页面只显示掩码。"
                aria-label="第三方收款方说明"
            /></span>
          </div>
        </div>
        <el-button v-hasPermi="['ops:settlement:edit']" type="primary" @click="openCreate"
          >新增收款方</el-button
        >
      </div>
    </template>

    <CrudTable
      :table="crud"
      row-key="payeeId"
      sort-field-label="账户编号"
      selectable
      :csv="csvOptions"
      :actions="rowActions"
      :empty-text="keyword.trim() ? '无匹配收款方，请调整关键词' : '暂无收款方'"
      @action="onRowAction"
    >
      <template #toolbar>
        <el-select v-model="category" clearable placeholder="类别" style="width: 150px">
          <el-option :label="categoryLabel('SUPPLIER')" value="SUPPLIER" />
          <el-option :label="categoryLabel('SITE')" value="SITE" />
          <el-option :label="categoryLabel('OPERATOR')" value="OPERATOR" />
          <el-option :label="categoryLabel('OTHER')" value="OTHER" />
        </el-select>
        <el-select v-model="status" clearable placeholder="状态" style="width: 130px">
          <el-option :label="statusLabel('ACTIVE')" value="ACTIVE" />
          <el-option :label="statusLabel('DISABLED')" value="DISABLED" />
        </el-select>
        <el-input
          v-model="keyword"
          clearable
          placeholder="账户编号 / 名称 / 联系人 / 绑定主体编号"
          style="width: 300px"
          @keyup.enter="crud.load({ resetPage: true })"
          @clear="crud.load({ resetPage: true })"
        />
        <el-button type="primary" @click="crud.load({ resetPage: true })">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </template>
      <el-table-column prop="payeeId" label="账户编号" width="100" class-name="col-text" />
      <el-table-column prop="payeeName" label="收款方名称" min-width="160" class-name="col-text" />
      <el-table-column label="类型" width="90" class-name="col-status">
        <template #default="{ row }">{{ typeLabel(row.payeeType) }}</template>
      </el-table-column>
      <el-table-column label="类别" width="130" class-name="col-status">
        <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
      </el-table-column>
      <el-table-column label="绑定主体" min-width="150" class-name="col-text">
        <template #default="{ row }">{{ bindingLabel(row) }}</template>
      </el-table-column>
      <el-table-column prop="contactName" label="联系人" width="110" class-name="col-text" />
      <el-table-column label="联系电话" width="130" class-name="col-text">
        <template #default="{ row }">{{ maskPhoneDisplay(row.contactPhone) || '暂无' }}</template>
      </el-table-column>
      <el-table-column label="默认账户" min-width="220" class-name="col-text">
        <template #default="{ row }">
          <template v-if="row.accounts?.length">
            <div v-for="account in row.accounts" :key="account.accountId" class="account-line">
              <span>{{ channelLabel(account.channel) }} · {{ account.accountNoMask }}</span>
              <el-tag v-if="account.status !== 'ACTIVE'" size="small" type="info">{{
                statusLabel(account.status)
              }}</el-tag>
              <el-tag v-else-if="account.isDefault" size="small" type="success">默认</el-tag>
              <el-button
                v-if="
                  canEdit &&
                  row.status === 'ACTIVE' &&
                  account.status === 'ACTIVE' &&
                  !account.isDefault
                "
                link
                type="primary"
                :disabled="saving"
                @click="setDefault(row, account)"
                >设默认</el-button
              >
              <el-button
                v-if="canEdit && account.status === 'ACTIVE'"
                link
                type="danger"
                :disabled="saving"
                @click="disableAccount(row, account)"
                >停用</el-button
              >
            </div>
          </template>
          <span v-else class="muted">未配置账户</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90" class-name="col-status">
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
            {{ statusLabel(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="160" class-name="col-text" />
    </CrudTable>
  </el-card>

  <el-dialog
    v-model="payeeDialog"
    :title="editingPayeeId ? '编辑收款方' : '新增收款方'"
    width="560px"
  >
    <el-form label-width="110px">
      <el-form-item label="收款方类型" required>
        <el-radio-group v-model="payeeForm.payeeType">
          <el-radio value="COMPANY">{{ typeLabel('COMPANY') }}</el-radio>
          <el-radio value="PERSONAL">{{ typeLabel('PERSONAL') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="类别" required>
        <el-select v-model="payeeForm.category" style="width: 100%" @change="resetBinding">
          <el-option :label="categoryLabel('SUPPLIER')" value="SUPPLIER" />
          <el-option :label="categoryLabel('SITE')" value="SITE" />
          <el-option :label="categoryLabel('OPERATOR')" value="OPERATOR" />
          <el-option :label="categoryLabel('OTHER')" value="OTHER" />
        </el-select>
      </el-form-item>
      <el-form-item label="收款方名称" required>
        <el-input v-model="payeeForm.payeeName" maxlength="128" />
      </el-form-item>
      <el-form-item v-if="payeeForm.category === 'SUPPLIER'" label="绑定供应商" required>
        <el-select
          v-model="payeeForm.supplierId"
          :loading="bindingLoading"
          filterable
          style="width: 100%"
        >
          <el-option
            v-for="item in supplierOptions"
            :key="item.supplierId"
            :label="`${item.supplierName}（${item.supplierId}）`"
            :value="item.supplierId"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="payeeForm.category === 'SITE'" label="绑定场地合同" required>
        <el-select
          v-model="payeeForm.siteContractId"
          :loading="bindingLoading"
          filterable
          style="width: 100%"
        >
          <el-option
            v-for="item in contractOptions"
            :key="item.contractId"
            :label="`${item.siteName}（合同 ${item.contractId}）`"
            :value="item.contractId"
          />
        </el-select>
      </el-form-item>
      <el-form-item v-if="payeeForm.category === 'OPERATOR'" label="绑定柜机" required>
        <el-select
          v-model="payeeForm.deviceId"
          :loading="bindingLoading"
          filterable
          style="width: 100%"
        >
          <el-option
            v-for="item in deviceOptions"
            :key="item.deviceId"
            :label="`${item.deviceName || item.deviceId}（${item.deviceId}）`"
            :value="item.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="联系人"
        ><el-input v-model="payeeForm.contactName" maxlength="64"
      /></el-form-item>
      <el-form-item label="联系电话"
        ><el-input v-model="payeeForm.contactPhone" maxlength="32"
      /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="payeeForm.status">
          <el-radio value="ACTIVE">{{ statusLabel('ACTIVE') }}</el-radio>
          <el-radio value="DISABLED">{{ statusLabel('DISABLED') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注"
        ><el-input v-model="payeeForm.remark" type="textarea" :rows="2" maxlength="500"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="payeeDialog = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="savePayee">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="accountDialog" title="新增收款账户" width="620px">
    <el-form label-width="110px">
      <el-form-item label="通道" required>
        <el-select v-model="accountForm.channel" style="width: 100%">
          <el-option :label="channelLabel('ALIPAY')" value="ALIPAY" />
          <el-option :label="channelLabel('BANK')" value="BANK" />
        </el-select>
      </el-form-item>
      <el-form-item label="账户类型" required>
        <el-radio-group v-model="accountForm.accountType">
          <el-radio value="COMPANY">{{ typeLabel('COMPANY') }}</el-radio>
          <el-radio value="PERSONAL">{{ typeLabel('PERSONAL') }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="户名" required
        ><el-input v-model="accountForm.accountName" maxlength="128"
      /></el-form-item>
      <el-form-item label="账号" required>
        <el-input
          v-model="accountForm.accountNo"
          :placeholder="accountForm.channel === 'BANK' ? '银行卡号' : '支付宝账号/UID'"
          maxlength="128"
        />
      </el-form-item>
      <template v-if="accountForm.channel === 'BANK'">
        <el-form-item label="开户行" required
          ><el-input v-model="accountForm.bankName" maxlength="128"
        /></el-form-item>
        <el-form-item label="省"
          ><el-input v-model="accountForm.bankProvince" maxlength="64"
        /></el-form-item>
        <el-form-item label="市"
          ><el-input v-model="accountForm.bankCity" maxlength="64"
        /></el-form-item>
        <el-form-item label="支行"
          ><el-input v-model="accountForm.bankBranch" maxlength="128"
        /></el-form-item>
        <el-form-item label="联行号"
          ><el-input v-model="accountForm.bankCode" maxlength="32" placeholder="12 位数字，可空"
        /></el-form-item>
      </template>
      <el-form-item>
        <el-checkbox v-model="accountForm.asDefault">设为默认账户</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="accountDialog = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="saveAccount">保存账户</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.account-line {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-1);
}
.muted {
  color: var(--layout-muted);
}
</style>
