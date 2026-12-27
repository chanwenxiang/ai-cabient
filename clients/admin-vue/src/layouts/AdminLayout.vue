<template>
  <el-container class="layout-main" :class="{ 'layout--fullscreen': isFullscreen }">
    <el-aside :width="sidebarWidthCss" class="sidebar" role="navigation" aria-label="主导航">
      <button
        type="button"
        class="brand"
        :class="{ collapsed: sidebarCollapsed }"
        :title="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
        :aria-label="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
        :aria-expanded="!sidebarCollapsed"
        @click="toggleSidebar"
      >
        <el-icon class="brand-toggle"><Expand v-if="sidebarCollapsed" /><Fold v-else /></el-icon>
        <img
          v-if="brand.logoUrl"
          class="brand-logo"
          :class="{ mini: sidebarCollapsed }"
          :src="brand.logoUrl"
          alt=""
        />
        <span v-if="!sidebarCollapsed" class="brand-text">{{ brand.sidebarTitle }}</span>
        <span v-else-if="!brand.logoUrl" class="brand-mini">{{ markChar }}</span>
      </button>
      <el-alert
        v-if="auth.navLoadFailed || auth.rbacLoadFailed"
        type="warning"
        :closable="false"
        show-icon
        title="导航加载失败"
        description="菜单/权限数据未能加载，这不是权限不足。"
      >
        <el-button size="small" type="primary" :loading="navRetrying" @click="retryNav">
          重新加载导航
        </el-button>
      </el-alert>
      <el-scrollbar class="sidebar-scroll">
        <el-menu
          ref="menuRef"
          :key="menuRenderKey"
          :default-active="active"
          :default-openeds="openedMenus"
          router
          :collapse="sidebarCollapsed"
          :collapse-transition="false"
          :background-color="sidebarBg"
          :text-color="sidebarText"
          active-text-color="#fff"
          :popper-class="'sidebar-menu-popper'"
          @open="onSubMenuOpen"
          @close="onSubMenuClose"
        >
          <SidebarMenuTree :nodes="sidebarTree" />
        </el-menu>
      </el-scrollbar>
    </el-aside>

    <el-container class="layout-content" direction="vertical">
      <el-header class="topbar">
        <div class="topbar-left">
          <el-button
            text
            :title="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
            :aria-label="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
            @click="toggleSidebar"
          >
            <el-icon><Expand v-if="sidebarCollapsed" /><Fold v-else /></el-icon>
          </el-button>
          <div class="title-block">
            <AppBreadcrumb />
          </div>
        </div>
        <div class="topbar-right">
          <GlobalSearch />
          <!-- 固定快捷入口：工作台/异常中心与审批铃铛并排；显隐按 canAccessNav
               （可真正进入才显示，菜单停用的超管置灰态不进顶栏，避免点了被守卫拦） -->
          <el-button
            v-for="link in topbarQuickLinks"
            :key="link.path"
            text
            class="topbar-quick"
            :class="{ 'is-active': route.path === link.path }"
            :title="link.title"
            :aria-label="link.title"
            :aria-current="route.path === link.path ? 'page' : undefined"
            @click="goPath(link.path)"
          >
            <el-icon><component :is="link.icon" /></el-icon>
            <span class="topbar-quick-label">{{ link.label }}</span>
          </el-button>
          <OpsApprovalInbox />
          <el-button
            text
            :title="isFullscreen ? '退出全屏' : '全屏'"
            :aria-label="isFullscreen ? '退出全屏' : '全屏'"
            @click="toggleFullscreen"
          >
            <el-icon><FullScreen /></el-icon>
          </el-button>
          <el-dropdown trigger="click" @command="onSettingCommand">
            <el-button text title="外观设置" aria-label="外观设置">
              <el-icon><Brush /></el-icon>
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="theme">{{
                  settings.theme === 'dark' ? '切换浅色' : '切换深色'
                }}</el-dropdown-item>
                <el-dropdown-item divided disabled>字号</el-dropdown-item>
                <el-dropdown-item command="font-sm" class="font-opt--sm">字号：小</el-dropdown-item>
                <el-dropdown-item command="font-md" class="font-opt--md">字号：中</el-dropdown-item>
                <el-dropdown-item command="font-lg" class="font-opt--lg">字号：大</el-dropdown-item>
                <el-dropdown-item divided disabled>主题色</el-dropdown-item>
                <el-dropdown-item
                  v-for="c in PRIMARY_OPTIONS"
                  :key="c.id"
                  :command="'color-' + c.id"
                >
                  <span class="color-dot" :style="{ background: c.color }" /> {{ c.label }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-dropdown trigger="click" @command="onUserCommand">
            <button type="button" class="user-trigger" aria-label="用户菜单">
              <el-avatar :size="32" class="user-avatar" :src="auth.avatarUrl || undefined">{{
                userInitial
              }}</el-avatar>
              <div class="user-text">
                <span class="user-name" :title="auth.displayName">{{ auth.displayName }}</span>
                <span class="user-detail" :title="`${maskedPhone || '暂无'} · ${auth.roleText}`"
                  >{{ maskedPhone || '暂无' }} · {{ auth.roleText }}</span
                >
                <span class="user-scope" :title="auth.dataScopeText">{{ auth.dataScopeText }}</span>
              </div>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">个人中心</el-dropdown-item>
                <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>

      <div
        class="tags-view"
        role="navigation"
        aria-label="已打开页面"
        @click="hideTagMenu"
        @contextmenu.prevent="onTagsContextMenu"
      >
        <div ref="tagsScrollRef" class="tags-scroll">
          <span
            v-for="tag in tags"
            :key="tag.path"
            class="tag-wrap"
            :data-path="tag.path"
            :data-title="tag.title"
          >
            <el-tag
              :type="tag.path === route.path ? 'primary' : 'info'"
              closable
              class="tag-item"
              role="link"
              tabindex="0"
              :aria-current="tag.path === route.path ? 'page' : undefined"
              :aria-label="`打开 ${tag.title}`"
              @click="router.push(tag.path)"
              @keydown.enter.prevent="router.push(tag.path)"
              @keydown.space.prevent="router.push(tag.path)"
              @keydown.f10.shift.prevent="openTagMenuFromKeyboard(tag)"
              @close.prevent="closeTag(tag.path)"
              >{{ tag.title }}</el-tag
            >
          </span>
        </div>
        <div v-if="tags.length > 1" class="tags-actions">
          <el-button text size="small" @click.stop="closeOtherTags">关闭其他</el-button>
        </div>
      </div>

      <Teleport to="body">
        <ul
          v-if="tagMenu.visible"
          ref="tagMenuRef"
          class="tag-context-menu"
          role="menu"
          aria-label="标签页操作"
          :style="{ left: tagMenu.x + 'px', top: tagMenu.y + 'px' }"
          @click.stop
          @contextmenu.prevent
          @keydown.escape.prevent="hideTagMenu"
        >
          <li
            role="menuitem"
            tabindex="0"
            @click="runTagAction('close')"
            @keydown.enter.prevent="runTagAction('close')"
            @keydown.space.prevent="runTagAction('close')"
          >
            关闭
          </li>
          <li
            role="menuitem"
            tabindex="0"
            @click="runTagAction('others')"
            @keydown.enter.prevent="runTagAction('others')"
            @keydown.space.prevent="runTagAction('others')"
          >
            关闭其他
          </li>
          <li
            role="menuitem"
            tabindex="0"
            @click="runTagAction('left')"
            @keydown.enter.prevent="runTagAction('left')"
            @keydown.space.prevent="runTagAction('left')"
          >
            关闭左侧
          </li>
          <li
            role="menuitem"
            tabindex="0"
            @click="runTagAction('right')"
            @keydown.enter.prevent="runTagAction('right')"
            @keydown.space.prevent="runTagAction('right')"
          >
            关闭右侧
          </li>
          <li
            class="danger"
            role="menuitem"
            tabindex="0"
            @click="confirmCloseAllTags"
            @keydown.enter.prevent="confirmCloseAllTags"
            @keydown.space.prevent="confirmCloseAllTags"
          >
            关闭全部
          </li>
        </ul>
      </Teleport>

      <el-main id="main-content" class="layout-main-scroll" tabindex="-1">
        <!--
          断网横幅（三端统一 use-network-status，纯 web 走 navigator.onLine + online/offline 事件）。
          只做「先知」告知：请求层超时/失败文案仍由 client.ts 兜底；恢复联网自动消失。
        -->
        <el-alert
          v-if="netOffline"
          class="net-offline-hint"
          type="error"
          show-icon
          :closable="false"
          title="网络已断开，操作可能失败。请检查网络连接，恢复后本提示自动消失。"
        />
        <el-alert
          v-if="showNarrowViewportHint"
          class="narrow-viewport-hint"
          type="warning"
          show-icon
          :closable="true"
          title="当前窗口较窄，列表操作列可能拥挤。建议浏览器宽度 ≥1280px 做运营验收。"
          @close="dismissNarrowViewportHint"
        />
        <router-view v-slot="{ Component, route: viewRoute }">
          <!-- 字典启停后 bump epoch，重建其他缓存页；字典管理页本身不重建以免丢选中 -->
          <keep-alive :max="12">
            <PageErrorBoundary
              :key="
                viewRoute.name === 'dicts'
                  ? String(viewRoute.path)
                  : `${String(viewRoute.name || viewRoute.path)}#${viewRoute.path}#d${dictRuntimeEpoch}`
              "
            >
              <component :is="Component" />
            </PageErrorBoundary>
          </keep-alive>
        </router-view>
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { storeToRefs } from 'pinia';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox, type MenuInstance } from 'element-plus';
import { Fold, Expand, Brush, FullScreen, Odometer, Warning } from '@element-plus/icons-vue';
import { findNavByPath } from '@/config/menu';
import { buildSidebarTree, sidebarOpenKeysForPath } from '@/config/sidebar';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { useBrandStore } from '@/stores/brand';
import { dictRuntimeEpoch } from '@/stores/dict-runtime';
import { PRIMARY_OPTIONS, useSettingsStore } from '@/stores/settings';
import {
  observeTableScrollFit,
  stopTableScrollFit,
  syncTableScrollFit
} from '@/utils/table-scroll-fit';
import { dismissPageOverlays } from '@/utils/dismiss-page-overlays';
import { adminDevWarn } from '@/utils/admin-dev-log';
import { maskPhoneDisplay } from '@/utils/phone-mask';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';
import AppBreadcrumb from '@/components/AppBreadcrumb.vue';
import GlobalSearch from '@/components/GlobalSearch.vue';
import OpsApprovalInbox from '@/components/OpsApprovalInbox.vue';
import SidebarMenuTree from '@/components/SidebarMenuTree.vue';
import PageErrorBoundary from '@/components/PageErrorBoundary.vue';
import { startBuildVersionCheck } from '@/utils/build-version-check';

