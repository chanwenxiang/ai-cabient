<template>
  <!-- 用 button 触发，勿依赖只读 el-input 的 click 穿透（部分环境下点了无弹层） -->
  <div class="global-search" title="全局搜索（Ctrl+K）">
    <button
      type="button"
      class="search-trigger"
      aria-label="全局搜索"
      aria-haspopup="dialog"
      aria-keyshortcuts="Control+K Meta+K"
      @click.stop="openPalette"
      @keydown.enter.prevent="openPalette"
      @keydown.space.prevent="openPalette"
    >
      <el-icon class="search-trigger__icon" aria-hidden="true"><Search /></el-icon>
      <span class="search-trigger__text">搜索页面名称或关键词…</span>
    </button>
    <el-dialog
      v-model="open"
      title="全局搜索"
      aria-label="全局搜索"
      append-to-body
      destroy-on-close
      :close-on-click-modal="true"
      align-center
      @opened="focusInput"
      @closed="onClosed"
    >
      <el-input
        ref="inputRef"
        v-model="keyword"
        aria-label="搜索页面"
        placeholder="输入页面名称、分组或关键词…"
        :prefix-icon="Search"
        clearable
        @keydown.enter="pickFirst"
        @keydown.esc.prevent="closePalette"
      />
      <div class="result-list" aria-label="搜索结果">
        <div v-if="results.length" class="result-section">页面</div>
        <button
          v-for="item in results"
          :key="item.path"
          type="button"
          class="result-item"
          @click="go(item.path)"
        >
          <span class="result-title">{{ item.title }}</span>
          <span class="result-meta">{{ item.group }}</span>
        </button>
        <div v-if="recordResults.length" class="result-section">记录</div>
        <button
          v-for="hit in recordResults"
          :key="hit.type + hit.title"
          type="button"
          class="result-item"
          @click="goRecord(hit)"
        >
          <span class="result-title">{{ hit.title }}</span>
          <span class="result-meta">{{ hit.meta }}</span>
        </button>
        <el-empty
          v-if="keyword && !results.length && !recordResults.length"
          description="无匹配结果"
          :image-size="64"
        />
        <div v-if="!keyword" class="hint">可搜索：设备、订单、争议、对账、个人中心等</div>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { Search } from '@element-plus/icons-vue';
import type { ElInput } from 'element-plus';
import { displayLabel } from '@aicabinet/shared-dict';
import { searchNavItems } from '@/config/menu';
import { useAuthStore } from '@/stores/auth';
import { useNavAccess } from '@/composables/useNavAccess';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { adminDevWarn } from '@/utils/admin-dev-log';

const router = useRouter();
const auth = useAuthStore();
const { canAccessPath } = useNavAccess();
const keyword = ref('');
const open = ref(false);
const inputRef = ref<InstanceType<typeof ElInput>>();
interface RecordHit {
  type: string;
  title: string;
  meta: string;
  path: string;
  query?: Record<string, string>;
}
const recordResults = ref<RecordHit[]>([]);
let searchTimer: ReturnType<typeof setTimeout> | null = null;
let searchSeq = 0;
/** 关闭后短时忽略再次打开，避免焦点回落到顶栏输入框又弹起对话框 */
let suppressOpenUntil = 0;

const results = computed(() =>
  searchNavItems(keyword.value, (item) => auth.canAccessNav(item)).slice(0, 12)
);

function openPalette() {
  if (Date.now() < suppressOpenUntil) return;
  if (open.value) return;
  open.value = true;
}

function closePalette() {
  suppressOpenUntil = Date.now() + 250;
  open.value = false;
}

function go(path: string) {
  suppressOpenUntil = Date.now() + 250;
  open.value = false;
  keyword.value = '';
  nextTick(() => {
    (document.activeElement as HTMLElement | null)?.blur?.();
  });
  router.push(path);
}

function goRecord(hit: RecordHit) {
  suppressOpenUntil = Date.now() + 250;
  open.value = false;
  keyword.value = '';
  nextTick(() => {
    (document.activeElement as HTMLElement | null)?.blur?.();
  });
  if (hit.query) router.push({ path: hit.path, query: hit.query });
  else router.push(hit.path);
}

