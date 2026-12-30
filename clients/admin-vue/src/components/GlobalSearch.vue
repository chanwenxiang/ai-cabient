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
        role="combobox"
        aria-expanded="true"
        aria-controls="global-search-results"
        :aria-activedescendant="activeDescendantId"
        placeholder="输入页面名称、分组或关键词…（↑↓ 选择，Enter 打开）"
        :prefix-icon="Search"
        clearable
        @keydown.enter.prevent="pickActive"
        @keydown.down.prevent="moveActive(1)"
        @keydown.up.prevent="moveActive(-1)"
        @keydown.esc.prevent="closePalette"
      />
      <div id="global-search-results" class="result-list" role="listbox" aria-label="搜索结果">
        <div v-if="!keyword && recentItems.length" class="result-section">最近访问</div>
        <button
          v-for="(item, idx) in keyword ? [] : recentItems"
          :id="`global-search-option-${idx}`"
          :key="'recent-' + item.path"
          type="button"
          role="option"
          :aria-selected="activeIndex === idx"
          class="result-item"
          :class="{ 'is-active': activeIndex === idx }"
          @mouseenter="activeIndex = idx"
          @click="go(item.path)"
        >
          <span class="result-title">{{ item.title }}</span>
          <span class="result-meta">{{ item.group }}</span>
        </button>
        <div v-if="keyword && results.length" class="result-section">页面</div>
        <button
          v-for="(item, idx) in keyword ? results : []"
          :id="`global-search-option-${idx}`"
          :key="item.path"
          type="button"
          role="option"
          :aria-selected="activeIndex === idx"
          class="result-item"
          :class="{ 'is-active': activeIndex === idx }"
          @mouseenter="activeIndex = idx"
          @click="go(item)"
        >
          <span class="result-title">
            <template v-for="(part, pi) in highlightParts(item.title)" :key="pi">
              <mark v-if="part.hit" class="result-mark">{{ part.text }}</mark>
              <template v-else>{{ part.text }}</template>
            </template>
          </span>
          <span class="result-meta">{{ item.group }}</span>
        </button>
        <div v-if="recordResults.length" class="result-section">记录</div>
        <button
          v-for="(hit, idx) in recordResults"
          :id="`global-search-option-${results.length + idx}`"
          :key="hit.type + hit.title"
          type="button"
          role="option"
          :aria-selected="activeIndex === results.length + idx"
          class="result-item"
          :class="{ 'is-active': activeIndex === results.length + idx }"
          @mouseenter="activeIndex = results.length + idx"
          @click="goRecord(hit)"
        >
          <span class="result-title">{{ hit.title }}</span>
          <span class="result-meta">{{ hit.meta }}</span>
        </button>
        <!-- 记录搜索在途且暂无任何结果时不能留白：运营分不清「还在搜」与「没结果」 -->
        <div
          v-if="keyword && recordSearching && !results.length && !recordResults.length"
          class="hint"
          role="status"
        >
          正在搜索记录…
        </div>
        <div v-if="keyword && recordSearchFailed" class="hint" role="status">
          部分记录搜索失败，结果可能不全，请稍后重试或到对应页面查询。
        </div>
        <el-empty
          v-if="keyword && !results.length && !recordResults.length && !recordSearching"
          :description="recordSearchFailed ? '无匹配结果（且部分记录搜索失败）' : '无匹配结果'"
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
import { searchNavItems, type NavItem } from '@/config/menu';
import { useAuthStore } from '@/stores/auth';
import { useNavAccess } from '@/composables/useNavAccess';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { adminDevWarn } from '@/utils/admin-dev-log';
import { maskPhoneDisplay } from '@/utils/phone-mask';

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

/** 方向键高亮（审查 §三.6）：页面结果在前、记录结果在后，空关键词时为最近访问 */
const activeIndex = ref(0);
const recordSearching = ref(false);
const recordSearchFailed = ref(false);
// localStorage 键，不是权限码（用点号避免与权限码形状混淆）
const RECENT_KEY = 'admin.globalSearch.recent';
const recentPaths = ref<string[]>(loadRecentPaths());

function loadRecentPaths(): string[] {
  try {
    const raw = JSON.parse(localStorage.getItem(RECENT_KEY) || '[]');
    return Array.isArray(raw) ? raw.filter((p) => typeof p === 'string').slice(0, 6) : [];
  } catch {
    return [];
  }
}

function rememberRecent(path: string) {
  recentPaths.value = [path, ...recentPaths.value.filter((p) => p !== path)].slice(0, 6);
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(recentPaths.value));
  } catch {
    // 本地存储不可用时仅保留内存态
  }
}

const recentItems = computed(() => {
  const accessible = searchNavItems('', (item) => auth.canAccessNav(item));
  return recentPaths.value
    .map((path) => accessible.find((i) => i.path === path))
    .filter((item): item is NonNullable<typeof item> => !!item);
});

