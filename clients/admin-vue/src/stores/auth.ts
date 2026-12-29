import { defineStore } from 'pinia';
import { computed, ref } from 'vue';
import { matchPermission } from '@aicabinet/shared-rbac';
import {
  api,
  applyLoginSession,
  isLoggedIn,
  isSessionSoftExpired,
  logoutSession
} from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { loadRuntimeDict, resetRuntimeDict } from '@/stores/dict-runtime';
import { isNavMenuActiveFor, permissionsAfterSoftFail } from '@/utils/rbac-cache-policy';
import { httpStatus } from '@/utils/error-message';
import { broadcastAuthLogout } from '@/utils/auth-tab-sync';

const PERM_KEY = 'admin_permissions';
const NAV_KEY = 'admin_active_nav';
/** 2FA 中间态 challenge：仅 sessionStorage（tab 关闭即清；禁止再写 localStorage，见 debt-tracker D9） */
const TWO_FACTOR_KEY = 'admin_2fa_challenge';

/** 权限/导航缓存键：只删不写（曾死写抬权风险，debt-tracker D10） */
function clearLegacyRbacCache() {
  localStorage.removeItem(PERM_KEY);
  localStorage.removeItem(NAV_KEY);
}

function setTwoFactorChallenge(token: string) {
  sessionStorage.setItem(TWO_FACTOR_KEY, token);
  localStorage.removeItem(TWO_FACTOR_KEY);
}

function readTwoFactorChallenge(): string | null {
  const current = sessionStorage.getItem(TWO_FACTOR_KEY);
  if (current) return current;
  // 兼容升级前写入 localStorage 的遗留值（读一次后迁走并清除）
  const legacy = localStorage.getItem(TWO_FACTOR_KEY);
  if (!legacy) return null;
  sessionStorage.setItem(TWO_FACTOR_KEY, legacy);
  localStorage.removeItem(TWO_FACTOR_KEY);
  return legacy;
}

function clearTwoFactorChallenge() {
  sessionStorage.removeItem(TWO_FACTOR_KEY);
  localStorage.removeItem(TWO_FACTOR_KEY);
}

export interface OpsProfile {
  userId: string;
  phoneNumber?: string;
  name?: string;
  email?: string;
  avatarUrl?: string;
  roleNames?: string[];
  permissionCount?: number;
  globalDataScope?: boolean;
  merchantIds?: string[];
  merchantNames?: string[];
}

