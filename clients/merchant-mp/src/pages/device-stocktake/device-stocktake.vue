<script setup lang="ts">
/**
 * 柜机盘点（开门柜）：扫码/选择柜机 → 盘点开门（先扫码选中柜机=人在柜边再开，关门即完成
 * 不结算）→ 逐商品实盘覆盖式提交（台账→实盘差值自动加/减，落批次台账）。
 * 非将邑柜不支持在线盘点（货道实盘链路已随「开门柜去掉货道」退场）。
 * 凭证照片按商户 ops-policy 强制（共用 stocktake-evidence 上传），可选附带定位（防伪）。
 *
 * 2026-11-10 版式重做（用户「这个页面重新设计一下」）：
 *   旧版是四张等高白卡纵排——「选择柜机 / 盘点开门 / 盘点凭证 / 商品实盘」，每张只有一行
 *   控件，右侧大片空白；说明长句与操作按钮同权，视线没有落点。
 *   新版按「现场盘点」的真实动线重排：
 *     ① 柜机身份收成一条（名称+编号+柜型，右侧「重新扫码」），没选柜时整块变成扫码入口；
 *     ② 开门与拍照合并成并排操作块（同一屏一次点完），说明压成一行小字；
 *     ③ 商品行把「台账数」和「差值」摆在数量旁边，步进攻克小数、输入框承接大好；
 *     ④ 提交改成吸底条，长列表不用滚到底部；条上直接显示待调账项数。
 *   业务链路（开门口径/凭证强制/空值不按 0/只提交差异行）一字未改。
 */
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { computed, ref } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { absoluteImageUrl } from '@/composables/useReplenishmentDisplay';
import { scanCabinetDeviceId } from '@/utils/scan-cabinet';
import { secureRandomToken } from '@/utils/secure-id';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { shanghaiDateKey } from '@aicabinet/shared-uni/format';
import { assertLocalImageSize } from '@aicabinet/shared-uni/upload-limits';
import {
  safeChooseImageWithReason,
  chooseImageErrorMessage
} from '@aicabinet/shared-uni/safe-uni-call';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';

interface StocktakeGoodsRow {
  skuId: string;
  skuName?: string | null;
  quantity?: number | null;
  imageUrl?: string | null;
  /** E-02：该 SKU 有待审批盘盈调整单（服务端设备详情下发，刷新/重进仍保留） */
  pendingApproval?: boolean | null;
  pendingApprovalDocNo?: string | null;
}

interface DoorStocktakeLineResult {
  skuId: string;
  /** 提交前从商品清单带过来的名称：结果区直接展示品名，不要甩一串 skuId 给商户看 */
  skuName?: string;
  quantityBefore: number;
  quantityAfter: number;
  delta: number;
}

interface DoorStocktakePendingGainLine {
  skuId: string;
  skuName?: string;
  quantityBefore: number;
  countedQuantity: number;
  delta: number;
}

interface DoorStocktakeGainLineResult {
  skuId: string;
  skuName?: string;
  quantityBefore: number;
  countedQuantity: number;
  delta: number;
  docNo?: string | null;
}

interface DoorStocktakePendingLossLine {
  skuId: string;
  skuName?: string;
  quantityBefore: number;
  countedQuantity: number;
  delta: number;
  docNo?: string | null;
}

interface DoorStocktakeApiResult {
  deviceId?: string;
  refId?: string;
  lines?: DoorStocktakeLineResult[];
  pendingApprovalDocNo?: string | null;
  pendingGainLines?: DoorStocktakePendingGainLine[];
  autoApprovedGainLines?: DoorStocktakeGainLineResult[];
  blockedExpiryGainLines?: DoorStocktakeGainLineResult[];
  lossDocNo?: string | null;
  lossPendingApproval?: boolean;
  pendingLossLines?: DoorStocktakePendingLossLine[];
}

const { me, meFromServer, refresh: refreshMerchantMe } = useMerchantMe();
const deviceId = ref('');
/**
 * 防盘点串柜（P1）：goods/goodsInputs/evidenceUrl 这份草稿所属的柜机。
 * 只有台账成功加载后才绑定；切柜瞬间先清草稿再加载，加载失败/加载中草稿为空，
 * 提交/开门/拍照一律核对 deviceId === loadedDeviceId，不一致 fail-closed。
 * 此前 seq 守卫只防旧柜响应回写，不防「B 柜已选中、A 柜明细仍在屏上可提交」。
 */
const loadedDeviceId = ref('');
const deviceName = ref('');
const loading = ref(false);
const opening = ref(false);
const scanning = ref(false);

// ---- 开门柜（商品实盘，2026-10-28） ----
const isDoorCabinet = ref(false);
const goods = ref<StocktakeGoodsRow[]>([]);
const goodsInputs = ref<Record<string, string>>({});
const submittingDoor = ref(false);
const doorResult = ref<DoorStocktakeLineResult[] | null>(null);
/** 2026-12-23 混合模式：盘盈行提交后进入调整单待平台审批，不即时入可售库存 */
const doorPendingResult = ref<DoorStocktakePendingGainLine[] | null>(null);
const doorPendingDocNo = ref('');
/** 2026-12-31 盘点闭环：盘盈按后端实际落账结果分三类展示 + 盘亏治理结果 */
const doorAutoGainResult = ref<DoorStocktakeGainLineResult[] | null>(null);
const doorBlockedGainResult = ref<DoorStocktakeGainLineResult[] | null>(null);
const doorPendingLossResult = ref<DoorStocktakePendingLossLine[] | null>(null);
const doorLossDocNo = ref('');
const doorLossPending = ref(false);
/** 盘盈行实物生产/到期日期（按 skuId 暂存；未录或效期不可售 → 审批/免审后入待核保质期） */
const gainProductionDates = ref<Record<string, string>>({});
const gainExpiryDates = ref<Record<string, string>>({});
const todayText = shanghaiDateKey();
function onGainDateChange(g: StocktakeGoodsRow, kind: 'production' | 'expiry', e: { detail: { value: string } }) {
  const value = String(e?.detail?.value || '');
  if (kind === 'production') gainProductionDates.value = { ...gainProductionDates.value, [g.skuId]: value };
  else gainExpiryDates.value = { ...gainExpiryDates.value, [g.skuId]: value };
}
/** E-02：服务端设备详情下发的待审批盘盈（刷新/重进页面后仍保留，不依赖提交当次响应） */
const persistedPendingGoods = computed(() =>
  goods.value.filter((g) => g.pendingApproval && g.pendingApprovalDocNo)
);
const persistedPendingDocNos = computed(() =>
  Array.from(
    new Set(persistedPendingGoods.value.map((g) => String(g.pendingApprovalDocNo || '')))
  ).filter(Boolean)
);

