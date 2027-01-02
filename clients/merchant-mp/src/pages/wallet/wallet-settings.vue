<template>
  <view class="page">
    <app-nav-bar title="提现设置" home-url="/pages/wallet/wallet" />
    <view class="page-body">
      <view class="intro">
        <text class="intro-title">收款账户与渠道余额</text>
        <text class="intro-desc">管理提现收款账户与默认账户；查看共享可提现池与各渠道在途提现</text>
      </view>

      <!-- 渠道余额拆分（共享池 + 各渠道在途） -->
      <view class="card">
        <text class="card-title">渠道余额拆分</text>
        <view class="shared-pool-row">
          <text class="field-label">全店可提现余额（共享池）</text>
          <text class="money-strong">{{ fmtMoney(sharedAvailableCents) }}</text>
        </view>
        <view v-if="channelSummaries.length" class="channel-list">
          <view v-for="item in channelSummaries" :key="item.label" class="channel-item">
            <view class="channel-head">
              <text class="channel-name">{{ item.label }}</text>
              <text class="hint-inline">{{ item.activeAccountCount }} 个生效账户</text>
            </view>
            <view class="kv-row">
              <text class="hint-inline">本渠道在途提现</text>
              <text class="money-inline">{{ fmtMoney(item.inTransitCents) }}</text>
            </view>
            <view class="kv-row">
              <text class="hint-inline">默认账户</text>
              <text class="hint-inline">{{
                item.defaultMask ? `尾号 ${payoutAccountMaskTail(item.defaultMask)}` : '未设置'
              }}</text>
            </view>
          </view>
        </view>
        <text v-else class="hint">暂未配置可用收款渠道，添加收款账户后按渠道展示在途金额</text>
        <text class="hint"
          >可提现余额为全店共享资金池，不按渠道分账；各渠道在途金额之和不等于可提现余额，不可相加重复计</text
        >
      </view>

      <!-- 商户选择（多绑定商户时） -->
      <view v-if="merchantOptions.length > 1" class="card">
        <picker
          mode="selector"
          :range="merchantOptions"
          range-key="name"
          :disabled="busy"
          @change="onMerchantPick"
        >
          <view class="picker-box">
            <text class="field-label">当前商户</text>
            <text class="field-value">{{ currentMerchantName }}</text>
          </view>
        </picker>
      </view>

      <!-- 收款账户列表 -->
      <view class="card">
        <view class="section-head">
          <text class="card-title">收款账户（仅显示掩码）</text>
          <app-button
            v-if="canWrite"
            variant="outline"
            label="新增账户"
            :disabled="busy"
            aria-label="新增收款账户"
            @click="startAdd"
          />
        </view>
        <text v-if="!canWrite" class="hint"
          >仅商户管理员可新增、修改、设默认或删除收款账户；当前仅展示列表</text
        >
        <list-skeleton v-if="loading && !accounts.length" :rows="3" label="收款账户" />
        <empty-state v-else-if="!accounts.length" compact title="暂无收款账户" />
        <view v-for="item in accounts" :key="item.accountId" class="account-item">
          <view class="account-main">
            <text class="account-title">{{ item.accountName }} · {{ item.accountNoMask }}</text>
            <text class="hint">{{ payoutAccountLabel(item) }}</text>
          </view>
          <view v-if="canWrite && isActive(item)" class="account-actions">
            <app-button variant="outline" label="编辑" :disabled="busy" @click="startEdit(item)" />
            <app-button
              v-if="!item.isDefault"
              variant="outline"
              label="设默认"
              :disabled="busy"
              @click="onSetDefault(item)"
            />
            <app-button variant="outline" label="删除" :disabled="busy" @click="onDisable(item)" />
          </view>
        </view>
        <text v-if="loadFailed" class="hint">加载失败，请下拉刷新或点击重试</text>
        <app-button
          v-if="loadFailed"
          variant="outline"
          block
          label="重新加载"
          :loading="loading"
          :disabled="busy || loading"
          @click="loadAll"
        />
      </view>

      <!-- 新增 / 编辑内联表单 -->
      <view v-if="formVisible && canWrite" class="card">
        <text class="card-title">{{
          editingAccountId == null ? '新增收款账户' : '编辑收款账户'
        }}</text>
        <view class="field">
          <text class="field-label">账户类型</text>
          <view class="picker-box"
            ><text class="field-value">对私个人账户（须与实名一致）</text></view
          >
        </view>
        <view class="field">
          <text class="field-label">收款渠道</text>
          <picker
            mode="selector"
            :range="channelLabels"
            :value="formChannelIndex"
            :disabled="busy"
            @change="onChannelChange"
          >
            <view class="picker-box">
              <text class="field-value">{{ channelLabels[formChannelIndex] }}</text>
            </view>
          </picker>
        </view>
        <view class="field">
          <text class="field-label">收款户名</text>
          <input
            v-model="formName"
            class="text-input"
            maxlength="128"
            :disabled="busy"
            placeholder="与收款账户实名一致的姓名"
          />
        </view>
        <view class="field">
          <text class="field-label">收款账号</text>
          <input
            v-model="formNo"
            class="text-input"
            maxlength="128"
            :disabled="busy"
            :placeholder="
              editingAccountId == null ? '微信 openid 或支付宝 UID/OpenID' : '留空则不修改原账号'
            "
          />
        </view>
        <text v-if="editingAccountId != null" class="hint"
          >更换渠道时须重新填写账号；账号仅用于提现打款，不在页面回显明文</text
        >
        <view v-if="editingAccountId == null" class="switch-row">
          <text class="field-label">设为默认账户</text>
          <switch :checked="formAsDefault" :disabled="busy" @change="onDefaultSwitch" />
        </view>
        <view class="form-actions">
          <app-button
            variant="outline"
            label="取消"
            :disabled="busy"
            @click="formVisible = false"
          />
          <app-button
            variant="primary"
            label="保存"
            :loading="busy"
            :disabled="busy"
            @click="saveForm"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { showConfirm, showError, showLongError, showSuccess } from '@/utils/notify';
