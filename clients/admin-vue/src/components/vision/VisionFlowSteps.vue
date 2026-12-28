<template>
  <div class="flow-steps">
    <el-steps :active="active" align-center finish-status="success" class="steps-bar">
      <el-step
        v-for="(step, i) in steps"
        :key="step.title"
        :title="step.title"
        :description="descriptions[i]"
        :status="stepStatus(i)"
        class="step"
        @click="go(i)"
      />
    </el-steps>
    <el-alert
      v-if="loadError"
      class="flow-error"
      type="error"
      :closable="false"
      show-icon
      :title="`流程数字加载失败：${loadError}`"
    />
    <el-alert
      v-if="summary?.vendorError"
      class="flow-error"
      type="warning"
      :closable="false"
      show-icon
      :title="`流程数字面板部分降级：${summary.vendorError}`"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { useNavAccess } from '@/composables/useNavAccess';

/**
 * 识别链路四步导航条（V16 商品特征识别）：
 * 挂接/建档 → 手机采集审核 → 补货上架与参数下发 → 柜内采集（可选）。
 * 数字来自 GET /jiangyi/flow-summary（本地读面）；点击整步跳转到该步的主操作页。
 * 手机采集在商户小程序 jiangyi-capture 页、补货上架与柜内采集在设备将邑卡面板；
 * 旧 69 类模型/映射复核/学习库步骤不再属于主流程。
 * active = 当前页主责的步骤下标；调用方各自传入。
 */

interface FlowSummary {
  linkedSkus: number;
  boundCabinets: number;
  needPhoneCapture: number;
  phoneReviewing: number;
  readyToRestock: number;
  cabinetPending: number;
  vendorError: string | null;
}

const props = defineProps<{ active: number; deviceId?: string }>();

const router = useRouter();
const { canAccessPath } = useNavAccess();
const summary = ref<FlowSummary | null>(null);
const loading = ref(false);
const loadError = ref('');

const steps = [
  { title: '挂接/建档', route: '/skus' },
  { title: '手机采集审核', route: '/jiangyi-products' },
  { title: '补货上架与参数下发', route: '/devices' },
  { title: '柜内采集（可选）', route: '/devices' }
];

const descriptions = computed(() => {
  const s = summary.value;
  const q = (v: number | null | undefined) => (v === null || v === undefined ? '？' : String(v));
  return [
    s ? `全站已挂接 ${q(s.linkedSkus)} 个 SKU` : loadError.value ? '数字加载失败' : '',
    s ? `待拍/驳回 ${q(s.needPhoneCapture)} · 审核中 ${q(s.phoneReviewing)}` : '',
    s ? `可补货 ${q(s.readyToRestock)} 个 · 提交后等参数下发` : '',
    s ? `待柜内采集 ${q(s.cabinetPending)} 个（可选增强）` : ''
  ];
});

/**
 * 数字是全站汇总，不能据此给某一步打绿勾（单个商品/柜机可能仍卡住）：
 * 只用 process 表示「全站还有待办」，当前页步骤同样 process，其余 wait。
 */
function stepStatus(i: number) {
  if (i === props.active) return 'process';
  const s = summary.value;
  if (!s) return 'wait';
  switch (i) {
    case 1:
      return s.needPhoneCapture + s.phoneReviewing > 0 ? 'process' : 'wait';
    case 2:
      return s.readyToRestock > 0 ? 'process' : 'wait';
    case 3:
      return s.cabinetPending > 0 ? 'process' : 'wait';
    default:
      return 'wait';
  }
}

function go(i: number) {
  // 补货上架/柜内采集都是「per 柜」动作：已选柜机时直达该柜详情（将邑卡），
  // 否则才回设备管理列表挑柜，避免点「上架」却落在无关的设备列表。
  const route =
    i >= 2 && props.deviceId ? `/devices/${encodeURIComponent(props.deviceId)}` : steps[i].route;
  if (!canAccessPath(steps[i].route)) {
    ElMessage.info('当前账号无该页面访问权限');
    return;
  }
  void router.push(route);
}

async function load() {
  loading.value = true;
  try {
    summary.value = await api.request<FlowSummary>(AdminEndpoints.jiangyiFlowSummary, 'GET');
  } catch (e) {
    summary.value = null;
    loadError.value = errorMessage(e, '读取流程数字失败');
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void load();
});

let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void load();
});
</script>

<style scoped>
.flow-steps {
  margin: var(--space-1) 0 var(--space-2);
}
.steps-bar :deep(.el-step) {
  cursor: pointer;
}
.steps-bar :deep(.el-step__title) {
  font-size: 13px;
}
.steps-bar :deep(.el-step__description) {
  font-size: 12px;
}
.flow-error {
  margin-top: var(--space-2);
}
</style>
