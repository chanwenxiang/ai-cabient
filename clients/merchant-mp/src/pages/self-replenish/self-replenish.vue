<template>
  <view class="page">
    <app-nav-bar title="临时补货" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="panel">
        <view class="card">
          <picker :range="deviceLabels" :value="deviceIndex" @change="onDevicePick">
            <view class="pick-row">
              <text class="label label--inline">目标柜机</text>
              <view class="pick-val">
                <text class="pick-name">{{ deviceLabels[deviceIndex] || '请选择柜机' }}</text>
                <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
              </view>
            </view>
          </picker>
          <text v-if="preferredId && selectedDeviceId === preferredId" class="hint"
            >当前为常驻柜</text
          >
        </view>

        <view class="card">
          <view class="row-between">
            <text class="label">补货明细</text>
            <text role="button" class="hint" @click="loadDraft">刷新建议</text>
          </view>
          <!-- MA-033：这句在「无明细」时是假话（下面紧跟着就是「该柜机暂无在架商品」），
               两句互相打脸 ⇒ 只在真有预填行时才显示。 -->
          <text v-if="draftLines.length" class="hint block-hint"
            >已按缺货与销量建议预填数量，可直接调整；数量为本次补充量（最小单位，非补后总量，不受「按补后数量输入」设置影响）</text
          >
          <text v-if="warehouseStockFailed && draftLines.length" class="hint block-hint"
            >分仓库存读取失败，提交时由服务端校验可领数量</text
          >
          <view v-if="draftLoading" class="empty-inline">{{ loadingLabel('建议') }}</view>
          <empty-state
            v-else-if="!draftLines.length"
            compact
            title="该柜机暂无在架商品"
            hint="（商品已下架或柜内无台账）"
          />
          <view
            v-for="line in draftLines"
            role="button"
            :key="line.skuId"
            class="line-row"
            @click="toggleLine(line)"
          >
            <view class="check" :class="{ on: line.selected }">{{ line.selected ? '✓' : '' }}</view>
            <!-- 2026-12-09 真机反馈：补货明细缺商品图，辨识度低 -->
            <image
              v-if="line.imageUrl"
              class="sku-thumb"
              :src="thumbUrl(line.imageUrl, 200)"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback">
              <text class="sku-thumb-text">{{
                (line.skuName || line.skuId || '?').slice(0, 1)
              }}</text>
            </view>
            <view class="line-copy">
              <text class="sku-name">{{
                formatSkuNameWithSpec(line.skuName, line.spec, line.skuId)
              }}</text>
              <text class="sku-meta">
                {{ line.skuId }} · 库存 {{ line.currentQty }}/{{ line.capacity
                }}{{ line.unit ? ` ${line.unit}` : '' }}
                <text v-if="line.suggestQty > 0">
                  · 建议 {{ line.suggestQty }}{{ line.unit ? ` ${line.unit}` : '' }}</text
                >
                <text v-if="line.soldQty7d > 0">
                  · 近7日销 {{ line.soldQty7d }}{{ line.unit ? ` ${line.unit}` : '' }}</text
                >
                <text v-if="warehouseStock">
                  ·
                  {{
                    lineAvailable(line) > 0
                      ? `分仓可领 ${lineAvailable(line)}${line.unit ? ` ${line.unit}` : ''}`
                      : '分仓无可用库存'
                  }}</text
                >
              </text>
              <text v-if="suggestReasonLabel(line.suggestReason)" class="sku-reason">{{
                suggestReasonLabel(line.suggestReason)
              }}</text>
            </view>
            <view role="button" class="qty-box" @click.stop>
              <text
                role="button"
                class="qty-btn"
                aria-label="减少补货数量"
                @click="adjustQty(line, -1)"
                >−</text
              >
              <input
                class="qty-input"
                type="number"
                inputmode="numeric"
                :maxlength="qtyInputMaxLength"
                aria-label="本次补充量"
                :value="qtyInputValue(line)"
                @input="onQtyInput(line, $event)"
                @blur="onQtyBlur(line)"
                @confirm="onQtyBlur(line)"
              />
              <text
                role="button"
                class="qty-btn"
                aria-label="增加补货数量"
                @click="adjustQty(line, 1)"
                >+</text
              >
            </view>
          </view>
        </view>

        <view class="card">
          <text class="label">备注（可选）</text>
          <input
            v-model="notes"
            class="input"
            placeholder="如：周末客流大，优先补可乐"
            maxlength="80"
          />
        </view>

        <app-button
          :disabled="submitting || !canSubmit"
          :loading="submitting"
          :label="submitting ? '提交中…' : `提交补货（${selectedCount} 种）`"
          @click="submit"
        />
        <text class="submit-hint">提交后直接生成补货任务，从仓库领货即可，无需审批</text>
        <text v-if="!canRequest" class="err">当前账号无补货权限</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { formatSkuNameWithSpec } from '@aicabinet/shared-uni/format';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, merchantApi, softFallback, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { getPreferredDeviceId } from '@/utils/preferred-device';
