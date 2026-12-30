<template>
  <view class="page">
    <app-nav-bar title="自助服务" home-url="/pages/home/home" />
    <view class="page-body">
      <!-- 中危 68：全失败错误态不得因 loaded=true 消失 -->
      <error-state v-if="error" :title="error" @retry="load" />
      <view class="card">
        <text class="section">租赁押金</text>
        <error-state
          v-if="sectionErrors.deposits"
          compact
          :title="sectionErrors.deposits"
          @retry="load"
        />
        <empty-state v-else-if="loaded && !deposits.length" compact title="暂无押金记录" />
        <view v-for="d in deposits" :key="d.depositId" class="row">
          <view class="row-main">
            <text class="row-title">柜机 {{ d.deviceId }}</text>
            <text class="row-sub"
              >状态 {{ depositStatusLabel(d.status) }} · 押金 {{ money(d.amountCents) }} · 余额
              {{ money(d.balanceCents) }}</text
            >
            <text v-if="d.monthlyRefundCents" class="row-sub"
              >每月返还 {{ money(d.monthlyRefundCents) }}</text
            >
          </view>
          <app-button
            variant="ghost"
            :block="false"
            compact
            label="流水"
            @click="toggleDepositEvents(d.depositId)"
          />
          <view v-if="depositEvents[d.depositId]" class="events">
            <text v-if="!depositEvents[d.depositId].length" class="row-sub">暂无流水</text>
            <text v-for="e in depositEvents[d.depositId]" :key="e.eventId" class="row-sub">
              {{ formatDateTimeShort(e.createdAt || '') }} {{ e.eventType || '' }}
              {{ money(e.amountCents) }}{{ e.reason ? ` · ${e.reason}` : '' }}
            </text>
          </view>
        </view>
      </view>
      <view class="card">
        <text class="section">推广任务</text>
        <error-state
          v-if="sectionErrors.promo"
          compact
          :title="sectionErrors.promo"
          @retry="load"
        />
        <empty-state v-else-if="loaded && !promoTasks.length" compact title="暂无推广任务" />
        <view v-for="t in promoTasks" :key="t.taskId" class="row">
          <view class="row-main">
            <text class="row-title">{{ t.title }}</text>
            <text class="row-sub"
              >{{ promoStatusLabel(t.status) }} · 进度 {{ t.doneQty }}/{{ t.targetQty }} · 赏金
              {{ money(t.bountyCents) }}{{ t.dueDate ? ` · 截止 ${t.dueDate}` : '' }}</text
            >
          </view>
        </view>
      </view>
      <view class="card">
        <text class="section">调拨收货</text>
        <error-state
          v-if="sectionErrors.transfers"
          compact
          :title="sectionErrors.transfers"
          @retry="load"
        />
        <empty-state v-else-if="loaded && !transfers.length" compact title="暂无调入单" />
        <view v-for="t in transfers" :key="t.transferId" class="row-block">
          <text class="row-title"
            >{{ t.transferNo || t.transferId }} · {{ t.fromWarehouseId }} → {{ t.toWarehouseId }} ·
            {{ transferStatusLabel(t.status) }}</text
          >
          <view v-for="l in t.lines" :key="l.lineId" class="line-row">
            <text class="row-sub"
              >{{ l.skuId }}{{ l.batchNo ? ` · 批号 ${l.batchNo}` : '' }} · 发运 {{ l.quantity }} ·
              已收 {{ l.receivedQty }} · 在途 {{ l.inTransitQty }}</text
            >
            <view v-if="canReceive(t) && canInventoryWrite" class="qty-row">
              <text class="qty-label">实收</text>
              <input
                class="qty-input"
                type="number"
                :value="
                  String(receiveDraft[t.transferId]?.[l.lineId]?.receivedQty ?? l.inTransitQty)
                "
                @input="setDraft(t.transferId, l.lineId, 'receivedQty', $event)"
              />
              <text class="qty-label">损耗</text>
              <input
                class="qty-input"
                type="number"
                :value="String(receiveDraft[t.transferId]?.[l.lineId]?.lossQty ?? 0)"
                @input="setDraft(t.transferId, l.lineId, 'lossQty', $event)"
              />
              <text class="qty-label">退回</text>
              <input
                class="qty-input"
                type="number"
                :value="String(receiveDraft[t.transferId]?.[l.lineId]?.returnedQty ?? 0)"
                @input="setDraft(t.transferId, l.lineId, 'returnedQty', $event)"
              />
            </view>
          </view>
          <app-button
            v-if="canReceive(t) && canInventoryWrite"
            :loading="acting === `transfer-${t.transferId}`"
            label="确认收货（逐行登记）"
            @click="onReceive(t)"
          />
        </view>
      </view>
      <view class="card">
        <text class="section">报损 / 临期下架</text>
        <text class="hint">提交后走审批，责任方由运营认定；请如实填写数量与原因。</text>
        <input
          class="input"
          placeholder="柜机编号"
          :value="wo.deviceId"
          @input="wo.deviceId = eventInput($event)"
        />
        <input
          class="input"
          placeholder="商品 SKU"
          :value="wo.skuId"
          @input="wo.skuId = eventInput($event)"
        />
        <input
          class="input"
          type="number"
          placeholder="数量"
          :value="wo.quantity"
          @input="wo.quantity = eventInput($event)"
        />
        <input
          class="input"
          placeholder="批次号（选填）"
          :value="wo.batchNo"
          @input="wo.batchNo = eventInput($event)"
        />
        <view class="chip-row">
          <text
            v-for="r in WRITE_OFF_REASONS"
            :key="r.key"
            role="button"
            class="chip"
            :class="{ active: wo.reasonCode === r.key }"
            @click="wo.reasonCode = r.key"
            >{{ r.label }}</text
          >
        </view>
        <input
          class="input"
          maxlength="200"
          placeholder="说明（选填）"
          :value="wo.note"
          @input="wo.note = eventInput($event)"
        />
        <app-button
          v-if="canWriteOff"
          :loading="acting === 'write-off'"
          label="提交报损"
          @click="onWriteOff"
        />
        <text v-else class="hint">当前账号无报损提交权限，请联系管理员</text>
      </view>
      <view class="card">
        <text class="section">资质提交</text>
        <error-state v-if="sectionErrors.account" :title="sectionErrors.account" @retry="load" />
        <!-- 高危 2：多商户必须显式选目标商户，单商户也明示目标名，防资质/执照串商户 -->
        <picker
          v-if="merchants.length > 1"
          :range="merchantOptions"
          range-key="label"
          :value="selectedMerchantIndex"
          @change="onMerchantPick"
        >
          <view class="input picker-input">办理商户：{{ selectedMerchantLabel }}</view>
        </picker>
        <text v-else-if="selectedMerchant" class="hint">办理商户：{{ selectedMerchantLabel }}</text>
        <text class="hint">{{ qualificationHint }}</text>
        <input
          class="input"
          placeholder="法人姓名"
          :value="qual.legalPerson"
          @input="qual.legalPerson = eventInput($event)"
        />
        <image
          v-if="licensePreview"
          class="license-preview"
          :src="licensePreview"
          mode="aspectFit"
          @click="previewLicense"
        />
        <text v-else-if="qual.businessLicenseUrl" class="hint"
          >已上传营业执照照片，可重新上传更换。</text
        >
        <app-button
          v-if="canProfileEdit"
          variant="ghost"
          :loading="acting === 'license-upload'"
          :label="qual.businessLicenseUrl ? '重新上传营业执照照片' : '上传营业执照照片'"
          @click="onUploadLicense"
        />
        <app-button
          v-if="canProfileEdit"
          :loading="acting === 'qualification'"
          label="提交资质审核"
          @click="onQualification"
        />
        <text v-else class="hint">当前账号无资质提交权限，请联系管理员</text>
      </view>
      <view class="card">
        <text class="section">支付进件</text>
        <text v-if="selectedMerchant" class="hint">办理商户：{{ selectedMerchantLabel }}</text>
        <text class="hint">提交后由运营审核登记；渠道实际开通以运营确认为准。</text>
        <view class="chip-row">
          <text
            v-for="c in ONBOARD_CHANNELS"
            :key="c.key"
            role="button"
            class="chip"
            :class="{ active: onboard.channel === c.key }"
            @click="onboard.channel = c.key"
            >{{ c.label }}</text
          >
        </view>
        <input
          class="input"
          placeholder="渠道商户号（微信/支付宝必填）"
          :value="onboard.externalMchId"
          @input="onboard.externalMchId = eventInput($event)"
        />
        <input
          class="input"
          placeholder="备注（选填）"
          :value="onboard.note"
          @input="onboard.note = eventInput($event)"
        />
        <app-button
          v-if="canProfileEdit"
          :loading="acting === 'onboarding'"
          label="提交进件"
          @click="onOnboarding"
        />
        <text v-else class="hint">当前账号无进件提交权限，请联系管理员</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { formatDateTimeShort, fmtMoney } from '@aicabinet/shared-uni/format';