const evidenceUrl = ref('');
/** 盘亏责任方（有盘亏行前端必选，枚举与后端 DTO @Pattern 一致）；无盘亏行不传 */
const RESPONSIBLE_PARTIES = [
  { value: 'MERCHANT', label: '商户' },
  { value: 'SUPPLIER', label: '供应商' },
  { value: 'LOGISTICS', label: '物流' },
  { value: 'NONE', label: '无责任方（自然损耗）' },
  { value: 'UNDETERMINED', label: '待认定' }
] as const;
type ResponsibleParty = (typeof RESPONSIBLE_PARTIES)[number]['value'];
const responsibleParty = ref<ResponsibleParty | ''>('');
const responsiblePartyIndex = computed(() =>
  Math.max(
    0,
    RESPONSIBLE_PARTIES.findIndex((x) => x.value === responsibleParty.value)
  )
);
const hasLossDiff = computed(() => goods.value.some((g) => (diffMap.value[g.skuId] ?? 0) < 0));
function onResponsiblePartyChange(e: { detail: { value: number } }) {
  responsibleParty.value = RESPONSIBLE_PARTIES[Number(e.detail.value)]?.value || '';
}
const uploadingEvidence = ref(false);
// MA-519：柜型判定失败原因——区分「无权限(403)」「网络异常」与「真实非将邑柜(bound=false)」，
// 避免把 403 降级渲染成「柜型不支持」误导商户。null=判定正常（含 bound=false 的真非开门柜）。
const gatherError = ref<'forbidden' | 'network' | null>(null);

const canStocktake = computed(() => hasPerm(me.value, 'merchant:slots:edit'));

/**
 * 单行差值：null = 未填写或非法（不参与调账，也绝不按 0 处理）。
 * 与 submitDoorStocktake 的过滤口径必须一致，否则吸底条上的「待调 N 项」会骗人。
 */
function diffOf(g: StocktakeGoodsRow): number | null {
  if (g.quantity == null) return null;
  const raw = String(goodsInputs.value[g.skuId] ?? '').trim();
  if (raw === '') return null;
  const n = Number(raw);
  if (!Number.isInteger(n) || n < 0) return null;
  return n - g.quantity;
}

/** 行内徽章直接读这张表：模板里不用反复调函数、也不用写 as 断言 */
const diffMap = computed<Record<string, number | null>>(() => {
  const m: Record<string, number | null> = {};
  for (const g of goods.value) m[g.skuId] = diffOf(g);
  return m;
});

/** 真正「没填」= 输入框为空；非法值不算没填，交给提交时的校验去点名 */
function isBlank(g: StocktakeGoodsRow): boolean {
  return String(goodsInputs.value[g.skuId] ?? '').trim() === '';
}

/** 吸底条：待处理行数 = 会动账的行 + 非法非空输入行（R3-B-R3-3：非法值也是「待处理」，
 *  否则吸底条禁用+「与台账一致」把非法输入说成没差异，提交校验永不可达） */
const pendingCount = computed(
  () =>
    goods.value.filter((g) => {
      const d = diffMap.value[g.skuId];
      if (d != null && d !== 0) return true;
      const raw = String(goodsInputs.value[g.skuId] ?? '').trim();
      return raw !== '' && d == null;
    }).length
);

const showDock = computed(
  () =>
    !!deviceId.value &&
    deviceId.value === loadedDeviceId.value &&
    isDoorCabinet.value &&
    goods.value.length > 0
);

/** B9 只看差异：差异行 + 未填/非法行（待处理行不能被过滤藏掉） */
const diffOnly = ref(false);
const visibleGoods = computed(() => {
  if (!diffOnly.value) return goods.value;
  return goods.value.filter((g) => {
    const d = diffMap.value[g.skuId];
    return d == null || d !== 0;
  });
});
/** B9 一键一致：全部实盘回填台账数（清掉误填差异；有真差异时先确认防误抹） */
function fillAllConsistent() {
  const apply = () => {
    const inputs: Record<string, string> = {};
    goods.value.forEach((g) => {
      inputs[g.skuId] = g.quantity == null ? '' : String(g.quantity);
    });
    goodsInputs.value = inputs;
    showSuccess('已全部填为台账数');
  };
  if (!pendingCount.value) {
    apply();
    return;
  }
  uni.showModal({
    title: '一键一致',
    content: `将把 ${pendingCount.value} 项待调行改回台账数，实盘差异会被清掉。确认？`,
    success: (res) => {
      if (res.confirm) apply();
    }
  });
}

// R11-M-N1：loadDevice 代际守卫——弱网下 A 柜在途时扫 B 柜，A 的迟到续体会把
// isDoorCabinet/deviceName/goods/goodsInputs 写成 A 柜数据（B 柜错账基础数据）。
// 声明必须先于 onLoad 注册（H5 端回调可同步触发，同 R10-1 TDZ 家族）。
let deviceLoadSeq = 0;

onLoad((opts) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  // uni 已解码 query：二次 decode 对含 % 的柜机号会抛 URIError，失败回落原值
  let id = '';
  try {
    id = opts?.deviceId ? decodeURIComponent(String(opts.deviceId)) : '';
  } catch {
    id = String(opts?.deviceId || '');
  }
  if (id) {
    deviceId.value = id;
    void loadDevice();
  }
});

/** pages.json 开了 enablePullDownRefresh，没有 handler 时下拉只会一直转圈（旧版就是）。 */
onPullDownRefresh(() => {
  if (!deviceId.value) {
    uni.stopPullDownRefresh();
    return;
  }
  // MA-518：下拉刷新保住用户已拍凭证（keepEvidence），否则刷新即丢、提交撞 400「拍照必填」。
  void loadDevice(false, true, true).finally(() => uni.stopPullDownRefresh());
});

// AU-138：弃用页内正则（EG 改版前旧口径，剥前缀+贪婪抓数字段），改走 shared-uni 权威解析
async function scanDevice() {
  if (scanning.value) return;
  // 提交在途时切柜会让结果/刷新落到新柜头上；先等本次提交结束（提交本身已快照柜机）
  if (submittingDoor.value) {
    showError('盘点提交中，请等待结果后再切换柜机');
    return;
  }
  scanning.value = true;
  try {
    const id = await scanCabinetDeviceId();
    if (!id) return; // 失败/取消/无效编号已在封装内提示或降级手输
    deviceId.value = id;
    // 门禁式：扫码成功即开门（仅开门柜；开门不结算无资金影响，全程留痕）
    await loadDevice(true);
  } finally {
    scanning.value = false;
  }
}

/**
 * @param autoOpen 扫码进来的：判完柜型直接开门（门禁式）
 * @param keepResult 重载时保住「本次调账结果」——提交成功后要刷新台账，
 *   旧实现无条件清空 doorResult，结果框永远来不及显示（死代码）。
 */