import { secureRandomToken } from '@/utils/secure-id';
import {
  buildPayoutRequestNo,
  channelBalanceSummary,
  payoutAccountLabel,
  payoutAccountMaskTail,
  validatePayoutAccountName,
  validatePayoutAccountNo,
  type PayoutAccountItem,
  type PayoutChannelBalanceItem
} from '@/utils/payout-account-settings';

const CHANNEL_CODES = ['WECHAT', 'ALIPAY'] as const;
const CHANNEL_LABELS = ['微信', '支付宝'] as const;

const { me, meFromServer } = useMerchantMe();
const accounts = ref<PayoutAccountItem[]>([]);
const overview = ref<Record<string, unknown> | null>(null);
const loading = ref(false);
const loadFailed = ref(false);
/** 写操作门闩：全程置位（防连点/多入口并发），不随弹窗提前释放 */
const busy = ref(false);
// 确认弹窗打开期间为 true：与 busy 一起作为切商户/写操作的门闩（P1 审查修复）
const confirmPending = ref(false);

const merchantId = ref('');
const merchantOptions = computed(() =>
  (me.value?.merchants || []).map((m) => ({
    id: String(m.merchantId || ''),
    name: String(m.merchantName || m.merchantId || '')
  }))
);
const currentMerchantName = computed(() => {
  const hit = merchantOptions.value.find((o) => o.id === merchantId.value);
  return hit ? hit.name : merchantId.value || '默认绑定商户';
});

const canWrite = computed(
  () => meFromServer.value && !!me.value && hasPerm(me.value, 'merchant:wallet:payout-account')
);

const sharedAvailableCents = computed(() => {
  const v = overview.value?.availableCents;
  return typeof v === 'number' && Number.isFinite(v) ? Math.max(0, Math.trunc(v)) : 0;
});
const channelSummaries = computed(() => {
  const raw = overview.value?.channelBalances;
  const list = Array.isArray(raw) ? (raw as PayoutChannelBalanceItem[]) : [];
  return list.map(channelBalanceSummary).map((s) => ({ ...s, label: `${s.label}收款` }));
});

const formVisible = ref(false);
const editingAccountId = ref<number | null>(null);
const formChannelIndex = ref(0);
const channelLabels = [...CHANNEL_LABELS];
const formName = ref('');
const formNo = ref('');
const formAsDefault = ref(true);
const formVersion = ref<number>(0);
/** 新增幂等请求号：打开新增表单时生成一次，失败重试原样复用；成功后重新生成 */
const createRequestNo = ref('');

function isActive(item: PayoutAccountItem): boolean {
  return String(item.status || 'ACTIVE').toUpperCase() === 'ACTIVE';
}

