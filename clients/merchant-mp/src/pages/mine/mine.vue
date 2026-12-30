<template>
  <view class="page">
    <app-nav-bar title="我的" hide-back home-url="/pages/home/home" />
    <OfflineBar />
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
      <picker
        v-if="profileMerchants.length > 1"
        mode="selector"
        :range="profileMerchantLabels"
        :value="profileMerchantIndex"
        @change="onProfileMerchantPick"
      >
        <text class="hint">商户：{{ profileMerchantLabel }}（点击切换）</text>
      </picker>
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
      <!-- 2026-12-17 按钮收敛：.btn 裸 button → app-button（ghost 取消 / primary 保存）。
           等分宽度由 .btn-cell 承担（页面 CSS 穿不进 app-button 内部）。 -->
      <view class="dialog-actions">
        <view class="btn-cell">
          <app-button variant="ghost" label="取消" @click="profileEditVisible = false" />
        </view>
        <view class="btn-cell">
          <app-button :loading="profileSaving" label="保存" @click="saveProfileEdit" />
        </view>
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
        <view class="btn-cell">
          <app-button variant="ghost" label="取消" @click="orgSheetVisible = false" />
        </view>
        <view class="btn-cell">
          <app-button label="显示全部组织" @click="pickOrg('')" />
        </view>
      </view>
    </AppSheet>

    <!-- 重复入口收敛（2026-12-27）：补货/柜机/待办/经营/订单/钱包/定价只在工作台与
         底部 Tab 出现，「我的」只列 MERCHANT_MINE_NAV 的其余工具（原更多+经营两组合并）。 -->
    <view v-if="toolNav.length" class="section-label">经营工具</view>
    <view v-if="toolNav.length" class="menu-list">
      <view
        v-for="item in toolNav"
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
        <text v-if="item.key === 'messages' && messageUnreadCount > 0" class="menu-badge">
          {{ messageUnreadCount > 99 ? '99+' : messageUnreadCount }}
        </text>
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

    <view class="section-label">新手与帮助</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" aria-label="新手引导" @click="goGuide">
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">新手引导 / 常见问题</text>
          <text class="menu-desc">首次任务清单、完成进度与经营教程入口</text>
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
    </view>

    <view class="menu-list">
      <view role="button" class="menu-cell" aria-label="自助服务" @click="goSelfService">
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">自助服务</text>
          <text class="menu-desc">押金、推广任务、调拨收货、报损、资质与进件</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <!-- 账户状态回流：资质/退出/进件此前只有运营后台可见，商户被驳回/冻结时无处看原因 -->
    <view v-if="accountStatusLines.length" class="section-label">账户状态</view>
    <view v-if="accountStatusLines.length" class="menu-list">
      <view v-for="line in accountStatusLines" :key="line.key" class="menu-cell">
        <view class="menu-text">
          <text class="menu-title">{{ line.title }}</text>
          <text class="menu-desc">{{ line.desc }}</text>
        </view>
      </view>
    </view>

    <!-- CB-018④：在线客服触点（热线来自 merchant.service_phone，未配置时热线行不渲染；
         意见反馈入口常驻，不随热线配置消失） -->
    <view class="section-label">帮助与客服</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" aria-label="意见反馈" @click="goFeedback">
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">意见反馈</text>
          <text class="menu-desc">提交问题或建议，查看运营回复</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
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
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { computed, ref } from 'vue';
import AppSheet from '@/components/AppSheet.vue';
import OfflineBar from '@/components/OfflineBar.vue';
import { merchantRoleLabelFromPerms } from '@/utils/team-display';
import { isMerchantMeFromServer } from '@/composables/useMerchantMe';
import {
  hasPerm,
  merchantApi,
  isMerchantLoggedIn,
  logoutMerchantSession
} from '@/utils/merchant-api';
import { showSuccess, showConfirm, showLongError } from '@/utils/notify';
import {
  canAccessNav,
  useMerchantMe,
  seedMerchantMeDisplayCache
} from '@/composables/useMerchantMe';
import type { OpenApiUpdateMerchantProfileRequest } from '@aicabinet/shared-types';
import {
  MERCHANT_DOCS_NAV,
  MERCHANT_MINE_NAV,
  MERCHANT_TEAM_NAV,
  type MerchantNavItem
} from '@/config/merchant-nav';
import { formatMerchantNames, merchantBindingState } from '@/utils/merchant-display';
import { loadMerchantFlags, merchantServicePhone } from '@/utils/merchant-config';
import { safeMakePhoneCall } from '@aicabinet/shared-uni/safe-uni-call';
import { menuIcon } from '@/utils/menu-icon';
import { getOrgFilter, reconcileOrgFilter, setOrgFilter } from '@/utils/org-filter';
import { setMessagesTabBadge } from '@/utils/todo-badge';