import { assertLocalImageSize } from '@aicabinet/shared-uni/upload-limits';
import {
  hasPerm,
  merchantApi,
  isMerchantLoggedIn,
  uploadBusinessLicenseFile,
  downloadBusinessLicenseFile,
  type MerchantAccountStatusRow,
  type MerchantLinePromoTask,
  type MerchantRentalDeposit,
  type MerchantRentalDepositEvent,
  type MerchantWarehouseTransfer
} from '@/utils/merchant-api';
import { showError, showSuccess, showLongError, showConfirm } from '@/utils/notify';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import { clearPendingSubmitAttempt, resolvePendingSubmitKey } from '@/utils/pending-idempotency';

const WRITE_OFF_REASONS = [
  { key: 'DAMAGED', label: '破损' },
  { key: 'EXPIRED', label: '过期/临期' }
] as const;
const ONBOARD_CHANNELS = [
  { key: 'WECHAT', label: '微信' },
  { key: 'ALIPAY', label: '支付宝' },
  { key: 'PAYSCORE', label: '支付分' }
] as const;

// 写操作权限与后端 MerchantSelfServiceController 注解逐项对齐：调拨收货=
// replenishment:request、报损=slots:edit、资质/进件/执照上传=profile:edit。
// me 未就绪时 hasPerm 恒 false，fail-closed。
const { me } = useMerchantMe();
const canInventoryWrite = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
const canWriteOff = computed(() => hasPerm(me.value, 'merchant:slots:edit'));
const canProfileEdit = computed(() => hasPerm(me.value, 'merchant:profile:edit'));
const loaded = ref(false);
const error = ref('');
/** 中危 68：四区块独立错误态，部分失败不得伪装空数据 */
const sectionErrors = reactive({ deposits: '', promo: '', transfers: '', account: '' });
const acting = ref('');
/** 高危 2：资质/执照/进件的目标商户（多商户显式选择，默认第一个） */
const selectedMerchantId = ref('');
let prefilledMerchantId = '';
/** 执照选图/上传在途门闩：选图 await 前同步置位，finally 复位，防连点叠开选图/重复上传。 */
const uploading = ref(false);
const deposits = ref<MerchantRentalDeposit[]>([]);
const depositEvents = reactive<Record<number, MerchantRentalDepositEvent[]>>({});
const promoTasks = ref<MerchantLinePromoTask[]>([]);
const transfers = ref<MerchantWarehouseTransfer[]>([]);
const merchants = ref<MerchantAccountStatusRow[]>([]);
const receiveDraft = reactive<
  Record<number, Record<number, { receivedQty: number; lossQty: number; returnedQty: number }>>
