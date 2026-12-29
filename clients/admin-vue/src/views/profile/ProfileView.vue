<template>
  <el-card class="page-card report-page profile-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">个人中心</span>
            <span class="hint">账号信息与当前外观偏好</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button type="primary" plain @click="openEditDialog">编辑资料</el-button>
          <el-button type="primary" plain @click="openPasswordDialog">修改密码</el-button>
          <el-button :icon="Refresh" :loading="loading" @click="reload">刷新资料</el-button>
        </div>
      </div>
    </template>

    <div class="profile-head">
      <el-avatar :size="64" class="avatar" :src="auth.avatarUrl || undefined">
        {{ initial }}
      </el-avatar>
      <div class="name-cell">
        <strong class="display-name">{{ profileReady ? auth.displayName : '…' }}</strong>
        <small>{{ profileReady ? maskPhoneDisplay(auth.phone) || '无' : '…' }}</small>
        <small v-if="profileReady && auth.email">{{ maskEmailDisplay(auth.email) }}</small>
        <small class="cell-id">ID {{ profileReady ? auth.userId || '无' : '…' }}</small>
      </div>
    </div>

    <el-descriptions :column="1" border class="profile-desc">
      <el-descriptions-item label="姓名">{{
        profileReady ? auth.displayName : '…'
      }}</el-descriptions-item>
      <el-descriptions-item label="手机号">{{
        profileReady ? maskPhoneDisplay(auth.phone) || '无' : '…'
      }}</el-descriptions-item>
      <el-descriptions-item label="邮箱">{{
        profileReady ? maskEmailDisplay(auth.email) || '未设置' : '…'
      }}</el-descriptions-item>
      <el-descriptions-item label="角色">{{
        profileReady ? auth.roleText : '…'
      }}</el-descriptions-item>
      <el-descriptions-item label="数据范围">{{
        profileReady ? auth.dataScopeText : '…'
      }}</el-descriptions-item>
      <el-descriptions-item label="主题">
        <el-tag size="small" :type="settings.theme === 'dark' ? 'info' : 'success'" effect="plain">
          {{ settings.theme === 'dark' ? '深色' : '浅色' }}
        </el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="字号">{{ fontLabel }}</el-descriptions-item>
    </el-descriptions>

    <div class="twofa-card">
      <div class="perm-head">
        <h4>双因子认证（TOTP）</h4>
        <el-tag
          size="small"
          :type="!twoFactorStatusKnown ? 'warning' : twoFactorEnabled ? 'success' : 'info'"
          effect="plain"
        >
          {{ !twoFactorStatusKnown ? '状态未知' : twoFactorEnabled ? '已启用' : '未启用' }}
        </el-tag>
      </div>
      <p class="meta">登录时除密码外需输入身份验证器动态码，建议所有运营账号启用</p>

      <!-- 状态没拉到时不得按「未启用」展示绑定入口：已启用账号会误点绑定且看不到关闭入口 -->
      <div v-if="!twoFactorStatusKnown" class="enroll-row">
        <span class="meta">双因子状态加载失败，请重试</span>
        <el-button plain :loading="twoFactorLoading" @click="loadTwoFactorStatus">重试</el-button>
      </div>
      <template v-else-if="!twoFactorEnabled">
        <template v-if="!enrollData">
          <!-- 绑定会下发 TOTP 密钥并作废旧后备码，须先验当前密码（与确认/关闭同口径） -->
          <el-input
            v-model="enrollPassword"
            type="password"
            show-password
            placeholder="当前登录密码（二次确认）"
            class="code-input step-up-input"
            @keyup.enter="enroll"
          />
          <el-button type="primary" plain :loading="twoFactorLoading" @click="enroll"
            >绑定身份验证器</el-button
          >
        </template>
        <div v-else class="enroll-box">
          <p class="meta">
            1. 打开身份验证器 App（Google Authenticator / Microsoft Authenticator
            等），选择手动输入密钥（本页不提供二维码）：
          </p>
          <el-input :model-value="enrollData.secret" readonly class="secret-input">
            <template #append>
              <el-button @click="copyText(enrollData.secret)">复制密钥</el-button>
            </template>
          </el-input>
          <p class="meta break-all">{{ enrollData.otpauthUri }}</p>
          <p class="meta">2. 输入 App 当前显示的 6 位动态码完成绑定：</p>
          <div class="enroll-row">
            <el-input
              v-model="confirmCode"
              maxlength="6"
              placeholder="6 位动态码"
              class="code-input"
              @keyup.enter="confirm"
            />
            <el-button type="primary" :loading="twoFactorLoading" @click="confirm"
              >确认绑定</el-button
            >
          </div>
          <!-- §04#13：启用/关闭 2FA 是账号接管的最后一道门，除动态码外必须再验当前密码 -->
          <el-input
            v-model="confirmPassword"
            type="password"
            show-password
            placeholder="当前登录密码（二次确认）"
            class="code-input step-up-input"
            @keyup.enter="confirm"
          />
          <p class="meta warn">
            请在确认绑定前保存以下 8
            个后备码（确认后不再显示；重新绑定会作废旧后备码），每个只能用一次：
          </p>
          <div class="recovery-codes">
            <el-tag v-for="c in enrollData.recoveryCodes" :key="c" size="small">{{ c }}</el-tag>
            <el-button size="small" plain @click="copyText(enrollData.recoveryCodes.join('\n'))"
              >复制全部后备码</el-button
            >
          </div>
        </div>
      </template>

      <div v-else class="enroll-row">
        <el-input
          v-model="disableCode"
          maxlength="6"
          placeholder="输入当前动态码以关闭"
          class="code-input"
          @keyup.enter="disable"
        />
        <el-button type="danger" plain :loading="twoFactorLoading" @click="disable"
          >关闭双因子认证</el-button
        >
      </div>
      <!-- §04#13：关闭 2FA 是攻击者最想要的一步，同样要验当前密码。
           此处曾误写 !twoFactorEnabled：已启用时密码框不渲染，disable() 永远报未输密码、关不掉 -->
      <el-input
        v-if="twoFactorStatusKnown && twoFactorEnabled"
        v-model="disablePassword"
        type="password"
        show-password
        placeholder="当前登录密码（二次确认）"
        class="code-input step-up-input"
        @keyup.enter="disable"
      />
    </div>

    <el-dialog v-model="editVisible" title="编辑资料" :close-on-click-modal="false">
      <el-form label-position="top" @submit.prevent="submitProfile">
        <el-form-item label="头像 / Logo">
          <div class="logo-edit">
            <el-avatar :size="56" class="avatar" :src="editForm.avatarUrl || undefined">
              {{ (editForm.name || '运').slice(0, 1) }}
            </el-avatar>
            <el-upload
              :show-file-list="false"
              accept="image/jpeg,image/png,image/webp,image/gif"
              :http-request="uploadAvatar"
              :disabled="avatarUploading"
            >
              <el-button :loading="avatarUploading">上传图片</el-button>
            </el-upload>
            <el-button v-if="editForm.avatarUrl" link type="danger" @click="editForm.avatarUrl = ''"
              >清除</el-button
            >
          </div>
        </el-form-item>
        <el-form-item label="姓名" required>
          <el-input v-model="editForm.name" maxlength="64" placeholder="显示名称" />
        </el-form-item>
        <el-form-item label="手机号" required>
          <el-input
            v-model="editForm.phoneNumber"
            type="tel"
            maxlength="11"
            inputmode="numeric"
            placeholder="11 位手机号"
          />
        </el-form-item>
        <el-form-item v-if="phoneChanged" label="短信验证码" required>
          <div class="enroll-row">
            <el-input
              v-model="editForm.phoneSmsCode"
              class="code-input"
              maxlength="6"
              inputmode="numeric"
              placeholder="发往新号码的 6 位验证码"
            />
            <el-button
              :disabled="smsCoolingForThisPhone"
              :loading="smsSending"
              @click="sendPhoneChangeCode"
            >
              {{ smsCoolingForThisPhone ? `${smsCooldown}s 后重发` : '获取验证码' }}
            </el-button>
          </div>
          <p class="hint">
            换绑手机号须校验发往<strong>新号码</strong>的短信验证码（C14）；号码未变则无需验证码。
          </p>
        </el-form-item>
        <el-form-item v-if="phoneChanged" label="当前密码" required>
          <el-input
            v-model="editForm.currentPassword"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="换绑须输入当前登录密码"
          />
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input
            v-model="editForm.email"
            maxlength="128"
            placeholder="选填，如 name@example.com"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="editSaving" @click="submitProfile">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pwdVisible" title="修改密码" :close-on-click-modal="false">
      <el-form label-position="top" @submit.prevent="submitPassword">
        <el-form-item label="原密码">
          <el-input
            v-model="pwdForm.oldPassword"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="请输入当前登录密码"
          />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input
            v-model="pwdForm.newPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="6-64 位，须同时含字母和数字"
          />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input
            v-model="pwdForm.confirmPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="再次输入新密码"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="pwdVisible = false">取消</el-button>
        <el-button type="primary" :loading="pwdSaving" @click="submitPassword">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, onUnmounted, reactive, ref } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import type { UploadRequestOptions } from 'element-plus';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { useSettingsStore } from '@/stores/settings';