const { me, refresh: refreshMe } = useMerchantMe();
const meName = ref('');
const merchantNames = ref('');
const phone = ref('');
const canEditProfile = computed(() => hasPerm(me.value, 'merchant:profile:edit'));
const profileEditVisible = ref(false);
const profileSaving = ref(false);
const profileForm = ref<OpenApiUpdateMerchantProfileRequest>({});
/**
 * MA-R3-4：联系方式按商户单独维护——后端带 merchantId 时只改这一个商户。
 * 多商户账号在弹层内选商户，保存只写所选商户，不再静默覆盖全部绑定商户的告警联系人。
 */
const profileMerchants = computed(() => me.value?.merchants || []);
const profileMerchantId = ref('');
const profileMerchantLabels = computed(() =>
  profileMerchants.value.map((m) => m.merchantName || m.merchantId)
);
const profileMerchantIndex = computed(() =>
  Math.max(
    0,
    profileMerchants.value.findIndex((m) => m.merchantId === profileMerchantId.value)
  )
);
const profileMerchantLabel = computed(
  () =>
    profileMerchants.value.find((m) => m.merchantId === profileMerchantId.value)?.merchantName ||
    profileMerchantId.value ||
    '—'
);

function loadProfileForm(merchantId: string) {
  const current = profileMerchants.value.find((m) => m.merchantId === merchantId);
  profileForm.value = {
    contactPhone: current?.contactPhone || '',
    alertContactName: current?.alertContactName || '',
    alertContactPhone: current?.alertContactPhone || ''
  };
}

function selectProfileMerchant(merchantId: string) {
  if (merchantId === profileMerchantId.value) return;
  profileMerchantId.value = merchantId;
  loadProfileForm(merchantId);
}

function onProfileMerchantPick(e: { detail?: { value?: number } }) {
  const m = profileMerchants.value[Number(e.detail?.value ?? 0)];
  if (m) selectProfileMerchant(m.merchantId);
}
const avatarText = computed(() => (meName.value || '商').slice(0, 1));
const profileSub = computed(() => {
  // 角色名（2026-12-24 体验审查）：me 无角色字段，按权限面推导；去权缓存时不瞎标
  const role = merchantRoleLabelFromPerms(
    (perm) => hasPerm(me.value, perm),
    isMerchantMeFromServer()
  );
  const bits = [role ? `角色：${role}` : '', merchantNames.value, phone.value].filter((s) =>
    String(s || '').trim()
  );
  return bits.join(' · ');
});

const toolNav = computed(() => MERCHANT_MINE_NAV.filter((i) => canAccessNav(me.value, i)));
/** 消息中心未读数：入口徽标 + 「我的」Tab 角标同源（此前只有进消息页才设角标，进页前永远看不到未读） */
const messageUnreadCount = ref(0);