// 断网横幅状态（三端统一 shared-uni 模块；纯 web 运行时走 navigator.onLine + 事件）
const { offline: netOffline, startNetworkWatch, stopNetworkWatch } = useNetworkStatus();

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const brandStore = useBrandStore();
const { brand, markChar } = storeToRefs(brandStore);
const { firstAccessiblePath, goPath } = useNavAccess();
const settings = useSettingsStore();
const MAX_TAGS = 12;
const TAGS_KEY = 'admin_vue_opened_tags';
/**
 * 🔴 标签栏要**持久化**：它是「这次进来开过哪些页面」的记忆。
 *
 * 只放内存（原实现 `ref([])`）在刷新后必然清空 —— 用户原话「历史的页面记录也清了」，
 * 而多标签的意义正在于跨刷新继续用。
 *
 * 用 sessionStorage 而非 localStorage：同一浏览器的多个标签页各维护自己的「已打开页面」，
 * 不该互相覆盖；关掉浏览器即忘，语义也更贴「本次会话」。
 */
const tags = ref<{ path: string; title: string }[]>(restoreTags());

function restoreTags(): { path: string; title: string }[] {
  try {
    const raw = sessionStorage.getItem(TAGS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw) as unknown;
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter(
        (t): t is { path: string; title: string } =>
          !!t &&
          typeof (t as { path?: unknown }).path === 'string' &&
          typeof (t as { title?: unknown }).title === 'string'
      )
      .slice(0, MAX_TAGS);
  } catch {
    return [];
  }
}