>({});
const wo = reactive({
  deviceId: '',
  skuId: '',
  quantity: '',
  batchNo: '',
  reasonCode: 'DAMAGED',
  note: ''
});
const qual = reactive({ legalPerson: '', businessLicenseUrl: '' });
const licensePreview = ref('');
const onboard = reactive({ channel: 'WECHAT', externalMchId: '', note: '' });
const qualificationHint = ref('提交后进入运营审核；已通过的资质如需变更请联系运营。');

const selectedMerchant = computed(
  () => merchants.value.find((m) => m.merchantId === selectedMerchantId.value) || null
);
const merchantOptions = computed(() =>
  merchants.value.map((m) => ({
    merchantId: m.merchantId,
    label: `${m.merchantName || '未命名商户'} · ${m.merchantId}`
  }))
);
const selectedMerchantIndex = computed(() =>
  Math.max(
    0,
    merchantOptions.value.findIndex((m) => m.merchantId === selectedMerchantId.value)
  )
);
const selectedMerchantLabel = computed(
  () =>
    merchantOptions.value.find((m) => m.merchantId === selectedMerchantId.value)?.label ||
    '请选择商户'
);

/** 按目标商户预填资质；force=切换商户时全量重置，防上一商户执照/法人串入。 */
function applyMerchantPrefill(merchant: MerchantAccountStatusRow | null, force: boolean) {
  if (!merchant) return;
  if (force || prefilledMerchantId !== merchant.merchantId) {
    qual.legalPerson = merchant.legalPerson || '';
    qual.businessLicenseUrl = merchant.businessLicenseUrl || '';
    licensePreview.value = '';
    onboard.externalMchId = '';
    onboard.note = '';
    prefilledMerchantId = merchant.merchantId;
  } else {
    if (!qual.legalPerson) qual.legalPerson = merchant.legalPerson || '';
    if (!qual.businessLicenseUrl) qual.businessLicenseUrl = merchant.businessLicenseUrl || '';
  }
  if (qual.businessLicenseUrl && !licensePreview.value) {
    const url = qual.businessLicenseUrl;
    void downloadBusinessLicenseFile(url).then((local) => {
      // 切换商户后迟到的下载不得把上一商户执照预览盖回来
      if (local && qual.businessLicenseUrl === url && !licensePreview.value) {
        licensePreview.value = local;
      }
    });
  }
  const qs = String(merchant.qualificationStatus || '').toUpperCase();
  qualificationHint.value =
    qs === 'APPROVED'
      ? '资质已通过；如需变更请联系运营（自助提交会被拒绝）。'
      : qs === 'REJECTED'
        ? `资质已驳回${merchant.qualificationRejectReason ? `：${merchant.qualificationRejectReason}` : ''}，修正后可重新提交。`
        : '提交后进入运营审核。';
}

