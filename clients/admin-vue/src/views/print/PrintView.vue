<template>
  <div class="print-page">
    <div class="no-print toolbar">
      <span class="toolbar-title">{{ pageTitle }}</span>
      <span class="toolbar-actions">
        <button type="button" class="toolbar-btn primary" @click="doPrint">打印</button>
        <button type="button" class="toolbar-btn" @click="closeWindow">关闭</button>
      </span>
    </div>

    <div v-if="loading" class="no-print loading">单据{{ UI_COPY.loading }}</div>

    <div v-else class="print-sheet">
      <!-- 拣货单 -->
      <template v-if="mode === 'picking' && outbound">
        <div class="sheet-head">
          <div>
            <h1>拣货单</h1>
            <p>出库单 {{ outbound.outboundId }} · {{ printTime }}</p>
          </div>
          <div class="sheet-meta">
            <p>
              仓库：{{ nameOf(warehouses, 'warehouseId', 'warehouseName', outbound.warehouseId) }}
            </p>
            <p>路线：{{ outbound.routeId || '暂无' }}</p>
            <p>状态：{{ displayLabel('warehouse_outbound_status', outbound.status, '未知') }}</p>
          </div>
        </div>
        <table class="print-table">
          <thead>
            <tr>
              <th>目标设备</th>
              <th>商品</th>
              <th>批次</th>
              <th>数量</th>
              <th>到期日</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(line, idx) in outbound.lines || []" :key="line.lineId || idx">
              <td>
                {{ line.deviceName || nameOf(devices, 'deviceId', 'deviceName', line.deviceId) }}
              </td>
              <td>{{ nameOf(skus, 'skuId', 'skuName', line.skuId) }}</td>
              <td>{{ line.batchNo || '暂无' }}</td>
              <td class="num">{{ line.quantity }}</td>
              <td>{{ line.expiryDate || '暂无' }}</td>
            </tr>
          </tbody>
        </table>
        <p class="sheet-foot">打印时间：{{ printTime }} · 请在拣货/领货时按单核对批次</p>
      </template>

      <!-- 采购收货单 -->
      <template v-else-if="mode === 'purchase' && purchase">
        <div class="sheet-head">
          <div>
            <h1>采购收货单</h1>
            <p>采购单 {{ purchase.purchaseOrderId }} · {{ printTime }}</p>
          </div>
          <div class="sheet-meta">
            <p>
              供应商：{{ nameOf(suppliers, 'supplierId', 'supplierName', purchase.supplierId) }}
            </p>
            <p>
              入库仓库：{{
                nameOf(warehouses, 'warehouseId', 'warehouseName', purchase.warehouseId)
              }}
            </p>
            <p v-if="purchase.refNo">外部单号：{{ purchase.refNo }}</p>
            <p>状态：{{ displayLabel('purchase_order_status', purchase.status, '未知') }}</p>
          </div>
        </div>
        <table class="print-table">
          <thead>
            <tr>
              <th>商品</th>
              <th>批次</th>
              <th>采购数</th>
              <th>已收数</th>
              <th>单价(元)</th>
              <th>到期日</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(line, idx) in purchase.lines || []" :key="line.lineId || idx">
              <td>{{ nameOf(skus, 'skuId', 'skuName', line.skuId) }}</td>
              <td>{{ line.batchNo || '暂无' }}</td>
              <td class="num">{{ line.orderedQty }}</td>
              <td class="num">{{ line.receivedQty }}</td>
              <td class="num">{{ money(line.unitCostCents) }}</td>
              <td>{{ line.expiryDate || '暂无' }}</td>
            </tr>
          </tbody>
        </table>
        <p class="sheet-foot">打印时间：{{ printTime }} · 收货时请核对批次、效期与实收数量</p>
      </template>

      <!-- 商品标签 -->
      <template v-else-if="mode === 'labels' && labels.length">
        <div class="sheet-head">
          <div>
            <h1>商品标签</h1>
            <p>共 {{ labels.length }} 个商品 · {{ printTime }}</p>
          </div>
        </div>
        <div class="label-grid">
          <div v-for="sku in labels" :key="sku.skuId" class="label-card">
            <div class="label-name">{{ sku.skuName || sku.skuId }}</div>
            <div class="label-row">
              <span>SKU {{ sku.skuId }}</span>
              <span>¥{{ money(sku.priceCents) }}</span>
            </div>
            <div v-if="sku.barcode" class="label-barcode">{{ sku.barcode }}</div>
            <div v-else class="label-barcode muted">无条码</div>
          </div>
        </div>
      </template>

      <p v-else-if="loadFailed" class="no-print empty-tip">
        打印数据加载失败（不是「这单没货」）。请关闭后从原页面重新打开，或
        <el-button link type="primary" @click="load">重试</el-button>
      </p>
      <p v-else class="no-print empty-tip">暂无打印内容</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { centsToYuanFixed } from '@/utils/display';