const flatCount = computed(() =>
  keyword.value ? results.value.length + recordResults.value.length : recentItems.value.length
);
const activeDescendantId = computed(() =>
  flatCount.value
    ? `global-search-option-${Math.min(activeIndex.value, flatCount.value - 1)}`
    : undefined
);

function moveActive(delta: number) {
  if (!flatCount.value) return;
  activeIndex.value = (activeIndex.value + delta + flatCount.value) % flatCount.value;
  nextTick(() => {
    document
      .getElementById(`global-search-option-${activeIndex.value}`)
      ?.scrollIntoView({ block: 'nearest' });
  });
}

function highlightParts(title: string): { text: string; hit: boolean }[] {
  const q = keyword.value.trim().toLowerCase();
  if (!q) return [{ text: title, hit: false }];
  const idx = title.toLowerCase().indexOf(q);
  if (idx < 0) return [{ text: title, hit: false }];
  return [
    { text: title.slice(0, idx), hit: false },
    { text: title.slice(idx, idx + q.length), hit: true },
    { text: title.slice(idx + q.length), hit: false }
  ].filter((part) => part.text);
}

function openPalette() {
  if (Date.now() < suppressOpenUntil) return;
  if (open.value) return;
  activeIndex.value = 0;
  open.value = true;
}

function closePalette() {
  suppressOpenUntil = Date.now() + 250;
  open.value = false;
}

function go(target: string | NavItem) {
  const path = typeof target === 'string' ? target : target.path;
  // 标了 searchKeywordQuery 的页（参数配置/告警规则）带词跳转首查定位：
  // 搜「破窗」进参数页即出指路、搜 super_admin_phone 进告警页即过滤到该键，
  // 不再落到无过滤列表让运营二次搜索。
  const query =
    typeof target !== 'string' && target.searchKeywordQuery && keyword.value.trim()
      ? { keyword: keyword.value.trim() }
      : undefined;
  rememberRecent(path);
  suppressOpenUntil = Date.now() + 250;
  open.value = false;
  keyword.value = '';
  nextTick(() => {
    (document.activeElement as HTMLElement | null)?.blur?.();
  });
  if (query) router.push({ path, query });
  else router.push(path);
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

async function searchRecords(q: string, seq: number) {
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
        // 失败不再静默装无结果（审查 §三.6）：面板明示结果可能不全
        if (seq === searchSeq) recordSearchFailed.value = true;
      });
    // 单路超时不拖垮整次搜索；慢接口被丢弃，但必须明示结果可能不全——
    // 此前超时静默丢路，与「无结果」长得一样（中危）。
    // 🔴 定时器此前从不清理：每次搜索 5 路各留一个 8s 定时器。
    const timeout = new Promise<void>((resolve) => {
      timer = setTimeout(() => {
        if (seq === searchSeq) recordSearchFailed.value = true;
        resolve();
      }, SEARCH_TIMEOUT_MS);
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
          // 标题脱敏（接口回原文也不上屏）；跳转 keyword 用 userId 精确查找——
          // 用手机号会把明文写进 URL，且接口已脱敏时脱敏号在用户页会被当姓名搜而定位不到
          title: maskPhoneDisplay(u.phoneNumber) || String(u.userId || ''),
          meta: `用户 ${u.userId || ''}`,
          path: '/users',
          query: { keyword: String(u.userId || '') }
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
  activeIndex.value = 0;
  recordSearchFailed.value = false;
  const q = (k || '').trim();
  if (!q) {
    searchSeq += 1;
    recordResults.value = [];
    recordSearching.value = false;
    return;
  }
  recordSearching.value = true;
  // U-F10：序号在输入时即递增（防抖窗口内旧请求完成也不得熄灭新搜索的 loading），
  // finally 按 seq 收口：只有最新一次搜索能关 loading。
  const seq = ++searchSeq;
  searchTimer = setTimeout(() => {
    void searchRecords(q, seq).finally(() => {
      if (seq === searchSeq) recordSearching.value = false;
    });
  }, 250);
});

function pickActive() {
  if (!keyword.value) {
    const item = recentItems.value[activeIndex.value] || recentItems.value[0];
    if (item) go(item.path);
    return;
  }
  const idx = Math.min(activeIndex.value, Math.max(flatCount.value - 1, 0));
  if (idx < results.value.length) go(results.value[idx]);
  else if (recordResults.value[idx - results.value.length])
    goRecord(recordResults.value[idx - results.value.length]);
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
.result-item:hover,
.result-item.is-active {
  background: var(--layout-hover);
  border-color: var(--el-color-primary);
}
.result-mark {
  background: color-mix(in srgb, var(--el-color-primary) 22%, transparent);
  color: inherit;
  border-radius: 2px;
  padding: 0 1px;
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
