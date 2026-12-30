<template>
  <view class="page">
    <app-nav-bar title="团队成员" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="canInvite" class="invite-card" role="button" @click="openInvite">
        <view class="invite-plus" aria-hidden="true">+</view>
        <view class="invite-copy">
          <text class="invite-title">邀请成员</text>
          <text class="invite-desc">用手机号开通账号，同事即可登录协同</text>
        </view>
        <view class="invite-go app-link-chevron" aria-hidden="true">去邀请</view>
      </view>

      <list-skeleton v-if="loading && !list.length" :rows="3" label="成员" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/team.png"
        title="暂无团队成员"
        hint="可邀请同事登录商户端协同补货与经营"
      />
      <view v-else class="list">
        <view v-if="error" class="refresh-banner">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" class="refresh-retry" @click="load">重试</text>
        </view>
        <text class="list-count">共 {{ list.length }} 人</text>
        <view
          v-for="u in list"
          role="button"
          :key="u.userId"
          class="card row"
          :class="{ inactive: u.status === 'INACTIVE' }"
          @click="openManage(u)"
        >
          <view class="avatar">{{ (u.displayName || u.phoneNumber || '员').slice(0, 1) }}</view>
          <view class="meta">
            <view class="name-row">
              <text class="name">{{
                teamMemberTitle(u.displayName, u.phoneNumber, u.userId)
              }}</text>
              <text class="role-tag">{{ teamRoleLabel(u.roleKey, u.roleName) }}</text>
            </view>
            <text class="sub">{{ maskTeamPhone(u.phoneNumber) || '无手机号' }}</text>
            <view class="status-row">
              <text class="status-tag" :class="{ off: u.status === 'INACTIVE' }">{{
                teamStatusLabel(u.status)
              }}</text>
              <text v-if="u.status === 'INACTIVE' && canManage" class="inactive"
                >点击可重新启用</text
              >
            </view>
          </view>
          <text v-if="u.self" class="self-tag">我</text>
          <view v-else-if="canManage" class="more app-link-chevron">管理</view>
        </view>
      </view>

      <AppSheet
        :visible="inviteVisible"
        :body-scroll="false"
        aria-label="邀请成员"
        @close="closeInvite"
      >
        <text class="dialog-title">邀请成员</text>
        <scroll-view scroll-y class="sheet-scroll">
          <input
            class="input"
            type="number"
            maxlength="11"
            placeholder="手机号"
            :value="form.phoneNumber"
            @input="form.phoneNumber = eventInput($event)"
          />
          <input
            class="input"
            password
            maxlength="64"
            placeholder="临时密码（6-64 位，须含字母和数字）"
            :value="form.password"
            @input="form.password = eventInput($event)"
          />
          <text class="hint"
            >请把临时密码转告本人；对方首次登录须修改密码后才能使用，不要与自己的密码相同。</text
          >
          <input
            class="input"
            placeholder="显示名（选填）"
            :value="form.displayName"
            @input="form.displayName = eventInput($event)"
          />
          <view class="role-row wrap">
            <text
              v-for="r in roles"
              role="button"
              :key="r.roleKey"
              class="role-chip"
              :class="{ active: form.roleKey === r.roleKey }"
              @click="form.roleKey = r.roleKey"
              >{{ teamRoleLabel(r.roleKey, r.roleName) }}</text
            >
          </view>
        </scroll-view>
        <!-- 2026-12-17 按钮收敛：.btn 裸 button → app-button（ghost 取消 / primary 确认邀请）。
             两枚仍等分 ⇒ 各套一层 .btn-cell（flex:1），页面 CSS 穿不进组件内部，宽度只能由宿主给。 -->
        <view class="dialog-actions">
          <view class="btn-cell">
            <app-button variant="ghost" label="取消" @click="closeInvite" />
          </view>
          <view class="btn-cell">
            <app-button
              :loading="saving"
              :disabled="!rolesLoaded"
              label="确认邀请"
              @click="onInvite"
            />
          </view>
        </view>
      </AppSheet>

      <AppSheet
        :visible="!!(manageVisible && manageUser)"
        :body-scroll="false"
        aria-label="成员管理"
        @close="closeManage"
      >
        <text class="dialog-title">{{
          teamMemberTitle(manageUser?.displayName, manageUser?.phoneNumber, manageUser?.userId)
        }}</text>
        <text class="hint"
          >{{ maskTeamPhone(manageUser?.phoneNumber) || '无手机号' }} ·
          {{ teamRoleLabel(manageUser?.roleKey, manageUser?.roleName) }}</text
        >

        <scroll-view scroll-y class="sheet-scroll">
          <view v-if="canEdit" class="section">
            <text class="section-title">角色</text>
            <view class="role-row wrap">
              <text
                v-for="r in roles"
                role="button"
                :key="'m-' + r.roleKey"
                class="role-chip"
                :class="{ active: manageRoleKey === r.roleKey }"
                @click="manageRoleKey = r.roleKey"
                >{{ teamRoleLabel(r.roleKey, r.roleName) }}</text
              >
            </view>
            <text v-if="!rolesLoaded" class="hint"
              >角色列表未加载成功，暂不可改角色，请下拉刷新重试</text
            >
            <app-button
              :loading="saving"
              :disabled="!rolesLoaded"
              label="保存角色"
              @click="onSaveRole"
            />
          </view>

          <view v-if="canReset" class="section">
            <text class="section-title">重置密码</text>
            <input
              class="input"
              password
              maxlength="64"
              placeholder="临时密码（6-64 位，须含字母和数字）"
              :value="resetPassword"
              @input="resetPassword = eventInput($event)"
            />
            <text class="hint">重置后请把临时密码转告本人；对方下次登录须修改密码后才能使用。</text>
            <!-- 重置密码 = 改掉他人登录凭证（不可逆、影响对方）⇒ danger-outline：
                 红色描边保留「否定类」语义，但不与上方实心「保存角色」抢权重。 -->
            <app-button
              variant="danger-outline"
              :loading="saving"
              label="确认重置"
              @click="onResetPassword"
            />
          </view>

          <!-- owner 转让（V605 后端已有，此前商户端无入口）：仅当前管理员可转给在职成员 -->
          <view v-if="canTransferOwnership" class="section">
            <text class="section-title">转让管理员</text>
            <text class="hint">
              转让后对方成为商户管理员，你将降为店员，双方当前会话立即失效，需重新登录。
            </text>
            <app-button
              variant="danger-outline"
              :loading="saving"
              label="转让管理员给该成员"
              @click="onTransferOwnership"
            />
          </view>

          <view
            v-if="
              manageUser &&
              !manageUser.self &&
              (manageUser.status === 'ACTIVE' || manageUser.status === 'INACTIVE'
                ? canDisable
                : false)
            "
            class="section"
          >
            <app-button
              v-if="manageUser.status === 'ACTIVE'"
              variant="danger"
              :loading="saving"
              label="停用该成员"
              @click="onDisable"
            />
            <app-button v-else :loading="saving" label="重新启用" @click="onEnable" />
          </view>
        </scroll-view>
        <app-button variant="ghost" label="关闭" @click="closeManage" />
      </AppSheet>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { showError, showSuccess, showLongError, showConfirm } from '@/utils/notify';
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import AppSheet from '@/components/AppSheet.vue';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import type { MerchantTeamRoleDto, MerchantUserDto } from '@aicabinet/shared-types';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import {
  isTeamInviteReconciledSuccess,
  maskTeamPhone,
  teamMemberTitle,
  teamRoleLabel,
  teamStatusLabel
} from '@/utils/team-display';