function onMerchantPick(e: { detail: { value: string | number } }) {
  if (acting.value) return;
  const next = merchantOptions.value[Number(e.detail.value)]?.merchantId || '';
  if (!next || next === selectedMerchantId.value) return;
  // 切换上下文同步清空受保护数据（防串商户）：资质/执照预览/进件表单是目标商户
  // 专属，异步执照下载完成前的保存窗口不得把旧商户数据写进新商户；预填随后覆盖。
  licensePreview.value = '';
  qualificationHint.value = '';
  qual.legalPerson = '';
  qual.businessLicenseUrl = '';
  onboard.externalMchId = '';
  onboard.note = '';
  selectedMerchantId.value = next;
  applyMerchantPrefill(selectedMerchant.value, true);
}

function eventInput(e: unknown) {
  const ev = e as { detail?: { value?: unknown }; target?: { value?: unknown } };
  return String(ev?.detail?.value ?? ev?.target?.value ?? '');
}
function money(cents?: number | null) {
  return cents == null ? '—' : fmtMoney(cents);
}
function depositStatusLabel(s?: string | null) {
  const v = String(s || '').toUpperCase();
  if (v === 'ACTIVE') return '生效中';
  if (v === 'SETTLED' || v === 'CLOSED') return '已结清';
  if (v === 'PENDING') return '待缴纳';
  return v || '未知';
}
function promoStatusLabel(s?: string | null) {
  const v = String(s || '').toUpperCase();
  if (v === 'OPEN') return '进行中';
  if (v === 'DONE') return '已完成';
  if (v === 'CANCELLED') return '已取消';
  return v || '未知';
}
function transferStatusLabel(s?: string | null) {
  const v = String(s || '').toUpperCase();
  if (v === 'SHIPPED' || v === 'IN_TRANSIT') return '在途';
  if (v === 'RECEIVED') return '已收货';
  if (v === 'PARTIALLY_RECEIVED') return '部分收货';
  if (v === 'CANCELLED') return '已取消';
  return v || '未知';
}
function canReceive(t: MerchantWarehouseTransfer) {
  return ['SHIPPED', 'PARTIALLY_RECEIVED'].includes(String(t.status || '').toUpperCase());
}
function setDraft(
  transferId: number,
  lineId: number,
  field: 'receivedQty' | 'lossQty' | 'returnedQty',
  e: unknown
) {
  if (!receiveDraft[transferId]) receiveDraft[transferId] = {};
  if (!receiveDraft[transferId][lineId]) {
    const l = transfers.value
      .find((x) => x.transferId === transferId)
      ?.lines.find((x) => x.lineId === lineId);
    receiveDraft[transferId][lineId] = {
      receivedQty: l?.inTransitQty ?? 0,
      lossQty: 0,
      returnedQty: 0
    };
  }
  receiveDraft[transferId][lineId][field] = Math.max(0, Math.floor(Number(eventInput(e)) || 0));
}