export const useAuthStore = defineStore('auth', () => {
  // 不从 localStorage 初始化权限：避免篡改缓存跳过路由 restore、抬权菜单
  const userId = ref(localStorage.getItem('admin_userId') || '');
  const permissions = ref<string[]>([]);
  /** ACTIVE 菜单/目录权限码（停用后非超管隐藏、超管置灰可见，RBAC 入口恒可达） */
  const activeNavPerms = ref<string[]>([]);
  const activeNavLoaded = ref(false);
  /** 导航（ACTIVE 菜单）加载失败显式标记：侧栏须展示重试入口，不得静默空导航 */
  const navLoadFailed = ref(false);
  /** 权限加载失败显式标记（软失败且未同步过） */
  const rbacLoadFailed = ref(false);
  /** 本会话是否已成功从服务端拉取过 permissions */
  const rbacHydrated = ref(false);
  const phone = ref(localStorage.getItem('admin_phone') || '');
  const profile = ref<OpsProfile | null>(null);
  /** 首屏 /me 未完成前勿用「未分配角色 / 运营账号」等默认文案占位 */
  const profileHydrated = ref(false);

  const displayName = computed(() => {
    if (profile.value?.name) return profile.value.name;
    return profileHydrated.value ? '运营账号' : '…';
  });
  const email = computed(() => profile.value?.email || '');
  const avatarUrl = computed(() => profile.value?.avatarUrl || '');
  const roleText = computed(() => {
    if (!profile.value) return profileHydrated.value ? '未分配角色' : '…';
    const names = (profile.value.roleNames || []).filter(Boolean);
    return names.length ? names.join('、') : '未分配角色';
  });
  const dataScopeText = computed(() => {
    const p = profile.value;
    if (!p) return profileHydrated.value ? '数据范围未知' : '…';
    // scope 统一：只有服务端明确 true 才报全局，undefined/缺失不得误报全局
    if (p.globalDataScope === true) return '全局数据范围';
    const names = (p.merchantNames || []).filter(Boolean);
    if (names.length) return `商户范围：${names.join('、')}`;
    const ids = p.merchantIds || [];
    return ids.length ? `商户范围：${ids.join('、')}` : '已限定（无商户）';
  });

  async function login(
    phoneNumber: string,
    password: string,
    captcha?: { captchaId: string; captchaCode: string }
  ) {
    const data = await api.loginByPassword(phoneNumber, password, captcha);
    if (data.twoFactorRequired) {
      // 密码已通过：保存短时 challenge，待动态码验证后完成登录
      setTwoFactorChallenge(data.token);
      phone.value = phoneNumber;
      return { twoFactorRequired: true, mustChangePassword: false };
    }
    applyLoginSession(data);
    userId.value = data.userId;
    phone.value = phoneNumber;
    if (data.mustChangePassword) {
      // 首登强制改密：不加载 RBAC/字典（业务接口此时会被服务端 403 拦），交由登录页引导改密
      return { twoFactorRequired: false, mustChangePassword: true };
    }
    await Promise.all([loadPermissions(), loadActiveNav(), loadProfile(), loadRuntimeDict()]);
    return { twoFactorRequired: false, mustChangePassword: false };
  }

  async function completeTwoFactor(code: string, recovery: boolean) {
    const challenge = readTwoFactorChallenge();
    if (!challenge) {
      throw new Error('登录状态已失效，请重新登录');
    }
    const data = recovery
      ? await api.recoveryTwoFactor(challenge, code)
      : await api.verifyTwoFactor(challenge, code);
    clearTwoFactorChallenge();
    applyLoginSession(data);
    userId.value = data.userId;
    if (data.mustChangePassword) {
      return { mustChangePassword: true };
    }
    await Promise.all([loadPermissions(), loadActiveNav(), loadProfile(), loadRuntimeDict()]);
    return { mustChangePassword: false };
  }

  /** 个人中心/首登强制改密：改密成功后清服务端 must_change 标记，调用方应重新登录拿干净 token。 */
  async function changeMyPassword(oldPassword: string, newPassword: string) {
    await api.changeMyPassword(oldPassword, newPassword);
  }

  async function loadPermissions() {
    try {
      const perms = await api.request<string[]>(AdminEndpoints.rbacMePermissions, 'GET');
      permissions.value = perms || [];
      rbacHydrated.value = true;
      rbacLoadFailed.value = false;
      clearLegacyRbacCache();
    } catch (e) {
      // 401 already clears session via ApiClient; keep token only for soft failures
      // R11-A-N8：判据改结构化 status（消息正则对纯英文 401 消息会漏判，软形态残留收口）
      if (httpStatus(e) === 401 || !isLoggedIn()) {
        permissions.value = [];
        rbacHydrated.value = false;
        rbacLoadFailed.value = false;
        clearLegacyRbacCache();
        return;
      }
      rbacLoadFailed.value = true;
      permissions.value = permissionsAfterSoftFail(rbacHydrated.value, permissions.value);
    }
  }

  async function loadActiveNav() {
    try {
      const codes = await api.request<string[]>(AdminEndpoints.rbacMeNav, 'GET');
      activeNavPerms.value = codes || [];
      activeNavLoaded.value = true;
      navLoadFailed.value = false;
      clearLegacyRbacCache();
    } catch (e) {
      // R11-A-N8：同上改结构化 status 判据
      if (httpStatus(e) === 401 || !isLoggedIn()) {
        activeNavPerms.value = [];
        activeNavLoaded.value = false;
        navLoadFailed.value = false;
        clearLegacyRbacCache();
        return;
      }
      // 加载失败显式标记供侧栏重试；未同步过保持未加载（fail-closed 不放行菜单），
      // 已同步过保留上次 ACTIVE 列表不闪退。不得再把失败伪装成「已加载的空导航」。
      navLoadFailed.value = true;
    }
  }

  /** Re-fetch permissions (+ profile + active menus) after role/menu edits. */
  async function refreshPermissions() {
    if (!isLoggedIn()) return false;
    await Promise.all([loadPermissions(), loadActiveNav(), loadProfile()]);
    return true;
  }

  async function loadProfile() {
    try {
      const me = await api.request<{
        userId: number | string;
        phoneNumber?: string;
        name?: string;
        email?: string;
        avatarUrl?: string;
        roleNames?: string[];
        permissionCount?: number;
        globalDataScope?: boolean;
        merchantIds?: string[];
        merchantNames?: string[];
      }>(AdminEndpoints.rbacMe, 'GET');
      profile.value = {
        userId: String(me.userId),
        phoneNumber: me.phoneNumber,
        name: me.name,
        email: me.email || '',
        avatarUrl: me.avatarUrl || '',
        roleNames: me.roleNames,
        permissionCount: me.permissionCount,
        globalDataScope: me.globalDataScope === true,
        merchantIds: me.merchantIds || [],
        merchantNames: me.merchantNames || []
      };
      userId.value = String(me.userId);
      if (me.phoneNumber && localStorage.getItem('admin_remember_phone') !== '0') {
        // AU-144：opt-out（admin_remember_phone='0'）不回写——此前 /me 无条件回写击穿「记住账号」开关
        phone.value = me.phoneNumber;
        localStorage.setItem('admin_phone', me.phoneNumber);
      }
      localStorage.setItem('admin_userId', String(me.userId));
    } catch {
      // soft fail: keep last good profile to avoid header/Profile flash to defaults
    } finally {
      profileHydrated.value = true;
    }
  }

  async function updateProfile(payload: {
    name: string;
    phoneNumber: string;
    email?: string | null;
    avatarUrl?: string | null;
    phoneSmsCode?: string | null;
    /** 外部82条 8-1：换绑手机号须当前登录密码步进校验，号码未变不传。 */
    currentPassword?: string | null;
  }) {
    const me = await api.request<{
      userId: number | string;
      phoneNumber?: string;
      name?: string;
      email?: string;
      avatarUrl?: string;
      roleNames?: string[];
      permissionCount?: number;
      globalDataScope?: boolean;
      merchantIds?: string[];
      merchantNames?: string[];
    }>(AdminEndpoints.rbacMe, 'PUT', {
      name: payload.name,
      phoneNumber: payload.phoneNumber,
      email: payload.email || null,
      avatarUrl: payload.avatarUrl || null,
      phoneSmsCode: payload.phoneSmsCode || null,
      currentPassword: payload.currentPassword || null
    });
    profile.value = {
      userId: String(me.userId),
      phoneNumber: me.phoneNumber,
      name: me.name,
      email: me.email || '',
      avatarUrl: me.avatarUrl || '',
      roleNames: me.roleNames,
      permissionCount: me.permissionCount,
      globalDataScope: me.globalDataScope === true,
      merchantIds: me.merchantIds || [],
      merchantNames: me.merchantNames || []
    };
    userId.value = String(me.userId);
    if (me.phoneNumber && localStorage.getItem('admin_remember_phone') !== '0') {
      // AU-144：opt-out（admin_remember_phone='0'）不回写——此前 /me 无条件回写击穿「记住账号」开关
      phone.value = me.phoneNumber;
      localStorage.setItem('admin_phone', me.phoneNumber);
    }
    localStorage.setItem('admin_userId', String(me.userId));
  }

  async function logout() {
    // 多标签页同步：先广播（本页会话随下清），其余标签页收到后清会话跳登录
    broadcastAuthLogout();
    await logoutSession();
    resetRuntimeDict();
    userId.value = '';
    permissions.value = [];
    activeNavPerms.value = [];
    activeNavLoaded.value = false;
    navLoadFailed.value = false;
    rbacLoadFailed.value = false;
    rbacHydrated.value = false;
    phone.value = '';
    profile.value = null;
    profileHydrated.value = false;
    clearLegacyRbacCache();
    clearTwoFactorChallenge();
  }

  function hasPerm(code?: string | null) {
    return matchPermission(permissions.value, code);
  }

  /** 超管判据与后端 scope 统一：ops:admin 权限码。 */
  const isSuperAdmin = computed(() => permissions.value.includes('ops:admin'));

  /** RBAC/菜单入口恒可达：停用菜单不得藏掉恢复入口（后端同步保护不可停用）。 */
  const ALWAYS_REACHABLE_NAV_PERMS = ['ops:rbac:role', 'ops:rbac:menu', 'ops:rbac:assign'];

  /** 菜单是否在系统中启用（ACTIVE）；RBAC 入口恒视为启用，未加载前其余 fail-closed。 */
  function isNavMenuActive(perm?: string | null) {
    if (perm && ALWAYS_REACHABLE_NAV_PERMS.includes(perm)) return true;
    return isNavMenuActiveFor(perm, activeNavLoaded.value, activeNavPerms.value);
  }

  function requiredNavPerms(item: { perm?: string; perms?: string[] } | null | undefined) {
    // P3-r19-6：perms 为 OR 语义（页面依赖多个模块接口时用）；perm 仍是旧的单码形态。
    return item?.perms?.length ? item.perms : item?.perm ? [item.perm] : [];
  }

  function canAccessNav(item: { perm?: string; perms?: string[] } | null | undefined) {
    if (!item) return false;
    const required = requiredNavPerms(item);
    if (!required.length) return true;
    // 服务端 RBAC 未就绪前不放行带权限菜单（防本地缓存抬权）
    if (!rbacHydrated.value) return false;
    return required.some((code) => hasPerm(code) && isNavMenuActive(code));
  }

  /**
   * 菜单停用但超管可见置灰：有权限、菜单已停用、且是超管 ⇒ 侧栏展示为禁用项
   * （知道入口被停用、可去菜单管理恢复），路由仍不可进入（canAccessNav 为 false）。
   * 非超管保持隐藏；RBAC 入口恒可达不进置灰态。
   */
  function isNavDisabledVisible(item: { perm?: string; perms?: string[] } | null | undefined) {
    if (!item || !isSuperAdmin.value || !rbacHydrated.value || !activeNavLoaded.value) {
      return false;
    }
    const required = requiredNavPerms(item);
    if (!required.length) return false;
    if (canAccessNav(item)) return false;
    return required.some(
      (code) =>
        hasPerm(code) && !ALWAYS_REACHABLE_NAV_PERMS.includes(code) && !isNavMenuActive(code)
    );
  }

  /** 侧栏可见性：可进入，或超管置灰可见。 */
  function canSeeNav(item: { perm?: string; perms?: string[] } | null | undefined) {
    return canAccessNav(item) || isNavDisabledVisible(item);
  }

  /** 导航/权限加载失败后显式重试（侧栏横幅按钮）。 */
  async function retryNavLoad() {
    await Promise.all([loadPermissions(), loadActiveNav()]);
    return !navLoadFailed.value && !rbacLoadFailed.value;
  }

  /** 并发 restore 共用一个 Promise，避免 App/路由竞态双拉 RBAC */
  let restoreInflight: Promise<boolean> | null = null;

  async function restore() {
    if (!isLoggedIn()) return false;
    if (rbacHydrated.value && activeNavLoaded.value && profileHydrated.value) {
      return true;
    }
    if (restoreInflight) return restoreInflight;
    restoreInflight = (async () => {
      if (isSessionSoftExpired()) {
        // R15-K1/K2：只有刷新端点「明确拒绝」（401/403）才 logout——logout 会经
        // BroadcastChannel 广播所有标签页强制登出，把瞬态失败（429/5xx/网络抖动）
        // 也广播出去等于误杀其他窗口里仍有效的会话。transient/no-session 时
        // 本次 restore 降级为失败，会话保留，用户重试即可。
        const outcome = await api.refreshWithOutcome();
        if (outcome.kind === 'invalid') {
          // 🔴 必须 await：logoutSession 要等网络返回后才清本地会话，
          // 不 await 就 return false ⇒ 路由守卫继续时 isLoggedIn() 仍为 true 且 rbacHydrated=false
          // ⇒ 被判成「权限加载失败」跳 rbac-unavailable（文案与真因相反，且「重新加载」静默无反应）
          await logout();
          return false;
        }
        if (outcome.kind !== 'ok') {
          return false;
        }
      }
      await Promise.all([loadPermissions(), loadActiveNav(), loadProfile(), loadRuntimeDict()]);
      // 导航/权限加载失败须让守卫走可重试页，不得伪装恢复成功后判无权
      return rbacHydrated.value && !navLoadFailed.value;
    })().finally(() => {
      restoreInflight = null;
    });
    return restoreInflight;
  }

  return {
    userId,
    permissions,
    activeNavPerms,
    activeNavLoaded,
    navLoadFailed,
    rbacLoadFailed,
    rbacHydrated,
    isSuperAdmin,
    phone,
    email,
    avatarUrl,
    profile,
    profileHydrated,
    displayName,
    roleText,
    dataScopeText,
    login,
    completeTwoFactor,
    cancelTwoFactor: clearTwoFactorChallenge,
    changeMyPassword,
    logout,
    loadPermissions,
    loadActiveNav,
    loadProfile,
    updateProfile,
    refreshPermissions,
    restore,
    hasPerm,
    isNavMenuActive,
    canAccessNav,
    isNavDisabledVisible,
    canSeeNav,
    retryNavLoad
  };
});