const { me, refresh: refreshMe } = useMerchantMe();
const canInvite = computed(() => hasPerm(me.value, 'merchant:users:invite'));
const canEdit = computed(() => hasPerm(me.value, 'merchant:users:edit'));
const canDisable = computed(() => hasPerm(me.value, 'merchant:users:disable'));
const canReset = computed(() => hasPerm(me.value, 'merchant:users:reset-password'));
const canManage = computed(() => canEdit.value || canDisable.value || canReset.value);
/** 本人是否商户管理员（owner 语义）：以成员列表中 self 行的角色为准，不猜权限码。 */
const selfIsAdmin = computed(() => {
  const self = list.value.find((u) => u.self);
  const roleKey = String(self?.roleKey || '').toLowerCase();
  return roleKey === 'merchant' || roleKey === 'merchant_admin';
});
const canTransferOwnership = computed(
  () =>
    canEdit.value &&
    selfIsAdmin.value &&
    !!manageUser.value &&
    !manageUser.value.self &&
    manageUser.value.status === 'ACTIVE'
);

const loading = ref(true);
const saving = ref(false);
const error = ref('');
const list = ref<MerchantUserDto[]>([]);
/**
 * 角色列表未从服务端加载成功时为 false：邀请/改角色一律禁用。
 * 默认列表不含商户管理员——原静默回落含管理员，列表拉取失败时可越权邀管理员。
 */