import type { TwoFactorEnroll, TwoFactorStatus } from '@aicabinet/shared-types';
import { validateImageFile } from '@/utils/upload-validate';
import { maskEmailDisplay, maskPhoneDisplay } from '@/utils/phone-mask';

const auth = useAuthStore();
const settings = useSettingsStore();
const loading = ref(false);
const profileHydrated = ref(!!auth.profile);

/** 有缓存资料则直接展示；首屏未拉完前不闪「无 / 未分配角色」 */
const profileReady = computed(() => !!auth.profile || (profileHydrated.value && !loading.value));
const initial = computed(() => (auth.displayName || '运').slice(0, 1));
const fontLabel = computed(() => ({ sm: '小', md: '中', lg: '大' })[settings.fontSize]);

const editVisible = ref(false);
const editSaving = ref(false);
const avatarUploading = ref(false);
const editForm = reactive({
  name: '',
  phoneNumber: '',
  email: '',
  avatarUrl: '',
  phoneSmsCode: '',
  currentPassword: ''
});
const originalPhone = ref('');
const smsSending = ref(false);
const smsCooldown = ref(0);
/** 冷却按目标号码计：服务端节流是「同一手机号 60s」，换个新号不该被上一个号的倒计时挡住。 */
const smsCooldownPhone = ref('');
let smsTimer: ReturnType<typeof setInterval> | null = null;

