<template>
  <view class="page">
    <app-nav-bar title="我的" hide-back home-url="/pages/home/home" />
    <view
      class="profile-cell"
      :hover-class="canEditProfile ? 'wx-cell-hover' : ''"
      :role="canEditProfile ? 'button' : undefined"
      :aria-label="canEditProfile ? '编辑资料' : undefined"
      @click="onProfileTap"
    >
      <view class="avatar">
        <text class="avatar-text">{{ avatarText }}</text>
      </view>
      <view class="profile-info">
        <text class="hello">{{ meName }}</text>
        <text class="sub">{{ profileSub }}</text>
      </view>
      <view
        v-if="canEditProfile"
        class="menu-arrow app-icon app-icon--chevron"
        aria-hidden="true"
      />
    </view>

    <AppSheet
      :visible="profileEditVisible"
      aria-label="编辑资料"
      @close="profileEditVisible = false"
    >
      <text class="dialog-title">编辑资料</text>
      <text class="hint">维护联系电话与告警联系人，用于异常通知与现场联系</text>
      <input
        class="input"
        type="number"
        maxlength="11"
        placeholder="联系电话"
        :value="profileForm.contactPhone"
        @input="profileForm.contactPhone = eventInput($event)"
      />
      <input
        class="input"
        placeholder="告警联系人"
        :value="profileForm.alertContactName"
        @input="profileForm.alertContactName = eventInput($event)"
      />
      <input
        class="input"
        type="number"
        maxlength="11"
        placeholder="告警电话"
        :value="profileForm.alertContactPhone"
        @input="profileForm.alertContactPhone = eventInput($event)"
      />
      <view class="dialog-actions">
        <button class="btn ghost" @click="profileEditVisible = false">取消</button>
        <button
          class="btn"
          :loading="profileSaving"
          :disabled="profileSaving"
          @click="saveProfileEdit"
        >
          保存
        </button>
      </view>
    </AppSheet>

    <!-- CB-050 扩展：切换组织面板（选择后存本地，设备/柜机列表按组织过滤） -->
    <AppSheet
      :visible="orgSheetVisible"
      :body-scroll="false"
      aria-label="切换组织"
      @close="orgSheetVisible = false"
    >
      <text class="dialog-title">切换组织</text>
      <text class="hint"
        >切换后柜机列表、订单、待办与补货任务按所选组织过滤；首页概览仍为全部组织合计；不影响账号权限</text
      >
      <scroll-view scroll-y class="sheet-scroll">
        <view class="org-list">
          <view
            v-for="org in orgs"
            :key="org.merchantId"
            role="button"
            class="org-cell"
            :class="{ current: org.merchantId === currentOrgId }"
            @click="pickOrg(org.merchantId)"
          >
            <text class="org-name">{{ org.merchantName }}</text>
            <text v-if="org.merchantId === currentOrgId" class="org-current">当前</text>
          </view>
        </view>
      </scroll-view>
      <view class="dialog-actions">
        <button class="btn ghost" @click="orgSheetVisible = false">取消</button>
        <button class="btn" @click="pickOrg('')">显示全部组织</button>
      </view>
    </AppSheet>

    <view v-if="fieldNav.length" class="section-label">现场作业</view>
    <view v-if="fieldNav.length" class="menu-list">
      <view
        v-for="item in fieldNav"
        role="button"
        :key="item.key"
        class="menu-cell"
        :class="{ highlight: item.key === 'replenishment' }"
        @click="goNav(item)"
      >
        <image class="menu-icon" :src="menuIcon(item.icon)" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ item.title }}</text>
          <text v-if="item.desc" class="menu-desc">{{ item.desc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view v-if="moreNav.length" class="section-label">更多功能</view>
    <view v-if="moreNav.length" class="menu-list">
      <view
        v-for="item in moreNav"
        role="button"
        :key="item.key"
        class="menu-cell"
        @click="goNav(item)"
      >
        <image class="menu-icon" :src="menuIcon(item.icon)" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ item.title }}</text>
          <text v-if="item.desc" class="menu-desc">{{ item.desc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view v-if="teamNav.length" class="section-label">团队与设置</view>
    <view v-if="teamNav.length" class="menu-list">
      <view
        v-for="item in teamNav"
        role="button"
        :key="item.key"
        class="menu-cell"
        @click="goNav(item)"
      >
        <image class="menu-icon" :src="menuIcon(item.icon)" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ item.title }}</text>
          <text v-if="item.desc" class="menu-desc">{{ item.desc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view v-if="docsNav.length" class="section-label">资料与报表</view>
    <view v-if="docsNav.length" class="menu-list">
      <view
        v-for="item in docsNav"
        role="button"
        :key="item.key"
        class="menu-cell"
        @click="goNav(item)"
      >
        <image class="menu-icon" :src="menuIcon(item.icon)" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ item.title }}</text>
          <text v-if="item.desc" class="menu-desc">{{ item.desc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view class="section-label">平台公告</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" @click="goAnnouncements">
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">通知公告</text>
          <text class="menu-desc">运营发布的维护、活动与规则通知</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view v-if="bizNav.length" class="section-label">经营工具</view>
    <view v-if="bizNav.length" class="menu-list">
      <view
        v-for="item in bizNav"
        role="button"
        :key="item.key"
        class="menu-cell"
        @click="goNav(item)"
      >
        <image class="menu-icon" :src="menuIcon(item.icon)" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ item.title }}</text>
          <text v-if="item.desc" class="menu-desc">{{ item.desc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <!-- CB-050 扩展：切换组织（绑定商户+下级树，前端上下文过滤；补货人员/管理员跨组织查看） -->
    <view class="section-label">当前组织</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" aria-label="切换组织" @click="onSwitchOrg">
        <image class="menu-icon" :src="menuIcon('team')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">{{ currentOrgName }}</text>
          <text class="menu-desc">{{ orgSwitchDesc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view class="menu-list">
      <!-- 2026-11-20：实名采集归位商户端；购物不需要实名，消费者端不再出现该入口。 -->
      <view role="button" class="menu-cell" aria-label="实名认证" @click="goRealname">
        <image class="menu-icon" :src="menuIcon('member')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">实名认证</text>
          <text class="menu-desc">提现打款合规校验，仅合作方需要</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goPasswordChange">
        <image class="menu-icon" :src="menuIcon('member')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">修改密码</text>
          <text class="menu-desc">使用当前密码验证后设置新密码</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="onAbout">
        <image class="menu-icon" :src="menuIcon('help')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">关于</text>
          <text class="menu-desc">商户端 {{ APP_VERSION }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <!-- CB-018④：在线客服触点（热线来自 merchant.service_phone，未配置时整组不渲染） -->
    <view v-if="supportPhone || supportEmail" class="section-label">帮助与客服</view>
    <view v-if="supportPhone || supportEmail" class="menu-list">
      <view
        v-if="supportPhone"
        role="button"
        class="menu-cell"
        aria-label="拨打客服热线"
        @click="onContactSupport"
      >
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">客服热线</text>
          <text class="menu-desc">{{ supportPhone }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view
        v-if="supportEmail"
        role="button"
        class="menu-cell"
        aria-label="复制客服邮箱"
        @click="onCopySupportEmail"
      >
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">客服邮箱</text>
          <text class="menu-desc">{{ supportEmail }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view class="menu-list">
      <view role="button" class="menu-cell danger-cell" @click="onLogout">
        <image class="menu-icon" :src="menuIcon('member')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title danger">退出登录</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app';
import { computed, ref } from 'vue';
import AppSheet from '@/components/AppSheet.vue';
import {
  hasPerm,
  merchantApi,
  isMerchantLoggedIn,
  logoutMerchantSession
} from '@/utils/merchant-api';
import { showError, showSuccess, showConfirm } from '@/utils/notify';
import {
  canAccessNav,
  useMerchantMe,
  seedMerchantMeDisplayCache
} from '@/composables/useMerchantMe';
import type { MerchantMe, OpenApiUpdateMerchantProfileRequest } from '@aicabinet/shared-types';
import {
  MERCHANT_BIZ_NAV,
  MERCHANT_DOCS_NAV,
  MERCHANT_FIELD_NAV,
  MERCHANT_MORE_NAV,
  MERCHANT_MORE_NAV_KEYS,
  MERCHANT_TEAM_NAV,
  type MerchantNavItem
} from '@/config/merchant-nav';
import { formatMerchantNames } from '@/utils/merchant-display';
import {
  loadMerchantFlags,
  merchantServicePhone,
  merchantSupportEmail
} from '@/utils/merchant-config';
import { safeMakePhoneCall } from '@aicabinet/shared-uni/safe-uni-call';
import { menuIcon } from '@/utils/menu-icon';
import { getOrgFilter, setOrgFilter } from '@/utils/org-filter';

const { me, refresh: refreshMe } = useMerchantMe();
const meName = ref('');
const merchantNames = ref('');
const phone = ref('');
const canEditProfile = computed(() => hasPerm(me.value, 'merchant:profile:edit'));
const profileEditVisible = ref(false);
const profileSaving = ref(false);
const profileForm = ref<OpenApiUpdateMerchantProfileRequest>({});
const avatarText = computed(() => (meName.value || '商').slice(0, 1));
const profileSub = computed(() => {
  const bits = [merchantNames.value, phone.value].filter((s) => String(s || '').trim());
  return bits.join(' · ');
});

const fieldNav = computed(() => MERCHANT_FIELD_NAV.filter((i) => canAccessNav(me.value, i)));
const moreNav = computed(() => MERCHANT_MORE_NAV.filter((i) => canAccessNav(me.value, i)));
const bizNav = computed(() =>
  MERCHANT_BIZ_NAV.filter((i) => canAccessNav(me.value, i) && !MERCHANT_MORE_NAV_KEYS.has(i.key))
);
const teamNav = computed(() => MERCHANT_TEAM_NAV.filter((i) => canAccessNav(me.value, i)));
const docsNav = computed(() => MERCHANT_DOCS_NAV.filter((i) => canAccessNav(me.value, i)));

function goNav(item: MerchantNavItem) {
  if (item.tab) {
    uni.switchTab({ url: item.url });
    return;
  }
  uni.navigateTo({ url: item.url });
}

function openProfileEdit() {
  // 回填现有值（2026-10-23 审计 M4）：此前每次打开都是全空输入框，像「被清空了」。
  // updateProfile 对该账号全部绑定商户生效，后端 /me 的 MerchantDto 三字段均已返回
  // （alertContactName/alertContactPhone 由 toMerchantDto 透出），取第一个商户作现状展示。
  const current = me.value?.merchants?.[0];
  profileForm.value = {
    contactPhone: current?.contactPhone || '',
    alertContactName: current?.alertContactName || '',
    alertContactPhone: current?.alertContactPhone || ''
  };
  profileEditVisible.value = true;
}

function onProfileTap() {
  if (!canEditProfile.value) return;
  openProfileEdit();
}

async function saveProfileEdit() {
  if (profileSaving.value) return; // 防重复提交（原生 button 的 loading 只显转圈不拦截点击）
  profileSaving.value = true;
  try {
    await merchantApi.updateMerchantProfile({
      // 表单已回填现值（openProfileEdit），语义=所见即所存：
      // 清空字段提交空串，后端 blankToNull("")→null 即清空该字段（2026-10-23 审计 M4）；
      // 不能再用 || undefined 把空串吞成「不修改」——用户清空保存会静默无效果。
      contactPhone: profileForm.value.contactPhone ?? undefined,
      alertContactName: profileForm.value.alertContactName ?? undefined,
      alertContactPhone: profileForm.value.alertContactPhone ?? undefined
    });
    showSuccess('已保存');
    profileEditVisible.value = false;
    await refreshMe();
  } catch (e) {
    showError(e instanceof Error ? e.message : '保存失败');
  } finally {
    profileSaving.value = false;
  }
}

function eventInput(e: unknown) {
  const ev = e as { detail?: { value?: unknown }; target?: { value?: unknown } };
  return String(ev?.detail?.value ?? ev?.target?.value ?? '');
}

function goAnnouncements() {
  uni.navigateTo({ url: '/pages/announcements/announcements' });
}

// ===== CB-050 扩展：切换组织 / 修改密码 / 关于 =====
// 2026-10-23 审计 L4：版本号由构建注入（vite define 读 package.json version），不再手写
const APP_VERSION = __APP_VERSION__;
const orgSheetVisible = ref(false);
const orgs = ref<Array<{ merchantId: string; merchantName: string }>>([]);
const currentOrgId = ref('');
const meOrgName = ref('');

const currentOrgName = computed(() => {
  if (!currentOrgId.value) return meOrgName.value || '全部组织';
  const hit = orgs.value.find((o) => o.merchantId === currentOrgId.value);
  return hit ? hit.merchantName : currentOrgId.value;
});
const orgSwitchDesc = computed(() =>
  orgs.value.length > 1 ? '点击切换可见组织' : '仅可见当前组织'
);

function goPasswordChange() {
  uni.navigateTo({ url: '/pages/password-change/password-change' });
}

/** 提现打款合规实名（与消费者购物无关，2026-11-20 从消费者端迁回）。 */
function goRealname() {
  uni.navigateTo({ url: '/pages/realname/realname' });
}

function onAbout() {
  uni.showModal({
    title: '关于',
    content: `AI Cabinet 商户端 ${APP_VERSION}\n自助开门柜运营平台`,
    showCancel: false
  });
}

function onSwitchOrg() {
  const list = (me.value?.merchants || []).map((m) => ({
    merchantId: m.merchantId,
    merchantName: m.merchantName
  }));
  if (list.length <= 1) {
    showSuccess('当前账号仅归属一个组织');
    return;
  }
  orgs.value = list;
  orgSheetVisible.value = true;
}

function pickOrg(merchantId: string) {
  currentOrgId.value = merchantId;
  setOrgFilter(merchantId);
  orgSheetVisible.value = false;
  showSuccess(merchantId ? '已切换组织' : '已切换为全部组织');
}

function loadOrgContext() {
  currentOrgId.value = getOrgFilter();
  const list = (me.value?.merchants || []).map((m) => ({
    merchantId: m.merchantId,
    merchantName: m.merchantName
  }));
  orgs.value = list;
  meOrgName.value = list[0]?.merchantName || '';
  // 所选组织不在可见树里（权限变化/换号）→ 自动清空，避免「切到看不见的组织」
  if (currentOrgId.value && !list.some((o) => o.merchantId === currentOrgId.value)) {
    currentOrgId.value = '';
    setOrgFilter('');
  }
}

// ===== CB-018④：在线客服触点 =====
const supportPhone = ref('');
const supportEmail = ref('');

/** 电话/邮箱来自公开配置；拨打走 safeMakePhoneCall（H5/非微信环境安全降级）。 */
function loadSupportContacts() {
  void loadMerchantFlags().then(() => {
    supportPhone.value = merchantServicePhone();
    supportEmail.value = merchantSupportEmail();
  });
}

function onContactSupport() {
  if (!supportPhone.value) return;
  safeMakePhoneCall(supportPhone.value);
}

function onCopySupportEmail() {
  if (!supportEmail.value) return;
  uni.setClipboardData({
    data: supportEmail.value,
    success: () => showSuccess('邮箱已复制')
  });
}

onShow(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  seedMerchantMeDisplayCache(me);
  const profile = me.value || ({} as MerchantMe);
  meName.value = profile.displayName || profile.phoneNumber || '商户';
  merchantNames.value = formatMerchantNames(profile.merchants, '未绑定');
  phone.value = profile.phoneNumber || '';
  loadSupportContacts();
  loadOrgContext();
});

async function onLogout() {
  const confirmed = await showConfirm({
    title: '退出登录',
    content: '确定退出当前账户吗？',
    confirmText: '退出'
  });
  if (!confirmed) return;
  // R15-K3：登出先尽力吊销服务端会话（补货员共用手机：登出后 JWT 不得继续有效/可续），
  // 本地清理在 logoutMerchantSession 内无条件收尾（吊销失败不阻塞）。
  await logoutMerchantSession();
  uni.reLaunch({ url: '/pages/login/login' });
}
</script>

<style scoped>
.dialog-title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand-deep, #115e59);
}
.hint {
  display: block;
  margin: var(--gap-xs) 0 20rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
/* 表单输入统一（88rpx + --radius-control + #f1f5f9），与 purchase/tax/team 等页一致 */
.input {
  display: block;
  width: 100%;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
  box-sizing: border-box;
  background: #f1f5f9;
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control, 12px);
  padding: 0 var(--gap-md);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary, #0f172a);
}
.dialog-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.btn {
  flex: 1;
  background: var(--brand, #0d9488);
  color: var(--white);
  border: none;
  border-radius: 16rpx;
  font-size: var(--font-size-md);
  min-height: 88rpx; /* 官方最小触控高度（44pt） */
  line-height: 1.2;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  box-sizing: border-box;
}
.btn.ghost {
  background: var(--color-border-subtle, #f1f5f9);
  color: var(--text-muted, #475569);
}

.page {
  min-height: 100%;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  background: var(--page-bg, #ededed);
}
.profile-cell {
  display: flex;
  align-items: center;
  gap: var(--gap-md);
  margin: 0 0 var(--gap-sm);
  padding: var(--gap-lg) var(--gap-lg) 36rpx;
  background: #ffffff;
  box-sizing: border-box;
}
.avatar {
  width: 128rpx;
  height: 128rpx;
  border-radius: 50%;
  background: var(--brand, #0d9488);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.avatar-text {
  color: #ffffff;
  font-size: 48rpx;
  font-weight: 600;
  line-height: 1;
}
.profile-info {
  flex: 1;
  min-width: 0;
}
.hello {
  font-size: 34rpx;
  font-weight: 600;
  color: #181818;
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 1.35;
}
.sub {
  font-size: 26rpx;
  color: #888888;
  display: block;
  margin-top: var(--gap-xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 1.4;
}
.section-label {
  /*
   * 🔴 上边距（14rpx）是**组间距**的唯一来源：除「退出登录」外，每组菜单前面都有一行
   * section-label，靠它把上一组卡片推开。退出登录组没有 label（见模板），
   * 因此上一组与它之间**一点间距都没有** —— 两张白卡直接黏成一块（2026-10-08 用户报）。
   * 故把组间距改为「上一组卡片 margin-bottom + label margin-top」两段共同承担。
   */
  margin: 10rpx 28rpx 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  letter-spacing: 1rpx;
}
.menu-list {
  /*
   * 🔴 卡片自身必须带下边距，不能只靠 section-label 隔开：
   * ① 「退出登录」组前面没有 label（模板里它是裸的 menu-list）；
   * ② 任何一组被 v-if 裁掉（fieldNav/bizNav 等为空）时，label 也会一起消失，
   *    只剩相邻两张 menu-list 贴在一起。
   * 两条路径都会产生「两张卡片黏成一块」，所以间距放在**卡片**上而不是标签上。
   */
  margin: 0 var(--page-gutter, var(--gap-md)) var(--gap-sm);
  background: var(--card-bg, #ffffff);
  border-radius: var(--radius-control);
  overflow: hidden;
}
.menu-cell {
  position: relative;
  /* 热区/视觉分离：视觉尺寸不变，可点范围纵向 ≥88rpx；min-width 让横向可证 */
  min-width: 88rpx;
  background: transparent;
  border-radius: 0;
  padding: 20rpx 22rpx;
  margin-bottom: 0;
  display: flex;
  align-items: center;
  gap: 14rpx;
  border: none;
  border-bottom: 1rpx solid var(--color-border-subtle, #f1f5f9);
  box-shadow: none;
  min-height: 88rpx;
  box-sizing: border-box;
}

.menu-cell::after {
  content: '';
  position: absolute;
  /* MA-162：行距=行高、没有间隙 ⇒ inset 不能大（会与相邻行热区重叠）；改为把行高抬到 88rpx。 */
  inset: -2rpx 0;
}
.menu-cell:last-child {
  border-bottom: none;
}
.menu-cell.highlight {
  border-color: transparent;
  border-bottom: 1rpx solid var(--color-border-subtle, #f1f5f9);
  background: #f8fffc;
}
.menu-icon {
  width: 40rpx;
  height: 40rpx;
  flex-shrink: 0;
}
.menu-text {
  flex: 1;
  min-width: 0;
}
.menu-title {
  font-size: var(--font-size-md);
  font-weight: 500;
  display: block;
  color: var(--text-primary, #0f172a);
  line-height: 1.3;
}
.menu-desc {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  display: block;
  margin-top: 2rpx;
  line-height: 1.3;
}
.menu-arrow {
  color: var(--text-subtle, #cbd5e1);
  flex-shrink: 0;
  width: 0.55em;
  height: 0.55em;
  font-size: var(--font-size-md);
  margin-left: var(--gap-xs);
}
.danger {
  color: var(--color-danger);
}
.danger-cell {
  /* MA-162：与 .menu-cell 同一元素（class="menu-cell danger-cell"），门禁按 class 逐个收候选 ⇒
     这里补一份同样的可证尺寸；::after 值必须与 .menu-cell 一致（同元素只有一个伪元素，后者生效）。 */
  min-width: 88rpx;
  min-height: 88rpx;
  position: relative;
  background: #fffafa;
}
.danger-cell::after {
  content: '';
  position: absolute;
  inset: -2rpx 0;
}
.danger-cell .menu-icon {
  background: #f9eded;
}
/* CB-050 扩展：切换组织面板 */
.org-list {
  display: flex;
  flex-direction: column;
  gap: 12rpx;
  margin: var(--gap-sm) 0;
}
.org-cell {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 20rpx var(--page-gutter, var(--gap-md));
  border: 1rpx solid var(--color-border, #ebeef5);
  border-radius: 12rpx;
}
.org-cell.current {
  border-color: var(--color-primary, #0f766e);
  background: rgba(15, 118, 110, 0.06);
}
.org-name {
  font-size: 28rpx;
}
.org-current {
  font-size: 24rpx;
  color: var(--color-primary, #0f766e);
  font-weight: 600;
}
/* 切换组织弹层（AppSheet bodyScroll=false）：组织列表滚动区，flex 列内占满剩余高度可滚动 */
.sheet-scroll {
  flex: 1 1 auto;
  min-height: 0;
}

/* 分组标题可读性：原来 22rpx 浅灰，几乎看不见（只改字号/字重/颜色，margin 与组间距逻辑不动） */
.section-label {
  font-size: 26rpx;
  font-weight: 600;
  color: #334155;
}
</style>