import type {
  MerchantDeviceInfo,
  OpenApiDeviceDetailDto,
  OpenApiMerchantWarehouseStockDto,
  OpenApiReplenishmentSuggestDto
} from '@aicabinet/shared-types';
import {
  buildDraftLines,
  buildSuggestMap,
  onShelfInventoryRows,
  pickDefaultDeviceIndex,
  suggestReasonLabel,
  type ReplenishDraftLine
} from '@/utils/self-replenish-draft';
import {
  SELF_REPLENISH_MAX_QTY_PER_LINE,
  applyAdjustDraftQty,
  applySetDraftQty,
  applyToggleDraftLine,
  applyWarehouseCapToDraft,
  buildSelfReplenishBody,
  canStartSelfReplenish,
  decidePrepResubmitWithRefresh,
  newSelfReplenishRequestNo,
  nextRequestNoAfterSubmit,
  requestActionErrorMessage,
  selfReplenishSubmitFingerprint,
  selectedReplenishLines,
  toWarehouseQtyMap,
  warehouseCapFor,
  type WarehouseQtyMap
} from '@/utils/self-replenish-submit';

type DraftLine = ReplenishDraftLine;

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const preferredId = ref(getPreferredDeviceId());
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));

const devices = ref<MerchantDeviceInfo[]>([]);
const deviceIndex = ref(0);
const selectedDeviceId = computed(() => devices.value[deviceIndex.value]?.deviceId || '');
const deviceLabels = computed(() =>
  devices.value.map((d) => {
    const name = d.deviceName || d.deviceId;
    return preferredId.value && d.deviceId === preferredId.value ? `${name}（常驻）` : name;
  })
);

const draftLoading = ref(false);
let draftSeq = 0;
const draftLines = ref<DraftLine[]>([]);
// C-01：分仓可领库存（按柜机所属分仓，FEFO 口径）。null=未取到/读取失败 ⇒ 不封顶（提交仍由后端兜底）。
const warehouseStock = ref<WarehouseQtyMap | null>(null);
const warehouseStockFailed = ref(false);
// MA-552：草稿归属的柜机——同柜刷新才保留已改 qty/勾选，换柜则重置（新柜=新草稿）
const draftDeviceId = ref('');
const notes = ref('');
const submitting = ref(false);
/** 提交全程门闩（含改量裁决的等待期）：submitting 只在真正发请求时置位，裁决期双击会双提。 */
let submitInFlight = false;
// V401 幂等键：同一提交意图一次一键；传输类错误保留键重放，成功/业务失败清空。
let clientRequestNo = '';
// 2026-12-15 审查 P1-6：该键对应的明细指纹。超时保留键后若用户改了量再提，后端只校验设备
// 不核对明细（MerchantReplenishmentService 回放分支直接返回原任务）⇒ 旧任务被回放、新数量静默丢失。
let clientRequestNoFingerprint = '';
/** 保留键属于哪个柜：换柜提交是新柜的新意图，旧键不得带过去复用。 */
let clientRequestNoDeviceId = '';

const selectedCount = computed(
  () => draftLines.value.filter((l) => l.selected && l.qty > 0).length
);
const canSubmit = computed(
  () =>
    canRequest.value &&
    !!selectedDeviceId.value &&
    selectedCount.value > 0 &&
    // 换柜后新草稿未加载完/加载失败时，旧柜草稿仍在屏上——不许拿旧明细提交到新柜
    !draftLoading.value &&
    draftDeviceId.value === selectedDeviceId.value
);

onLoad((opts) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  let deviceId = '';
  if (typeof opts?.deviceId === 'string') {
    try {
      deviceId = decodeURIComponent(opts.deviceId);
    } catch {
      deviceId = opts.deviceId;
    }
  }
  void bootstrap(deviceId);
});