/** 号码改动才要验证码：与后端 doUpdateMyProfile 的判据同形（不等才校验）。 */
const phoneChanged = computed(() => originalPhone.value !== editForm.phoneNumber.trim());
const smsCoolingForThisPhone = computed(
  () => smsCooldown.value > 0 && smsCooldownPhone.value === editForm.phoneNumber.trim()
);

const pwdVisible = ref(false);
const pwdSaving = ref(false);
const pwdForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' });
const twoFactorEnabled = ref(false);
/** 状态接口成功返回前为 false：未知不得伪装成「未启用」 */
const twoFactorStatusKnown = ref(false);
const twoFactorLoading = ref(false);
const enrollData = ref<TwoFactorEnroll | null>(null);
const confirmCode = ref('');
const disableCode = ref('');
// §04#13：2FA 绑定/启用/关闭的当前密码 step-up
const enrollPassword = ref('');
const confirmPassword = ref('');
const disablePassword = ref('');

onMounted(() => {
  void loadTwoFactorStatus();
});

onUnmounted(() => {
  if (smsTimer) clearInterval(smsTimer);
  smsTimer = null;
});

async function loadTwoFactorStatus() {
  twoFactorLoading.value = true;
  try {
    const s = await api.request<TwoFactorStatus>(AdminEndpoints.rbacMeTwoFactorStatus, 'GET');
    twoFactorEnabled.value = !!s?.enabled;
    twoFactorStatusKnown.value = true;
  } catch {
    // 失败保持「状态未知」，不伪装成未启用（已启用账号会失去关闭入口）
    twoFactorStatusKnown.value = false;
  } finally {
    twoFactorLoading.value = false;
  }
}

async function enroll() {
  const password = enrollPassword.value;
  if (!password) {
    ElMessage.error('请输入当前登录密码（二次确认）');
    return;
  }
  twoFactorLoading.value = true;
  try {
    // POST + 密码 step-up：绑定会下发密钥并作废旧后备码，不再用无副作用语义的 GET
    enrollData.value = await api.request<TwoFactorEnroll>(
      AdminEndpoints.rbacMeTwoFactorEnroll,
      'POST',
      { password }
    );
    enrollPassword.value = '';
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '绑定失败');
  } finally {
    twoFactorLoading.value = false;
  }
}

