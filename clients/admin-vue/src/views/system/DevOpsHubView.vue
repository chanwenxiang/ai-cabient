<template>
  <div class="devops-hub">
    <div class="devops-header">
      <div>
        <h2>
          DevOps 中心
          <HelpTip
            content="监控、CI/CD 与代码质量工具统一入口（集成在运营后台内）。"
            aria-label="DevOps 中心说明"
          />
        </h2>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="load">刷新状态</el-button>
    </div>

    <el-empty
      v-if="loadFailed"
      description="运维工具信息加载失败，无法判断各工具状态（不是「工具未启动」），请重试"
    >
      <el-button size="small" @click="load">重试</el-button>
    </el-empty>
    <el-empty
      v-else-if="!loading && tools.length === 0"
      description="暂无运维工具：当前环境可能未配置或已关闭运维中心，请联系运维确认"
    />

    <el-row v-else :gutter="16" class="tool-grid">
      <el-col v-for="tool in tools" :key="tool.id" :xs="24" :sm="12" :md="8" :lg="6">
        <el-card shadow="hover" class="tool-card">
          <div class="tool-card-head">
            <span class="tool-name">{{ displayName(tool) }}</span>
            <el-tag :type="tool.online ? 'success' : 'info'" size="small">{{
              tool.statusHint || (tool.online ? '在线' : '未检测到服务')
            }}</el-tag>
          </div>
          <p class="tool-desc">{{ tool.description || '暂无说明' }}</p>
          <div class="tool-actions">
            <el-button
              v-if="toolUrlReachable(tool)"
              type="primary"
              link
              @click="openExternal(tool.url)"
            >
              新窗口打开
            </el-button>
            <span v-else-if="tool.id !== 'github'" class="tool-unreachable">
              未配置远程入口（仅内网可达）
            </span>
            <el-button
              v-if="tool.id === 'sonarqube'"
              v-hasPermi="['ops:devops:scan']"
              type="warning"
              link
              :loading="sonarScanning"
              :disabled="!tool.online || sonarScanning"
              @click="triggerSonarScan"
            >
              重跑 Sonar
            </el-button>
            <el-button
              v-if="tool.id === 'grafana' && grafanaEmbedPath"
              type="primary"
              link
              @click="scrollToGrafana"
            >
              下方嵌入看板
            </el-button>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-card class="prom-helper" shadow="never">
      <template #header>
        <div class="grafana-panel-head">
          <span>Prometheus 常用查询（中文）</span>
          <HelpTip
            content="官方 UI 仅英文；点下方按钮会打开 Prometheus 并自动填入查询。日常看图请用上方「Grafana」（已默认中文界面）。Prometheus 适合临时 PromQL 调试。"
            aria-label="Prometheus 查询说明"
          />
        </div>
      </template>
      <div class="prom-query-grid">
        <el-button
          v-for="q in promQueries"
          :key="q.label"
          :disabled="!prometheusUrl"
          @click="openPromQuery(q.expr)"
        >
          {{ q.label }}
        </el-button>
      </div>
      <p v-if="loadFailed" class="hint prom-note">
        运维工具信息加载失败，暂时无法判断 Prometheus 入口，请点上方刷新重试。
      </p>
      <p v-else-if="!loading && !prometheusUrl" class="hint prom-note">
        Prometheus 未配置远程入口（仅内网可达），远程访问时查询按钮不可用；日常看图请用下方看板。
      </p>
    </el-card>

    <el-card v-if="grafanaEmbedPath" ref="grafanaSection" class="grafana-panel" shadow="never">
      <template #header>
        <div class="grafana-panel-head">
          <span>Grafana · AI Cabinet 运营概览</span>
          <HelpTip
            content="同源嵌入；如提示登录，请使用运维开通的看板账号（后台不展示口令）。请从本页入口进入；若看板区显示后台首页而非看板，说明当前环境看板入口未配置或路由未生效，请联系运维，不要在框内重复登录。"
            aria-label="Grafana 嵌入说明"
          />
        </div>
      </template>
      <div class="grafana-frame-wrap">
        <InlineNotice
          v-if="grafanaOnline && !loadFailed && frameState !== 'ok' && frameState !== 'loading'"
          :title="grafanaFrameMessage(frameState)"
          type="warning"
          show-icon
          :closable="false"
        />
        <iframe
          v-if="grafanaOnline && !loadFailed"
          ref="grafanaFrame"
          :src="grafanaEmbedPath"
          title="Grafana Dashboard"
          class="grafana-frame"
          referrerpolicy="no-referrer"
          @load="onFrameLoad"
        />
        <el-empty
          v-else-if="loadFailed"
          description="运维看板信息加载失败（不是「Grafana 未启动」），请点上方刷新重试"
        />
        <el-empty
          v-else
          description="Grafana 未启动或未配置（仅内网部署时远程不可达），请联系运维确认看板服务与入口配置"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';

