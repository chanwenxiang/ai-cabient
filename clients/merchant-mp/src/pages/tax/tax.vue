<template>
  <view class="page">
    <app-nav-bar title="税号" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="intro">
        <text class="intro-title">开票抬头</text>
        <text class="intro-desc"
          >月结或运营给您开发票时使用。请填公司全称和纳税人识别号；地址、电话选填，方便写进发票备注。</text
        >
      </view>

      <view v-if="merchantOptions.length" class="card">
        <picker
          v-if="merchantOptions.length > 1"
          mode="selector"
          :range="merchantLabels"
          :value="merchantIndex"
          :disabled="taxSaving"
          @change="onMerchantPick"
        >
          <view class="merchant-pick">
            <text class="field-label">开票商户</text>
            <view class="merchant-pick-val">
              <text class="merchant-name">{{ currentMerchantName }}</text>
              <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
            </view>
          </view>
        </picker>
        <view v-else class="merchant-pick">
          <text class="field-label">开票商户</text>
          <text class="merchant-name">{{ currentMerchantName }}</text>
        </view>

        <empty-state v-if="!taxMerchantId" compact title="暂无绑定商户" />
        <view v-else class="tax-form">
          <view class="field">
            <text class="field-label">公司名称</text>
            <view class="field-box">
              <input
                v-model="taxForm.companyName"
                class="tax-input"
                :disabled="taxFormLocked"
                placeholder="与营业执照一致"
              />
            </view>
          </view>
          <view class="field">
            <text class="field-label">纳税人识别号</text>
            <view class="field-box">
              <input
                v-model="taxForm.taxNo"
                class="tax-input"
                :disabled="taxFormLocked"
                maxlength="18"
                placeholder="18 位统一社会信用代码"
              />
            </view>
          </view>
          <view class="field">
            <text class="field-label">地址（选填）</text>
            <view class="field-box">
              <input
                v-model="taxForm.address"
                class="tax-input"
                :disabled="taxFormLocked"
                placeholder="注册或收票地址"
              />
            </view>
          </view>
          <view class="field">
            <text class="field-label">电话（选填）</text>
            <view class="field-box">
              <input
                v-model="taxForm.phone"
                class="tax-input"
                :disabled="taxFormLocked"
                type="number"
                maxlength="11"
                placeholder="联系电话"
              />
            </view>
          </view>
          <view v-if="taxLoadFailed" class="actions">
            <text class="hint">税号档案加载失败，已禁止保存（避免空表单覆盖已有档案）</text>
            <app-button
              variant="outline"
              block
              :loading="taxLoading"
              :disabled="taxLoading || taxSaving"
              label="重新加载"
              @click="retryLoadTax"
            />
          </view>
          <view v-if="canEditProfile" class="actions">
            <app-button
              variant="primary"
              block
              :loading="taxSaving || taxLoading"
              :disabled="!canSaveTax"
              label="保存"
              @click="saveTax"
            />
          </view>
          <text v-else class="hint">当前账号不能改税号，请联系管理员</text>
        </view>
      </view>
      <view v-else class="card"><empty-state compact title="暂无绑定商户" /></view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import { showConfirm, showError, showSuccess, showLongError } from '@/utils/notify';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import {
  isMerchantMeFromServer,
  seedMerchantMeDisplayCache,
  useMerchantMe
} from '@/composables/useMerchantMe';
import {
  buildSaveTaxProfileBody,
  canSaveTaxProfile,
  emptyTaxProfileForm,
  mapTaxProfileToForm,
  taxProfileFormError
} from '@/utils/business-tax';