async function refreshMessageUnread() {
  try {
    const { count } = await merchantApi.notificationUnreadCount();
    messageUnreadCount.value = Math.max(0, Number(count) || 0);
  } catch {
    // 计数失败保持上次值，不把未知误报成 0 清掉角标
    return;
  }
  setMessagesTabBadge(messageUnreadCount.value);
}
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
  // MA-R3-4：默认选中「当前组织」，否则第一个商户；保存只写所选商户。
  const list = profileMerchants.value;
  const preferred = list.find((m) => m.merchantId === currentOrgId.value)?.merchantId;
  profileMerchantId.value = preferred || list[0]?.merchantId || '';
  loadProfileForm(profileMerchantId.value);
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
      alertContactPhone: profileForm.value.alertContactPhone ?? undefined,
      // MA-R3-4：只写所选商户，不覆盖其它绑定商户
      merchantId: profileMerchantId.value || undefined
    });
    showSuccess('已保存');
    profileEditVisible.value = false;
    await refreshMe();
  } catch (e) {
    showLongError(e, '保存失败');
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

function goGuide() {
  uni.navigateTo({ url: '/pages/guide/guide' });
}

function goFeedback() {
  uni.navigateTo({ url: '/pages/feedback/feedback' });
}

function goSelfService() {
  uni.navigateTo({ url: '/pages/self-service/self-service' });
}

// ===== 账户状态回流（资质/退出/进件）=====
// 只列异常/待处理行：全部正常时整组不渲染，不给正常商户加噪音。
// 加载失败保持空（不可知不误报正常，也不弹错打扰「我的」页）。
const accountStatusLines = ref<Array<{ key: string; title: string; desc: string }>>([]);

function channelLabel(channel?: string | null) {
  const c = String(channel || '').toUpperCase();
  if (c === 'WECHAT') return '微信';
  if (c === 'ALIPAY') return '支付宝';
  if (c === 'PAYSCORE') return '支付分';
  return c || '支付';
}

async function loadAccountStatus() {
  try {
    const status = await merchantApi.accountStatus();
    const lines: Array<{ key: string; title: string; desc: string }> = [];
    for (const m of status?.merchants || []) {
      const name = m.merchantName || m.merchantId;
      const qual = String(m.qualificationStatus || '').toUpperCase();
      if (qual === 'REJECTED') {
        lines.push({
          key: `qual-${m.merchantId}`,
          title: `${name} · 资质审核已驳回`,
          desc: m.qualificationRejectReason
            ? `驳回原因：${m.qualificationRejectReason}。补齐资料后请联系运营复审`
            : '请联系运营确认驳回原因并补齐资料'
        });
      } else if (qual && qual !== 'APPROVED') {
        lines.push({
          key: `qual-${m.merchantId}`,
          title: `${name} · 资质审核待通过`,
          desc: m.qualificationGraceUntil
            ? `宽限期至 ${String(m.qualificationGraceUntil).slice(0, 10)}，逾期未通过将影响提现`
            : '审核通过前可能影响提现，请联系运营确认进度'
        });
      }
      const exit = String(m.exitStatus || '').toUpperCase();
      if (exit && exit !== 'NONE') {
        const exitLabel =
          exit === 'EXIT_FROZEN'
            ? '退出冻结中（已停止新开门）'
            : exit === 'EXIT_OBSERVING'
              ? '退出观察期'
              : exit === 'EXIT_SETTLED'
                ? '退出已结算'
                : exit === 'EXIT_COMPLETED'
                  ? '退出已完成'
                  : '退出处理中';
        lines.push({
          key: `exit-${m.merchantId}`,
          title: `${name} · ${exitLabel}`,
          desc: m.exitObservationEndsAt
            ? `观察期至 ${String(m.exitObservationEndsAt).slice(0, 10)}，结算进度请联系运营确认`
            : '结算进度请联系运营确认'
        });
      } else if (String(m.merchantStatus || '').toUpperCase() === 'INACTIVE') {
        lines.push({
          key: `inactive-${m.merchantId}`,
          title: `${name} · 商户已停用`,
          desc: '柜机已停止新开门，如有疑问请联系运营'
        });
      }
    }
    for (const o of status?.onboarding || []) {
      const s = String(o.status || '').toUpperCase();
      if (s === 'ACTIVE') continue;
      const name = o.merchantName || o.merchantId;
      const label =
        s === 'REJECTED'
          ? '进件已驳回'
          : s === 'SUBMITTED'
            ? '进件待审核'
            : s === 'DRAFT'
              ? '进件资料待提交'
              : '进件处理中';
      lines.push({
        key: `onboard-${o.merchantId}-${o.channel || ''}`,
        title: `${name} · ${channelLabel(o.channel)}${label}`,
        desc:
          s === 'REJECTED' && o.rejectReason ? `驳回原因：${o.rejectReason}` : '进度请联系运营确认'
      });
    }
    accountStatusLines.value = lines;
  } catch {
    // 不可知保持上次结果，不清空成「一切正常」
  }
}

// ===== CB-050 扩展：切换组织 =====
const orgSheetVisible = ref(false);
const orgs = ref<Array<{ merchantId: string; merchantName: string }>>([]);
const currentOrgId = ref('');
const meOrgName = ref('');

const currentOrgName = computed(() => {
  if (!currentOrgId.value) return meOrgName.value || '全部组织';
  const hit = orgs.value.find((o) => o.merchantId === currentOrgId.value);
  return hit ? hit.merchantName : '所选组织';
});
const orgSwitchDesc = computed(() =>
  orgs.value.length > 1 ? '点击切换可见组织' : '仅可见当前组织'
);

/** 提现打款合规实名（与消费者购物无关，2026-11-20 从消费者端迁回）。 */
function goRealname() {
  uni.navigateTo({ url: '/pages/realname/realname' });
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
  // 所选组织不在可见树里（权限变化/换号）→ 自动清空；空集=不可知不清
  currentOrgId.value = reconcileOrgFilter(list.map((o) => o.merchantId));
}

// ===== CB-018④：在线客服触点 =====
const supportPhone = ref('');

/** 电话/邮箱来自公开配置；拨打走 safeMakePhoneCall（H5/非微信环境安全降级）。 */
function loadSupportContacts() {
  void loadMerchantFlags().then(() => {
    supportPhone.value = merchantServicePhone();
  });
}

function onContactSupport() {
  if (!supportPhone.value) return;
  safeMakePhoneCall(supportPhone.value);
}

async function loadMine() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  let meOk = true;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
    meOk = false;
  }
  seedMerchantMeDisplayCache(me);
  const profile = me.value;
  // MA-558：refreshMe 失败是「不可知」——不能把空商户名说成「未绑定」（merchantBindingState
  // 的 unknown 态就是为此），也不能因 merchants 为空就清掉用户已保存的组织过滤。
  const binding = merchantBindingState(profile);
  meName.value = profile?.displayName || profile?.phoneNumber || '商户';
  merchantNames.value =
    binding === 'unknown'
      ? '网络异常，暂时无法确认商户'
      : formatMerchantNames(profile?.merchants, '未绑定');
  phone.value = profile?.phoneNumber || '';
  loadSupportContacts();
  void refreshMessageUnread();
  void loadAccountStatus();
  if (meOk) loadOrgContext();
}