import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import {
  grafanaFrameMessage,
  probeGrafanaFrame,
  type GrafanaFrameState
} from '@/utils/grafana-frame';
interface DevOpsTool {
  id: string;
  name: string;
  description: string;
  url: string;
  embedUrl?: string | null;
  online: boolean;
  statusHint: string;
}

interface DevOpsHub {
  tools: DevOpsTool[];
  githubUrl: string;
  grafanaEmbedPath?: string | null;
}

interface SonarScanResult {
  accepted: boolean;
  jobName: string;
  queueUrl?: string | null;
  actionsUrl?: string | null;
  sonarDashboardUrl?: string | null;
  message: string;
}

const NAME_ZH: Record<string, string> = {
  grafana: 'Grafana 看板',
  prometheus: 'Prometheus 指标',
  sonarqube: 'SonarQube 代码质量',
  github: 'GitHub Actions'
};

const promQueries = [
  { label: '服务是否在线', expr: 'up' },
  { label: '在线设备数', expr: 'cabinet_devices_online' },
  { label: '设备总数', expr: 'cabinet_devices_count' },
  {
    // MA-439（2026-12-05）：离线率分母用 activated（曾心跳过的设备），与 Prometheus
    // DeviceOfflineRateHigh 同一口径。用全量设备数时，未激活的新柜机会把离线率钉在 100%。
    label: '设备离线率',
    expr: '(cabinet_devices_activated_count - cabinet_devices_online) / cabinet_devices_activated_count'
  },
  { label: '开门成功速率', expr: 'rate(cabinet_door_open_total{result="success"}[5m])' },
  { label: '开门失败速率', expr: 'rate(cabinet_door_open_total{result="failure"}[5m])' },
  {
    label: '结算失败率',
    expr: 'sum(rate(cabinet_settlement_total{result="failure"}[5m])) / sum(rate(cabinet_settlement_total[5m]))'
  },
  { label: 'MQTT 转发失败', expr: 'sum(rate(device_trade_forward_total{result="failure"}[5m]))' }
];

const loading = ref(false);
const sonarScanning = ref(false);
const hub = ref<DevOpsHub | null>(null);
const grafanaSection = ref<{ $el?: HTMLElement } | null>(null);

const tools = computed(() => hub.value?.tools ?? []);
const grafanaEmbedPath = computed(() => hub.value?.grafanaEmbedPath || '');
const grafanaOnline = computed(() => tools.value.find((t) => t.id === 'grafana')?.online ?? false);
const loadFailed = ref(false);
const frameState = ref<GrafanaFrameState>('loading');
const grafanaFrame = ref<HTMLIFrameElement | null>(null);
let frameTimer: ReturnType<typeof setTimeout> | undefined;

const prometheusUrl = computed(() => {
  if (loadFailed.value) return '';
  const tool = tools.value.find((t) => t.id === 'prometheus');
  // 不回退本机地址：远程访问后台时本机地址指向访问者自己的电脑，必错且暴露内部口径。
  return tool && toolUrlReachable(tool) ? tool.url : '';
});

function displayName(tool: DevOpsTool) {
  // 未知工具不原样显示服务端英文名，统一中文兜底，避免内部代号直出。
  return NAME_ZH[tool.id] || '其它运维工具';
}

function isLocalUrl(url: string) {
  try {
    const host = new URL(url).hostname.toLowerCase();
    return (
      host === 'localhost' ||
      host === '::1' ||
      host.startsWith('127.') ||
      host.startsWith('10.') ||
      host.startsWith('192.168.') ||
      /^172\.(1[6-9]|2\d|3[01])\./.test(host) ||
      host === '0.0.0.0' ||
      host.startsWith('169.254.') ||
      /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(host) ||
      host.startsWith('fc') ||
      host.startsWith('fd') ||
      /^fe[89ab]/.test(host) ||
      (!host.includes('.') && !host.includes(':')) ||
      host.endsWith('.local') ||
      host.endsWith('.internal') ||
      host.endsWith('.lan') ||
      host.endsWith('.home') ||
      host.endsWith('.corp')
    );
  } catch {
    return false;
  }
}

function toolUrlReachable(tool: DevOpsTool) {
  if (!tool.url) return false;
  const pageIsLocal = ['localhost', '127.0.0.1', '::1'].includes(window.location.hostname);
  return pageIsLocal || !isLocalUrl(tool.url);
}

/** 🔴 失败态：原实现无 catch ⇒ hub 为 null，页面把「接口 403/网络故障」说成「Grafana 未启动」 */