async function confirm() {
  const code = confirmCode.value.replace(/\s/g, '');
  const password = confirmPassword.value;
  if (!password) {
    ElMessage.error('请输入当前登录密码（二次确认）');
    return;
  }
  if (!code) {
    ElMessage.warning('请输入动态码');
    return;
  }
  twoFactorLoading.value = true;
  try {
    await api.request(AdminEndpoints.rbacMeTwoFactorConfirm, 'POST', { code, password });
    twoFactorEnabled.value = true;
    twoFactorStatusKnown.value = true;
    enrollData.value = null;
    confirmCode.value = '';
    confirmPassword.value = '';
    // 刚用过的动态码已被一次性消费，下次登录请等 App 刷新出新码
    ElMessage.success('双因子认证已启用，下次登录请使用 App 刷新的新动态码');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '启用失败');
  } finally {
    twoFactorLoading.value = false;
  }
}

async function disable() {
  const code = disableCode.value.replace(/\s/g, '');
  const password = disablePassword.value;
  if (!password) {
    ElMessage.error('请输入当前登录密码（二次确认）');
    return;
  }
  if (!code) {
    ElMessage.warning('请输入动态码');
    return;
  }
  twoFactorLoading.value = true;
  try {
    await api.request(AdminEndpoints.rbacMeTwoFactorDisable, 'POST', { code, password });
    twoFactorEnabled.value = false;
    twoFactorStatusKnown.value = true;
    enrollData.value = null;
    disableCode.value = '';
    disablePassword.value = '';
    ElMessage.success('已关闭双因子认证');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '关闭失败');
  } finally {
    twoFactorLoading.value = false;
  }
}

function copyText(text: string) {
  navigator.clipboard
    ?.writeText(text)
    .then(() => ElMessage.success('已复制'))
    .catch(() => ElMessage.warning('复制失败'));
}

function openEditDialog() {
  editForm.name = auth.profile?.name || auth.displayName || '';
  editForm.phoneNumber = auth.profile?.phoneNumber || auth.phone || '';
  editForm.email = auth.email || '';
  editForm.avatarUrl = auth.avatarUrl || '';
  editForm.phoneSmsCode = '';
  editForm.currentPassword = '';
  originalPhone.value = editForm.phoneNumber;
  editVisible.value = true;
}

function startSmsCooldown(phoneNumber: string) {
  smsCooldownPhone.value = phoneNumber;
  smsCooldown.value = 60;
  if (smsTimer) clearInterval(smsTimer);
  smsTimer = setInterval(() => {
    smsCooldown.value -= 1;
    if (smsCooldown.value <= 0 && smsTimer) {
      clearInterval(smsTimer);
      smsTimer = null;
    }
  }, 1000);
}

/** C14 换绑：验证码发往「新号码」，冷却与后端 SmsCodeService 的 60s 节流同值。 */
async function sendPhoneChangeCode() {
  const phoneNumber = editForm.phoneNumber.trim();
  if (!/^1\d{10}$/.test(phoneNumber)) {
    ElMessage.warning('请先输入 11 位新手机号');
    return;
  }
  smsSending.value = true;
  try {
    await api.request<void>(AdminEndpoints.rbacMePhoneSmsCode(phoneNumber), 'POST');
    ElMessage.success('验证码已发往新号码，5 分钟内有效');
    editForm.phoneSmsCode = '';
    startSmsCooldown(phoneNumber);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '验证码发送失败');
  } finally {
    smsSending.value = false;
  }
}