// 「我的」是 tabBar 常驻页：切 Tab 回来与下拉都必须重拉资料/组织/客服配置，
// 否则其它页改了组织或资料后这里仍是旧值（此前四 Tab 里唯独本页没声明下拉刷新）。
onShow(() => {
  void loadMine();
});
onPullDownRefresh(() => loadMine().finally(() => uni.stopPullDownRefresh()));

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
  messageUnreadCount.value = 0;
  setMessagesTabBadge(0);
  uni.reLaunch({ url: '/pages/login/login' });
}
</script>

<style scoped>
.dialog-title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand-deep);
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
  background: var(--color-border-subtle);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: 0 var(--gap-md);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.dialog-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
/* 2026-12-17：.btn / .btn.ghost 已随按钮收敛到 app-button 删除（模板无引用）。 */
.btn-cell {
  flex: 1 1 0;
  min-width: 0;
}

.page {
  min-height: 100%;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  background: var(--page-bg);
}
.profile-cell {
  display: flex;
  align-items: center;
  gap: var(--gap-md);
  margin: 0 0 var(--gap-sm);
  padding: var(--gap-lg) var(--gap-lg) 36rpx;
  background: var(--card-bg);
  box-sizing: border-box;
  /* 2026-12-14 热区可证（整块可点，实际高度远超 88rpx） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.avatar {
  width: 128rpx;
  height: 128rpx;
  border-radius: 50%;
  background: var(--brand);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.avatar-text {
  color: var(--white);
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
  color: var(--text-primary);
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 1.35;
}
.sub {
  font-size: 26rpx;
  color: var(--text-muted);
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
   * ② 任何一组被 v-if 裁掉（toolNav/teamNav 等为空）时，label 也会一起消失，
   *    只剩相邻两张 menu-list 贴在一起。
   * 两条路径都会产生「两张卡片黏成一块」，所以间距放在**卡片**上而不是标签上。
   */
  margin: 0 var(--page-gutter) var(--gap-sm);
  background: var(--card-bg);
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
  border-bottom: 1rpx solid var(--color-border-subtle);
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
  color: var(--text-primary);
  line-height: 1.3;
}
.menu-desc {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  display: block;
  margin-top: 2rpx;
  line-height: 1.3;
}
.menu-badge {
  flex-shrink: 0;
  min-width: 36rpx;
  padding: 2rpx 10rpx;
  border-radius: 999rpx;
  background: var(--color-danger);
  color: var(--white);
  font-size: var(--font-size-xs);
  line-height: 1.4;
  text-align: center;
  box-sizing: border-box;
}
.menu-arrow {
  color: var(--text-subtle);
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
  background: var(--danger-soft);
}
.danger-cell::after {
  content: '';
  position: absolute;
  inset: -2rpx 0;
}
.danger-cell .menu-icon {
  background: var(--danger-soft);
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
  padding: 20rpx var(--page-gutter);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.org-cell.current {
  border-color: var(--color-primary);
  background: var(--brand-soft);
}
.org-name {
  font-size: 28rpx;
}
.org-current {
  font-size: 24rpx;
  color: var(--color-primary);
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
  color: var(--text-primary);
}
</style>