async function searchRecords(q: string) {
  const seq = ++searchSeq;
  /** 按通道分桶：命中此前按各路完成先后 push ⇒ 同一关键词多次搜索顺序可能不同 */
  const channelHits: RecordHit[][] = [];
  const SEARCH_TIMEOUT_MS = 8_000;
  type PageOrList<T> = T[] | { items?: T[] };
  const take = <T,>(
    channel: number,
    perm: string,
    pagePath: string,
    url: string,
    pick: (items: T[]) => RecordHit[]
  ) => {
    // 🔴 记录类命中此前只校验功能码、不校验菜单可见性：菜单被停用时仍出结果，点进去落到「无权访问」
    if (!auth.hasPerm(perm) || !canAccessPath(pagePath)) return Promise.resolve();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const req = api
      .request<PageOrList<T>>(url, 'GET')
      .then((data) => {
        if (seq !== searchSeq) return;
        const items = Array.isArray(data) ? data : data?.items || [];
        channelHits[channel] = pick(items);
      })
      .catch((err) => {
        adminDevWarn('[admin] 全局搜索单路失败', err);
      });
    // 单路超时不拖垮整次搜索；慢接口被丢弃。
    // 🔴 定时器此前从不清理：每次搜索 5 路各留一个 8s 定时器。
    const timeout = new Promise<void>((resolve) => {
      timer = setTimeout(resolve, SEARCH_TIMEOUT_MS);
    });
    return Promise.race([req, timeout]).finally(() => {
      if (timer !== undefined) clearTimeout(timer);
    });
  };
  await Promise.all([
    take<{ deviceId: string; deviceName?: string; onlineStatus?: string }>(
      0,
      'ops:device:list',
      '/devices',
      AdminEndpoints.devicesList(`page=0&size=5&q=${encodeURIComponent(q)}`),
      (items) =>
        items.map((d) => ({
          type: 'device',
          title: d.deviceName || d.deviceId,
          meta: `设备 ${d.deviceId} · ${displayLabel('online_status', String(d.onlineStatus || ''), '未知')}`,
          path: `/devices/${encodeURIComponent(d.deviceId)}`
        }))
    ),
    take<{ orderId?: string; payChannel?: string; channel?: string; status?: string }>(
      1,
      'ops:order:list',
      '/orders',
      AdminEndpoints.ordersList(`page=0&size=5&orderId=${encodeURIComponent(q)}`),
      (items) =>
        items.map((o) => ({
          type: 'order',
          title: String(o.orderId || ''),
          meta: [
            '订单',
            displayLabel('pay_channel', String(o.payChannel || o.channel || ''), ''),
            displayLabel('order_status', String(o.status || ''), '')
          ]
            .filter(Boolean)
            .join(' · '),
          path: '/orders',
          query: { orderId: String(o.orderId) }
        }))
    ),
    take<{ sessionId?: string; deviceId?: string; state?: string }>(
      2,
      'ops:session:list',
      '/sessions',
      AdminEndpoints.sessionsList(`page=0&size=5&q=${encodeURIComponent(q)}`),
      (items) =>
        items.map((s) => ({
          type: 'session',
          title: String(s.sessionId || ''),
          meta: ['会话', s.deviceId || '', displayLabel('session_state', String(s.state || ''), '')]
            .filter(Boolean)
            .join(' · '),
          path: '/sessions',
          query: { sessionId: String(s.sessionId) }
        }))
    ),
    take<{ phoneNumber?: string; userId?: string | number }>(
      3,
      'ops:user:list',
      '/users',
      AdminEndpoints.usersSearchByPhone(q),
      (items) =>
        items.map((u) => ({
          type: 'user',
          title: String(u.phoneNumber || u.userId || ''),
          meta: `用户 ${u.userId || ''}`,
          path: '/users',
          query: { keyword: String(u.phoneNumber || u.userId || '') }
        }))
    ),
    take<{ merchantId?: string; merchantName?: string }>(
      4,
      'ops:merchant:list',
      '/merchants',
      AdminEndpoints.merchantsList(`page=0&size=5&q=${encodeURIComponent(q)}`),
      (items) =>
        items.slice(0, 5).map((m) => ({
          type: 'merchant',
          title: m.merchantName || String(m.merchantId || ''),
          meta: `商户 ${m.merchantId || ''}`,
          path: '/merchants',
          // 🔴 商户页只认 tab/merchantId（applyRouteQuery 不读 keyword）⇒ 原先跳进去既不过滤也不定位
          query: { tab: 'splits', merchantId: String(m.merchantId || '') }
        }))
    )
  ]);
  if (seq !== searchSeq) return;
  // 按固定通道顺序归并（设备 → 订单 → 会话 → 用户 → 商户），不再受各路返回先后影响
  recordResults.value = channelHits
    .filter((c) => c?.length)
    .flat()
    .slice(0, 12);
}