onPullDownRefresh(() => {
  void bootstrap().finally(() => uni.stopPullDownRefresh());
});

let draftWatchSuppressed = false;
watch(selectedDeviceId, (id, prev) => {
  if (id && prev && id !== prev) notes.value = '';
  if (draftWatchSuppressed) return;
  if (id && id !== prev) void loadDraft();
});

async function bootstrap(preferDeviceId?: string) {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无补货权限」
  if (!meFromServer.value) {
    showError('网络异常，暂时无法确认权限，请重试');
    return;
  }
  if (!canRequest.value) {
    showError('无补货权限');
    uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
    return;
  }
  // 保留下拉刷新前用户手选的柜机（2026-10-23 第五轮审计 L-2）：旧逻辑一律回落
  // 常驻柜，手动选过柜机 B 的用户一刷新选择就被重置、草稿勾选一并丢失
  const keepDeviceId = devices.value[deviceIndex.value]?.deviceId || '';
  try {
    devices.value = (await merchantApi.devices()) || [];
  } catch (e) {
    showLongError(e, '柜机加载失败');
    // MA-552：列表失败保留旧 devices——清空会让 loadDraft 落到「该柜机暂无在架商品」假空态并丢草稿
  }
  const prefer = preferDeviceId || keepDeviceId || preferredId.value;
  // 深链指定柜不在可见列表（解绑/切组织/无权限）：pickDefault 会静默回落缺货最多柜，
  // 不明示就会对着错柜填草稿提交——先警告，草稿柜名以页面选择器为准
  if (
    preferDeviceId &&
    devices.value.length &&
    !devices.value.some(
      (d) =>
        String(d.deviceId || '')
          .trim()
          .toUpperCase() === preferDeviceId.trim().toUpperCase()
    )
  ) {
    showError('指定柜机不在当前柜机列表，已切换到其他柜机，请确认后再提交');
  }
  // R-17：赋值 deviceIndex 会触发 watch 里的 loadDraft，这里抑制 watch 后统一只加载一次。
  draftWatchSuppressed = true;
  deviceIndex.value = pickDefaultDeviceIndex(devices.value, prefer);
  await nextTick();
  draftWatchSuppressed = false;
  await loadDraft();
}

function onDevicePick(e: { detail: { value: string } }) {
  deviceIndex.value = Number(e.detail.value) || 0;
}

async function loadDraft() {
  const deviceId = selectedDeviceId.value;
  if (!deviceId) {
    draftLines.value = [];
    return;
  }
  const seq = ++draftSeq;
  draftLoading.value = true;
  try {
    const [suggest, detail, stockRows] = await Promise.all([
      softFallback(
        merchantApi.replenishmentSuggestions(deviceId),
        [] as OpenApiReplenishmentSuggestDto[],
        '补货建议'
      ),
      // 在架台账=补货明细骨架（CB-069）；读失败回 null ⇒ 退回货道口径，静默不打扰（有可用兜底）
      softFallback(
        merchantApi.deviceDetail(deviceId),
        null as OpenApiDeviceDetailDto | null,
        '在架商品',
        { silent: true }
      ),
      // C-01 分仓库存预检（FEFO 可领）；读失败回 null ⇒ 仅提示、不封顶，提交由后端校验兜底
      softFallback(
        merchantApi.replenishmentWarehouseStock(deviceId),
        null as OpenApiMerchantWarehouseStockDto[] | null,
        '分仓库存'
      )
    ]);
    if (seq !== draftSeq) return;
    const onShelf = onShelfInventoryRows(detail);
    if (onShelf === null) {
      // MA-551：deviceDetail 读失败 ⇒ 不能退回「孤儿建议」（会把已下架/演示 SKU 全勾预填，
      // 一键提交即为不在架商品建任务 + 扣分仓库存）。保留旧草稿 + 显式报错，让用户重试。
      showError('在架商品读取失败，请重试');
      return;
    }
    const stock = toWarehouseQtyMap(stockRows);
    warehouseStock.value = stock;
    warehouseStockFailed.value = stock === null;
    // MA-552：同柜刷新保留用户已改的 qty/勾选（否则下拉/切回即回落建议量并重新全勾）；
    // 换柜则重置，不带上一个柜的编辑。
    const sameDevice = draftDeviceId.value === deviceId;
    draftDeviceId.value = deviceId;
    const prev = sameDevice ? new Map(draftLines.value.map((l) => [l.skuId, l])) : new Map();
    for (const key of Object.keys(qtyDrafts)) delete qtyDrafts[key];
    const merged = buildDraftLines(buildSuggestMap(suggest), onShelf).map((line) => {
      const old = prev.get(line.skuId);
      return old ? { ...line, qty: old.qty, selected: old.selected } : line;
    });
    draftLines.value = applyWarehouseCapToDraft(merged, stock);
  } catch (e) {
    if (seq !== draftSeq) return;
    draftLines.value = [];
    showLongError(e, '建议加载失败');
  } finally {
    if (seq === draftSeq) draftLoading.value = false;
  }
}