const { me, refresh: refreshMe } = useMerchantMe();
const taxMerchantId = ref('');
const taxSaving = ref(false);
/** 切换商户后档案加载中的门闩：加载完成前禁止保存（第五轮审计 M-2 跨商户写穿窗口） */
const taxLoading = ref(false);
/** 档案加载失败态：禁保存 + 给重试，空表单不得覆盖服务端已有税档 */
const taxLoadFailed = ref(false);
/** 表单当前对应已成功加载的商户；与 taxMerchantId 不一致时禁保存 */
const taxLoadedMerchantId = ref('');
const taxForm = ref(emptyTaxProfileForm());
const taxFormLocked = computed(() => taxLoading.value || taxSaving.value || taxLoadFailed.value);
const canSaveTax = computed(() =>
  canSaveTaxProfile({
    merchantId: taxMerchantId.value,
    loadedMerchantId: taxLoadedMerchantId.value,
    loading: taxLoading.value,
    saving: taxSaving.value,
    loadFailed: taxLoadFailed.value
  })
);

const merchantOptions = computed(() =>
  (me.value?.merchants || [])
    .filter((m) => m.merchantId)
    .map((m) => ({
      id: String(m.merchantId),
      name: m.merchantName || String(m.merchantId)
    }))
);
const merchantLabels = computed(() => merchantOptions.value.map((m) => m.name));
const merchantIndex = computed(() => {
  const i = merchantOptions.value.findIndex((m) => m.id === taxMerchantId.value);
  return i < 0 ? 0 : i;
});
const currentMerchantName = computed(() => {
  const hit = merchantOptions.value.find((m) => m.id === taxMerchantId.value);
  return hit?.name || '请选择商户';
});
const canEditProfile = computed(() => hasPerm(me.value, 'merchant:profile:edit'));

async function ensureLogin() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return false;
  }
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  return true;
}

/** 请求序号守卫（2026-10-23 审计 H1）：多商户快速切换时，迟到的旧商户响应不得灌进表单——
 * 否则「picker 显示 B、表单是 A」，用户一保存就把 A 的开票抬头写进商户 B（跨商户写穿） */
let loadTaxSeq = 0;

/** 表单「已加载基线」快照：onShow 重拉前比对，用户有未保存编辑时不被服务端值覆盖
 * （2026-10-23 第四轮审计：编辑中切后台再回前台，编辑被静默冲掉）。
 * 🔴 初值必须取当前表单的序列化：若为 ''，首屏 taxForm=emptyTaxProfileForm()
 * 就与 '' 不等 → taxDirty 永真 → onShow 永远跳过加载，税号页空表单（第五轮自查回归）。 */
const taxBaseline = ref(JSON.stringify(taxForm.value));

function captureTaxBaseline() {
  taxBaseline.value = JSON.stringify(taxForm.value);
}

const taxDirty = computed(() => JSON.stringify(taxForm.value) !== taxBaseline.value);

async function loadTaxProfile() {
  const mid = taxMerchantId.value;
  if (!mid) return;
  const seq = ++loadTaxSeq;
  taxLoading.value = true;
  try {
    const p = await merchantApi.getTaxProfile(mid);
    if (seq !== loadTaxSeq) return;
    taxForm.value = mapTaxProfileToForm(p);
    captureTaxBaseline();
    taxLoadedMerchantId.value = mid;
    taxLoadFailed.value = false;
  } catch {
    if (seq !== loadTaxSeq) return;
    taxForm.value = emptyTaxProfileForm();
    // 失败分支也要重置基线：否则空表单与初始 '' 不等，dirty 永真，
    // 之后 onShow 再也不重拉，失败态会被钉死在本页。
    captureTaxBaseline();
    taxLoadedMerchantId.value = '';
    taxLoadFailed.value = true;
    // MA-531：失败不能静默清空——否则用户误判「无税号」而重填覆盖。
    showError('税号档案加载失败，请稍后重试');
  } finally {
    // 只有当前序号的加载能释放门闩；切商户后旧加载迟到不得提前解锁新商户表单
    if (seq === loadTaxSeq) taxLoading.value = false;
  }
}

function retryLoadTax() {
  if (taxLoading.value || taxSaving.value) return;
  void loadTaxProfile();
}