import { computed, nextTick, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';
import { displayLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { adminDevError } from '@/utils/admin-dev-log';
import { softFallback } from '@/utils/soft-fallback';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

type Row = Record<string, any>;

const route = useRoute();
const loading = ref(true);
/** 打印数据加载失败（与「确实没有可打印内容」区分） */
const loadFailed = ref(false);
const outbound = ref<Row | null>(null);
const purchase = ref<Row | null>(null);
const labels = ref<Row[]>([]);
const warehouses = ref<Row[]>([]);
const devices = ref<Row[]>([]);
const skus = ref<Row[]>([]);
const suppliers = ref<Row[]>([]);

/** route.query 的值可能是 string | string[] | null，统一归一为单个字符串。 */
function queryString(v: unknown): string {
  if (Array.isArray(v)) return v.length ? String(v[0] ?? '') : '';
  return v == null ? '' : String(v);
}

const mode = computed(() => String(route.query.type || ''));
const pageTitle = computed(() => {
  if (mode.value === 'picking') return '拣货单打印';
  if (mode.value === 'purchase') return '采购收货单打印';
  if (mode.value === 'labels') return '商品标签打印';
  return '打印单据';
});
/** 打印时刻（非模块加载时刻） */
const printTime = ref(
  new Date().toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' })
);

function stampPrintTime() {
  printTime.value = new Date().toLocaleString('zh-CN', {
    hour12: false,
    timeZone: 'Asia/Shanghai'
  });
}

function nameOf(rows: Row[], keyField: string, nameField: string, id?: string) {
  if (!id) return '暂无';
  return rows.find((r) => String(r[keyField]) === String(id))?.[nameField] || id;
}
function money(cents: number) {
  return centsToYuanFixed(cents);
}

function hasPrintableData(): boolean {
  if (mode.value === 'picking') return !!outbound.value;
  if (mode.value === 'purchase') return !!purchase.value;
  if (mode.value === 'labels') return labels.value.length > 0;
  return false;
}

function scheduleAutoPrint() {
  stampPrintTime();
  nextTick(() => {
    setTimeout(() => globalThis.print(), 300);
  });
}

/** L2-6：>500 SKU 时分页拉全，防标签静默缺失（softFallback 包裹降级不变）。 */
async function fetchAllSkus(): Promise<Row[]> {
  const out: Row[] = [];
  for (let page = 0; page < 20; page++) {
    const r = await api.request<{ items: Row[]; total?: number }>(
      `${AdminEndpoints.skus}?page=${page}&size=500`,
      'GET'
    );
    const items = r?.items ?? [];
    out.push(...items);
    if (items.length === 0 || (r?.total != null && out.length >= r.total)) break;
  }
  return out;
}

async function load() {
  let ok = false;
  try {
    if (mode.value === 'picking') {
      const outboundId = queryString(route.query.outboundId);
      if (!outboundId) throw new Error('缺少出库单 ID');
      const [ob, whs, devs, skuRows] = await Promise.all([
        api.request<Row>(AdminEndpoints.warehouseOutbound(outboundId), 'GET'),
        softFallback(
          api
            .request<{ items: Row[] }>(AdminEndpoints.warehouseListAll, 'GET')
            .then((r) => r.items || []),
          [] as Row[],
          '仓库列表'
        ),
        softFallback(api.request<Row[]>(AdminEndpoints.devicesRef, 'GET'), [] as Row[], '设备参照'),
        softFallback(fetchAllSkus(), [] as Row[], '商品目录')
      ]);
      outbound.value = ob;
      warehouses.value = whs;
      devices.value = devs;
      skus.value = skuRows;
    } else if (mode.value === 'purchase') {
      const purchaseOrderId = queryString(route.query.purchaseOrderId);
      if (!purchaseOrderId) throw new Error('缺少采购单 ID');
      const [po, sups, whs, skuRows] = await Promise.all([
        api.request<Row>(AdminEndpoints.purchaseOrder(purchaseOrderId), 'GET'),
        softFallback(
          api
            .request<{ items: Row[] }>(AdminEndpoints.suppliersListAll, 'GET')
            .then((r) => r.items || []),
          [] as Row[],
          '供应商列表'
        ),
        softFallback(
          api
            .request<{ items: Row[] }>(AdminEndpoints.warehouseListAll, 'GET')
            .then((r) => r.items || []),
          [] as Row[],
          '仓库列表'
        ),
        softFallback(fetchAllSkus(), [] as Row[], '商品目录')
      ]);
      purchase.value = po;
      suppliers.value = sups;
      warehouses.value = whs;
      skus.value = skuRows;
    } else if (mode.value === 'labels') {
      const ids = new Set(
        String(route.query.ids || '')
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean)
      );
      const rows = await softFallback(fetchAllSkus(), [] as Row[], '商品目录');
      labels.value = rows.filter((r) => ids.has(String(r.skuId)));
    }
    ok = hasPrintableData();
  } catch (e) {
    // 🔴 失败此前只写开发日志，界面显示「暂无打印内容」——拣货单是仓库实操凭据，
    // 403/500 会被当成「这单没货」
    loadFailed.value = true;
    adminDevError('打印数据加载失败', e);
  } finally {
    loading.value = false;
    if (ok) scheduleAutoPrint();
  }
}

function doPrint() {
  stampPrintTime();
  globalThis.print();
}
function closeWindow() {
  globalThis.close();
}

onMounted(load);
</script>

<style scoped>
.print-page {
  min-height: 100vh;
  background: #f5f7fa;
}
.toolbar {
  position: sticky;
  top: 0;
  z-index: var(--z-sticky, 10);
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-3) var(--space-6);
  background: #fff;
  border-bottom: 1px solid #e4e7ed;
}
.toolbar-title {
  font-size: var(--font-size-lg, 16px);
  font-weight: 600;
}
.toolbar-actions {
  display: flex;
  gap: var(--space-2);
}
.toolbar-btn {
  padding: 6px var(--space-4);
  border: 1px solid #dcdfe6;
  border-radius: 6px;
  background: #fff;
  cursor: pointer;
  font-size: var(--admin-font-size-menu);
}
.toolbar-btn.primary {
  background: #2563eb;
  border-color: #2563eb;
  color: #fff;
}
.loading,
.empty-tip {
  padding: 48px;
  text-align: center;
  color: #909399;
}
.print-sheet {
  /* 固定 720px + 左右 40px 内边距在窄视口（如 702px 内置浏览器）会溢出 ⇒ margin:auto 失效、看着偏左。
     改成随视口收缩并把内边距计入宽度，任何宽度都居中；打印媒体查询里另有 100% 宽度覆盖。 */
  box-sizing: border-box;
  width: min(720px, calc(100% - 32px));
  margin: var(--space-6) auto;
  padding: var(--space-7) var(--space-8);
  background: #fff;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.06);
}
@media (max-width: 760px) {
  .print-sheet {
    padding: var(--space-5) var(--space-4);
  }
}
.sheet-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: var(--space-5);
  padding-bottom: var(--space-3);
  border-bottom: 2px solid #303133;
}
.sheet-head h1 {
  margin: 0 0 6px;
  font-size: var(--admin-font-size-display-md);
}
.sheet-head p {
  margin: 2px 0;
  color: #606266;
  font-size: var(--admin-font-size-table);
}
.sheet-meta {
  text-align: right;
}
.print-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--admin-font-size-table);
}
.print-table th,
.print-table td {
  border: 1px solid #dcdfe6;
  padding: 7px var(--space-2);
  text-align: left;
}
.print-table th {
  background: #f5f7fa;
  font-weight: 600;
}
.print-table .num {
  text-align: right;
}
.sheet-foot {
  margin-top: var(--space-4);
  color: #909399;
  font-size: var(--admin-font-size-sm);
}
.label-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: var(--space-3);
}
.label-card {
  padding: var(--space-3);
  border: 1px dashed #909399;
  border-radius: 6px;
  page-break-inside: avoid;
}
.label-name {
  font-size: var(--admin-font-size-title);
  font-weight: 700;
  margin-bottom: 6px;
}
.label-row {
  display: flex;
  justify-content: space-between;
  font-size: var(--admin-font-size-sm);
  color: #606266;
}
.label-barcode {
  margin-top: var(--space-2);
  padding: 6px var(--space-2);
  border: 1px solid #dcdfe6;
  border-radius: 4px;
  font-family: var(--app-font-mono);
  font-size: var(--font-size-lg, 16px);
  letter-spacing: 2px;
  text-align: center;
}
.muted {
  color: #c0c4cc;
}
@media print {
  @page {
    margin: 12mm;
  }
  /* 打印深灰（审查 §三.10）：屏幕 muted 浅灰（#909399/#c0c4cc）打出来接近消失，
     打印时统一压到深灰，正文信息不靠灰度区分层级 */
  .print-sheet,
  .sheet-head p,
  .sheet-foot,
  .label-row,
  .muted {
    color: var(--el-text-color-primary);
  }
  .label-card {
    border-color: var(--el-text-color-regular);
  }
  body * {
    visibility: hidden;
  }
  .print-sheet,
  .print-sheet * {
    visibility: visible;
  }
  .print-sheet {
    position: absolute;
    left: 0;
    top: 0;
    width: 100%;
    margin: 0;
    box-shadow: none;
  }
  .no-print {
    display: none !important;
  }
}
</style>