/** 该 SKU 分仓可领上限：null=库存未知（不封顶）；已知但无该 SKU=0。 */
function lineCap(line: DraftLine): number | null {
  return warehouseCapFor(line.skuId, warehouseStock.value);
}

function lineAvailable(line: DraftLine): number {
  return lineCap(line) ?? 0;
}

function toggleLine(line: DraftLine) {
  const toast = applyToggleDraftLine(line, lineCap(line));
  if (toast) showError(toast);
}

/** 输入框聚焦时的原始文本，避免清空重输时被回写成 0 顶掉光标 */
const qtyDrafts = reactive<Record<string, string>>({});
const qtyInputMaxLength = String(SELF_REPLENISH_MAX_QTY_PER_LINE).length;

function qtyInputValue(line: DraftLine): string {
  return qtyDrafts[line.skuId] !== undefined ? qtyDrafts[line.skuId] : String(line.qty);
}

function adjustQty(line: DraftLine, delta: number) {
  delete qtyDrafts[line.skuId];
  const cap = lineCap(line);
  const before = line.qty || 0;
  applyAdjustDraftQty(line, delta, cap);
  if (delta > 0 && cap !== null && before >= cap) {
    showError(
      cap <= 0 ? '分仓暂无可用库存' : `分仓最多可领 ${cap}${line.unit ? ` ${line.unit}` : ''}`
    );
  }
}

function onQtyInput(line: DraftLine, e: unknown) {
  // 小程序 @input 值在 detail.value，H5 原生事件在 target.value
  const ev = (e || {}) as { detail?: unknown; target?: { value?: unknown } };
  const detailValue =
    ev.detail && typeof ev.detail === 'object'
      ? (ev.detail as { value?: unknown }).value
      : undefined;
  const raw = String(detailValue ?? ev.target?.value ?? '');
  const digits = raw.replace(/[^\d]/g, '').slice(0, qtyInputMaxLength);
  qtyDrafts[line.skuId] = digits;
  if (!digits) {
    line.qty = 0;
    line.selected = false;
    return;
  }
  applySetDraftQty(line, digits, lineCap(line));
  qtyDrafts[line.skuId] = String(line.qty);
}

function onQtyBlur(line: DraftLine) {
  delete qtyDrafts[line.skuId];
}

async function submit() {
  if (submitInFlight) return;
  submitInFlight = true;
  try {
    await submitOnce();
  } finally {
    submitInFlight = false;
  }
}