function onMerchantPick(e: { detail?: { value?: string | number } }) {
  if (taxSaving.value) return; // 保存期锁切换，防把 A 商户表单写进 B
  const next = merchantOptions.value[Number(e.detail?.value)]?.id || '';
  if (!next || next === taxMerchantId.value) return;
  if (taxDirty.value) {
    // 切商户=放弃未保存编辑（2026-10-23 第五轮审计 L-1）：显式确认，不静默冲掉
    void showConfirm({
      title: '放弃未保存的修改？',
      content: '切换开票商户后，当前未保存的编辑将丢失',
      confirmText: '放弃并切换'
    }).then((ok) => {
      if (ok) switchTaxMerchant(next);
    });
    return;
  }
  switchTaxMerchant(next);
}

function switchTaxMerchant(next: string) {
  taxMerchantId.value = next;
  // 🔴 同步清空表单+置加载中（第五轮审计 M-2）：档案异步到达前 saveTax 会把旧商户
  // 抬头写进新商户（跨商户写穿窗口）。空表单+重置基线=不 dirty；taxLoading 门闩
  // 拦保存，按钮同步置灰，加载完成才恢复。
  taxForm.value = emptyTaxProfileForm();
  captureTaxBaseline();
  taxLoadedMerchantId.value = '';
  taxLoadFailed.value = false;
  void loadTaxProfile();
}

async function saveTax() {
  const mid = taxMerchantId.value;
  if (!canSaveTax.value) {
    if (taxLoadFailed.value) showError('税号档案加载失败，请先重新加载');
    return;
  }
  if (!canEditProfile.value) {
    // R7：同经营分析页 —— 去权缓存下的 false 是「不可知」
    showError(isMerchantMeFromServer() ? '无资料编辑权限' : '网络异常，暂时无法确认权限，请重试');
    return;
  }
  const formErr = taxProfileFormError(taxForm.value);
  if (formErr) {
    showError(formErr);
    return;
  }
  taxSaving.value = true;
  const body = buildSaveTaxProfileBody(mid, taxForm.value);
  try {
    await merchantApi.saveTaxProfile(body);
    showSuccess('已保存');
    // 保存成功=服务端已认可当前表单，重置基线避免残留 dirty 拦之后的重拉
    if (taxMerchantId.value === mid) captureTaxBaseline();
  } catch (e) {
    showLongError(e, '保存失败');
  } finally {
    taxSaving.value = false;
  }
}

onShow(async () => {
  if (taxSaving.value) return;
  // F3：门闩前置到 ensureLogin 握手前——否则登录握手窗口内保存按钮未置灰、可二次提交。
  // 握手序号与加载序号共用：期间切商户/新加载后，旧 onShow 不得释放新门闩。
  const seq = ++loadTaxSeq;
  taxLoading.value = true;
  if (!(await ensureLogin())) {
    if (seq === loadTaxSeq) taxLoading.value = false;
    return;
  }
  if (seq !== loadTaxSeq) return;
  if (!taxMerchantId.value) taxMerchantId.value = merchantOptions.value[0]?.id || '';
  // 绑定商户已变化（换号/组织切换）：旧商户表单作废并切到当前首个，禁止把旧抬头保存到已失效商户
  if (
    taxMerchantId.value &&
    merchantOptions.value.length &&
    !merchantOptions.value.some((m) => m.id === taxMerchantId.value)
  ) {
    taxMerchantId.value = merchantOptions.value[0]?.id || '';
    taxForm.value = emptyTaxProfileForm();
    captureTaxBaseline();
    taxLoadedMerchantId.value = '';
    taxLoadFailed.value = false;
  }
  // 有未保存编辑时不重拉（2026-10-23 第四轮审计）：切后台回前台不该冲掉用户输入；
  // 表单干净时才重拉，保证他人/他端修改能同步进来。切商户走 onMerchantPick 显式重拉。
  // 加载失败态表单为空且不 dirty，会走到重拉自愈。
  if (taxDirty.value && !taxLoadFailed.value) {
    if (seq === loadTaxSeq) taxLoading.value = false;
    return;
  }
  await loadTaxProfile();
});
</script>

<style scoped src="./tax.page.css"></style>