async function loadDevice(autoOpen = false, keepResult = false, keepEvidence = false) {
  if (!deviceId.value) return;
  const seq = ++deviceLoadSeq;
  const requestedDeviceId = deviceId.value;
  // 每处 await 后赋值/报错前都必须双判（seq + 设备号），否则旧柜响应回写新柜
  const stale = () => seq !== deviceLoadSeq || requestedDeviceId !== deviceId.value;
  loading.value = true;
  gatherError.value = null;
  // 防串柜：换柜瞬间同步清掉旧柜草稿（明细/实盘/凭证/责任方/结果/柜名），不给
  // 「新柜编号 + 旧柜明细」的展示与提交窗口；同柜刷新（下拉/提交后）不走这里。
  // 加载失败时草稿保持为空、loadedDeviceId 不绑定，提交被守卫拦下，只能重试加载。
  if (requestedDeviceId !== loadedDeviceId.value) {
    loadedDeviceId.value = '';
    goods.value = [];
    goodsInputs.value = {};
    deviceName.value = '';
    isDoorCabinet.value = false;
    responsibleParty.value = '';
    evidenceUrl.value = '';
    gainProductionDates.value = {};
    gainExpiryDates.value = {};
    doorResult.value = null;
    doorPendingResult.value = null;
    doorPendingDocNo.value = '';
    doorAutoGainResult.value = null;
    doorBlockedGainResult.value = null;
    doorPendingLossResult.value = null;
    doorLossDocNo.value = '';
    doorLossPending.value = false;
  }
  if (!keepResult) {
    doorResult.value = null;
    doorPendingResult.value = null;
    doorPendingDocNo.value = '';
    doorAutoGainResult.value = null;
    doorBlockedGainResult.value = null;
    doorPendingLossResult.value = null;
    doorLossDocNo.value = '';
    doorLossPending.value = false;
  }
  // R2-B4：凭证是「本次盘点」的证据，换柜/重盘/提交成功后必须清 —— 全仓只有上传成功一处赋值，
  // 否则上一柜（或上一次盘点）的照片会静默满足「必须拍照」（后端只判 URL 非空）。
  // MA-518：下拉刷新（keepEvidence）保住用户已拍凭证，否则刷新即丢、提交撞 400「拍照必填」。
  if (!keepEvidence) evidenceUrl.value = '';
  try {
    // 判柜型：将邑绑定柜=开门柜（与柜机详情页同判据 jiangyiBound）
    let bound = false;
    try {
      const st = await merchantApi.jiangyiGatherStatus(deviceId.value);
      bound = !!st?.bound;
    } catch (e) {
      if (stale()) return;
      // MA-519：后端读面对未绑定恒 200+bound:false；抛错只会是无权限(403)或网络类失败。
      // 403 如实报「无权限」，不再降级成 bound=false（否则渲染成「柜型不支持」误导商户）；
      // 网络类失败提示可重试。两者都不落 bound；换柜时旧草稿已在 loadDevice 入口清掉
      // （防串柜），同柜重试不丢已填实盘，重试无需重新扫码。
      const status = (e as { status?: number })?.status;
      gatherError.value = status === 403 ? 'forbidden' : 'network';
      // MA-580：403 带的是服务端驳回文案（50 字级会被 toast 截成 19 字）⇒ 走 showLongError；
      // 网络类失败是本地固定短文案，仍用 toast
      if (status === 403) showLongError(e, '权限不足');
      else showError('网络异常，暂时无法确认柜型，请重试');
      return;
    }
    if (stale()) return;
    isDoorCabinet.value = bound;
    if (!bound) {
      // 货道实盘随「开门柜去掉货道」退场：非将邑柜没有可用的盘点链路
      goods.value = [];
      goodsInputs.value = {};
      loadedDeviceId.value = requestedDeviceId;
      showError('该柜不支持在线盘点：仅智能识别柜支持按商品盘点');
      return;
    }
    const detail = await merchantApi.deviceDetail(deviceId.value);
    if (stale()) return;
    deviceName.value = detail.device?.deviceName || deviceId.value;
    const rows: StocktakeGoodsRow[] = (detail.skuInventory ?? [])
      .filter((g) => !!g.skuId)
      .map((g) => ({
        skuId: String(g.skuId),
        skuName: g.skuName,
        quantity: g.quantity,
        // 图片地址必须绝对化，否则小程序端加载不到、只渲染空白方块（与补货页同源 helper）
        imageUrl: absoluteImageUrl(g.imageUrl) || null,
        pendingApproval: g.pendingApproval ?? null,
        pendingApprovalDocNo: g.pendingApprovalDocNo ?? null
      }));
    // 同柜刷新保住已录实盘（下拉刷新不能把现场清点冲回台账数）；新出现的 SKU 才预填
    const prevInputs = requestedDeviceId === loadedDeviceId.value ? { ...goodsInputs.value } : {};
    goods.value = rows;
    // 台账与柜机在此刻绑定：此后 goods/inputs/evidence 只属于 requestedDeviceId
    loadedDeviceId.value = requestedDeviceId;
    const inputs: Record<string, string> = {};
    rows.forEach((g) => {
      inputs[g.skuId] = prevInputs[g.skuId] ?? (g.quantity == null ? '' : String(g.quantity));
    });
    goodsInputs.value = inputs;
    if (!rows.length) {
      showError('该柜台账暂无在架商品');
    } else if (autoOpen) {
      void executeOpenDoor();
    }
  } catch (e) {
    if (!stale()) showLongError(e, '加载柜机信息失败');
  } finally {
    if (seq === deviceLoadSeq) loading.value = false;
  }
}

// ---- 盘点开门（仅开门柜） ----
/** 门禁式：扫码触发，直接开门不弹确认（开门不结算无资金影响，全程留痕）。 */
async function executeOpenDoor() {
  if (opening.value) return;
  // 防串柜：只开台账已绑定的柜机，且柜号在发起时快照，await 期间切柜不改开门对象
  if (!deviceId.value || deviceId.value !== loadedDeviceId.value) {
    showError('柜机信息尚未加载完成，请等待加载后再开门');
    return;
  }
  const targetDeviceId = deviceId.value;
  opening.value = true;
  try {
    await merchantApi.openStocktakeDoor(targetDeviceId);
    if (targetDeviceId === deviceId.value) {
      uni.showToast({ title: '门已开，请清点商品', icon: 'none' });
    }
  } catch (e) {
    if (targetDeviceId === deviceId.value) showLongError(e, '盘点开门失败');
  } finally {
    opening.value = false;
  }
}

/** 手动开门按钮：保留确认弹窗防误开。 */
function openDoor() {
  if (opening.value) return;
  uni.showModal({
    title: '盘点开门',
    content: '将远程打开柜门进行盘点，请确认已在柜机旁。开门与关门全程留痕。继续？',
    success: (res) => {
      if (res.confirm) void executeOpenDoor();
    }
  });
}

// ---- 凭证照（两分支共用） ----
async function chooseEvidence() {
  if (uploadingEvidence.value) return;
  if (!deviceId.value || deviceId.value !== loadedDeviceId.value) {
    showError('柜机信息尚未加载完成，请等待加载后再拍照');
    return;
  }
  const targetDeviceId = deviceId.value;
  // busy 从打开系统选图开始，一直覆盖到上传结束，不能只覆盖上传半程。
  uploadingEvidence.value = true;
  try {
    const chosen = await safeChooseImageWithReason(1, { sourceType: ['camera'] });
    if (chosen.status === 'cancelled') return;
    const path = chosen.paths[0];
    if (chosen.status !== 'success' || !path) {
      showError(chooseImageErrorMessage(chosen, '拍照'));
      return;
    }
    await uploadEvidence(path, targetDeviceId);
  } finally {
    uploadingEvidence.value = false;
  }
}