function persistTags() {
  try {
    sessionStorage.setItem(TAGS_KEY, JSON.stringify(tags.value));
  } catch {
    /* ignore quota */
  }
}

watch(tags, persistTags, { deep: true });
const tagsScrollRef = ref<HTMLElement | null>(null);
const menuRef = ref<MenuInstance>();
const openedMenus = ref<string[]>([]);
const menuEpoch = ref(0);
/** Ignore @close while remounting — destroy fires close and would wipe openeds. */
const ignoreMenuClose = ref(false);
const OPENED_MENUS_KEY = 'admin_vue_sidebar_openeds';
const tagMenu = ref({ visible: false, x: 0, y: 0, path: '' });
const tagMenuRef = ref<HTMLElement | null>(null);
const compactViewport = ref(false);
/** 列表验收建议宽度：低于此值提示（IMP-048） */
const narrowOpsViewport = ref(false);
/** 窄屏自动收起时，用户临时展开不写 localStorage */
const userExpandedInCompact = ref(false);
const isFullscreen = ref(!!document.fullscreenElement);
const NARROW_HINT_KEY = 'admin_vue_narrow_viewport_hint_dismissed';
const narrowHintDismissed = ref(
  typeof sessionStorage !== 'undefined' && sessionStorage.getItem(NARROW_HINT_KEY) === '1'
);
const showNarrowViewportHint = computed(
  () => narrowOpsViewport.value && !narrowHintDismissed.value
);

function dismissNarrowViewportHint() {
  narrowHintDismissed.value = true;
  try {
    sessionStorage.setItem(NARROW_HINT_KEY, '1');
  } catch {
    /* ignore quota */
  }
}

function toggleFullscreen() {
  if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {});
    return;
  }
  document.documentElement.requestFullscreen().catch(() => {});
}

function onFullscreenChange() {
  isFullscreen.value = !!document.fullscreenElement;
}

const sidebarCollapsed = computed(() => {
  if (compactViewport.value && !userExpandedInCompact.value) return true;
  return settings.sidebarCollapsed;
});

/** Remount only for route/collapse — EP reads default-openeds on mount. Do not remount on @open. */
const menuRenderKey = computed(() => `m${menuEpoch.value}-${sidebarCollapsed.value ? 'c' : 'e'}`);

function toggleSidebar() {
  if (compactViewport.value) {
    userExpandedInCompact.value = !userExpandedInCompact.value;
    return;
  }
  settings.toggleSidebarCollapsed();
}

const sidebarTree = computed(() =>
  buildSidebarTree(
    (item) => auth.canSeeNav(item),
    (item) => auth.isNavDisabledVisible(item)
  )
);
/**
 * 顶栏固定快捷入口（审批已有 OpsApprovalInbox 铃铛，不重复加）。
 * 显隐按 canAccessNav 而非 canSeeNav：菜单被停用时超管在侧栏是置灰可见，
 * 但顶栏入口点了会被路由守卫拦下，故只在可真正进入时显示；
 * 权限/菜单 ACTIVE 状态变化后 computed 随 auth store 自动重算。
 */
const TOPBAR_QUICK_LINKS = [
  { path: '/dashboard', label: '工作台', title: '运营工作台', icon: Odometer },
  { path: '/exceptions', label: '异常中心', title: '异常中心', icon: Warning }
];
const topbarQuickLinks = computed(() =>
  TOPBAR_QUICK_LINKS.filter((link) => auth.canAccessNav(findNavByPath(link.path)))
);
const navRetrying = ref(false);
async function retryNav() {
  navRetrying.value = true;
  try {
    await auth.retryNavLoad();
  } finally {
    navRetrying.value = false;
  }
}
const active = computed(() => (route.path.startsWith('/devices') ? '/devices' : route.path));
const userInitial = computed(() => (auth.displayName || '运').slice(0, 1));
/** 顶栏常驻展示（易被截图/旁观）：手机号脱敏，hover title 同样不得露原文 */
const maskedPhone = computed(() => maskPhoneDisplay(auth.phone));
const sidebarBg = computed(() => (settings.theme === 'dark' ? '#111827' : '#1e293b'));
const sidebarText = computed(() => '#cbd5e1');

function collectDirKeys(nodes: ReturnType<typeof buildSidebarTree>): Set<string> {
  const keys = new Set<string>();
  const walk = (list: typeof nodes) => {
    for (const node of list) {
      if (node.children?.length) {
        keys.add(node.key);
        walk(node.children);
      }
    }
  };
  walk(nodes);
  return keys;
}

