<script setup lang="ts">
import { computed, ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import {
  isMerchantMeFromServer,
  seedMerchantMeDisplayCache,
  useMerchantMe
} from '@/composables/useMerchantMe';

type OpsConfig = import('@aicabinet/shared-types').OpenApiMerchantOpsConfigDto;

const { me, refresh: refreshMe } = useMerchantMe();
const loading = ref(false);
const saving = ref(false);
const loadError = ref('');
const merchantId = ref('');
const merchantName = ref('');
const merchantOptions = ref<{ merchantId: string; merchantName?: string }[]>([]);
const cfg = ref<OpsConfig | null>(null);

const merchantNames = computed(() =>
  merchantOptions.value.map((m) => m.merchantName || m.merchantId)
);
const merchantIndex = computed(() =>
  Math.max(
    0,
    merchantOptions.value.findIndex((m) => m.merchantId === merchantId.value)
  )
);

// MA-576：GET 只过控制器粗门 merchant:replenishment:view，PUT 还在服务层校验
// merchant:replenishment:request（MerchantPortalService#saveMyOpsConfig）。此前前端只凭
// cfg 是否加载成功就放开开关与保存——角色拆分后只看不改的账号能拨动开关、点保存才 403。
const canConfigure = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
// 弱网/me 不可知 ≠ 没有权限：两种文案必须分开，别把「暂时确认不了」报成「无权限」
const configureBlockedText = computed(() => {
  if (canConfigure.value) return '';
  return isMerchantMeFromServer()
    ? '当前账号无补货配置修改权限，仅可查看'
    : '网络异常，暂时无法确认修改权限，请稍后重试';
});

onShow(async () => {
  await load();
});

async function load() {
  loading.value = true;
  loadError.value = '';
  try {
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
    const list = (me.value?.merchants || []) as { merchantId: string; merchantName?: string }[];
    merchantOptions.value = list;
    // CB-070：/merchant/me 本身要 merchant:portal:access——缺权限/超管误登时根本拿不到资料，
    // 不能把「资料未到」报成「账号未绑定商户」。
    if (!me.value) {
      loadError.value = '账号资料未加载，请稍后重试';
      cfg.value = null;
      return;
    }
    if (!list.length) {
      loadError.value = '账号未绑定商户';
      cfg.value = null;
      return;
    }
    // 多商户（2026-10-23 第四轮审计）：此前恒取 merchants[0]，第二个商户的
    // 缺货阈值/拍照开关不可见不可改。保留当前选择，仅当选择不在列表里才回落第一个。
    if (!list.some((m) => m.merchantId === merchantId.value)) {
      merchantId.value = list[0].merchantId;
      merchantName.value = list[0].merchantName || '';
    }
    await loadConfig();
  } catch (e) {
    cfg.value = null;
    loadError.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    loading.value = false;
  }
}

// R11-M-N3：GET/PUT 响应必须比对请求时商户——B→C 快速两跳时 B 的迟到响应会把 B 的
// 配置写进 cfg，随后 save() 再把 B 的开关写穿到 C（A-R3-1 admin 侧同科，两端同批改）。
let cfgLoadSeq = 0;

async function loadConfig() {
  const seq = ++cfgLoadSeq;
  const requestedMerchantId = merchantId.value;
  const data = await merchantApi.opsConfig(requestedMerchantId);
  if (seq !== cfgLoadSeq || requestedMerchantId !== merchantId.value) return;
  cfg.value = data;
}

function onMerchantChange(e: unknown) {
  // 保存/加载在途时禁止切换（uni picker 无 disabled）：在途切换会让两个响应交叉回写
  if (saving.value || loading.value) {
    showError('正在处理中，请稍后再切换商户');
    return;
  }
  const idx = Number((e as { detail?: { value?: number } })?.detail?.value ?? -1);
  const picked = merchantOptions.value[idx];
  if (!picked || picked.merchantId === merchantId.value) return;
  merchantId.value = picked.merchantId;
  merchantName.value = picked.merchantName || '';
  // 🔴 同步清空旧商户配置（2026-10-23 第五轮审计）：异步加载完成前 save() 会把
  // 旧商户的 photoReplenish 等开关写进新商户（切换窗口写穿）。cfg=null 时
  // 模板显示加载态、save() 与 onFlagChange 均有 !cfg 守卫，窗口内无法提交。
  cfg.value = null;
  loading.value = true;
  loadError.value = '';
  const switchTarget = picked.merchantId;
  loadConfig()
    .catch((err) => {
      // 旧商户的迟到失败不得清掉新商户正在展示的配置/触发错误卡
      if (merchantId.value === switchTarget) {
        cfg.value = null;
        loadError.value = err instanceof Error ? err.message : '加载失败';
      }
    })
    .finally(() => {
      if (merchantId.value === switchTarget) loading.value = false;
    });
}

function onFlagChange(key: 'photoReplenish' | 'photoStocktake' | 'useStockingList', e: unknown) {
  // MA-577：保存在途时拨动只改本地 cfg，save() 成功后 cfg=saved 会把它静默回滚，
  // 用户以为改了其实没生效；无细门权限时拨动同样只会得到 PUT 403。两者都直接忽略。
  if (!cfg.value || saving.value || !canConfigure.value) return;
  const on = !!(e as { detail?: { value?: boolean } }).detail?.value;
  cfg.value = { ...cfg.value, [key]: on };
}

function onReplenishInputTypeChange(e: unknown) {
  // MA-577：同 onFlagChange 的在途/权限守卫
  if (!cfg.value || saving.value || !canConfigure.value) return;
  // 🔴 不能写在模板内联箭头函数里：模板表达式不支持 TS `as` 断言（vue-tsc 报
  // TS1109 Expression expected），断言必须放 script（同 onFlagChange 的写法）。
  const val = !!(e as { detail?: { value?: boolean } }).detail?.value;
  cfg.value = { ...cfg.value, replenishInputType: val ? 'AFTER_QTY' : 'ADD_QTY' };
}

async function save() {
  if (!cfg.value || saving.value) return;
  // MA-576：无细门权限直接给明确文案，不发注定 403 的 PUT
  if (!canConfigure.value) {
    showError(configureBlockedText.value || '无补货配置修改权限');
    return;
  }
  saving.value = true;
  const requestedMerchantId = merchantId.value;
  try {
    // 缺货阈值不再由商户端设置（2026-10-28 拍板「按后台阈值为准统一」）：
    // 显式剔除该字段，服务端收到 0 会保留库中现值，不会被商户侧保存动作冲成默认 50。
    const payload = { ...cfg.value };
    delete payload.stockoutThresholdPct;
    const saved = await merchantApi.saveOpsConfig(payload, requestedMerchantId);
    // R11-M-N3：保存在途切商户时，旧商户的响应不得写进新商户的 cfg（写穿路径的第二跳）
    if (requestedMerchantId !== merchantId.value) return;
    cfg.value = saved;
    showSuccess('已保存');
  } catch (e) {
    showLongError(e, '保存失败');
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <view class="page">
    <app-nav-bar title="补货配置" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="intro">
        <text class="intro-title">现场补货规则</text>
        <text class="intro-desc">拍照与是否按补货单执行。缺货阈值、签到定位由平台统一设置。</text>
      </view>

      <view v-if="loading && !cfg" class="card empty">正在加载配置…</view>
      <error-state v-else-if="loadError && !cfg" :title="loadError" @retry="load" />
      <view v-else-if="cfg" class="card">
        <view v-if="merchantOptions.length > 1" class="row">
          <text class="field-label">当前商户</text>
          <picker :value="merchantIndex" :range="merchantNames" @change="onMerchantChange">
            <view class="status-val picker-val">
              <text>{{ merchantName || '未命名商户' }}</text>
              <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
            </view>
          </picker>
        </view>
        <view v-else class="row">
          <text class="field-label">当前商户</text>
          <text class="status-val">{{ merchantName || '未命名商户' }}</text>
        </view>

        <view class="row">
          <view class="row-copy">
            <text class="row-title">缺货提醒阈值</text>
            <text class="row-desc">由平台在柜机「库存台账」按商品统一设置，商户端不可修改</text>
          </view>
        </view>
        <view class="row">
          <view class="row-copy">
            <text class="row-title">补货后拍照</text>
            <text class="row-desc">完成补货前需拍摄现场照片</text>
          </view>
          <switch
            :checked="cfg.photoReplenish"
            :disabled="saving || !canConfigure"
            color="var(--brand)"
            @change="(e) => onFlagChange('photoReplenish', e)"
          />
        </view>
        <view class="row">
          <view class="row-copy">
            <text class="row-title">盘点拍照</text>
            <text class="row-desc">提交盘点结果时需拍照核对</text>
          </view>
          <switch
            :checked="cfg.photoStocktake"
            :disabled="saving || !canConfigure"
            color="var(--brand)"
            @change="(e) => onFlagChange('photoStocktake', e)"
          />
        </view>
        <view class="row">
          <view class="row-copy">
            <text class="row-title">按补货单补货</text>
            <text class="row-desc">开启后在首页展示备货单入口</text>
          </view>
          <switch
            :checked="cfg.useStockingList"
            :disabled="saving || !canConfigure"
            color="var(--brand)"
            @change="(e) => onFlagChange('useStockingList', e)"
          />
        </view>
        <view class="row">
          <view class="row-copy">
            <text class="row-title">按补后数量输入</text>
            <text class="row-desc"
              >开启后补货任务页按「补后总量」录入（关闭为本次补充量）；临时补货始终按本次补充量</text
            >
          </view>
          <switch
            :checked="cfg.replenishInputType === 'AFTER_QTY'"
            :disabled="saving || !canConfigure"
            color="var(--brand)"
            @change="onReplenishInputTypeChange"
          />
        </view>
        <text v-if="configureBlockedText" class="perm-hint">{{ configureBlockedText }}</text>
        <view class="actions">
          <app-button
            variant="primary"
            block
            :loading="saving"
            :disabled="!canConfigure"
            label="保存"
            @click="save"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<style scoped src="./ops-config.page.css"></style>