async function uploadEvidence(path: string, targetDeviceId: string) {
  try {
    // 5MB 预检（第四轮审计）：与补货证据同口径，避免大图直撞后端报原始错误
    await assertLocalImageSize(path);
    // 防串柜：凭证挂到拍照时快照的柜机；上传期间已切柜则丢弃回写，不让 A 柜照片满足 B 柜必填
    const att = await merchantApi.uploadDeviceStocktakeEvidenceFile(targetDeviceId, path);
    if (targetDeviceId !== deviceId.value || targetDeviceId !== loadedDeviceId.value) return;
    if (!att.url) {
      showError('凭证上传失败：服务端未返回凭证地址，请重试');
      return;
    }
    evidenceUrl.value = att.url;
    showSuccess('凭证已上传');
  } catch (e) {
    if (targetDeviceId === deviceId.value) showLongError(e, '凭证上传失败');
  }
}

function fetchLocation(): Promise<{ latitude: number; longitude: number } | null> {
  return new Promise((resolve) => {
    uni.getLocation({
      type: 'gcj02',
      success: (res) => resolve({ latitude: res.latitude, longitude: res.longitude }),
      fail: () => resolve(null)
    });
  });
}

// ---- 实盘步进 ----
/**
 * 点 −/+ 视为「已给出一个明确实盘数」：被清空的行从 0 起算，
 * 而不是悄悄回填台账数（那样会显示「一致」却和用户看到的不符）。
 */
function adjustQty(g: StocktakeGoodsRow, delta: number) {
  const raw = String(goodsInputs.value[g.skuId] ?? '').trim();
  const cur = raw === '' ? 0 : Number(raw);
  if (!Number.isInteger(cur) || cur < 0) {
    showError(`实盘数量无效，已恢复为台账数 ${g.quantity ?? '—'}`);
    goodsInputs.value[g.skuId] = g.quantity == null ? '' : String(g.quantity);
    return;
  }
  goodsInputs.value[g.skuId] = String(Math.max(0, cur + delta));
}

// ---- 开门柜：批量提交实盘 ----
// 幂等键（同自助补货契约）：同一提交意图一次一键，传输失败保留键重试；
// 明细/柜机/凭证/责任方任一变化即新意图换新键，服务端再按柜+人+指纹核对。
let stocktakeClientRequestNo = '';
let stocktakeClientRequestFingerprint = '';

let submitConfirming = false;
async function submitDoorStocktake() {
  if (submittingDoor.value || submitConfirming) return;
  // 防串柜 fail-closed：草稿未绑定当前柜机（切柜加载中/加载失败）绝不提交
  if (loading.value || !deviceId.value || deviceId.value !== loadedDeviceId.value) {
    showError('柜机台账尚未加载完成，请等待加载或重新扫码后再提交');
    return;
  }
  /**
   * 🔴 2026-11-10 审计 P1-2'：输入框被清空时 `Number('') === 0`，原实现把它当成
   * 「实盘 0 且有差异」提交；后端 `InventoryLotService.stocktakeAdjust` 是覆盖式绝对值语义
   * （`delta = counted - current`），等于把该 SKU 库存直接清零。
   * 现按「未填写 ≠ 填 0」处理：空值行跳过；非整数/负数阻断并指名到行。
   */
  const invalid: string[] = [];
  const changed: {
    skuId: string;
    countedQuantity: number;
    expectedQuantity: number;
    productionDate?: string;
    expiryDate?: string;
  }[] = [];
  let blankRows = 0;
  for (const g of goods.value) {
    if (g.quantity == null) {
      invalid.push(`${g.skuName || g.skuId}（台账数缺失）`);
      continue;
    }
    const raw = String(goodsInputs.value[g.skuId] ?? '').trim();
    if (raw === '') {
      blankRows += 1;
      continue;
    }
    const n = Number(raw);
    if (!Number.isInteger(n) || n < 0) {
      invalid.push(`${g.skuName || g.skuId}「${raw}」`);
      continue;
    }
    const book = g.quantity ?? 0;
    // 2026-12-15 审查 P2：带上「看到台账那一刻」的账面快照，服务端在锁内核对；
    // 期间若发生销售扣减/补货，整单 409 让商户重新核对（否则实盘绝对值会把那笔变动抹掉）。
    if (n !== book) {
      if (n > book) {
        const productionDate = String(gainProductionDates.value[g.skuId] || '').trim() || undefined;
        const expiryDate = String(gainExpiryDates.value[g.skuId] || '').trim() || undefined;
        if (productionDate && productionDate > todayText) {
          invalid.push(`${g.skuName || g.skuId}（生产日期不能晚于今天）`);
          continue;
        }
        if (expiryDate && expiryDate < todayText) {
          invalid.push(`${g.skuName || g.skuId}（到期日期不能早于今天）`);
          continue;
        }
        if (productionDate && expiryDate && expiryDate <= productionDate) {
          invalid.push(`${g.skuName || g.skuId}（到期日期须晚于生产日期）`);
          continue;
        }
        changed.push({
          skuId: g.skuId,
          countedQuantity: n,
          expectedQuantity: book,
          productionDate,
          expiryDate
        });
      } else {
        changed.push({ skuId: g.skuId, countedQuantity: n, expectedQuantity: book });
      }
    }
  }
  if (invalid.length) {
    showError(
      `实盘数量/日期不合法：${invalid.slice(0, 3).join('、')}${
        invalid.length > 3 ? ` 等 ${invalid.length} 行` : ''
      }`
    );
    return;
  }
  if (changed.some((l) => l.countedQuantity < l.expectedQuantity) && !responsibleParty.value) {
    showError('存在盘亏行，必须选择责任方（可填待认定）');
    return;
  }
  if (!changed.length) {
    showError(
      blankRows
        ? `有 ${blankRows} 行未填写实盘数量（未填写不会按 0 处理），其余与台账一致，无需调账`
        : '实盘与台账全部一致，无需调账'
    );
    return;
  }
  // B9 差值带商品名：此前只有一串 +2、-1，商户对不上是哪件商品
  const diffText =
    changed
      .slice(0, 5)
      .map((l) => {
        const row = goods.value.find((g) => g.skuId === l.skuId);
        const book = row?.quantity ?? 0;
        const d = l.countedQuantity - book;
        return `${row?.skuName || l.skuId} ${d > 0 ? '+' : ''}${d}`;
      })
      .join('、') + (changed.length > 5 ? ` 等 ${changed.length} 行` : '');
  const hasGain = changed.some((l) => {
    const book = goods.value.find((g) => g.skuId === l.skuId)?.quantity ?? 0;
    return l.countedQuantity - book > 0;
  });
  const blankHint = blankRows ? `；另有 ${blankRows} 行未填写，本次不调账` : '';
  // 提交快照：柜机/凭证/责任方在此刻固化，弹窗与定位 await 期间切柜也不改提交对象
  const snapshot = {
    deviceId: deviceId.value,
    evidenceUrl: evidenceUrl.value,
    responsibleParty: responsibleParty.value
  };
  submitConfirming = true;
  uni.showModal({
    title: `提交盘点（${changed.length} 行）`,
    content: `柜机：${deviceName.value || snapshot.deviceId}。差值：${diffText}${blankHint}${snapshot.evidenceUrl ? '（含凭证）' : ''}。${
      hasGain
        ? '盘亏按阈值即时落报损台账或转审批；盘盈按小额免审/待审批/待核保质期处理（未录或效期不可售将入待核保质期，核实后才可售）。'
        : '盘亏按阈值即时落报损台账或转审批。'
    }确认提交？`,
    success: (res) => {
      submitConfirming = false;
      if (res.confirm) void doSubmitDoor(changed, snapshot);
    },
    fail: () => {
      submitConfirming = false;
    }
  });
}