function readOpenedMenus(): string[] {
  try {
    const raw = localStorage.getItem(OPENED_MENUS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((key) => typeof key === 'string') : [];
  } catch {
    return [];
  }
}

function persistOpenedMenus(keys: string[]) {
  localStorage.setItem(OPENED_MENUS_KEY, JSON.stringify(keys));
}

function remountMenu(nextOpeneds: string[]) {
  ignoreMenuClose.value = true;
  openedMenus.value = nextOpeneds;
  menuEpoch.value += 1;
  nextTick(() => {
    ignoreMenuClose.value = false;
  });
}

function syncOpenedMenusForRoute(path: string, collapsed: boolean) {
  if (collapsed) {
    if (openedMenus.value.length) {
      remountMenu([]);
    }
    return;
  }
  const routeKeys = sidebarOpenKeysForPath(path);
  let next: string[];
  if (routeKeys.length) {
    next = routeKeys;
    persistOpenedMenus(next);
  } else {
    const valid = collectDirKeys(sidebarTree.value);
    next = readOpenedMenus().filter((key) => valid.has(key));
  }
  const prev = openedMenus.value.join('\0');
  const joined = next.join('\0');
  if (prev === joined) return;
  remountMenu(next);
}

function collectOpenedWithParent(key: string, parent: string): Set<string> {
  const next = new Set<string>();
  for (const opened of openedMenus.value) {
    if (
      opened === parent ||
      opened === key ||
      opened.startsWith(`${key}:`) ||
      !opened.startsWith(`${parent}:`)
    ) {
      next.add(opened);
    }
  }
  next.add(parent);
  next.add(key);
  return next;
}

function collectOpenedRoot(key: string): Set<string> {
  const next = new Set<string>();
  for (const opened of openedMenus.value) {
    if (opened === key || opened.startsWith(`${key}:`)) next.add(opened);
  }
  next.add(key);
  return next;
}

function closeRemovedSubMenus(prevKeys: Set<string>, next: Set<string>) {
  const menu = menuRef.value;
  if (!menu) return;
  for (const keyToClose of prevKeys) {
    if (!next.has(keyToClose)) menu.close(keyToClose);
  }
}

function onSubMenuOpen(key: string) {
  // 同级唯一展开（勿用 EP unique-opened：会禁止「一级+二级」同时展开）
  const parent = key.includes(':') ? key.slice(0, key.lastIndexOf(':')) : null;
  const next = parent ? collectOpenedWithParent(key, parent) : collectOpenedRoot(key);

  const prevKeys = new Set(openedMenus.value);
  const list = [...next];
  openedMenus.value = list;
  persistOpenedMenus(list);
  // Close removed keys via EP API — remounting here races with @close and snaps back to route keys
  closeRemovedSubMenus(prevKeys, next);
}

function onSubMenuClose(key: string) {
  if (ignoreMenuClose.value) return;
  if (!openedMenus.value.includes(key)) return;
  openedMenus.value = openedMenus.value.filter(
    (item) => item !== key && !item.startsWith(`${key}:`)
  );
  persistOpenedMenus(openedMenus.value);
}

watch(
  () => route.path,
  (path) => syncOpenedMenusForRoute(path, sidebarCollapsed.value),
  { immediate: true }
);

watch(sidebarCollapsed, (collapsed) => syncOpenedMenusForRoute(route.path, collapsed));

watch(
  () => route.path,
  (path) => {
    dismissPageOverlays();
    if (path === '/login') return;
    // 404/403 不进标签栏，避免错误页污染多标签并干扰「返回」
    if (route.name === 'not-found' || route.name === 'forbidden') return;
    const t = (route.meta.title as string) || path;
    if (!tags.value.some((x) => x.path === path)) {
      tags.value.push({ path, title: t });
    }
    // 超出上限时关闭最旧的非当前标签，避免标签栏无限堆积
    while (tags.value.length > MAX_TAGS) {
      const dropIdx = tags.value.findIndex((x) => x.path !== path);
      if (dropIdx < 0) break;
      tags.value.splice(dropIdx, 1);
    }
    scrollActiveTagIntoView();
    // 切页后重测表宽（不再靠监听 class，避免 hover-row 连环触发）
    nextTick(() => syncTableScrollFit());
  },
  { immediate: true }
);

function scrollActiveTagIntoView() {
  nextTick(() => {
    const root = tagsScrollRef.value;
    if (!root) return;
    const escaped =
      typeof CSS !== 'undefined' && CSS.escape
        ? CSS.escape(route.path)
        : route.path.replaceAll('"', String.raw`\"`);
    const active = root.querySelector(`.tag-wrap[data-path="${escaped}"]`) as HTMLElement | null;
    if (!active) return;
    // 只用标签条横向滚动；禁止 scrollIntoView，避免带动右侧主内容区纵向跳动
    const rootRect = root.getBoundingClientRect();
    const activeRect = active.getBoundingClientRect();
    if (activeRect.left < rootRect.left) {
      root.scrollLeft -= rootRect.left - activeRect.left + 8;
    } else if (activeRect.right > rootRect.right) {
      root.scrollLeft += activeRect.right - rootRect.right + 8;
    }
  });
}

function navigateAfterClose() {
  if (tags.value.some((t) => t.path === route.path)) return;
  const fallback = tags.value[tags.value.length - 1];
  if (fallback) {
    router.push(fallback.path);
    return;
  }
  goPath(firstAccessiblePath());
}

function closeTag(path: string) {
  tags.value = tags.value.filter((t) => t.path !== path);
  hideTagMenu();
  navigateAfterClose();
}

function closeOtherTags() {
  const current = route.path;
  tags.value = tags.value.filter((t) => t.path === current);
  hideTagMenu();
  if (!tags.value.length) {
    goPath(firstAccessiblePath());
  }
}

function openTagMenu(e: MouseEvent, tag: { path: string; title: string }) {
  const menuW = 160;
  const menuH = 220;
  const x = Math.min(e.clientX, globalThis.innerWidth - menuW - 8);
  const y = Math.min(e.clientY, globalThis.innerHeight - menuH - 8);
  tagMenu.value = { visible: true, x: Math.max(8, x), y: Math.max(8, y), path: tag.path };
  focusTagMenu();
}

function openTagMenuFromKeyboard(tag: { path: string; title: string }) {
  const escaped =
    typeof CSS !== 'undefined' && CSS.escape
      ? CSS.escape(tag.path)
      : tag.path.replaceAll('"', String.raw`\"`);
  const wrap = tagsScrollRef.value?.querySelector(
    `.tag-wrap[data-path="${escaped}"]`
  ) as HTMLElement | null;
  const rect = wrap?.getBoundingClientRect();
  const x = rect ? Math.min(rect.left, globalThis.innerWidth - 168) : 24;
  const y = rect ? Math.min(rect.bottom + 4, globalThis.innerHeight - 228) : 72;
  tagMenu.value = { visible: true, x: Math.max(8, x), y: Math.max(8, y), path: tag.path };
  focusTagMenu();
}

function focusTagMenu() {
  nextTick(() => {
    const first = tagMenuRef.value?.querySelector('[role="menuitem"]') as HTMLElement | null;
    first?.focus();
  });
}

function onTagsContextMenu(e: MouseEvent) {
  const el = (e.target as HTMLElement | null)?.closest?.('.tag-wrap') as HTMLElement | null;
  if (!el?.dataset.path) return;
  openTagMenu(e, { path: el.dataset.path, title: el.dataset.title || el.dataset.path });
}

function hideTagMenu() {
  if (!tagMenu.value.visible) return;
  tagMenu.value.visible = false;
}

function onTagMenuKeydown(e: KeyboardEvent) {
  if (!tagMenu.value.visible) return;
  if (e.key === 'Escape') {
    e.preventDefault();
    hideTagMenu();
  }
}

function runTagAction(action: 'close' | 'others' | 'left' | 'right' | 'all') {
  const target = tagMenu.value.path;
  const idx = tags.value.findIndex((t) => t.path === target);
  if (idx < 0) {
    hideTagMenu();
    return;
  }
  if (action === 'close') {
    closeTag(target);
    return;
  }
  if (action === 'all') {
    tags.value = [];
    hideTagMenu();
    goPath(firstAccessiblePath());
    return;
  }
  if (action === 'others') {
    tags.value = tags.value.filter((t) => t.path === target);
  } else if (action === 'left') {
    tags.value = tags.value.filter((_, i) => i >= idx);
  } else if (action === 'right') {
    tags.value = tags.value.filter((_, i) => i <= idx);
  }
  hideTagMenu();
  navigateAfterClose();
  if (!tags.value.some((t) => t.path === route.path) && tags.value.some((t) => t.path === target)) {
    router.push(target);
  }
}

async function confirmCloseAllTags() {
  try {
    await ElMessageBox.confirm('确定关闭全部页签吗？', '关闭全部', {
      type: 'warning',
      confirmButtonText: '关闭全部',
      cancelButtonText: '取消'
    });
  } catch {
    hideTagMenu();
    return;
  }
  runTagAction('all');
}

async function onUserCommand(cmd: string) {
  if (cmd === 'profile') router.push('/profile');
  if (cmd === 'logout') {
    try {
      await ElMessageBox.confirm('确定退出登录吗？', '退出登录', {
        type: 'warning',
        confirmButtonText: '退出',
        cancelButtonText: '取消'
      });
    } catch {
      return;
    }
    try {
      await auth.logout();
      ElMessage.closeAll();
      await router.replace('/login');
    } catch {
      // logoutSession 已清理本地态；导航失败时仍落到登录页
      await router.replace('/login').catch(() => undefined);
    }
  }
}

function onSettingCommand(cmd: string) {
  if (cmd === 'theme') settings.toggleTheme();
  if (cmd === 'font-sm') settings.setFontSize('sm');
  if (cmd === 'font-md') settings.setFontSize('md');
  if (cmd === 'font-lg') settings.setFontSize('lg');
  if (cmd.startsWith('color-')) settings.setPrimaryColor(cmd.replace('color-', ''));
}

function syncSidebarWithViewport() {
  const compact = globalThis.innerWidth <= 992;
  if (!compact) {
    userExpandedInCompact.value = false;
  }
  compactViewport.value = compact;
  narrowOpsViewport.value = globalThis.innerWidth < 1280;
}

/** 侧栏展开/收起设计宽（CSS px）；实际写入前按 devicePixelRatio 取整到设备像素 */
const SIDEBAR_EXPANDED_PX = 220;
const SIDEBAR_COLLAPSED_PX = 64;
/** ≥2px 回滞：任务栏/浏览器栏边缘 1px 抖不改壳高，避免整页跟着微跳 */
const LAYOUT_VH_HYSTERESIS_PX = 2;

/**
 * CSS px → 对齐设备像素。DPR≈1.25/1.5/1.75/1.81 时裸 `220px` 会落成 219.99，
 * 再叠加主列 `margin-left:-1px` 会与侧栏重叠约 1px → 鼠标移动时合成层亚像素上下抖
 *（维修工单等列表页同构；真机 127.0.0.1 实测 gap≈-1、dpr≈1.815）。
 */
function snapCssPx(cssPx: number): number {
  const dpr = globalThis.devicePixelRatio || 1;
  if (!Number.isFinite(dpr) || dpr <= 0) return cssPx;
  return Math.round(cssPx * dpr) / dpr;
}

/** 触发 sidebarWidthCss 在 resize / DPR 变化后重算 */
const layoutShellEpoch = ref(0);

const sidebarWidthCss = computed(() => {
  // 读 epoch 建立响应依赖：resize/DPR 变化 → epoch+1 → 重算（_ 前缀是 lint 豁免约定）
  const _epoch = layoutShellEpoch.value;
  const base = sidebarCollapsed.value ? SIDEBAR_COLLAPSED_PX : SIDEBAR_EXPANDED_PX;
  const snapped = snapCssPx(base);
  // 最多 3 位小数，避免 EP inline width 写成超长浮点
  return `${Number(snapped.toFixed(3))}px`;
});

let lastPinnedLayoutVh = 0;

/** 把壳层高度钉成整数 px，避免 svh 亚像素（如 882.767）在缩放/任务栏边缘来回抖 */
function pinLayoutViewportHeight() {
  const h = Math.max(1, Math.round(globalThis.innerHeight || 0));
  if (!(lastPinnedLayoutVh > 0 && Math.abs(lastPinnedLayoutVh - h) < LAYOUT_VH_HYSTERESIS_PX)) {
    lastPinnedLayoutVh = h;
    document.documentElement.style.setProperty('--layout-vh-px', `${h}px`);
  }
  // resize 也可能只改 DPR/缩放：重算侧栏设备像素对齐宽
  layoutShellEpoch.value += 1;
}

/** 窗口聚焦刷新权限的最小间隔：Alt-Tab / 看文档回来不必每次都打 3 个接口 */
const FOCUS_REFRESH_MIN_MS = 30_000;
let lastFocusRefreshAt = 0;
/** 版本检测的停止句柄：登出回登录页后必须摘掉，否则 5 分钟 interval 与 focus 监听仍在跑 */
let stopBuildVersionCheck: (() => void) | undefined;

function onWindowFocus() {
  const now = Date.now();
  if (now - lastFocusRefreshAt < FOCUS_REFRESH_MIN_MS) return;
  lastFocusRefreshAt = now;
  auth.refreshPermissions().catch((err) => {
    adminDevWarn('[admin] 窗口聚焦时刷新权限失败', err);
  });
}

onMounted(() => {
  // 断网横幅：布局级监听（navigator.onLine / online+offline 事件），随布局卸载摘除
  startNetworkWatch();
  // 版本更新检测：发版后旧 bundle 标签页聚焦时提示刷新（dev 指纹不变不误报）
  stopBuildVersionCheck = startBuildVersionCheck();
  settings.init();
  pinLayoutViewportHeight();
  syncSidebarWithViewport();
  // 窄屏且用户从未保存侧栏偏好时，首次进入默认展开（IMP-003）
  if (
    compactViewport.value &&
    !localStorage.getItem('admin_vue_sidebar_collapsed') &&
    localStorage.getItem('admin_vue_sidebar_user_set') !== '1'
  ) {
    userExpandedInCompact.value = true;
  }
  // A-P2-003：首屏 RBAC 已由 router.beforeEach → restore 拉取；此处不再 refresh 避免双拉
  observeTableScrollFit(document.getElementById('main-content') as HTMLElement);
  globalThis.addEventListener('click', hideTagMenu);
  globalThis.addEventListener('scroll', hideTagMenu, true);
  globalThis.addEventListener('keydown', onTagMenuKeydown);
  globalThis.addEventListener('resize', syncSidebarWithViewport);
  globalThis.addEventListener('resize', pinLayoutViewportHeight);
  globalThis.addEventListener('focus', onWindowFocus);
  document.addEventListener('fullscreenchange', onFullscreenChange);
});

onUnmounted(() => {
  stopBuildVersionCheck?.();
  stopNetworkWatch();
  stopTableScrollFit();
  globalThis.removeEventListener('click', hideTagMenu);
  globalThis.removeEventListener('scroll', hideTagMenu, true);
  globalThis.removeEventListener('keydown', onTagMenuKeydown);
  globalThis.removeEventListener('resize', syncSidebarWithViewport);
  globalThis.removeEventListener('resize', pinLayoutViewportHeight);
  globalThis.removeEventListener('focus', onWindowFocus);
  document.removeEventListener('fullscreenchange', onFullscreenChange);
});
</script>

<style scoped>
.layout-main {
  width: 100%;
  /* svh：稳定小视口。dvh 会随浏览器栏/任务栏显隐变高，鼠标移到上下边缘时整页抖 */
  /* --layout-vh-px：整数 px 覆盖，消除亚像素高度抖动 */
  height: 100vh;
  height: 100svh;
  height: var(--layout-vh-px, 100svh);
  max-height: 100vh;
  max-height: 100svh;
  max-height: var(--layout-vh-px, 100svh);
  overflow: hidden;
  /* 侧栏宽度常为 219.99px，交界 1px 缝若透出浅灰底会像竖条；用侧栏色填缝 */
  background: var(--layout-sidebar);
}
.sidebar {
  background: var(--layout-sidebar);
  height: 100vh;
  height: 100svh;
  height: var(--layout-vh-px, 100svh);
  transition: width 0.15s ease;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  /* 侧栏内部变化不向外传导布局/滚动锚定 */
  contain: layout style;
  overscroll-behavior: contain;
  position: relative;
  z-index: 2;
  border-right: none !important;
  box-shadow: none !important;
}
/* 盖住侧栏与主区间任何 1px 浅色缝/菜单右边框（部分页仍可见） */
.sidebar::after {
  content: '';
  position: absolute;
  top: 0;
  right: -2px;
  bottom: 0;
  width: 3px;
  background: var(--layout-sidebar);
  pointer-events: none;
  z-index: 3;
}
/* EP 竖向菜单默认右边框（浅灰），深色侧栏上会多出一条竖线 */
:deep(.sidebar .el-menu),
:deep(.el-aside.sidebar),
:deep(.sidebar.el-aside) {
  border-right: none !important;
  box-shadow: none !important;
}
/* 侧栏滚动条：隐藏原生；自定义 thumb 用侧栏近色，避免浅灰轨 */
:deep(.sidebar-scroll .el-scrollbar__bar.is-vertical) {
  width: 4px;
  right: 2px;
  opacity: 0;
  transition: opacity 0.15s ease;
}
.sidebar-scroll:hover :deep(.el-scrollbar__bar.is-vertical) {
  opacity: 1;
}
:deep(.sidebar-scroll .el-scrollbar__thumb) {
  background: rgba(148, 163, 184, 0.35);
  opacity: 0.8;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  color: #f8fafc;
  font-weight: 700;
  padding: 14px var(--space-4);
  font-size: 0.95rem;
  white-space: nowrap;
  overflow: hidden;
  cursor: pointer;
  user-select: none;
  flex-shrink: 0;
  border: none;
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
  background: transparent;
  text-align: left;
  font-family: inherit;
}
.brand:hover {
  background: rgba(255, 255, 255, 0.06);
}
.brand.collapsed {
  justify-content: center;
  padding: 14px 0;
}
.brand-toggle {
  font-size: var(--admin-font-size-display-sm);
  color: #94a3b8;
  flex-shrink: 0;
}
.brand-logo {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  object-fit: cover;
  flex-shrink: 0;
  background: rgba(255, 255, 255, 0.08);
}
.brand-logo.mini {
  width: 28px;
  height: 28px;
}
.brand-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.brand-mini {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: var(--app-primary);
  font-size: 1rem;
}
.brand-text.hidden,
.brand-mini.hidden {
  display: none;
}
.sidebar-scroll {
  flex: 1;
  min-height: 0;
  overscroll-behavior: contain;
}
:deep(.sidebar-scroll .el-scrollbar__wrap) {
  overscroll-behavior: contain;
}

.layout-content {
  flex: 1;
  width: auto;
  min-width: 0;
  height: 100vh;
  height: 100svh;
  height: var(--layout-vh-px, 100svh);
  max-height: 100vh;
  max-height: 100svh;
  max-height: var(--layout-vh-px, 100svh);
  overflow: hidden;
  display: flex;
  flex-direction: column;
  position: relative;
  /* 禁止再与侧栏负 margin 重叠（高 DPR 下会负间隙≈1px，鼠标移动时整列合成层抖） */
  margin-left: 0;
  background: var(--layout-bg);
  /* 与侧栏分层隔离，避免鼠标在侧栏移动时主内容合成层亚像素上下抖 */
  isolation: isolate;
  contain: layout style;
}
/* 盖住侧栏交界的亚像素发丝线 / 卡片左边框残影（sidebar overflow:hidden 会裁掉自身 ::after） */
.layout-content::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  bottom: 0;
  width: 3px;
  background: var(--layout-sidebar);
  pointer-events: none;
  z-index: 30;
}
.topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 0 var(--space-3) 0 var(--space-2);
  background: var(--layout-topbar);
  border-bottom: 1px solid var(--layout-border);
  height: var(--header-height);
  min-height: var(--header-height);
  flex-shrink: 0;
  overflow: hidden;
}
.topbar-left {
  display: flex;
  align-items: center;
  gap: var(--space-1);
  min-width: 0;
  flex: 1 1 auto;
  overflow: hidden;
}
.topbar-left > .el-button {
  position: relative;
  z-index: 2;
  flex-shrink: 0;
}
.title-block {
  min-width: 0;
  flex: 1 1 auto;
  display: flex;
  align-items: center;
  overflow: hidden;
}
.topbar-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 0 1 auto;
  min-width: 0;
  /* 勿 overflow:hidden：会裁切右侧全局搜索点击区，表现为点了无反应 */
  overflow: visible;
}
.topbar-quick {
  flex-shrink: 0;
}
.topbar-quick .el-icon {
  margin-right: var(--space-1);
}
.topbar-quick.is-active {
  color: var(--el-color-primary);
  font-weight: 600;
}
.user-trigger {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  cursor: pointer;
  padding: var(--space-1) var(--space-2);
  border-radius: 8px;
  min-width: 0;
  flex-shrink: 1;
  border: none;
  background: transparent;
  font: inherit;
  color: inherit;
  text-align: left;
}
.user-trigger:focus-visible {
  outline: none;
  box-shadow: 0 0 0 2px var(--el-color-primary);
}
.user-trigger:hover {
  background: var(--layout-hover);
}
.user-avatar {
  background: var(--app-primary);
  color: #fff;
  flex-shrink: 0;
}
.user-text {
  line-height: 1.3;
  min-width: 0;
  /**
   * 🔴 上限曾是 clamp(72px, 12vw, 180px)：按最长的「手机号 · 全部角色名」量，
   *    实测自然宽 256px ⇒ 1440 下被截 83px、1092 下被截 125px（几乎半个字段读不到）。
   *    顶栏右侧实测仍有约 500px 空白。22vw 时 1092 仍差 16px，故取 26vw：
   *    1092 ⇒ 280px、1280/1440 ⇒ 280px，均可完整显示；
   *    仍放不下的极窄视口由 .user-detail 的 title 属性兜底（hover 可见全文）。
   */
  max-width: clamp(72px, 26vw, 280px);
}
.user-name {
  display: block;
  font-size: var(--admin-font-size-table);
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.user-detail {
  display: block;
  font-size: var(--admin-font-size-xs);
  color: var(--layout-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.user-scope {
  display: block;
  font-size: var(--admin-font-size-xs);
  color: var(--layout-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  opacity: 0.9;
}
@media (max-width: 900px) {
  .title-block {
    flex: 1 1 120px;
    min-width: 88px;
  }
  .topbar-right {
    flex: 0 0 auto;
    overflow: visible;
  }
  /* 窄屏顶栏放不下文字入口：只留图标，title/aria-label 仍标明去向 */
  .topbar-quick-label {
    display: none;
  }
  .topbar-quick .el-icon {
    margin-right: 0;
  }
  .user-text {
    display: none;
  }
  .user-trigger {
    padding: var(--space-1);
    flex-shrink: 0;
  }
}
.tags-view {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  /* 固定高度：避免横向滚动条显隐把主内容区顶上/顶下 */
  height: 40px;
  min-height: 40px;
  max-height: 40px;
  padding: 0 var(--space-3) 0 var(--space-4);
  background: var(--layout-topbar);
  border-bottom: 1px solid var(--layout-border);
  flex-shrink: 0;
  box-sizing: border-box;
  overflow: hidden;
}
.tags-scroll {
  display: flex;
  flex-wrap: nowrap;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1 1 auto;
  height: 100%;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-gutter: stable;
  overscroll-behavior-x: contain;
}
.tags-actions {
  display: flex;
  align-items: center;
  flex-shrink: 0;
  padding-left: var(--space-1);
  border-left: 1px solid var(--layout-border);
}
@media (max-width: 640px) {
  .tags-actions {
    display: none;
  }
}
.tag-item {
  flex-shrink: 0;
  cursor: pointer;
}
.tag-wrap {
  display: inline-flex;
  flex-shrink: 0;
}
.layout-main-scroll {
  flex: 1;
  width: 100%;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: var(--admin-space-md, var(--space-3));
  /* 覆盖 EP .el-main 默认 padding，避免双 padding 叠高导致亚像素溢出 */
  --el-main-padding: 0;
  /* 左右对称留白；侧栏竖条已用隐藏原生滚动条解决，勿再清零左侧 padding */
  padding: var(--admin-space-md, var(--space-3)) var(--admin-space-lg, var(--space-4))
    var(--space-6) var(--admin-space-lg, var(--space-4));
  box-sizing: border-box;
  /* 页面级滚动：内容超宽时由页面横向滚动，而非表格内部滚动 */
  overflow-x: auto;
  overflow-y: scroll;
  /* 切页时滚动条显隐不再挤动内容宽度 */
  scrollbar-gutter: stable;
  /* 侧栏展开/滚动条变化时，禁止浏览器滚动锚定带动主区上下跳 */
  overflow-anchor: none;
  background: var(--layout-bg);
  color: var(--layout-text);
  overscroll-behavior: contain;
  /* 勿再用 translateZ(0) 强开合成层：偶发亚像素错位，刷新才消，像「随机跳动」 */
}
.narrow-viewport-hint {
  flex-shrink: 0;
  margin: 0;
}
.net-offline-hint {
  flex-shrink: 0;
  margin: 0;
  border-radius: 0;
}

/* 页面根节点横向铺满主区；允许超宽内容撑开触发页面级横向滚动 */
.layout-main-scroll > * {
  width: 100%;
  max-width: none;
  min-width: 0;
  box-sizing: border-box;
}
/* 客流坪效：不许撑开主区，否则白卡片整页横滑、左右边「缺一截」 */
.layout-main-scroll > .footfall-page,
.layout-main-scroll > .page-fill > .footfall-page {
  max-width: 100% !important;
}
.color-dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  margin-right: 6px;
}
:deep(.el-dropdown-menu__item.is-active-pref) {
  color: var(--el-color-primary);
  font-weight: 600;
}
:deep(.el-menu--collapse) {
  width: 64px;
}
:deep(.el-sub-menu__title) {
  cursor: pointer;
  user-select: none;
}
:deep(.el-sub-menu__icon-arrow) {
  transition: transform 0.2s ease;
}
:deep(.el-sub-menu.is-opened > .el-sub-menu__title .el-sub-menu__icon-arrow) {
  transform: rotate(180deg);
}
:deep(.el-sub-menu__title:hover),
:deep(.el-menu-item:hover) {
  background-color: rgba(255, 255, 255, 0.06) !important;
}
:deep(.el-sub-menu .el-menu-item) {
  min-height: 44px;
}
:deep(.el-sub-menu .el-sub-menu > .el-sub-menu__title) {
  padding-left: var(--space-8) !important;
}
:deep(.el-sub-menu .el-sub-menu .el-menu-item) {
  padding-left: 56px !important;
}
:deep(.el-sub-menu__title),
:deep(.el-menu-item) {
  height: 44px;
  font-size: var(--admin-font-size-menu);
}
:deep(.sidebar-scroll .el-scrollbar__view) {
  padding-bottom: var(--space-2);
}
</style>

<style>
.sidebar-menu-popper.el-popper {
  border: none;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.18);
}
.sidebar-menu-popper .el-menu {
  min-width: 180px;
}
.sidebar-menu-popper .el-sub-menu .el-menu-item {
  min-height: 40px;
  padding-left: 28px !important;
}
.sidebar-menu-popper .el-sub-menu__title {
  font-weight: 600;
}
.tag-context-menu {
  position: fixed;
  z-index: var(--z-context-menu, 5000);
  margin: 0;
  padding: 6px 0;
  list-style: none;
  min-width: 148px;
  border-radius: 8px;
  border: 1px solid var(--layout-border);
  background: var(--layout-card);
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.28);
  color: var(--layout-text);
}
.tag-context-menu li {
  padding: var(--space-2) 14px;
  font-size: var(--admin-font-size-table);
  cursor: pointer;
}
.tag-context-menu li:hover,
.tag-context-menu li:focus-visible {
  background: var(--layout-hover);
  outline: none;
}
.tag-context-menu li:focus-visible {
  box-shadow: inset 0 0 0 2px var(--el-color-primary);
}
.tag-context-menu li.danger {
  color: #f87171;
}
</style>