const rolesLoaded = ref(false);
const roles = ref<MerchantTeamRoleDto[]>([
  { roleKey: 'merchant_store_manager', roleName: '店长' },
  { roleKey: 'merchant_finance', roleName: '财务' },
  { roleKey: 'merchant_replenisher', roleName: '补货员' },
  { roleKey: 'merchant_staff', roleName: '店员' },
  { roleKey: 'merchant_service', roleName: '客服' }
]);
const inviteVisible = ref(false);
const manageVisible = ref(false);
const manageUser = ref<MerchantUserDto | null>(null);
const manageRoleKey = ref('merchant_staff');
const resetPassword = ref('');
const form = reactive({
  phoneNumber: '',
  password: '',
  displayName: '',
  roleKey: 'merchant_staff'
});

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load();
});

onPullDownRefresh(async () => {
  try {
    await load();
  } finally {
    uni.stopPullDownRefresh();
  }
});

function eventInput(e: unknown) {
  const ev = e as { detail?: { value?: unknown }; target?: { value?: unknown } };
  return String(ev?.detail?.value ?? ev?.target?.value ?? '');
}

function closeInvite() {
  if (saving.value) {
    showError('保存中，请等待完成后再关闭');
    return;
  }
  inviteVisible.value = false;
  form.password = '';
}

function closeManage() {
  if (saving.value) {
    showError('保存中，请等待完成后再关闭');
    return;
  }
  manageVisible.value = false;
  resetPassword.value = '';
}

function openInvite() {
  if (saving.value) return;
  if (!rolesLoaded.value) {
    showError('角色列表未加载成功，暂不可邀请，请下拉刷新重试');
    return;
  }
  form.phoneNumber = '';
  form.password = '';
  form.displayName = '';
  // 默认店员；角色列表是运行态拉取的，店员不在列表时退回第一项（避免无选中态提交）
  form.roleKey = roles.value.some((r) => r.roleKey === 'merchant_staff')
    ? 'merchant_staff'
    : (roles.value[0]?.roleKey ?? 'merchant_staff');
  inviteVisible.value = true;
}

function openManage(u: MerchantUserDto) {
  if (saving.value) return;
  if (u.self) {
    showError('这是你自己的账号，不能在此管理');
    return;
  }
  if (!canManage.value) {
    // MA-572：无管理权限点成员行给明确提示（原静默 return，用户点了没反应）
    showError('无成员管理权限');
    return;
  }
  manageUser.value = u;
  manageRoleKey.value = u.roleKey || 'merchant_staff';
  resetPassword.value = '';
  manageVisible.value = true;
}