async function doSubmitDoor(
  lines: {
    skuId: string;
    countedQuantity: number;
    expectedQuantity: number;
    productionDate?: string;
    expiryDate?: string;
  }[],
  snapshot: { deviceId: string; evidenceUrl: string; responsibleParty: ResponsibleParty | '' }
) {
  if (submittingDoor.value) return;
  submittingDoor.value = true;
  // 先抓品名：刷新台账后 goods 会被替换，结果区还要按品类展示 before→after
  const nameOf = new Map(goods.value.map((g) => [g.skuId, g.skuName || g.skuId]));
  const fingerprint = JSON.stringify([
    snapshot.deviceId,
    snapshot.evidenceUrl,
    snapshot.responsibleParty,
    [...lines].sort((a, b) => a.skuId.localeCompare(b.skuId))
  ]);
  if (!stocktakeClientRequestNo || stocktakeClientRequestFingerprint !== fingerprint) {
    stocktakeClientRequestNo = `DST-${Date.now().toString(36)}-${secureRandomToken(4)}`;
    stocktakeClientRequestFingerprint = fingerprint;
  }
  try {
    const location = await fetchLocation();
    const result = (await merchantApi.submitDoorStocktake(snapshot.deviceId, {
      lines,
      photoEvidenceUrl: snapshot.evidenceUrl || undefined,
      latitude: location?.latitude,
      longitude: location?.longitude,
      // deviceId/clientRequestNo/responsibleParty 后端 DTO 已收，类型见 merchant-api
      // 的 MerchantDoorStocktakeSubmitRequest 交叉声明（shared-types 待 OpenAPI regen）
      deviceId: snapshot.deviceId,
      clientRequestNo: stocktakeClientRequestNo,
      ...(snapshot.responsibleParty ? { responsibleParty: snapshot.responsibleParty } : {})
    })) as unknown as DoorStocktakeApiResult;
    stocktakeClientRequestNo = '';
    stocktakeClientRequestFingerprint = '';
    // 提交期间已切柜：结果不回写新柜页面（账已记在快照柜机，服务端事件可查）
    if (snapshot.deviceId !== deviceId.value) return;
    doorResult.value = (result.lines ?? []).map((r) => ({
      skuId: String(r.skuId ?? ''),
      skuName: nameOf.get(String(r.skuId ?? '')) || String(r.skuId ?? ''),
      quantityBefore: Number(r.quantityBefore ?? 0),
      quantityAfter: Number(r.quantityAfter ?? 0),
      delta: Number(r.delta ?? 0)
    }));
    doorPendingResult.value = (result.pendingGainLines ?? []).map((r) => ({
      skuId: String(r.skuId ?? ''),
      skuName: nameOf.get(String(r.skuId ?? '')) || String(r.skuId ?? ''),
      quantityBefore: Number(r.quantityBefore ?? 0),
      countedQuantity: Number(r.countedQuantity ?? 0),
      delta: Number(r.delta ?? 0)
    }));
    doorPendingDocNo.value = String(result.pendingApprovalDocNo || '');
    const mapGain = (r: DoorStocktakeGainLineResult): DoorStocktakeGainLineResult => ({
      skuId: String(r.skuId ?? ''),
      skuName: nameOf.get(String(r.skuId ?? '')) || String(r.skuId ?? ''),
      quantityBefore: Number(r.quantityBefore ?? 0),
      countedQuantity: Number(r.countedQuantity ?? 0),
      delta: Number(r.delta ?? 0),
      docNo: r.docNo ? String(r.docNo) : ''
    });
    doorAutoGainResult.value = (result.autoApprovedGainLines ?? []).map(mapGain);
    doorBlockedGainResult.value = (result.blockedExpiryGainLines ?? []).map(mapGain);
    doorPendingLossResult.value = (result.pendingLossLines ?? []).map((r) => ({
      skuId: String(r.skuId ?? ''),
      skuName: nameOf.get(String(r.skuId ?? '')) || String(r.skuId ?? ''),
      quantityBefore: Number(r.quantityBefore ?? 0),
      countedQuantity: Number(r.countedQuantity ?? 0),
      delta: Number(r.delta ?? 0),
      docNo: r.docNo ? String(r.docNo) : ''
    }));
    doorLossDocNo.value = String(result.lossDocNo || '');
    doorLossPending.value = !!result.lossPendingApproval;
    const pendingGainCount = doorPendingResult.value?.length ?? 0;
    const pendingLossCount = doorPendingLossResult.value?.length ?? 0;
    const blockedCount = doorBlockedGainResult.value?.length ?? 0;
    const pendingTotal = pendingGainCount + pendingLossCount;
    showSuccess(
      pendingTotal
        ? `盘点已提交，${pendingTotal} 项待审批${doorPendingDocNo.value ? `（单号 ${doorPendingDocNo.value}）` : ''}`
        : blockedCount
          ? `盘点已提交，${blockedCount} 项盘盈待核保质期`
          : '盘点已提交'
    );
    // keepResult=true：否则这里把刚拿到的调账结果清空，商户永远看不到本次改了哪几项
    await loadDevice(false, true);
  } catch (e) {
    // 2026-12-15 审查 P2：台账已变化（409）⇒ 必须刷新最新账面，否则商户对着旧数字再提交还是 409
    const status = (e as { status?: number } | null)?.status;
    // 有 HTTP 状态=服务端已明确裁决（业务拒绝/已提交），清键让下次成为新意图；
    // 无状态=传输失败结果未知，保留键重试，服务端按同键核对防重复调账。
    if (status != null) {
      stocktakeClientRequestNo = '';
      stocktakeClientRequestFingerprint = '';
    }
    if (snapshot.deviceId !== deviceId.value) return;
    if (status === 409) {
      await loadDevice(false, true);
      showLongError(e, '台账已变化或该盘点已提交，已刷新最新账面，请重新核对后再提交');
    } else {
      showLongError(e, '盘点提交失败');
    }
  } finally {
    submittingDoor.value = false;
  }
}
</script>

