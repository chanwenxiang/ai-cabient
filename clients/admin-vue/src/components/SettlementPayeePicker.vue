<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { api } from '@/api/client';
import { SettlementPayeeEndpoints } from '@/api/settlement-payee-endpoints';

export interface SettlementPayeeAccount {
  accountId: number;
  payeeId: number;
  channel: 'ALIPAY' | 'BANK';
  accountType: 'COMPANY' | 'PERSONAL';
  accountName: string;
  accountNoMask: string;
  bankName?: string | null;
  bankBranch?: string | null;
  isDefault?: boolean;
  status: string;
}

export interface SettlementPayee {
  payeeId: number;
  payeeType: 'COMPANY' | 'PERSONAL';
  payeeName: string;
  category: string;
  supplierId?: string | null;
  siteContractId?: number | null;
  deviceId?: string | null;
  contactName?: string | null;
  contactPhone?: string | null;
  status: string;
  remark?: string | null;
  accounts: SettlementPayeeAccount[];
}

const props = withDefaults(
  defineProps<{
    modelValue: { payeeId: number | null; payeeAccountId: number | null };
    categories: string[];
    supplierId?: string | null;
    siteContractId?: number | null;
    deviceId?: string | null;
    disabled?: boolean;
  }>(),
  { disabled: false }
);

const emit = defineEmits<{
  'update:modelValue': [value: { payeeId: number | null; payeeAccountId: number | null }];
}>();

const loading = ref(false);
const payees = ref<SettlementPayee[]>([]);
const selectedPayeeId = computed(() => props.modelValue.payeeId);
const selectedAccountId = computed(() => props.modelValue.payeeAccountId);
const selectedPayee = computed(() =>
  payees.value.find((item) => item.payeeId === selectedPayeeId.value)
);
const activeAccounts = computed(() =>
  (selectedPayee.value?.accounts || []).filter((item) => item.status === 'ACTIVE')
);

function accountLabel(account: SettlementPayeeAccount) {
  const channel = account.channel === 'ALIPAY' ? '支付宝' : '银行卡';
  const bank = account.bankName ? ` · ${account.bankName}` : '';
  return `${channel} · ${account.accountNoMask}${bank}${account.isDefault ? ' · 默认' : ''}`;
}

function matchesSubject(payee: SettlementPayee) {
  if (props.supplierId != null) {
    return payee.category === 'SUPPLIER' && payee.supplierId === props.supplierId;
  }
  if (props.siteContractId != null) {
    return payee.category === 'SITE' && payee.siteContractId === props.siteContractId;
  }
  if (props.deviceId != null) {
    return payee.category === 'OPERATOR' || payee.category === 'SITE';
  }
  return props.categories.includes(payee.category);
}

async function load() {
  loading.value = true;
  try {
    const query = new URLSearchParams({ status: 'ACTIVE' });
    if (props.supplierId) query.set('supplierId', props.supplierId);
    if (props.siteContractId != null) query.set('siteContractId', String(props.siteContractId));
    if (props.deviceId) query.set('deviceId', props.deviceId);
    payees.value = (
      await api.request<SettlementPayee[]>(SettlementPayeeEndpoints.list(query), 'GET')
    ).filter((item) => props.categories.includes(item.category) && matchesSubject(item));
    const current = props.modelValue;
    if (current.payeeId && !payees.value.some((item) => item.payeeId === current.payeeId)) {
      emit('update:modelValue', { payeeId: null, payeeAccountId: null });
    }
  } catch {
    payees.value = [];
  } finally {
    loading.value = false;
  }
}

function onPayeeChange(value: number | null) {
  const payee = payees.value.find((item) => item.payeeId === value);
  const defaultAccount =
    payee?.accounts.find((item) => item.status === 'ACTIVE' && item.isDefault) ||
    payee?.accounts.find((item) => item.status === 'ACTIVE');
  emit('update:modelValue', {
    payeeId: value,
    payeeAccountId: defaultAccount?.accountId || null
  });
}

function onAccountChange(value: number | null) {
  emit('update:modelValue', {
    payeeId: props.modelValue.payeeId,
    payeeAccountId: value
  });
}

watch(
  () =>
    [props.categories.join(','), props.supplierId, props.siteContractId, props.deviceId].join('|'),
  load,
  { immediate: true }
);
</script>

<template>
  <div class="payee-picker">
    <el-form-item label="收款方" required>
      <el-select
        :model-value="selectedPayeeId"
        :loading="loading"
        :disabled="disabled"
        filterable
        placeholder="请选择收款方"
        style="width: 100%"
        @update:model-value="onPayeeChange"
      >
        <el-option
          v-for="payee in payees"
          :key="payee.payeeId"
          :label="`${payee.payeeName}（${payee.category}）`"
          :value="payee.payeeId"
        />
      </el-select>
    </el-form-item>
    <el-form-item label="收款账户" required>
      <el-select
        :model-value="selectedAccountId"
        :disabled="disabled || !selectedPayee"
        filterable
        placeholder="请选择收款账户"
        style="width: 100%"
        @update:model-value="onAccountChange"
      >
        <el-option
          v-for="account in activeAccounts"
          :key="account.accountId"
          :label="accountLabel(account)"
          :value="account.accountId"
        />
      </el-select>
    </el-form-item>
  </div>
</template>