let loadSeq = 0;
async function load() {
  const seq = ++loadSeq;
  error.value = '';
  const [d, p, t, a] = await Promise.allSettled([
    merchantApi.rentalDeposits(),
    merchantApi.linePromoTasks(),
    merchantApi.warehouseTransfers(),
    merchantApi.accountStatus()
  ]);
  if (seq !== loadSeq) return;
  // 中危 68：每区块独立成败；失败保留旧数据并明示错误，不伪装「暂无」
  sectionErrors.deposits = d.status === 'rejected' ? '押金记录加载失败' : '';
  sectionErrors.promo = p.status === 'rejected' ? '推广任务加载失败' : '';
  sectionErrors.transfers = t.status === 'rejected' ? '调入单加载失败' : '';
  sectionErrors.account = a.status === 'rejected' ? '商户资质信息加载失败' : '';
  if (d.status === 'fulfilled') deposits.value = d.value || [];
  if (p.status === 'fulfilled') promoTasks.value = p.value?.items || [];
  if (t.status === 'fulfilled') transfers.value = t.value || [];
  if (a.status === 'fulfilled') {
    merchants.value = a.value?.merchants || [];
    if (!merchants.value.some((m) => m.merchantId === selectedMerchantId.value)) {
      selectedMerchantId.value = merchants.value[0]?.merchantId || '';
    }
    applyMerchantPrefill(selectedMerchant.value, false);
  }
  if ([d, p, t, a].every((r) => r.status === 'rejected')) error.value = '加载失败，请下拉重试';
  loaded.value = true;
}

async function toggleDepositEvents(depositId: number) {
  if (depositEvents[depositId]) {
    delete depositEvents[depositId];
    return;
  }
  try {
    depositEvents[depositId] = await merchantApi.rentalDepositEvents(depositId);
  } catch (e) {
    showLongError(e, '押金流水加载失败');
  }
}

async function onReceive(t: MerchantWarehouseTransfer) {
  if (acting.value) return;
  if (!hasPerm(me.value, 'merchant:replenishment:request')) {
    showError('当前账号无调拨收货权限，请联系管理员');
    return;
  }
  const lines = t.lines.map((l) => {
    const draft = receiveDraft[t.transferId]?.[l.lineId];
    return {
      lineId: l.lineId,
      receivedQty: draft?.receivedQty ?? l.inTransitQty,
      lossQty: draft?.lossQty ?? 0,
      returnedQty: draft?.returnedQty ?? 0
    };
  });
  if (lines.some((l, i) => l.receivedQty + l.lossQty + l.returnedQty > t.lines[i].inTransitQty)) {
    showError('实收+损耗+退回不能超过在途数量');
    return;
  }
  // 中危 48：确认弹窗前同步占位，确认期间连点不得叠开多个收货
  acting.value = `transfer-${t.transferId}`;
  try {
    const confirmed = await showConfirm({
      title: '确认收货？',
      content: '按逐行登记入账；损耗/退回将按登记处理，请核对数量。',
      confirmText: '确认收货'
    });
    if (!confirmed) return;
    await merchantApi.warehouseTransferReceive(t.transferId, lines);
    showSuccess('收货已登记');
    await load();
  } catch (e) {
    showLongError(e, '收货失败');
  } finally {
    acting.value = '';
  }
}