<template>
  <view>
    <app-nav-bar title="柜机盘点" home-url="/pages/home/home" />
    <view class="page-body" :class="{ 'page-body-dock': showDock }">
      <view v-if="!canStocktake" class="card"
        ><text class="err">{{
          meFromServer ? '当前账号无盘点权限' : '网络异常，暂时无法确认权限，请重试'
        }}</text>
        <!-- R9-化妆3：弱网不可知给页内重试（刷 me，模板响应式切换） -->
        <view
          v-if="!meFromServer"
          role="button"
          class="retry-hit"
          @click="refreshMerchantMe().catch(() => {})"
          >重试</view
        >
      </view>
      <template v-else>
        <!-- ① 柜机身份：已选柜只占一条；未选柜就是整块扫码入口 -->
        <view class="card">
          <view v-if="!deviceId" class="scan-entry">
            <view class="scan-mark" aria-hidden="true"><text class="scan-mark-txt">扫</text></view>
            <text class="scan-title">扫描柜机二维码开始盘点</text>
            <text class="scan-hint">扫码后自动开门；盘点不涉及结算，开门与关门全程留痕</text>
            <app-button label="扫码识别柜机" :loading="scanning" @click="scanDevice" />
          </view>
          <view v-else class="cabinet-head">
            <image
              class="cabinet-thumb"
              src="/static/device-default.png"
              mode="aspectFill"
              aria-hidden="true"
            />
            <view class="cabinet-id">
              <!-- 名称与「重新扫码」同一行，编号/柜型独占整卡宽度：
                   否则右侧按钮会把状态文字挤成「…按商品 / 盘点」这种断字换行 -->
              <view class="cabinet-name-row">
                <text class="cabinet-name">{{ deviceName || deviceId }}</text>
                <app-button
                  variant="text"
                  size="sm"
                  :block="false"
                  label="重新扫码"
                  :loading="scanning"
                  @click="scanDevice"
                />
              </view>
              <!-- 无名称时 deviceName 已兜底成编号，再单列一行编号就成了同一串重复两遍 -->
              <text v-if="deviceName && deviceName !== deviceId" class="cabinet-code">{{
                deviceId
              }}</text>
              <text class="cabinet-state" :class="isDoorCabinet ? 'is-ok' : 'is-warn'">
                {{
                  gatherError === 'forbidden'
                    ? '无权限查看该柜机，请联系管理员'
                    : gatherError === 'network'
                      ? '网络异常，暂时无法确认柜型，请重试'
                      : isDoorCabinet
                        ? '开门柜 · 按商品盘点'
                        : '不支持在线盘点 · 仅智能识别柜可按商品盘点'
                }}
              </text>
            </view>
          </view>
        </view>

        <template v-if="deviceId && isDoorCabinet">
          <!-- ② 现场两件事：开门 + 留证，并排一次点完 -->
          <view class="op-grid">
            <view class="op-tile">
              <text class="op-label">盘点开门</text>
              <app-button :loading="opening" label="开门" @click="openDoor" />
            </view>
            <view class="op-tile" :class="{ 'is-done': !!evidenceUrl }">
              <text class="op-label">盘点凭证</text>
              <app-button
                variant="outline"
                :loading="uploadingEvidence"
                :label="evidenceUrl ? '已拍·重拍' : '拍现场照'"
                @click="chooseEvidence"
              />
            </view>
          </view>
          <text class="op-hint"
            >扫柜机码即自动开门，此按钮为手动兜底（带确认）；凭证需拍到柜内商品。盘亏须选责任方，超阈值转审批、阈值内落报损台账；盘盈可录生产/到期日，按小额免审/待审批/待核保质期处理，待核批次核实效期后才可售。</text
          >

          <view v-if="hasLossDiff" class="card">
            <text class="section">盘亏责任方（必填）</text>
            <picker
              :range="RESPONSIBLE_PARTIES"
              range-key="label"
              :value="responsiblePartyIndex"
              @change="onResponsiblePartyChange"
            >
              <view class="meta">{{
                RESPONSIBLE_PARTIES.find((x) => x.value === responsibleParty)?.label ||
                '请选择责任方（可填待认定）'
              }}</view>
            </picker>
          </view>

          <!-- ③ 实盘清单：台账与差值就在数量旁边 -->
          <view class="card">
            <view class="list-head">
              <text class="section">商品实盘</text>
              <text class="list-stat">{{ goods.length }} 项 · 待调 {{ pendingCount }}</text>
            </view>
            <!-- B9 一键一致/只看差异 -->
            <view
              v-if="goods.length"
              class="st-tools"
              style="display: flex; gap: var(--gap-sm); flex-wrap: wrap; margin: 12rpx 0"
            >
              <app-button
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                label="一键一致"
                @click="fillAllConsistent"
              />
              <app-button
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                :label="diffOnly ? '显示全部' : '只看差异'"
                @click="diffOnly = !diffOnly"
              />
            </view>
            <text v-if="loading" class="meta">{{ UI_COPY.loading }}</text>

            <!-- 本次调账结果：提交后刷新台账也要保住这块（此前被 loadDevice 清空成死代码） -->
            <view v-if="doorPendingResult?.length" class="result-box pending-box">
              <view class="result-head">
                <text class="result-title">盘盈待平台审批</text>
                <text class="result-count"
                  >{{ doorPendingResult.length }} 项{{
                    doorPendingDocNo ? ` · ${doorPendingDocNo}` : ''
                  }}</text
                >
              </view>
              <text class="pending-tip"
                >盘盈不会立即入可售库存，平台审批通过后生成盘盈凭据才可售。</text
              >
              <view v-for="r in doorPendingResult" :key="'p-' + r.skuId" class="result-row">
                <text class="result-name">{{ r.skuName || r.skuId }}</text>
                <text class="result-flow">{{ r.quantityBefore }} → {{ r.countedQuantity }}</text>
                <text class="result-delta is-up">{{ r.delta > 0 ? '+' : '' }}{{ r.delta }}</text>
              </view>
            </view>
            <!-- 2026-12-31：盘盈三类区分（小额免审已入账 / 待核保质期） -->
            <view v-if="doorAutoGainResult?.length" class="result-box">
              <view class="result-head">
                <text class="result-title">小额免审已入账</text>
                <text class="result-count">{{ doorAutoGainResult.length }} 项</text>
              </view>
              <text class="pending-tip">小额盘盈免审通过，效期可售，已生成可售批次。</text>
              <view v-for="r in doorAutoGainResult" :key="'ag-' + r.skuId" class="result-row">
                <text class="result-name">{{ r.skuName || r.skuId }}</text>
                <text class="result-flow">{{ r.quantityBefore }} → {{ r.countedQuantity }}</text>
                <text class="result-delta is-up">+{{ r.delta }}</text>
              </view>
            </view>
            <view v-if="doorBlockedGainResult?.length" class="result-box pending-box">
              <view class="result-head">
                <text class="result-title">盘盈待核保质期</text>
                <text class="result-count"
                  >{{ doorBlockedGainResult.length }} 项{{
                    doorBlockedGainResult[0]?.docNo ? ` · ${doorBlockedGainResult[0].docNo}` : ''
                  }}</text
                >
              </view>
              <text class="pending-tip"
                >盘盈已入账但批次已冻结（未录效期或效期不可售），需运营在后台核实效期放行后才可售。</text
              >
              <view v-for="r in doorBlockedGainResult" :key="'bg-' + r.skuId" class="result-row">
                <text class="result-name">{{ r.skuName || r.skuId }}</text>
                <text class="result-flow">{{ r.quantityBefore }} → {{ r.countedQuantity }}</text>
                <text class="result-delta is-up">待核保质期</text>
              </view>
            </view>
            <view v-if="doorPendingLossResult?.length" class="result-box pending-box">
              <view class="result-head">
                <text class="result-title">盘亏待审批</text>
                <text class="result-count"
                  >{{ doorPendingLossResult.length }} 项{{
                    doorLossDocNo ? ` · ${doorLossDocNo}` : ''
                  }}</text
                >
              </view>
              <text class="pending-tip"
                >盘亏超过审批阈值，库存暂未变动；平台审批通过后落报损台账。</text
              >
              <view v-for="r in doorPendingLossResult" :key="'pl-' + r.skuId" class="result-row">
                <text class="result-name">{{ r.skuName || r.skuId }}</text>
                <text class="result-flow">{{ r.quantityBefore }} → {{ r.countedQuantity }}</text>
                <text class="result-delta is-down">{{ r.delta }}</text>
              </view>
            </view>
            <!-- E-02：服务端下发的在途盘盈单（刷新/重进页面仍可见，审批通过后自动消失） -->
            <view v-if="persistedPendingGoods.length" class="result-box pending-box">
              <view class="result-head">
                <text class="result-title">待审批盘盈</text>
                <text class="result-count"
                  >{{ persistedPendingGoods.length }} 项{{
                    persistedPendingDocNos.length ? ` · ${persistedPendingDocNos.join('、')}` : ''
                  }}</text
                >
              </view>
              <text class="pending-tip"
                >平台审批通过前不会入可售库存；如已审批仍显示，请下拉刷新。</text
              >
              <view v-for="g in persistedPendingGoods" :key="'pp-' + g.skuId" class="result-row">
                <text class="result-name">{{ g.skuName || g.skuId }}</text>
                <text class="result-flow">台账 {{ g.quantity ?? '—' }}</text>
                <text class="result-delta is-up">待审批</text>
              </view>
            </view>
            <view v-if="doorResult?.length" class="result-box">
              <view class="result-head">
                <text class="result-title">本次已调账</text>
                <text class="result-count"
                  >{{ doorResult.length }} 项{{
                    doorLossDocNo && !doorLossPending ? ` · 报损台账 ${doorLossDocNo}` : ''
                  }}</text
                >
              </view>
              <view v-for="r in doorResult" :key="r.skuId" class="result-row">
                <text class="result-name">{{ r.skuName || r.skuId }}</text>
                <text class="result-flow">{{ r.quantityBefore }} → {{ r.quantityAfter }}</text>
                <text class="result-delta" :class="r.delta > 0 ? 'is-up' : 'is-down'">
                  {{ r.delta > 0 ? '+' : '' }}{{ r.delta }}
                </text>
              </view>
            </view>

            <text v-if="diffOnly && !visibleGoods.length" class="meta"
              >无差异行，实盘与台账一致</text
            >
            <view v-for="g in visibleGoods" :key="g.skuId" class="goods-row">
              <image
                v-if="g.imageUrl"
                :src="g.imageUrl"
                mode="aspectFill"
                class="goods-img"
                @error="g.imageUrl = null"
              />
              <view v-else class="goods-img goods-img-fallback">
                <text>{{ (g.skuName || g.skuId).slice(0, 1) }}</text>
              </view>
              <view class="goods-main">
                <text class="goods-name">{{ g.skuName || g.skuId }}</text>
                <view class="goods-facts">
                  <text class="book">台账 {{ g.quantity ?? '—' }}</text>
                  <text v-if="g.pendingApproval" class="delta is-up"
                    >待审批{{ g.pendingApprovalDocNo ? ` ${g.pendingApprovalDocNo}` : '' }}</text
                  >
                  <text v-if="isBlank(g)" class="delta is-blank">未填</text>
                  <text v-else-if="diffMap[g.skuId] === 0" class="delta is-same">一致</text>
                  <text
                    v-else-if="diffMap[g.skuId] != null"
                    class="delta"
                    :class="(diffMap[g.skuId] ?? 0) > 0 ? 'is-up' : 'is-down'"
                  >
                    差 {{ (diffMap[g.skuId] ?? 0) > 0 ? '+' : '' }}{{ diffMap[g.skuId] }}
                  </text>
                </view>
                <!-- 盘盈行录实物生产/到期日期（未录或效期不可售 → 待核保质期） -->
                <view v-if="(diffMap[g.skuId] ?? 0) > 0" class="gain-dates">
                  <picker
                    mode="date"
                    :value="gainProductionDates[g.skuId] || todayText"
                    @change="onGainDateChange(g, 'production', $event)"
                  >
                    <text class="date-pill"
                      >生产 {{ gainProductionDates[g.skuId] || '选填' }}</text
                    >
                  </picker>
                  <picker
                    mode="date"
                    :value="gainExpiryDates[g.skuId] || todayText"
                    @change="onGainDateChange(g, 'expiry', $event)"
                  >
                    <text class="date-pill">到期 {{ gainExpiryDates[g.skuId] || '选填' }}</text>
                  </picker>
                </view>
              </view>
              <view class="stepper">
                <text
                  class="step-btn"
                  role="button"
                  aria-label="减少实盘数量"
                  hover-class="step-btn-hover"
                  @click="adjustQty(g, -1)"
                  >−</text
                >
                <input
                  v-model="goodsInputs[g.skuId]"
                  class="step-input"
                  type="number"
                  placeholder="—"
                />
                <text
                  class="step-btn"
                  role="button"
                  aria-label="增加实盘数量"
                  hover-class="step-btn-hover"
                  @click="adjustQty(g, 1)"
                  >+</text
                >
              </view>
            </view>
            <text v-if="!loading && !goods.length" class="meta">暂无在架商品</text>
          </view>
        </template>

        <!-- 不支持在线盘点：说明已并入上方柜机条的状态行，这里不再重复一张红字卡 -->
      </template>
    </view>

    <!-- ④ 吸底提交：长清单不用滚到底，条上先告诉你要动几项 -->
    <view v-if="showDock" class="dock">
      <view class="dock-stat">
        <text v-if="pendingCount" class="dock-num">{{ pendingCount }}</text>
        <text class="dock-label">{{ pendingCount ? ' 项待调账' : '与台账一致' }}</text>
      </view>
      <app-button
        class="dock-btn"
        :block="false"
        :disabled="!pendingCount"
        :loading="submittingDoor"
        label="提交实盘调账"
        @click="submitDoorStocktake"
      />
    </view>
  </view>
