import { ref } from 'vue';
import { onPageShow, onShow } from '@dcloudio/uni-app';
import {
  isMerchantLoggedIn,
  merchantApi,
  hasPerm,
  registerMerchantSessionClearHook
} from '@/utils/merchant-api';
import type { MerchantMe } from '@aicabinet/shared-types';
import type { MerchantNavItem, MerchantPack } from '@/config/merchant-nav';

const meRef = ref<MerchantMe | null>(null);
// R4-B-新3：区分「服务端权威资料」与「去权展示缓存」—— 首页 hydrateFromCache 会先把
// permissions:[] 的缓存 seed 进共享单例，页面若只判 `me 非空` 会把弱网误报成「无权限」。
// permUnknown 判据统一用本标志：false = 服务端资料不可知（网络失败且无历史服务端态）。
const meFromServerRef = ref(false);
const loadingRef = ref(false);

let meSeq = 0;
let inflight: Promise<MerchantMe> | null = null;

/** M-P2-5：登出/401 必须清内存态，避免 H5 SPA 重登前闪旧账号资料。 */
export function clearMerchantMe(): void {
  meSeq += 1;
  inflight = null;
  meRef.value = null;
  loadingRef.value = false;
  meFromServerRef.value = false;
}

registerMerchantSessionClearHook(clearMerchantMe);

/** 去掉授权字段，仅保留展示信息，避免 storage 篡改抬权 */
export function stripMerchantGrants(me: MerchantMe): MerchantMe {
  return {
    ...me,
    permissions: [],
    enabledPacks: [],
    canEditPricing: false,
    merchants: (me.merchants || []).map((m) => ({
      ...m,
      allowMerchantPricingEdit: false,
      packFieldEnabled: false,
      packBizEnabled: false,
      packTeamEnabled: false
    }))
  };
}

/** 本地缓存仅作弱网展示；权限/套餐一律清空 */
export function peekMerchantMeCacheForDisplay(): MerchantMe | null {
  const raw = uni.getStorageSync('merchant_me');
  if (!raw || typeof raw !== 'object') return null;
  return stripMerchantGrants(raw as MerchantMe);
}

/** me 为空时用去权缓存占位；已有内存态（多半来自服务端）不覆盖 */
export function seedMerchantMeDisplayCache(target: { value: MerchantMe | null }): void {
  if (target.value) return;
  target.value = peekMerchantMeCacheForDisplay();
}

export async function refreshMerchantMe(): Promise<MerchantMe> {
  if (inflight) return inflight;
  const seq = ++meSeq;
  const p = (async () => {
    loadingRef.value = true;
    try {
      const me = await merchantApi.me();
      // 登出/换号后旧请求晚到：不得把旧账号资料交回调用方（首页会据此渲染旧账号）
      if (seq !== meSeq) throw new Error('会话已变更');
      // 仅提交最新一次，避免并发响应覆盖较新资料
      if (seq === meSeq) {
        // 数据最小化（2026-10-24 审计留置④）：本地弱网缓存不落手机号。
        // 离线展示名兜底链为 displayName →「同事」（见 useHomeWorkbench.hydrateFromCache），
        // 无需手机号副本；内存态 meRef 仍带完整资料，在线功能不受影响。
        const { phoneNumber: _stripped, ...cacheable } = me;
        uni.setStorageSync('merchant_me', cacheable);
        meRef.value = me;
        meFromServerRef.value = true;
      }
      return me;
    } finally {
      if (seq === meSeq) loadingRef.value = false;
      // R5-A7：只在本请求仍是最新代际时清 —— clear（登出）会 meSeq++，旧请求的
      // finally 不得误清新 refresh 的 inflight（否则单飞在「登出→重登」窗口失效）。
      if (seq === meSeq) inflight = null;
    }
  })();
  inflight = p;
  return p;
}

export function useMerchantMe() {
  /**
   * 🔴 两套钩子都必须注册：本函数的宿主既可能是**页面**（`onShow` 生效），
   * 也可能被**自定义组件**调用 —— 实测 `components/WalletPage.vue` 就是组件宿主。
   * 小程序端 uni 运行时只对**页面实例**派发 `onShow`；组件可见时走的是
   * `pageLifetimes.show` → `onPageShow`。只注册 `onShow` 时，组件宿主的这段刷新
   * **永远不执行**（与 WalletPage 曾经的 `onShow(load)` 是同一个坑，见 lessons #111）。
   * 重复触发无副作用：`refreshMerchantMe` 入口有 inflight 单飞，两套钩子同刻触发只发一个请求。
   */
  const refreshIfLoggedIn = () => {
    if (!isMerchantLoggedIn()) return;
    refreshMerchantMe().catch(() => {
      // 软失败不回读 storage 里的 permissions（可被篡改抬权）；仅保留本会话已成功拉取的内存态
      if (!isMerchantLoggedIn()) {
        meRef.value = null;
      }
    });
  };
  onShow(refreshIfLoggedIn);
  onPageShow(refreshIfLoggedIn);

  return {
    me: meRef,
    meFromServer: meFromServerRef,
    loading: loadingRef,
    refresh: refreshMerchantMe,
    clear: clearMerchantMe
  };
}

/** R4-B-新3：跨模块（composable 层）判「服务端 me 是否可知」，供 shell 型调用免透传。 */
export function isMerchantMeFromServer(): boolean {
  return meFromServerRef.value;
}

export function hasPack(me: MerchantMe | null | undefined, pack: MerchantPack): boolean {
  if (!me) return false;
  // enabledPacks 有值（含空数组）即以服务端并集为准；仅未下发时回退商户行开关
  if (Array.isArray(me.enabledPacks)) {
    return me.enabledPacks.includes(pack);
  }
  const merchants = me.merchants || [];
  if (!merchants.length) return false;
  return merchants.some((m) => {
    if (pack === 'field') return m.packFieldEnabled !== false;
    if (pack === 'biz') return m.packBizEnabled !== false;
    return m.packTeamEnabled !== false;
  });
}

export function canAccessNav(me: MerchantMe | null | undefined, item: MerchantNavItem): boolean {
  if (!hasPack(me, item.pack)) return false;
  const perms = Array.isArray(item.perm) ? item.perm : [item.perm];
  return perms.some((p) => hasPerm(me, p));
}

export function canEditPricingForMe(me: MerchantMe | null): boolean {
  if (!me) return false;
  if (!hasPack(me, 'biz')) return false;
  if (me.canEditPricing) return true;
  return (me.merchants || []).some((m) => m.allowMerchantPricingEdit);
}

export function canEditPricingWithPerm(me: MerchantMe | null): boolean {
  return canEditPricingForMe(me) && hasPerm(me, 'merchant:pricing:edit');
}