async function uploadAvatar(options: UploadRequestOptions) {
  const file = options.file as File;
  if (!file) return;
  const check = validateImageFile(file);
  if (!check.ok) {
    ElMessage.warning(check.message);
    return;
  }
  avatarUploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const form = new FormData();
    form.append('file', file);
    const res = await authFetch(`${base}${AdminEndpoints.rbacMeAvatar}`, {
      method: 'POST',
      body: form
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const uploaded = json.data as { url?: string };
    if (!uploaded?.url) {
      throw new Error('上传失败：未返回地址');
    }
    editForm.avatarUrl = uploaded.url;
    options.onSuccess?.(uploaded as never);
    ElMessage.success('头像已上传，请保存资料');
  } catch (e) {
    const msg = e instanceof Error ? e.message : '上传失败';
    options.onError?.(e as never);
    ElMessage.error(msg);
  } finally {
    avatarUploading.value = false;
  }
}

async function submitProfile() {
  const name = editForm.name.trim();
  const phoneNumber = editForm.phoneNumber.trim();
  const email = editForm.email.trim();
  if (!name) {
    ElMessage.warning('请填写姓名');
    return;
  }
  if (!/^1\d{10}$/.test(phoneNumber)) {
    ElMessage.warning('请输入 11 位手机号');
    return;
  }
  if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    ElMessage.warning('邮箱格式不正确');
    return;
  }
  const phoneSmsCode = editForm.phoneSmsCode.trim();
  if (phoneChanged.value && !/^\d{6}$/.test(phoneSmsCode)) {
    ElMessage.warning('换绑手机号需填写发往新号码的 6 位短信验证码');
    return;
  }
  if (phoneChanged.value && !editForm.currentPassword) {
    ElMessage.warning('换绑手机号需输入当前登录密码');
    return;
  }
  editSaving.value = true;
  try {
    await auth.updateProfile({
      name,
      phoneNumber,
      email: email ?? null,
      avatarUrl: editForm.avatarUrl.trim() ?? null,
      phoneSmsCode: phoneChanged.value ? phoneSmsCode : null,
      currentPassword: phoneChanged.value ? editForm.currentPassword : null
    });
    ElMessage.success(phoneChanged.value ? '手机号已换绑' : '资料已保存');
    originalPhone.value = phoneNumber;
    editForm.phoneSmsCode = '';
    editForm.currentPassword = '';
    editVisible.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    editSaving.value = false;
  }
}

function openPasswordDialog() {
  pwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' };
  pwdVisible.value = true;
}

async function submitPassword() {
  const f = pwdForm.value;
  if (!f.oldPassword) {
    ElMessage.warning('请输入原密码');
    return;
  }
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(f.newPassword || '')) {
    ElMessage.warning('新密码须6-64位且同时包含字母和数字');
    return;
  }
  if (f.newPassword !== f.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致');
    return;
  }
  pwdSaving.value = true;
  try {
    await api.request(AdminEndpoints.rbacMePassword, 'PUT', {
      oldPassword: f.oldPassword,
      newPassword: f.newPassword
    });
    ElMessage.success('密码已修改');
    pwdVisible.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '修改失败');
  } finally {
    pwdSaving.value = false;
  }
}

async function reload() {
  loading.value = true;
  // 2FA 状态与资料同刷：keep-alive 回到本页/别处改过绑定时不展示 stale 状态
  void loadTwoFactorStatus();
  try {
    await auth.loadProfile();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    profileHydrated.value = true;
    loading.value = false;
  }
}

onMounted(() => reload());
onActivated(() => {
  void reload();
});
</script>

<style scoped>
.twofa-card {
  margin-top: var(--space-5);
  padding: var(--space-4);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 10px;
  background: var(--el-fill-color-blank);
}
.enroll-box {
  margin-top: var(--space-3);
}
.secret-input {
  max-width: 420px;
  margin: var(--space-2) 0;
}
.enroll-row {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.code-input {
  max-width: 260px;
}

/* §04#13：密码 step-up 输入独占一行 */
.step-up-input {
  width: 100%;
  margin-top: var(--space-2);
}
.recovery-codes {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-2);
}
.warn {
  color: #b45309;
}
.break-all {
  word-break: break-all;
}

.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}

.profile-head {
  display: flex;
  gap: var(--space-4);
  align-items: center;
}
.avatar {
  background: var(--app-primary);
  color: #fff;
  font-size: var(--admin-font-size-display-lg);
  flex-shrink: 0;
}
.name-cell {
  display: grid;
  gap: 2px;
  line-height: 1.35;
}
.display-name {
  font-size: var(--admin-font-size-display-sm);
  font-weight: 650;
}
.name-cell small {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.cell-id {
  font-family: inherit;
  font-size: inherit;
}

.profile-desc {
  margin-top: var(--space-5);
  max-width: 560px;
}

.perm-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}
.perm-head h4 {
  margin: 0;
  font-size: var(--admin-font-size-menu);
}
.meta {
  color: var(--el-text-color-secondary);
  margin: var(--space-2) 0 0;
  font-size: var(--admin-font-size-sm);
}

.logo-edit {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.logo-edit .avatar {
  font-size: var(--admin-font-size-display);
}
</style>