</template>

<style scoped>
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
}
/* 吸底条占位：否则最后一行商品被压在提交条下面 */
.page-body-dock {
  padding-bottom: calc(200rpx + env(safe-area-inset-bottom));
}
.meta {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
}
.err {
  color: var(--danger);
  font-size: var(--font-size-md);
}

/* —— ① 扫码入口 / 柜机身份 —— */
.scan-entry {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12rpx;
  padding: var(--gap-sm) 0 var(--gap-xs);
}
.scan-mark {
  width: 104rpx;
  height: 104rpx;
  border-radius: var(--radius-card);
  /* 纯 --brand-soft 在白色卡片上几乎看不出块形，用更深一档的 mist 才有「入口」的分量 */
  background: var(--brand-mist);
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4rpx;
}
.scan-mark-txt {
  font-size: 44rpx;
  font-weight: 700;
  color: var(--brand);
}
.scan-title {
  font-size: var(--font-size-lg);
  font-weight: 650;
  color: var(--color-text-primary);
}
.scan-hint {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
  text-align: center;
  line-height: 1.5;
  margin-bottom: 12rpx;
}
.cabinet-head {
  display: flex;
  align-items: center;
  gap: 20rpx;
}
.cabinet-thumb {
  width: 88rpx;
  height: 88rpx;
  border-radius: var(--radius-panel);
  flex-shrink: 0;
  background: var(--surface-muted);
}
.cabinet-id {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}
.cabinet-name-row {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
}
.cabinet-name {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--color-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cabinet-code {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
}
.cabinet-state {
  font-size: var(--font-size-sm);
  font-weight: 600;
  line-height: 1.45;
}
.cabinet-state.is-ok {
  color: var(--brand);
}
.cabinet-state.is-warn {
  color: var(--warning);
}

/* —— ② 开门 / 凭证 并排 —— */
.op-grid {
  display: flex;
  gap: var(--gap-sm);
  margin-bottom: 12rpx;
}
.op-tile {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12rpx;
  padding: 20rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: 0 2rpx 12rpx rgba(15, 23, 42, 0.04);
}
/* 凭证已拍：左侧一道品牌色细边，扫一眼就知道「这步做完了」 */
.op-tile.is-done {
  box-shadow:
    inset 3rpx 0 0 var(--brand),
    0 2rpx 12rpx rgba(15, 23, 42, 0.04);
}
.op-label {
  font-size: var(--font-size-sm);
  font-weight: 650;
  color: var(--color-text-secondary);
}
.op-hint {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
  line-height: 1.5;
  padding: 0 4rpx;
  margin-bottom: 20rpx;
}

/* —— ③ 实盘清单 —— */
.list-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12rpx;
  margin-bottom: 4rpx;
}
.list-stat {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
}
.goods-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: 18rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.goods-row:last-child {
  border-bottom: none;
}
.goods-img {
  width: 80rpx;
  height: 80rpx;
  border-radius: var(--radius-panel);
  flex-shrink: 0;
  background: var(--surface-muted);
}
.goods-img-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--brand-soft);
  color: var(--brand);
  font-size: 36rpx;
  font-weight: 600;
}
.goods-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6rpx;
}
.goods-name {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--color-text-primary);
  line-height: 1.35;
}
.goods-facts {
  display: flex;
  align-items: center;
  gap: 10rpx;
  flex-wrap: wrap;
}
.book {
  font-size: var(--font-size-xs);
  color: var(--color-text-secondary);
}
.delta {
  font-size: var(--font-size-xs);
  font-weight: 700;
  padding: 2rpx 10rpx;
  border-radius: var(--radius-tag);
}
.delta.is-up {
  color: var(--brand);
  background: var(--brand-soft);
}
.delta.is-down {
  color: var(--warning);
  background: var(--warning-soft);
}
.delta.is-same {
  color: var(--color-text-muted);
  background: var(--surface-muted);
}
.delta.is-blank {
  color: var(--warning);
  background: var(--warning-soft);
}

