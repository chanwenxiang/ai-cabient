<template>
  <view class="page">
    <app-nav-bar title="备货汇总" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading" class="empty-inline">{{ loadingLabel('备货汇总') }}</view>
      <view v-else-if="error" class="card">
        <text class="err">{{ error }}</text>
        <text role="button" class="retry-hit" @click="load">重试</text>
      </view>
      <view v-else-if="!rows.length" class="card">
        <empty-state title="没有可汇总的备货单" hint="生成备货单后，这里按商品合并成拣货清单" />
      </view>
      <block v-else>
        <view class="card head-card">
          <text class="head-title">跨单按商品汇总</text>
          <text class="meta">未撤销的备货单（含待锁定与已锁定）</text>
          <view class="kpi-row">
            <view class="kpi">
              <text class="kpi-label">备货单</text>
              <text class="kpi-val">{{ summary?.orderCount }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">货柜</text>
              <text class="kpi-val">{{ summary?.deviceCount }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">商品</text>
              <text class="kpi-val">{{ summary?.skuCount }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">确认合计</text>
              <text class="kpi-val is-brand">{{ summary?.confirmUnits }}</text>
            </view>
          </view>
        </view>

        <view class="card">
          <view class="list-head">
            <text class="list-title">拣货清单（{{ rows.length }} 种）</text>
            <text class="list-tip">按商品名称排序</text>
          </view>
          <view v-for="row in rows" :key="row.skuId" class="line-row">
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
              <text class="qty-val">{{ row.confirmQty }}</text>
              <text class="qty-unit">{{ row.unit }}</text>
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
import { onLoad } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { showLongError, showSuccess } from '@/utils/notify';
import type { OpenApiMerchantPrepOrderSummaryDto } from '@aicabinet/shared-types';

interface SummaryRow {
  skuId: string;
  skuName: string;
  imageUrl: string;
  barcode: string;
  unit: string;
  confirmQty: number;
  deviceNames: string[];
}

const loading = ref(true);
const exporting = ref(false);
const error = ref('');
const summary = ref<OpenApiMerchantPrepOrderSummaryDto | null>(null);
const rows = computed<SummaryRow[]>(() =>
  (summary.value?.items || []).map((r) => ({
    skuId: String(r.skuId || ''),
    skuName: String(r.skuName || r.skuId || ''),
    imageUrl: String(r.imageUrl || ''),
    barcode: String(r.barcode || ''),
    unit: String(r.unit || '件'),
    confirmQty: Number(r.confirmQty) || 0,
    deviceNames: (r.deviceNames || []).map((d) => String(d))
  }))
);

onLoad(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  await load();
});

async function load() {
  loading.value = true;
  error.value = '';
  try {
    summary.value = await merchantApi.prepOrderSummary();
  } catch (e) {
    summary.value = null;
    error.value = '备货汇总加载失败，请重试';
    showLongError(e, '备货汇总加载失败');
  } finally {
    loading.value = false;
  }
}

// ── 清单图片 ────────────────────────────────────────────────────────────────

/** 单页最多行数：canvas 高度有上限，行数多时拆多张图分别保存 */
const PAGE_ROWS = 18;
const CANVAS_W = 375;
const HEAD_H = 118;
const ROW_H = 62;
const FOOT_H = 48;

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

function drawPage(ctx: any, pageRows: SummaryRow[], pageNo: number, pageTotal: number) {
  const W = CANVAS_W;
  const H = canvasHeight(pageRows.length);
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, W, H);

  ctx.fillStyle = '#0f172a';
  ctx.font = 'bold 20px sans-serif';
  ctx.fillText('备货汇总清单', 16, 34);

  ctx.fillStyle = '#64748b';
  ctx.font = '12px sans-serif';
  const s = summary.value;
  ctx.fillText(
    `${s?.orderCount || 0} 张单 · ${s?.deviceCount || 0} 台柜 · ${s?.skuCount || 0} 种商品 · 确认合计 ${s?.confirmUnits || 0}`,
    16,
    56
  );
  ctx.fillText(`生成时间 ${nowText()}`, 16, 74);

  ctx.strokeStyle = '#e2e8f0';
  ctx.beginPath();
  ctx.moveTo(16, 90);
  ctx.lineTo(W - 16, 90);
  ctx.stroke();

  ctx.fillStyle = '#64748b';
  ctx.font = '12px sans-serif';
  ctx.fillText('商品', 16, 110);
  ctx.textAlign = 'right';
  ctx.fillText('确认量', W - 16, 110);
  ctx.textAlign = 'left';

  let y = HEAD_H;
  for (const row of pageRows) {
    ctx.fillStyle = '#0f172a';
    ctx.font = 'bold 14px sans-serif';
    ctx.fillText(truncate(ctx, row.skuName, W - 110), 16, y + 22);

    ctx.fillStyle = '#64748b';
    ctx.font = '11px sans-serif';
    const sub = [row.barcode ? `条形码 ${row.barcode}` : '', row.deviceNames.join('、')]
      .filter(Boolean)
      .join(' · ');
    ctx.fillText(truncate(ctx, sub, W - 110), 16, y + 42);

    ctx.fillStyle = '#0f172a';
    ctx.font = 'bold 18px sans-serif';
    ctx.textAlign = 'right';
    ctx.fillText(`${row.confirmQty}${row.unit}`, W - 16, y + 32);
    ctx.textAlign = 'left';

    ctx.strokeStyle = '#f1f5f9';
    ctx.beginPath();
    ctx.moveTo(16, y + ROW_H - 8);
    ctx.lineTo(W - 16, y + ROW_H - 8);
    ctx.stroke();
    y += ROW_H;
  }

  ctx.fillStyle = '#94a3b8';
  ctx.font = '11px sans-serif';
  ctx.textAlign = 'center';
  ctx.fillText(`第 ${pageNo} / ${pageTotal} 页`, W / 2, H - 18);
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
  try {
    const canvas = await getCanvasNode();
    const ctx = canvas.getContext('2d');
    const dpr = 2;
    const total = Math.ceil(rows.value.length / PAGE_ROWS);
    for (let i = 0; i < total; i++) {
      const pageRows = rows.value.slice(i * PAGE_ROWS, (i + 1) * PAGE_ROWS);
      canvas.width = CANVAS_W * dpr;
      canvas.height = canvasHeight(pageRows.length) * dpr;
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      drawPage(ctx, pageRows, i + 1, total);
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
    }
    showSuccess(total > 1 ? `已保存 ${total} 张清单图` : '已保存到相册');
  } catch (e) {
    showLongError(e, '清单图片生成失败，可先截图');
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
.err {
  font-size: var(--font-size-body);
  color: var(--color-danger);
}
.retry-hit {
  margin-top: var(--gap-xs);
  color: var(--color-warning);
  display: inline-block;
  min-width: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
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
  align-items: baseline;
  gap: 4rpx;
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