async function submitOnce() {
  const lines = selectedReplenishLines(draftLines.value);
  const gate = canStartSelfReplenish({
    canSubmit: canSubmit.value,
    submitting: submitting.value,
    lineCount: lines.length
  });
  if (gate === 'blocked') return;
  if (gate === 'no_lines') {
    showError('请选择补货商品');
    return;
  }
  // C-01 提交前复查：库存快照可能已过期/被并发占用，超出分仓可领时先拦截（后端出库分配仍兜底）
  const overLine = lines.find((l) => {
    const cap = warehouseCapFor(l.skuId, warehouseStock.value);
    return cap !== null && l.qty > cap;
  });
  if (overLine) {
    const cap = warehouseCapFor(overLine.skuId, warehouseStock.value) ?? 0;
    showError(`商品 ${overLine.skuId} 分仓仅可领 ${cap}，请调整数量后再提交`);
    return;
  }
  const deviceId = selectedDeviceId.value;
  const fingerprint = selfReplenishSubmitFingerprint({ deviceId, notes: notes.value, lines });
  // 保留键属于别的柜：本次是新柜的新意图，作废旧键按新键提交，不走同柜改量裁决
  // （裁决查的是新柜最近任务，与旧柜那笔结果未知无关，会误拦或误放）。
  if (clientRequestNo && clientRequestNoDeviceId && clientRequestNoDeviceId !== deviceId) {
    clientRequestNo = '';
    clientRequestNoFingerprint = '';
    clientRequestNoDeviceId = '';
  }
  // 2026-12-15 审查 P1-6：保留键 + 改了明细 = 上次结果未知且本次是新意图。
  // 直接复用旧键 ⇒ 后端回放旧任务、新数量被静默吞掉；直接换新键 ⇒ 上次若其实已建任务，
  // 就是重复建任务 + 重复扣分仓库存。按任务现状裁决：还在进行中就拦下让用户去任务页核对，
  // 已结束（或压根没建出来）才放行。
  if (clientRequestNo && clientRequestNoFingerprint && clientRequestNoFingerprint !== fingerprint) {
    const verdict = await decidePrepResubmitWithRefresh(
      { prevFingerprint: clientRequestNoFingerprint, fingerprint, lastTaskStatus: null },
      deviceId,
      latestTaskStatusForDevice
    );
    if (verdict === 'block_changed_with_active_task') {
      showLongError(
        '上次提交结果未知，且本次改了补货明细或备注：请先到「补货任务」核对是否已生成任务，' +
          '确认后再回来重新提交（避免新明细被旧任务覆盖）',
        '请先核对补货任务'
      );
      return;
    }
    if (verdict === 'renew_after_ended_task') {
      clientRequestNo = '';
    }
  }
  // V401 幂等契约：同一提交意图一次一键；传输类错误（超时）后保留键重试 ⇒ 服务端幂等返回原任务，
  // 不再重复出库；成功/业务失败清空 ⇒ 下次提交是新意图。对齐提现 requestNo 模式（2026-10-20）。
  if (!clientRequestNo) clientRequestNo = newSelfReplenishRequestNo();
  clientRequestNoFingerprint = fingerprint;
  clientRequestNoDeviceId = deviceId;
  submitting.value = true;
  let outcome: 'success' | 'business_error' | 'transport_error' = 'business_error';
  try {
    const task = await merchantApi.selfInitiateReplenishment(
      buildSelfReplenishBody({ deviceId, notes: notes.value, lines, clientRequestNo })
    );
    outcome = 'success';
    showSuccess(`已生成补货任务 ${task.taskId}`);
    // 提交期间 picker 未禁用：已切柜时屏上是新柜草稿，旧柜成功不得清掉新柜勾选/备注
    if (selectedDeviceId.value === deviceId) {
      notes.value = '';
      // 修复 2026-10-14：清空勾选与数量，防止从任务页返回后一键重复下单（该接口直接生效）。
      draftLines.value = draftLines.value.map((line) => ({ ...line, selected: false, qty: 0 }));
    }
    uni.navigateTo({ url: `/pages/replenishment/replenishment?taskId=${task.taskId}` });
  } catch (e) {
    // 接口层审计（2026-10-20）H2：超时=结果未知（服务端可能已生成出库+任务）；
    // 已带 clientRequestNo ⇒ 直接重试也幂等；文案仍引导核对，避免用户重复走整个表单。
    // 审计 2026-10-23 M3：后端业务拒绝（容量/限额说明）是长文案，走 showLongError 全文。
    const base = requestActionErrorMessage(e, '提交失败');
    const retriable = isRetriableMpTransportError(e);
    if (retriable) outcome = 'transport_error';
    showLongError(
      retriable ? base + '；提交结果未知，请先到「补货任务」列表核对是否已生成' : e,
      '提交失败'
    );
  } finally {
    clientRequestNo = nextRequestNoAfterSubmit(clientRequestNo, outcome);
    if (!clientRequestNo) {
      clientRequestNoFingerprint = '';
      clientRequestNoDeviceId = '';
    }
    submitting.value = false;
  }
}

/**
 * 该柜最近一张补货任务的状态（无则 null）。仅用于「保留键 + 改了量」的罕见分支裁决，
 * 失败按 fail-closed 处理（decidePrepResubmitWithRefresh 内部会维持拦截）。
 */
async function latestTaskStatusForDevice(deviceId: string): Promise<string | null> {
  const tasks = await merchantApi.replenishmentTasks();
  const mine = (tasks || []).filter((t) => String(t.deviceId || '') === String(deviceId || ''));
  if (!mine.length) return null;
  const newest = mine.reduce((a, b) =>
    String(b.createdAt || '') > String(a.createdAt || '') ? b : a
  );
  return newest.status ?? null;
}
</script>

<style scoped src="./self-replenish.page.css"></style>