let loadSeq = 0;
async function load() {
  const seq = ++loadSeq;
  if (!list.value.length) loading.value = true;
  error.value = '';
  try {
    await refreshMe();
    if (seq !== loadSeq) return;
    if (!hasPerm(me.value, 'merchant:users:list')) {
      error.value = '无团队成员权限';
      list.value = [];
      return;
    }
    const users = (await merchantApi.teamUsers()) || [];
    if (seq !== loadSeq) return;
    list.value = users;
    if (canInvite.value || canEdit.value) {
      rolesLoaded.value = false;
      try {
        const rs = await merchantApi.teamRoles();
        if (seq !== loadSeq) return;
        if (rs?.length) {
          roles.value = rs.map((r) => ({
            ...r,
            roleName: teamRoleLabel(r.roleKey, r.roleName)
          }));
          rolesLoaded.value = true;
        }
      } catch {
        if (seq !== loadSeq) return;
        // 失败不静默回落默认角色：rolesLoaded 保持 false，邀请/改角色禁用并明示
        rolesLoaded.value = false;
      }
    } else {
      rolesLoaded.value = false;
    }
  } catch (e) {
    if (seq !== loadSeq || !isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

async function onInvite() {
  if (saving.value) return;
  if (!rolesLoaded.value) {
    showError('角色列表未加载成功，暂不可邀请，请下拉刷新重试');
    return;
  }
  const phone = form.phoneNumber.trim();
  const password = form.password;
  if (password !== password.trim()) {
    showError('临时密码不能以空格开头或结尾');
    return;
  }
  if (!/^1\d{10}$/.test(phone)) {
    showError('请输入正确手机号');
    return;
  }
  // 与后端 PasswordPolicy 对齐：6-64 位且须同时含字母和数字（此前只查长度，纯数字直撞后端才报错）
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(password)) {
    showError('临时密码须6-64位且同时包含字母和数字');
    return;
  }
  // 2026-12-02：可邀请角色已固定 5 个，但服务端列表是运行态拉取的——提交前校验所选角色
  // 确实在当前列表内（默认 merchant_staff 若不在列表中会静默以无效角色创建成员）
  if (!roles.value.some((r) => r.roleKey === form.roleKey)) {
    showError('所选角色不可用，请重新选择');
    return;
  }
  const displayName = form.displayName.trim() || undefined;
  const roleKey = form.roleKey;
  // 对账快照：邀请前成员列表（后端对他人只下发脱敏号，明文比对恒不命中，见 team-display）
  const membersBefore = [...list.value];
  saving.value = true;
  try {
    await merchantApi.createTeamUser({
      phoneNumber: phone,
      password,
      displayName,
      roleKey
    });
    showSuccess('已邀请，请转告临时密码');
    inviteVisible.value = false;
    form.password = '';
    await load();
  } catch (e) {
    // 仅结果未知（超时/网络/5xx）才对账：409 已注册等明确驳回绝不因列表里有该成员
    // 就误报已邀请、让转告未设置的临时密码（重复邀请/他人刚建号都不是本次建的）
    await load();
    if (
      isTeamInviteReconciledSuccess({
        outcomeUnknown: isRetriableMpTransportError(e),
        phoneNumber: phone,
        displayName,
        roleKey,
        before: membersBefore,
        after: list.value
      })
    ) {
      showSuccess('已邀请，请转告临时密码');
      inviteVisible.value = false;
      form.password = '';
    } else {
      showLongError(e, '邀请失败');
    }
  } finally {
    saving.value = false;
  }
}

async function onSaveRole() {
  if (!manageUser.value || saving.value) return;
  if (!rolesLoaded.value) {
    showError('角色列表未加载成功，暂不可改角色，请下拉刷新重试');
    return;
  }
  if (!roles.value.some((r) => r.roleKey === manageRoleKey.value)) {
    showError('所选角色不可用，请重新选择');
    return;
  }
  const userId = manageUser.value.userId;
  const roleKey = manageRoleKey.value;
  saving.value = true;
  try {
    await merchantApi.updateTeamUser(userId, { roleKey });
    showSuccess('已更新角色');
    if (manageUser.value?.userId === userId) manageVisible.value = false;
    await load();
  } catch (e) {
    showLongError(e, '更新失败');
  } finally {
    saving.value = false;
  }
}

async function onResetPassword() {
  if (!manageUser.value || saving.value) return;
  const userId = manageUser.value.userId;
  const pwd = resetPassword.value;
  if (pwd !== pwd.trim()) {
    showError('临时密码不能以空格开头或结尾');
    return;
  }
  // 与后端 PasswordPolicy 对齐：6-64 位且须同时含字母和数字
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(pwd)) {
    showError('临时密码须6-64位且同时包含字母和数字');
    return;
  }
  // M-11：重置他人密码是不可逆凭证变更，增加二次确认。
  const confirmed = await showConfirm({
    title: '重置该成员密码？',
    content: '重置后对方需用你设置的临时密码登录，当前会话立即失效；下次登录须先修改密码。',
    confirmText: '确认重置'
  });
  if (!confirmed) return;
  // 确认期间弹层已被锁定关闭/切换时（saving 尚未置位）以捕获 userId 为准，不串单
  if (manageUser.value?.userId !== userId) return;
  saving.value = true;
  try {
    await merchantApi.resetTeamUserPassword(userId, pwd);
    showSuccess('已重置，请转告临时密码');
    if (manageUser.value?.userId === userId) resetPassword.value = '';
  } catch (e) {
    showLongError(e, '重置失败');
  } finally {
    saving.value = false;
  }
}

async function onDisable() {
  if (!manageUser.value || saving.value) return;
  const userId = manageUser.value.userId;
  const title = teamMemberTitle(
    manageUser.value.displayName,
    manageUser.value.phoneNumber,
    manageUser.value.userId
  );
  // 停用即断对方登录（误触代价高）⇒ 二次确认，与重置密码同口径
  const confirmed = await showConfirm({
    title: '停用该成员？',
    content: `停用后「${title}」将无法登录商户端，当前会话立即失效；之后可重新启用。`,
    confirmText: '确认停用'
  });
  if (!confirmed) return;
  // 确认期间弹层被关闭/切换成员时以捕获 userId 为准校验，不串人停用
  if (saving.value || manageUser.value?.userId !== userId) return;
  saving.value = true;
  try {
    await merchantApi.disableTeamUser(userId);
    showSuccess('已停用');
    if (manageUser.value?.userId === userId) manageVisible.value = false;
    await load();
  } catch (e) {
    showLongError(e, '停用失败');
  } finally {
    saving.value = false;
  }
}

async function onEnable() {
  if (!manageUser.value || saving.value) return;
  const userId = manageUser.value.userId;
  saving.value = true;
  try {
    await merchantApi.enableTeamUser(userId);
    showSuccess('已启用');
    if (manageUser.value?.userId === userId) manageVisible.value = false;
    await load();
  } catch (e) {
    showLongError(e, '启用失败');
  } finally {
    saving.value = false;
  }
}

async function onTransferOwnership() {
  if (!manageUser.value || saving.value || !canTransferOwnership.value) return;
  const userId = manageUser.value.userId;
  const title = teamMemberTitle(
    manageUser.value.displayName,
    manageUser.value.phoneNumber,
    manageUser.value.userId
  );
  const confirmed = await showConfirm({
    title: '转让管理员？',
    content: `转让后「${title}」成为商户管理员，你将降为店员，双方当前会话立即失效，需重新登录。`,
    confirmText: '确认转让'
  });
  if (!confirmed) return;
  if (saving.value || manageUser.value?.userId !== userId) return;
  saving.value = true;
  try {
    await merchantApi.transferTeamOwnership(userId);
    manageVisible.value = false;
    showSuccess('已转让管理员，请重新登录');
    await load();
  } catch (e) {
    showLongError(e, '转让失败');
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped src="./team.page.css"></style>