onLoad((query) => {
  const q = query as Record<string, string | undefined> | undefined;
  if (q?.merchantId) merchantId.value = String(q.merchantId);
});

onShow(() => {
  // onLoad 先写 merchantId，首次 onShow 与后续返回本页统一走这里
  void loadAll();
});

onPullDownRefresh(() => {
  void loadAll().finally(() => {
    uni.stopPullDownRefresh();
  });
});

let loadSeq = 0;

async function loadAll(): Promise<void> {
  const seq = ++loadSeq;
  const targetMid = merchantId.value || undefined;
  loading.value = true;
  try {
    const [list, wallet] = await Promise.all([
      merchantApi.walletPayoutAccounts(targetMid),
      merchantApi.wallet(targetMid).catch(() => null)
    ]);
    // 仅最新一次加载落地：切商户后迟到的旧商户响应直接丢弃，杜绝跨商户写穿
    if (seq !== loadSeq) return;
    accounts.value = Array.isArray(list) ? list : [];
    overview.value = (wallet as unknown as Record<string, unknown> | null) ?? null;
    loadFailed.value = false;
  } catch (e) {
    if (seq !== loadSeq) return;
    loadFailed.value = true;
    showLongError(e, '收款账户加载失败，请下拉刷新重试');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function onMerchantPick(e: { detail?: { value?: string | number } }) {
  // 🔴 P1 审查修复：确认弹窗（confirmPending）与执行中（busy）期间一律禁止切换商户——
  //    弹窗确认的是旧商户的账户操作，此时切走会让操作落在错误主体或读串上下文。
  if (busy.value || confirmPending.value) return;
  const next = merchantOptions.value[Number(e.detail?.value)]?.id || '';
  if (!next || next === merchantId.value) return;
  merchantId.value = next;
  // 切换立即清空受保护数据 ref + 表单，并触发新 loadAll（递增 loadSeq 作废在途旧请求）
  accounts.value = [];
  overview.value = null;
  formVisible.value = false;
  loadFailed.value = false;
  void loadAll();
}

function onChannelChange(e: { detail?: { value?: string | number } }) {
  const idx = Number(e.detail?.value ?? 0);
  if (idx === formChannelIndex.value) return;
  formChannelIndex.value = Number.isFinite(idx) && idx >= 0 && idx < CHANNEL_CODES.length ? idx : 0;
  // 🔴 P1 审查修复：切换收款渠道必须清空已填账号强制重填——账号密文 AAD 绑定渠道，
  //    旧渠道输入的账号对渠道无效；accountType（个人收款账户）保持不变。
  formNo.value = '';
}

/**
 * 🔴 P1 审查修复：确认弹窗期间置位 confirmPending（配合 onMerchantPick 的门闩），
 * 防止弹窗打开时切换商户/重复触发写操作。
 */
async function withConfirm(opts: Parameters<typeof showConfirm>[0]): Promise<boolean> {
  confirmPending.value = true;
  try {
    return await showConfirm(opts);
  } finally {
    confirmPending.value = false;
  }
}

function onDefaultSwitch(e: unknown) {
  const detail = (e as { detail?: { value?: boolean } } | null)?.detail;
  formAsDefault.value = Boolean(detail?.value);
}

function startAdd() {
  if (!canWrite.value) {
    showError('仅商户管理员可管理');
    return;
  }
  editingAccountId.value = null;
  formChannelIndex.value = 0;
  formName.value = '';
  formNo.value = '';
  formAsDefault.value = true;
  formVersion.value = 0;
  createRequestNo.value = buildPayoutRequestNo('PA', secureRandomToken(12));
  formVisible.value = true;
}

function startEdit(item: PayoutAccountItem) {
  if (!canWrite.value || !isActive(item)) return;
  editingAccountId.value = item.accountId;
  const idx = CHANNEL_CODES.indexOf(
    String(item.channel || '').toUpperCase() as (typeof CHANNEL_CODES)[number]
  );
  formChannelIndex.value = idx >= 0 ? idx : 0;
  formName.value = item.accountName || '';
  formNo.value = '';
  formAsDefault.value = Boolean(item.isDefault);
  formVersion.value = item.version ?? 0;
  formVisible.value = true;
}

async function saveForm() {
  if (busy.value) return;
  if (!canWrite.value) {
    showError('仅商户管理员可管理');
    return;
  }
  const name = formName.value.trim();
  const no = formNo.value.trim();
  const channel = CHANNEL_CODES[formChannelIndex.value] || 'WECHAT';
  const nameErr = validatePayoutAccountName(name);
  if (nameErr) {
    showError(nameErr);
    return;
  }
  if (editingAccountId.value == null || no) {
    const noErr = validatePayoutAccountNo(channel, no);
    if (noErr) {
      showError(noErr);
      return;
    }
  }
  // 🔴 P1 审查修复：保存（新增/编辑）是资金敏感写操作，与其他操作同规格二次确认；
  //    编辑场景额外明示账号/户名变更对在途提现的影响（服务端在途守卫会拦截在途账户改字段）。
  const editing = editingAccountId.value != null;
  const confirmOk = await withConfirm({
    title: editing ? '确认修改收款账户' : '确认新增收款账户',
    content: editing
      ? `确认保存对「${accounts.value.find((a) => a.accountId === editingAccountId.value)?.accountNoMask || '该账户'}」的修改？若该账户有在途提现，服务端将拒绝修改；换渠道须重新填写收款账号。`
      : `确认新增${channel === 'ALIPAY' ? '支付宝' : '微信'}收款账户「${name}」并${formAsDefault.value ? '设为默认' : '不设默认'}？`,
    confirmText: editing ? '确认修改' : '确认新增'
  });
  if (!confirmOk) return;
  busy.value = true;
  try {
    if (editingAccountId.value == null) {
      if (!createRequestNo.value) {
        createRequestNo.value = buildPayoutRequestNo('PA', secureRandomToken(12));
      }
      await merchantApi.walletPayoutAccountCreate({
        merchantId: merchantId.value || undefined,
        accountType: 'PAYEE_TYPE_PERSONAL',
        channel,
        accountName: name,
        accountNo: no,
        asDefault: formAsDefault.value,
        clientRequestNo: createRequestNo.value
      });
      // 创建成功后才换新幂等号；失败保留原号供同参安全重试
      createRequestNo.value = buildPayoutRequestNo('PA', secureRandomToken(12));
      showSuccess('已新增收款账户');
    } else {
      await merchantApi.walletPayoutAccountUpdate(editingAccountId.value, {
        merchantId: merchantId.value || undefined,
        accountType: 'PAYEE_TYPE_PERSONAL',
        channel,
        accountName: name,
        accountNo: no || undefined,
        expectedVersion: formVersion.value
      });
      showSuccess('收款账户已更新');
    }
    formVisible.value = false;
    await loadAll();
  } catch (e) {
    showLongError(e, '保存失败，请核对账户状态后重试');
    await loadAll();
  } finally {
    busy.value = false;
  }
}

async function onSetDefault(item: PayoutAccountItem) {
  if (busy.value || !canWrite.value) return;
  const ok = await withConfirm({
    title: '设为默认账户',
    content: `确认将「${item.accountNoMask}」设为默认提现收款账户？只影响后续新提现，不改变已在途提现单。`,
    confirmText: '设为默认'
  });
  if (!ok) return;
  busy.value = true;
  try {
    await merchantApi.walletPayoutAccountSetDefault(item.accountId, {
      merchantId: merchantId.value || undefined,
      expectedVersion: item.version ?? undefined
    });
    showSuccess('已设为默认');
    await loadAll();
  } catch (e) {
    showLongError(e, '设置默认失败，请稍后重试');
  } finally {
    busy.value = false;
  }
}

async function onDisable(item: PayoutAccountItem) {
  if (busy.value || !canWrite.value) return;
  const ok = await withConfirm({
    title: '删除（停用）收款账户',
    content: `确认停用账户「${item.accountNoMask}」？停用后不再用于新提现，历史记录保留掩码快照；若该账户有在途提现，系统将拒绝停用。`,
    confirmText: '确认停用'
  });
  if (!ok) return;
  busy.value = true;
  try {
    await merchantApi.walletPayoutAccountDisable(item.accountId, {
      merchantId: merchantId.value || undefined,
      expectedVersion: item.version ?? undefined
    });
    showSuccess('已停用账户');
    await loadAll();
  } catch (e) {
    showLongError(e, '停用失败，请稍后重试');
  } finally {
    busy.value = false;
  }
}
</script>

<style scoped src="./wallet-settings.page.css"></style>
