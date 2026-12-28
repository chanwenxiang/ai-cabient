<template>
  <view class="page">
    <app-nav-bar title="备货汇总" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading" class="empty-inline">{{ loadingLabel('备货汇总') }}</view>
      <view v-else-if="error" class="card">
        <error-state title="备货汇总加载失败" hint="点下方按钮重试" @retry="load" />
      </view>
      <view v-else-if="!rows.length" class="card">
        <empty-state title="没有可汇总的备货单" hint="生成备货单后，这里按商品合并成拣货清单" />
      </view>
      <block v-else>
        <view class="card head-card">
          <text class="head-title">跨单按商品汇总</text>
          <text class="meta">组织：{{ orgName }} · 未撤销的备货单（含待锁定与已锁定）</text>
          <!-- 🔴 2026-12-15 审查 P2-1：汇总被 200 张窗口截断时合计是**少算的**，必须讲明白 -->
          <text v-if="summary?.truncated" class="meta meta-warn"
            >备货单超过单页 200 张，上面的合计与下方清单只统计了最近的部分（会比实际少）</text
          >
          <view class="kpi-row">
            <view class="kpi">
              <text class="kpi-label">备货单</text>
              <text class="kpi-val">{{ summary?.orderCount ?? '—' }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">货柜</text>
              <text class="kpi-val">{{ summary?.deviceCount ?? '—' }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">商品</text>
              <text class="kpi-val">{{ summary?.skuCount ?? '—' }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">{{ multiUnit ? '确认合计·多单位' : '确认合计' }}</text>
              <text class="kpi-val is-brand"
                >{{ summary?.confirmUnits ?? '—' }}{{ unitSuffix }}</text
              >
            </view>
          </view>
        </view>

        <view class="card">
          <view class="list-head">
            <text class="list-title">拣货清单（{{ rows.length }} 种）</text>
            <text class="list-tip">按商品名称排序</text>
          </view>
          <view v-for="(row, idx) in rows" :key="row.skuId || `row-${idx}`" class="line-row">
            <image
              v-if="row.imageUrl"
              class="sku-thumb"
              :src="thumbUrl(row.imageUrl, 200)"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback">
              <text class="sku-thumb-text">{{
                (row.skuName || row.skuId || '?').slice(0, 1)
              }}</text>
            </view>
            <view class="line-copy">
              <text class="sku-name">{{ row.skuName }}</text>
              <text v-if="row.barcode" class="sku-meta">条形码 {{ row.barcode }}</text>
              <text class="sku-meta">{{ row.deviceNames.join('、') }}</text>
            </view>
            <view class="line-qty">
              <view class="qty-main">
                <text class="qty-val">{{ row.confirmQty ?? '—' }}</text>
                <text class="qty-unit">{{ row.unit }}</text>
              </view>
              <text
                v-if="
                  row.confirmQty != null && prepPackUnitsText(row.confirmQty, row.packQty, row.unit)
                "
                class="qty-pack"
                >{{ prepPackUnitsText(row.confirmQty ?? 0, row.packQty, row.unit) }}</text
              >
            </view>
          </view>
        </view>

        <app-button
          :loading="exporting"
          :label="exporting ? '正在生成清单图片…' : '生成清单图片（保存到相册）'"
          @click="exportImages"
        />
        <text class="foot-tip"
          >清单按商品合并全部未撤销备货单；行数多时自动分多张图，可保存后转发。</text
        >
      </block>

      <!-- 离屏画布：只用于绘制清单图片，不参与布局 -->
      <canvas type="2d" id="summaryCanvas" class="summary-canvas" />
    </view>
  </view>
</template>

<script setup lang="ts">
/**
 * 备货汇总（CB-104「汇总」+「打印」）：跨单按商品合并全部未撤销备货单，
 * 小程序无云打印，按台账结论用「生成备货清单图片（可保存/转发）」替代。
 */
import { computed, ref } from 'vue';
import { onLoad, onShow } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import ErrorState from '@aicabinet/shared-uni/components/error-state.vue';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { prepPackUnitsText } from '@/utils/prep-pack';
import { getOrgFilter, reconcileOrgFilter } from '@/utils/org-filter';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { showLongError, showSuccess } from '@/utils/notify';
import type { OpenApiMerchantPrepSummaryDto } from '@aicabinet/shared-types';

interface SummaryRow {
  skuId: string;
  skuName: string;
  imageUrl: string;
  barcode: string;
  unit: string;
  /** 件装数（CB-061）：1 件 = packQty 个单位 */
  packQty: number;
  confirmQty: number | null;
  deviceNames: string[];
}

const loading = ref(true);
const exporting = ref(false);
const error = ref('');
const summary = ref<OpenApiMerchantPrepSummaryDto | null>(null);
const rows = computed<SummaryRow[]>(() =>
  (summary.value?.items || []).map((r) => ({
    skuId: String(r.skuId || ''),
    skuName: String(r.skuName || '').trim() || '未知商品',
    imageUrl: String(r.imageUrl || ''),
    barcode: String(r.barcode || ''),
    unit: String(r.unit || '支'),
    packQty: Math.trunc(Number(r.packQty)) > 0 ? Math.trunc(Number(r.packQty)) : 1,
    confirmQty:
      r.confirmQty == null || !Number.isFinite(Number(r.confirmQty)) ? null : Number(r.confirmQty),
    deviceNames: (r.deviceNames || []).map((d) => String(d))
  }))
);

const { me, refresh: refreshMe } = useMerchantMe();
/** 当前汇总所属组织（'' = 全部组织）；与 getOrgFilter() 不一致即旧汇总作废 */
const loadedOrgId = ref<string | null>(null);
const orgName = computed(() => {
  const org = loadedOrgId.value ?? getOrgFilter();
  if (!org) return '全部组织';
  const hit = (me.value?.merchants || []).find((m) => m.merchantId === org);
  return hit?.merchantName || '所选组织';
});
// M-15：多页导出中途失败要能续传，避免重试重复保存已完成页。
let exportResumeKey = '';
let exportSavedPages = 0;

let loadSeq = 0;
let booted = false;

onLoad(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  booted = true;
  await load();
});

// 2026-12-27 P1：切组织/备货变更后回本页必须按当前组织重拉——
// 只 onLoad 拉数时旧组织汇总会冒充当前组织，导出图也跟着错。
onShow(() => {
  if (!booted) return;
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load();
});

async function load() {
  const seq = ++loadSeq;
  // 先核组织可见性（me 拉不到时 reconcile 不清，保留原选择）
  try {
    await refreshMe();
  } catch {
    /* 弱网：组织名/可见性不可知，不阻断汇总 */
  }
  if (seq !== loadSeq) return;
  const org = reconcileOrgFilter((me.value?.merchants || []).map((m) => m.merchantId));
  if (loadedOrgId.value !== null && loadedOrgId.value !== org) {
    // 组织变了：旧汇总与导出续传一律作废，绝不拿旧图续传新组织清单
    summary.value = null;
    exportResumeKey = '';
    exportSavedPages = 0;
  }
  loading.value = true;
  error.value = '';
  try {
    // 2026-12-15 审查 P2：汇总按所选组织收窄（服务端聚合，前端无法自行重算）
    const next = await merchantApi.prepOrderSummary(org || undefined);
    if (seq !== loadSeq) return;
    // 拉取期间组织又被切走：本份已过期，丢弃并按新组织重拉
    if (getOrgFilter() !== org) {
      void load();
      return;
    }
    summary.value = next;
    loadedOrgId.value = org;
  } catch {
    if (seq !== loadSeq) return;
    // 页内 error-state 已给可见错误与重试入口；不再叠一层 toast/modal
    summary.value = null;
    loadedOrgId.value = org;
    error.value = 'load-failed';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

// ── 清单图片 ────────────────────────────────────────────────────────────────

/**
 * 小票风格（用户 2026-12-15 拍板）：窄长竖版、标题居中、虚线分隔、数量右对齐，
 * 适合转发给仓管或直接打印。
 */
const PAGE_ROWS = 16;
const CANVAS_W = 320;
const PAD = 20;
const HEAD_H = 196;
const ROW_H = 56;
const FOOT_H = 76;

function canvasHeight(rowCount: number) {
  return HEAD_H + Math.max(1, rowCount) * ROW_H + FOOT_H;
}

function getCanvasNode(): Promise<any> {
  return new Promise((resolve, reject) => {
    uni
      .createSelectorQuery()
      .select('#summaryCanvas')
      .fields({ node: true, size: true }, () => {})
      .exec((res) => {
        const item = res && res[0];
        if (item && item.node) resolve(item.node);
        else reject(new Error('canvas 不可用'));
      });
  });
}

function truncate(ctx: any, text: string, maxWidth: number) {
  if (ctx.measureText(text).width <= maxWidth) return text;
  let out = text;
  while (out.length > 1 && ctx.measureText(out + '…').width > maxWidth) {
    out = out.slice(0, -1);
  }
  return out + '…';
}

/** 汇总口径的单位：单一单位直接带出，多单位交给文案说「多单位」（不能把支/瓶混成一个数） */
const unitList = computed(() => {
  const set: string[] = [];
  for (const r of rows.value) {
    const u = String(r.unit || '').trim();
    if (u && !set.includes(u)) set.push(u);
  }
  return set;
});
const singleUnit = computed(() => (unitList.value.length === 1 ? unitList.value[0] : ''));
/** 合计后缀：单单位「3支」；无单位/多单位只留数字（多单位另给提示） */
const unitSuffix = computed(() => (singleUnit.value ? singleUnit.value : ''));
const multiUnit = computed(() => unitList.value.length > 1);

function dashedLine(ctx: any, y: number, W: number) {
  ctx.save();
  ctx.setLineDash([4, 4]);
  ctx.strokeStyle = '#cbd5e1';
  ctx.beginPath();
  ctx.moveTo(PAD, y);
  ctx.lineTo(W - PAD, y);
  ctx.stroke();
  ctx.restore();
}

interface ExportSnapshot {
  rows: SummaryRow[];
  orgName: string;
  orderCount: number | null;
  deviceCount: number | null;
  skuCount: number | null;
  confirmUnits: number | null;
  truncated: boolean;
  singleUnit: string;
  multiUnit: boolean;
}
function drawPage(
  ctx: any,
  pageRows: SummaryRow[],
  pageNo: number,
  pageTotal: number,
  snap: ExportSnapshot
) {
  const W = CANVAS_W;
  const H = canvasHeight(pageRows.length);
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, W, H);

  // 票头：居中标题 + 两行小字 + 虚线
  ctx.textAlign = 'center';
  ctx.fillStyle = '#0f172a';
  ctx.font = 'bold 18px sans-serif';
  ctx.fillText('备货汇总清单', W / 2, 32);

  ctx.fillStyle = '#64748b';
  ctx.font = '11px sans-serif';
  const s = snap;
  const unitText = snap.singleUnit ? snap.singleUnit : snap.multiUnit ? '多单位' : '';
  // 2026-12-27 P1：导出图必须自带组织名与截断警告——图会被转发，
  // 脱离页面后看似完整的少算清单比没有清单更危险。
  ctx.fillText(truncate(ctx, `组织：${snap.orgName}`, W - PAD * 2), W / 2, 52);
  ctx.fillText(
    `${s.orderCount ?? '—'} 张单 · ${s.deviceCount ?? '—'} 台柜 · ${s.skuCount ?? '—'} 种商品`,
    W / 2,
    68
  );
  ctx.fillText(`确认合计 ${s.confirmUnits ?? '—'}${unitText ? ` ${unitText}` : ''}`, W / 2, 84);
  ctx.fillText(`生成时间 ${nowText()}`, W / 2, 100);
  if (s.truncated) {
    ctx.fillStyle = '#b45309';
    ctx.font = 'bold 11px sans-serif';
    ctx.fillText('⚠ 备货单超过 200 张，本图只统计最近部分，合计会比实际少', W / 2, 118);
    ctx.fillStyle = '#64748b';
    ctx.font = '11px sans-serif';
  }
  ctx.textAlign = 'left';

  dashedLine(ctx, 132, W);

  // 表头
  ctx.fillStyle = '#94a3b8';
  ctx.font = '11px sans-serif';
  ctx.fillText('商品', PAD, 150);
  ctx.textAlign = 'right';
  ctx.fillText('数量', W - PAD, 150);
  ctx.textAlign = 'left';
  dashedLine(ctx, 158, W);

  let y = HEAD_H - 14;
  for (const row of pageRows) {
    ctx.fillStyle = '#0f172a';
    ctx.font = 'bold 13px sans-serif';
    const qtyText = row.confirmQty == null ? '—' : `${row.confirmQty}${row.unit}`;
    ctx.fillText(truncate(ctx, row.skuName, W - PAD * 2 - 52), PAD, y + 18);

    ctx.fillStyle = '#64748b';
    ctx.font = '10px sans-serif';
    const sub = [row.barcode ? row.barcode : '', row.deviceNames.join('、')]
      .filter(Boolean)
      .join(' · ');
    ctx.fillText(truncate(ctx, sub, W - PAD * 2 - 52), PAD, y + 34);

    ctx.fillStyle = '#0f172a';
    ctx.font = 'bold 15px sans-serif';
    ctx.textAlign = 'right';
    const conv =
      row.confirmQty == null ? '' : prepPackUnitsText(row.confirmQty, row.packQty, row.unit);
    ctx.fillText(qtyText, W - PAD, conv ? y + 20 : y + 24);
    if (conv) {
      ctx.fillStyle = '#94a3b8';
      ctx.font = '10px sans-serif';
      ctx.fillText(conv, W - PAD, y + 36);
    }
    ctx.textAlign = 'left';

    y += ROW_H;
  }

  dashedLine(ctx, y + 8, W);

  // 票尾：合计（全部单，不随分页变化）+ 页码
  ctx.fillStyle = '#0f172a';
  ctx.font = 'bold 14px sans-serif';
  ctx.fillText('合计', PAD, y + 32);
  ctx.textAlign = 'right';
  ctx.fillText(`${s.confirmUnits ?? '—'}${unitText ? ` ${unitText}` : ''}`, W - PAD, y + 32);
  ctx.textAlign = 'center';
  if (snap.multiUnit) {
    ctx.fillStyle = '#94a3b8';
    ctx.font = '10px sans-serif';
    ctx.fillText('含多种计量单位，明细见上行', W / 2, y + 50);
  }
  ctx.fillStyle = '#94a3b8';
  ctx.font = '10px sans-serif';
  if (s.truncated) {
    ctx.fillStyle = '#b45309';
    ctx.font = 'bold 10px sans-serif';
    ctx.fillText('⚠ 清单不完整：只统计最近 200 张备货单', W / 2, H - 30);
    ctx.fillStyle = '#94a3b8';
    ctx.font = '10px sans-serif';
  }
  ctx.fillText(`第 ${pageNo} / ${pageTotal} 页`, W / 2, H - 16);
  ctx.textAlign = 'left';
}

function nowText() {
  // 打印时间戳必须与展示层同源（东八区）：直接取 getFullYear/getHours 是**设备本地时区**，
  // 手机时区不是东八区时会打出错时间（check:mp-local-date-parts 判据）。
  return formatDateTimeMinute(new Date());
}

function saveToAlbum(filePath: string): Promise<void> {
  return new Promise((resolve, reject) => {
    uni.saveImageToPhotosAlbum({
      filePath,
      success: () => resolve(),
      fail: (err: any) => {
        const msg = String(err?.errMsg || '');
        // 原始 errMsg 不直出（平台英文串）；授权被拒给设置引导，其余给固定文案
        if (msg.includes('auth') || msg.includes('deny')) {
          uni.showModal({
            title: '需要相册权限',
            content: '请在设置里打开「保存到相册」后再试',
            confirmText: '去设置',
            success: (r) => {
              if (r.confirm) uni.openSetting({});
              reject(new Error('未授权'));
            },
            fail: () => reject(new Error('未授权'))
          });
          return;
        }
        reject(new Error('保存失败'));
      }
    });
  });
}

async function exportImages() {
  if (exporting.value || !rows.value.length) return;
  exporting.value = true;
  // 导出全程用快照：导出中途 onShow 重拉替换 rows/summary 不得把新旧页拼成一张清单
  const snap: ExportSnapshot = {
    rows: rows.value.map((r) => ({ ...r, deviceNames: [...r.deviceNames] })),
    orgName: orgName.value,
    orderCount: summary.value?.orderCount ?? null,
    deviceCount: summary.value?.deviceCount ?? null,
    skuCount: summary.value?.skuCount ?? null,
    confirmUnits: summary.value?.confirmUnits ?? null,
    truncated: !!summary.value?.truncated,
    singleUnit: singleUnit.value,
    multiUnit: multiUnit.value
  };
  const total = Math.ceil(snap.rows.length / PAGE_ROWS);
  // 续传键纳入组织/柜名/单位/条码/截断：任一变了都不是同一张清单，不得续传旧页
  const resumeKey = [
    loadedOrgId.value ?? '',
    orgName.value,
    summary.value?.truncated ? 'truncated' : 'full',
    ...snap.rows.map(
      (r) =>
        `${r.skuId}:${r.skuName}:${r.barcode}:${r.unit}:${r.packQty}:${r.confirmQty ?? '—'}:${r.deviceNames.join('、')}`
    ),
    `#${total}`
  ].join('|');
  if (resumeKey !== exportResumeKey) {
    exportResumeKey = resumeKey;
    exportSavedPages = 0;
  }
  try {
    const canvas = await getCanvasNode();
    const ctx = canvas.getContext('2d');
    const dpr = 2;
    for (let i = exportSavedPages; i < total; i++) {
      const pageRows = snap.rows.slice(i * PAGE_ROWS, (i + 1) * PAGE_ROWS);
      canvas.width = CANVAS_W * dpr;
      canvas.height = canvasHeight(pageRows.length) * dpr;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      drawPage(ctx, pageRows, i + 1, total, snap);
      const filePath = await new Promise<string>((resolve, reject) => {
        uni.canvasToTempFilePath({
          canvasId: 'summaryCanvas',
          canvas,
          fileType: 'png',
          success: (r: any) => resolve(String(r.tempFilePath)),
          fail: () => reject(new Error('生成图片失败'))
        });
      });
      await saveToAlbum(filePath);
      exportSavedPages = i + 1;
    }
    exportSavedPages = 0;
    showSuccess(total > 1 ? `已保存 ${total} 张清单图` : '已保存到相册');
  } catch (e) {
    if (exportSavedPages > 0) {
      showLongError(
        `已保存 ${exportSavedPages}/${total} 张，第 ${exportSavedPages + 1} 张导出失败，可再次点击继续剩余页`,
        '清单图片导出未完成'
      );
    } else {
      showLongError(e, '清单图片生成失败，可先截图');
    }
  } finally {
    exporting.value = false;
  }
}
</script>

<style scoped>
.page {
  min-height: 100%;
  background: var(--page-bg);
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
.head-card {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.head-title {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--text-primary);
}
.meta {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
/* 截断提示：合计少算属于必须看见的信息，用警示色区别于普通说明 */
.meta-warn {
  color: var(--color-warning);
}
.kpi-row {
  display: flex;
  gap: var(--gap-xs);
  margin: var(--gap-xs) 0;
}
.kpi {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: var(--gap-xs) 0;
  border-radius: var(--radius-control);
  background: var(--page-bg);
}
.kpi-label {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
.kpi-val {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.kpi-val.is-brand {
  color: var(--brand);
}
.list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-xs);
}
.list-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.list-tip {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.line-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
}
.line-row:first-of-type {
  border-top: none;
}
.sku-thumb {
  width: 88rpx;
  height: 88rpx;
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  flex-shrink: 0;
}
.sku-thumb--fallback {
  display: flex;
  align-items: center;
  justify-content: center;
}
.sku-thumb-text {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--brand);
}
.line-copy {
  flex: 1;
  min-width: 0;
}
.sku-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.sku-meta {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.line-qty {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2rpx;
}
.qty-main {
  display: flex;
  align-items: baseline;
  gap: 4rpx;
}
.qty-pack {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
  white-space: nowrap;
}
.qty-val {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand);
}
.qty-unit {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.empty-inline {
  padding: var(--gap-lg) 0;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.foot-tip {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  text-align: center;
}
.summary-canvas {
  position: fixed;
  left: -2000rpx;
  top: 0;
  width: 375px;
  height: 100px;
}
</style>