async function onWriteOff() {
  if (acting.value) return;
  if (!hasPerm(me.value, 'merchant:slots:edit')) {
    showError('当前账号无报损提交权限，请联系管理员');
    return;
  }
  const qty = Math.floor(Number(wo.quantity));
  if (!wo.deviceId.trim() || !wo.skuId.trim() || !(qty > 0)) {
    showError('请填写柜机、SKU 和数量');
    return;
  }
  // V671/V672 后端幂等键：键+指纹落盘，传输未知同指纹重试复用同键走后端
  // 回放原单不重复扣库存；成功/业务拒绝清键。
  const fingerprint = JSON.stringify({
    deviceId: wo.deviceId.trim(),
    skuId: wo.skuId.trim(),
    quantity: qty,
    batchNo: wo.batchNo.trim(),
    reasonCode: wo.reasonCode,
    note: wo.note.trim()
  });
  const pendingKey =
    'merchant_pending_writeoff:' + String(uni.getStorageSync('merchant_user_id') || '');
  let idempotencyKey = '';
  acting.value = 'write-off';
  try {
    const confirmed = await showConfirm({
      title: '确认提交报损？',
      content:
        '柜机 ' +
        wo.deviceId.trim() +
        ' · SKU ' +
        wo.skuId.trim() +
        ' · 数量 ' +
        qty +
        '，提交后走审批。',
      confirmText: '确认提交'
    });
    if (!confirmed) return;
    idempotencyKey = resolvePendingSubmitKey(pendingKey, fingerprint, 'writeoff') || '';
    if (!idempotencyKey) {
      showError('本地保存失败，无法安全提交报损，请清理存储空间后重试');
      return;
    }
    const r = await merchantApi.deviceWriteOff(wo.deviceId.trim(), {
      skuId: wo.skuId.trim(),
      quantity: qty,
      batchNo: wo.batchNo.trim() || undefined,
      reasonCode: wo.reasonCode,
      note: wo.note.trim() || undefined,
      idempotencyKey
    });
    clearPendingSubmitAttempt(pendingKey, idempotencyKey);
    showSuccess(r.pendingApproval ? `报损已提交待审批（${r.docNo}）` : `报损已处理（${r.docNo}）`);
    wo.skuId = '';
    wo.quantity = '';
    wo.note = '';
  } catch (e) {
    const unknown = isRetriableMpTransportError(e);
    if (!unknown && idempotencyKey) {
      clearPendingSubmitAttempt(pendingKey, idempotencyKey);
    }
    showLongError(
      e,
      unknown ? '报损结果尚未确认，请勿改内容直接重试，系统会核对原单' : '报损提交失败'
    );
  } finally {
    acting.value = '';
  }
}

/** 高危 2：目标商户取显式选择，不再恒取 merchants[0] */
function targetMerchantId() {
  return selectedMerchant.value?.merchantId || '';
}

function previewLicense() {
  if (licensePreview.value) uni.previewImage({ urls: [licensePreview.value] });
}

async function onUploadLicense() {
  if (acting.value || uploading.value) return;
  if (!hasPerm(me.value, 'merchant:profile:edit')) {
    showError('当前账号无资质提交权限，请联系管理员');
    return;
  }
  // 同步门闩：选图 await 之前就占位，连点不得叠开多个选图/重复上传；
  // 取消选图、校验失败、上传成败都由 finally 释放。
  uploading.value = true;
  acting.value = 'license-upload';
  try {
    const merchantId = targetMerchantId();
    if (!merchantId) {
      showError('未找到绑定商户，请重新登录后重试');
      return;
    }
    const chosen = await new Promise<string>((resolve) => {
      uni.chooseImage({
        count: 1,
        sizeType: ['compressed'],
        sourceType: ['album', 'camera'],
        success: (res) => resolve(res.tempFilePaths?.[0] || ''),
        fail: () => resolve('')
      });
    });
    if (!chosen) return;
    await assertLocalImageSize(chosen);
    const uploaded = await uploadBusinessLicenseFile(merchantId, chosen);
    if (!uploaded.url) throw new Error('上传失败，请重试');
    qual.businessLicenseUrl = uploaded.url;
    licensePreview.value = chosen;
    showSuccess('营业执照照片已上传');
  } catch (e) {
    showLongError(e, '营业执照照片上传失败');
  } finally {
    uploading.value = false;
    acting.value = '';
  }
}