watch(keyword, (k) => {
  if (searchTimer) clearTimeout(searchTimer);
  const q = (k || '').trim();
  if (!q) {
    searchSeq += 1;
    recordResults.value = [];
    return;
  }
  searchTimer = setTimeout(() => void searchRecords(q), 250);
});

function pickFirst() {
  if (results.value[0]) go(results.value[0].path);
  else if (recordResults.value[0]) goRecord(recordResults.value[0]);
}

function focusInput() {
  inputRef.value?.focus();
}

function onClosed() {
  suppressOpenUntil = Date.now() + 250;
  keyword.value = '';
  recordResults.value = [];
  nextTick(() => {
    (document.activeElement as HTMLElement | null)?.blur?.();
  });
}

function onKeydown(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault();
    openPalette();
    return;
  }
  if (e.key === 'Escape' && open.value) {
    e.preventDefault();
    closePalette();
  }
}

onMounted(() => globalThis.addEventListener('keydown', onKeydown));
onUnmounted(() => {
  globalThis.removeEventListener('keydown', onKeydown);
  if (searchTimer) clearTimeout(searchTimer);
});
</script>

<style scoped>
.global-search {
  flex: 0 0 auto;
  min-width: 0;
  max-width: 220px;
}
.search-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  /**
   * 🔴 下限曾是 108px，而 16vw 在 1100px 以下都小于该值 ⇒ 900–1100 区间是「截断带」：
   *    图标 14 + 间距 6 + 内边距 22 = 42px 固定开销，占位文案「搜索页面名称或关键词…」
   *    实测自然宽 141px ⇒ 需要 183px 以上才不省略。实测 1092 视口下 16vw=174.7px ⇒ 被截。
   *    下限抬到 190px 后，只要不进 (max-width:900px) 的图标模式，文案就完整。
   */
  width: clamp(190px, 16vw, 220px);
  max-width: 100%;
  height: 32px;
  padding: 0 11px;
  margin: 0;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base, 4px);
  background: var(--el-fill-color-blank, #fff);
  color: var(--el-text-color-placeholder);
  font: inherit;
  font-size: 13px;
  line-height: 1;
  cursor: pointer;
  box-sizing: border-box;
  transition: border-color 0.15s ease;
}
.search-trigger:hover {
  border-color: var(--el-border-color-hover, var(--el-color-primary));
}
.search-trigger:focus-visible {
  outline: none;
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 1px var(--el-color-primary) inset;
}
.search-trigger__icon {
  flex-shrink: 0;
  font-size: 14px;
  color: var(--el-text-color-placeholder);
}
.search-trigger__text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  text-align: left;
}
.result-list {
  margin-top: var(--space-3);
  max-height: 360px;
  overflow-y: auto;
  overscroll-behavior: contain;
}
.result-item {
  display: block;
  width: 100%;
  text-align: left;
  font: inherit;
  color: inherit;
  background: transparent;
  padding: 10px var(--space-3);
  border-radius: 8px;
  cursor: pointer;
  border: 1px solid var(--layout-border);
  margin-bottom: var(--space-2);
}
.result-item:hover {
  background: var(--layout-hover);
}
.result-item:focus-visible {
  outline: none;
  box-shadow: 0 0 0 2px var(--el-color-primary);
}
.result-title {
  display: block;
  font-weight: 600;
}
.result-meta {
  font-size: 12px;
  color: var(--layout-muted);
}
.result-section {
  font-size: 12px;
  color: var(--layout-muted);
  margin: var(--space-1) 2px 6px;
  font-weight: 600;
}
.hint {
  color: var(--layout-muted);
  font-size: 13px;
  padding: var(--space-2) 0;
}
@media (max-width: 900px) {
  .global-search {
    max-width: 40px;
  }
  .search-trigger {
    width: 40px;
    padding: 0 var(--space-2);
    justify-content: center;
  }
  .search-trigger__text {
    display: none;
  }
}
</style>