/* 数量步进：视觉 56rpx，热区靠 ::after 撑到 92rpx（门禁口径 88rpx，同 ReplenishLinesSection） */
.stepper {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  padding: 4rpx;
  border-radius: var(--radius-pill);
  background: var(--brand-soft);
}
.step-btn {
  position: relative;
  width: 56rpx;
  height: 56rpx;
  line-height: 56rpx;
  text-align: center;
  border-radius: 50%;
  background: var(--card-bg);
  color: var(--brand);
  font-size: var(--font-size-lg);
  font-weight: 700;
}
.step-btn::after {
  content: '';
  position: absolute;
  inset: -18rpx;
}
.step-btn-hover {
  background: var(--brand-mist);
}
.step-input {
  width: 88rpx;
  height: 56rpx;
  min-height: 56rpx;
  text-align: center;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--color-text-primary);
}

/* —— 本次调账结果 —— */
.result-box {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
  margin: var(--gap-sm) 0 var(--gap-xs);
  padding: 20rpx;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
}
.pending-box {
  background: var(--warning-soft);
}
.pending-tip {
  font-size: var(--font-size-xs);
  color: var(--color-text-secondary);
  line-height: 1.45;
}
.result-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}
.result-title {
  font-size: var(--font-size-body);
  font-weight: 700;
  color: var(--brand-deep);
}
.result-count {
  font-size: var(--font-size-xs);
  color: var(--brand-deep);
}
.result-row {
  display: flex;
  align-items: center;
  gap: 12rpx;
}
.result-name {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-sm);
  color: var(--color-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.result-flow {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
}
.result-delta {
  font-size: var(--font-size-sm);
  font-weight: 700;
  min-width: 56rpx;
  text-align: right;
}
.result-delta.is-up {
  color: var(--brand);
}
.result-delta.is-down {
  color: var(--warning);
}

/* —— ④ 吸底提交条 —— */
.dock {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  gap: 20rpx;
  padding: var(--gap-sm) var(--page-gutter) calc(var(--gap-sm) + env(safe-area-inset-bottom));
  background: var(--card-bg);
  border-top: 1rpx solid var(--color-border-subtle);
  box-shadow: 0 -4rpx 20rpx rgba(15, 23, 42, 0.06);
}
.dock-stat {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
}
.dock-num {
  font-size: var(--font-size-h3);
  font-weight: 700;
  color: var(--warning);
  line-height: 1;
}
.dock-label {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
}
.dock-btn {
  flex: 0 0 auto;
  /* 尺寸写在本类上：app-button 的 88rpx 在组件样式里，页面这层看不见 ⇒ 触控门禁会把它
     算成「量不出热区的可点类」（实测 285→286）。这里显式重复一次，判据可证。 */
  min-width: 88rpx;
  min-height: 88rpx;
}

/* R9-化妆3 配套：重试钮显式热区（88rpx），不进触控棘轮「量不出」桶 */
.retry-hit {
  color: var(--color-warning);
  display: inline-block;
  min-width: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
}
.gain-dates {
  display: flex;
  gap: 12rpx;
  margin-top: 8rpx;
  flex-wrap: wrap;
}
.date-pill {
  font-size: var(--font-size-sm);
  color: var(--color-text-secondary);
  border: 1rpx solid var(--surface-muted);
  border-radius: 999rpx;
  padding: 4rpx 14rpx;
}
</style>