async function onQualification() {
  if (acting.value) return;
  if (!hasPerm(me.value, 'merchant:profile:edit')) {
    showError('当前账号无资质提交权限，请联系管理员');
    return;
  }
  const merchantId = targetMerchantId();
  if (!merchantId) {
    showError('未找到绑定商户，请重新登录后重试');
    return;
  }
  if (!qual.legalPerson.trim() || !qual.businessLicenseUrl.trim()) {
    showError('请填写法人并上传营业执照照片');
    return;
  }
  acting.value = 'qualification';
  try {
    const confirmed = await showConfirm({
      title: '确认提交资质？',
      content: '办理商户：' + selectedMerchantLabel.value + '，法人：' + qual.legalPerson.trim(),
      confirmText: '确认提交'
    });
    if (!confirmed) return;
    await merchantApi.qualificationSubmit({
      merchantId,
      legalPerson: qual.legalPerson.trim(),
      businessLicenseUrl: qual.businessLicenseUrl.trim()
    });
    showSuccess('资质已提交，等待运营审核');
    await load();
  } catch (e) {
    showLongError(e, '资质提交失败');
  } finally {
    acting.value = '';
  }
}

async function onOnboarding() {
  if (acting.value) return;
  if (!hasPerm(me.value, 'merchant:profile:edit')) {
    showError('当前账号无进件提交权限，请联系管理员');
    return;
  }
  const merchantId = targetMerchantId();
  if (!merchantId) {
    showError('未找到绑定商户，请重新登录后重试');
    return;
  }
  if (onboard.channel !== 'PAYSCORE' && !onboard.externalMchId.trim()) {
    showError('请填写渠道商户号');
    return;
  }
  acting.value = 'onboarding';
  try {
    const confirmed = await showConfirm({
      title: '确认提交进件？',
      content: '办理商户：' + selectedMerchantLabel.value + '，渠道：' + onboard.channel,
      confirmText: '确认提交'
    });
    if (!confirmed) return;
    await merchantApi.onboardingSubmit({
      merchantId,
      channel: onboard.channel,
      externalMchId: onboard.externalMchId.trim() || undefined,
      note: onboard.note.trim() || undefined
    });
    showSuccess('进件已提交，等待运营审核登记');
    await load();
  } catch (e) {
    showLongError(e, '进件提交失败');
  } finally {
    acting.value = '';
  }
}

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load();
});
onPullDownRefresh(async () => {
  try {
    await load();
  } finally {
    uni.stopPullDownRefresh();
  }
});
</script>

<style scoped>
.page {
  min-height: 100vh;
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-sm) var(--gap-md) calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-md);
  margin-bottom: var(--gap-sm);
  box-sizing: border-box;
}
.section {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 650;
  color: var(--brand-deep);
  margin-bottom: var(--gap-sm);
}
.hint {
  display: block;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  margin-bottom: var(--gap-sm);
  line-height: 1.5;
}
.row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--spacing-sm);
  padding: var(--spacing-sm) 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.row-block {
  padding: var(--spacing-sm) 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.row-main {
  flex: 1;
  min-width: 0;
}
.row-title {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
}
.row-sub {
  display: block;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  line-height: 1.5;
}
.events {
  width: 100%;
  padding: var(--gap-xs) var(--gap-sm);
  background: var(--color-border-subtle);
  border-radius: var(--radius-control);
}
.line-row {
  margin: var(--gap-xs) 0;
}
.qty-row {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-top: var(--gap-xs);
}
.qty-label {
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.qty-input {
  width: 120rpx;
  height: 72rpx;
  line-height: 72rpx;
  box-sizing: border-box;
  background: var(--color-border-subtle);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: 0 var(--spacing-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.input {
  display: block;
  width: 100%;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
  box-sizing: border-box;
  background: var(--color-border-subtle);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: 0 var(--gap-md);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
.chip {
  padding: var(--spacing-sm) var(--gap-md);
  border-radius: var(--radius-pill);
  border: 1rpx solid var(--color-border);
  font-size: var(--font-size-body);
  color: var(--text-muted);
  /* 触控热区两轴 ≥88rpx（touch-target 门禁） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
}
.chip.active {
  color: var(--white);
  background: var(--brand);
  border-color: var(--brand);
}
.license-preview {
  display: block;
  width: 100%;
  height: 320rpx;
  border-radius: var(--radius-control);
  background: var(--color-border-subtle);
  margin-bottom: var(--gap-sm);
}
</style>