function onFrameLoad() {
  if (frameTimer) clearTimeout(frameTimer);
  // Grafana 应用异步挂载：load 后周期重探，blank/unknown 可能是慢加载，
  // 只探一次会把误报空白钉死在页面上（看板随后正常也不恢复）。
  let attempts = 0;
  const probe = () => {
    if (!grafanaFrame.value) return;
    const state = probeGrafanaFrame(grafanaFrame.value);
    frameState.value = state;
    attempts += 1;
    if ((state === 'blank' || state === 'unknown') && attempts < 6) {
      frameTimer = setTimeout(probe, 2500);
    }
  };
  frameTimer = setTimeout(probe, 2500);
}

async function load() {
  loading.value = true;
  frameState.value = 'loading';
  if (frameTimer) clearTimeout(frameTimer);
  frameTimer = setTimeout(() => {
    if (frameState.value === 'loading' && grafanaOnline.value) frameState.value = 'timeout';
  }, 20000);
  try {
    hub.value = await api.request<DevOpsHub>(AdminEndpoints.devopsHub, 'GET');
    loadFailed.value = false;
  } catch (e: unknown) {
    loadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '运维看板信息加载失败');
  } finally {
    loading.value = false;
  }
}

async function triggerSonarScan() {
  try {
    await ElMessageBox.confirm(
      '将排队一次代码质量全量扫描。扫描需数分钟，期间可继续使用后台。',
      '重跑 Sonar 扫描',
      { type: 'warning', confirmButtonText: '开始扫描', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  sonarScanning.value = true;
  try {
    const result = await api.request<SonarScanResult>(AdminEndpoints.devopsSonarScan, 'POST');
    if (!result.accepted) {
      ElMessage.warning(result.message || '扫描未被接受，请稍后重试');
      return;
    }
    ElMessage.success(
      result.accepted
        ? '已提交代码质量扫描，完成后可在 SonarQube 查看'
        : result.message || '扫描未被接受'
    );
    const actionsUrl = result.actionsUrl || result.queueUrl;
    if (actionsUrl) {
      await ElMessageBox.confirm('是否打开 GitHub Actions 查看进度？', '已提交', {
        confirmButtonText: '打开 Actions',
        cancelButtonText: '稍后再看',
        type: 'success'
      })
        .then(() => openExternal(actionsUrl))
        .catch(() => undefined);
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '触发扫描失败');
  } finally {
    sonarScanning.value = false;
  }
}

// §05#37（2026-12-06）：tool.url 与 actionsUrl 都是**服务端下发的任意串**，
// 原实现 window.open 不做任何校验 —— javascript:/data: 伪协议、file: 都会被当链接打开，
// 运营台登录态下的 XSS 落地点。收窄：只放行 http(s) 绝对地址，其余一律拒绝并提示。
function openExternal(url: string) {
  let parsed: URL;
  try {
    parsed = new URL(url, window.location.origin);
  } catch {
    return;
  }
  if (parsed.username || parsed.password) return;
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    // 非常规协议不弹窗不报错——正常使用不会走到这里，走到就是有人在喂非法串
    return;
  }
  window.open(parsed.toString(), '_blank', 'noopener,noreferrer');
}

function openPromQuery(expr: string) {
  if (!prometheusUrl.value) {
    ElMessage.warning('Prometheus 未配置远程入口（仅内网可达），无法打开查询');
    return;
  }
  const base = prometheusUrl.value.replace(/\/$/, '');
  const url = `${base}/graph?g0.expr=${encodeURIComponent(expr)}&g0.tab=0&g0.range_input=1h`;
  openExternal(url);
}

function scrollToGrafana() {
  grafanaSection.value?.$el?.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

onMounted(load);
onBeforeUnmount(() => {
  if (frameTimer) clearTimeout(frameTimer);
});
</script>

<style scoped>
.devops-hub {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.devops-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
}

.devops-header h2 {
  margin: 0 0 var(--space-1);
  font-size: var(--admin-font-size-display);
}

.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
}

.tool-grid {
  margin-top: var(--space-1);
}

.tool-card {
  min-height: 140px;
}

.tool-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}

.tool-name {
  font-weight: 600;
}

.tool-desc {
  margin: 0 0 var(--space-3);
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
  min-height: 36px;
}

.tool-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
}

.tool-unreachable {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
}

.grafana-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.prom-query-grid {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.prom-note {
  margin-top: var(--space-3);
}

.grafana-frame-wrap {
  min-height: 480px;
  background: var(--el-fill-color-light);
  border-radius: 8px;
  overflow: hidden;
}

.grafana-frame {
  width: 100%;
  height: 520px;
  border: 0;
  display: block;
}
</style>
