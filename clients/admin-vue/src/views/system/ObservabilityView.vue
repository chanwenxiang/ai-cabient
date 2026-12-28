<template>
  <div class="observability">
    <div class="obs-header">
      <div>
        <h2>
          日志中心
          <HelpTip
            content="服务日志与链路追踪。日志按主题拆成 6 个页签（含错误计数与运营概览），切换上方页签即可；与「DevOps 中心」共用同一个看板，这里直达日志。请从本页入口进入；若看板区显示后台首页而非看板，说明当前环境看板入口未配置或路由未生效，请联系运维，不要在框内重复登录。"
            aria-label="日志中心说明"
          />
        </h2>
      </div>
      <div class="obs-actions">
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新状态</el-button>
        <el-button v-if="grafanaOnline" type="primary" link @click="openInNewTab">
          新窗口打开
        </el-button>
      </div>
    </div>

    <el-empty
      v-if="loadFailed"
      class="obs-alert"
      :image-size="64"
      description="运维看板信息加载失败（不是「Grafana 未启动」）：接口 403/5xx 或网络故障时无法判断 Grafana 状态，请重试。"
    >
      <el-button size="small" @click="load">重试</el-button>
    </el-empty>

    <el-empty
      v-else-if="!loading && !grafanaOnline"
      class="obs-alert"
      :image-size="64"
      description="Grafana 未启动或未配置，无法嵌入看板（仅内网部署时远程不可达）。请联系运维确认看板与日志服务及入口配置。"
    />

    <el-card class="obs-panel" shadow="never">
      <template #header>
        <div class="obs-panel-head">
          <el-radio-group v-model="activeBoard" size="small">
            <el-radio-button v-for="b in boards" :key="b.key" :value="b.key">
              {{ b.title }}
            </el-radio-button>
          </el-radio-group>
          <HelpTip :content="activeBoardMeta.hint" aria-label="当前看板说明" />
        </div>
      </template>
      <div ref="frameWrap" class="obs-frame-wrap">
        <!-- 只挂当前页签一个 iframe：6 个同时加载会并发打看板且互相抢会话/高度测量 -->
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
          @load="onFrameLoad"
          :key="activeBoard"
          :src="activeBoardMeta.kioskUrl"
          :title="activeBoardMeta.title"
          class="obs-frame"
          scrolling="no"
          referrerpolicy="no-referrer"
        />
        <el-empty v-else-if="loading" description="正在加载看板状态…" />
        <el-empty v-else-if="loadFailed" description="运维看板信息加载失败，请点上方刷新重试" />
        <el-empty
          v-else
          description="Grafana 未启动或未配置（仅内网部署时远程不可达），无法嵌入看板"
        />
      </div>
    </el-card>

    <el-card class="obs-tips" shadow="never">
      <template #header>
        <div class="obs-panel-head">
          <span>排查提示</span>
        </div>
      </template>
      <ul class="obs-tip-list">
        <li><b>故障先看「错误与告警」</b>，再用「全栈日志流」按服务与关键词缩小范围。</li>
        <li><b>单次请求</b>：把日志中的追踪编号粘到「一次调用追踪」，按时间串起整条链路。</li>
        <li>
          <b>看板打不开</b
          >：若显示未配置/仅内网或跳回后台首页，说明当前环境入口未生效，请联系运维确认，不要反复刷新或在框内重复登录。
        </li>
      </ul>
      <p class="hint obs-warn">
        注意：日志保留时长以运维配置为准，服务停机期间的日志可能缺失；日志里有追踪编号不代表该链路已完整上报。
      </p>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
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
  url: string;
  online: boolean;
}

interface DevOpsHub {
  tools: DevOpsTool[];
  githubUrl: string;
  grafanaEmbedPath?: string | null;
}

interface Board {
  key: string;
  title: string;
  hint: string;
  /** kiosk（纯净）视图，用于 iframe 嵌入 */
  kioskUrl: string;
  /** 完整 Grafana 视图，用于新窗口打开 */
  viewUrl: string;
}

const hub = ref<DevOpsHub | null>(null);
const loading = ref(false);
const activeBoard = ref('stream');
const frameState = ref<GrafanaFrameState>('loading');
const grafanaFrame = ref<HTMLIFrameElement | null>(null);
let frameTimer: ReturnType<typeof setTimeout> | undefined;

function onFrameLoad() {
  fitFrames();
  if (frameTimer) clearTimeout(frameTimer);
  // 同 DevOpsHub：blank/unknown 周期重探，慢加载误报空白须能自愈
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

const grafanaTool = computed(() => hub.value?.tools.find((t) => t.id === 'grafana'));
const grafanaOnline = computed(() => grafanaTool.value?.online ?? false);

/**
 * 只取后端下发 URL 的 path 部分（如 /devops/grafana）再拼看板路径。
 * 不硬编码 host：绝对 URL 里的 localhost 换成别的访问地址就会指向错误的主机，
 * 而同源相对路径在任何访问入口下都成立。
 */
const grafanaPath = computed(() => {
  const raw = grafanaTool.value?.url || '';
  try {
    const parsed = new URL(raw);
    const host = parsed.hostname.toLowerCase();
    const pageIsLocal = ['localhost', '127.0.0.1', '::1'].includes(window.location.hostname);
    const toolIsLocal =
      host === 'localhost' || host === '::1' || host.startsWith('127.') || host.endsWith('.local');
    // 远程访问时不采信本机/内网工具地址的路径，统一走同源嵌入入口；入口未生效时页面已有明确提示。
    if (toolIsLocal && !pageIsLocal) return '/devops/grafana';
    return parsed.pathname.replace(/\/$/, '') || '/devops/grafana';
  } catch {
    return '/devops/grafana';
  }
});

const boards = computed<Board[]>(() => {
  const base = grafanaPath.value;
  const query = 'orgId=1&kiosk=tv&theme=light';
  const page = (key: string, uid: string, title: string, hint: string): Board => ({
    key,
    title,
    hint,
    kioskUrl: `${base}/d/${uid}/?${query}`,
    viewUrl: `${base}/d/${uid}/?orgId=1&theme=light`
  });
  return [
    page(
      'stream',
      'ai-cabinet-logs-stream',
      '全栈日志流',
      '原始日志，不预过滤：服务可多选，关键词可做包含过滤'
    ),
    page(
      'errors',
      'ai-cabinet-logs-errors',
      '错误与告警',
      '只看错误、警告与异常行 —— 排查故障先看这页'
    ),
    page(
      'rate',
      'ai-cabinet-logs-rate',
      '日志速率',
      '每服务日志行速率（行/秒）：突增＝刷屏或重试风暴，骤降＝服务卡住'
    ),
    page(
      'errorcount',
      'ai-cabinet-logs-errorcount',
      '错误计数',
      '5 分钟内错误日志行数（注意：这是日志计数，不是业务失败率）'
    ),
    page(
      'trace',
      'ai-cabinet-logs-trace',
      '一次调用追踪',
      '粘贴追踪编号，把这次调用的日志按时间串起来'
    ),
    page(
      'overview',
      'ai-cabinet-overview',
      '运营概览',
      '指标概览：开门成功率、设备在线、对账不一致、设备消息链路等'
    )
  ];
});

const activeBoardMeta = computed(
  () => boards.value.find((b) => b.key === activeBoard.value) ?? boards.value[0]
);

/** 🔴 失败态：原实现无 catch ⇒ hub 为 null，页面把「接口 403/网络故障」说成「Grafana 未启动」 */
const loadFailed = ref(false);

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

function openInNewTab() {
  window.open(activeBoardMeta.value.viewUrl, '_blank', 'noopener,noreferrer');
}

/**
 * 消除 iframe 内滚动条：后台页与 Grafana 都经同一个 gateway（同源），
 * 可读 iframe 文档里的真实内容高度，把 iframe 撑到与内容齐平 —— 只留外层页面一条滚动条。
 *
 * ⚠️ 不能量 `documentElement.scrollHeight`：Grafana 给 html/body/main 都设了 `height:100%`，
 * 这个值恒等于 iframe 自身高度（实测视口 640 时内容实际需要 960，它仍返回 640），
 * 照它设高就是原样保持、内部照旧滚。必须量**面板元素的几何底边**。
 */
function measureContentHeight(doc: Document): number {
  const scrolled = doc.scrollingElement?.scrollTop ?? 0;
  let bottom = 0;
  doc.querySelectorAll<HTMLElement>('[data-panelid]').forEach((el) => {
    const rect = el.getBoundingClientRect();
    if (rect.height <= 0) return;
    bottom = Math.max(bottom, rect.bottom + scrolled);
  });
  // 面板下方留 16px 呼吸位；仪表盘没有面板（加载中）时返回 0 表示「这次不调」
  return bottom > 0 ? Math.ceil(bottom + 16) : 0;
}

function fitFrames() {
  document.querySelectorAll<HTMLIFrameElement>('.obs-frame').forEach((frame) => {
    if (frame.offsetWidth === 0) return; // v-show 隐藏的页签不参与测量
    let height = 0;
    try {
      const doc = frame.contentDocument;
      if (!doc || !doc.documentElement) throw new Error('no doc');
      height = measureContentHeight(doc);
    } catch {
      /* 跨源（如绕过 gateway 直连容器端口）取不到文档 ⇒ 退回可滚动 */
      frame.setAttribute('scrolling', 'auto');
      return;
    }
    frame.setAttribute('scrolling', 'no');
    if (height < 200) return;
    // 只在真的有差异时改，避免每次轮询都触发重排
    const current = parseFloat(frame.style.height || '0');
    if (Math.abs(current - height) > 4) frame.style.height = `${height}px`;
  });
}

let fitTimer: ReturnType<typeof setInterval> | undefined;

watch(activeBoard, () => {
  frameState.value = 'loading';
  nextTick(fitFrames);
});

onMounted(() => {
  load();
  // Grafana 异步加载面板数据，内容高度会变化：轮询兜底，直到卸载
  fitTimer = setInterval(fitFrames, 1500);
});

onBeforeUnmount(() => {
  if (fitTimer) clearInterval(fitTimer);
  if (frameTimer) clearTimeout(frameTimer);
});
</script>

<style scoped>
.observability {
  padding: var(--space-4);
}

.obs-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-3);
}

.obs-header h2 {
  margin: 0 0 var(--space-1);
}

.obs-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.obs-alert {
  margin-bottom: var(--space-3);
}

.obs-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}

/* 日志按主题拆成 5 页 + 运营概览，共 6 个页签：窄屏时允许换行，不要横向溢出 */
.obs-panel-head :deep(.el-radio-group) {
  flex-wrap: wrap;
  row-gap: 6px;
}

.obs-frame-wrap {
  /* 不再当「框」：背景透明、不裁剪，高度由 fitFrames 撑到 iframe 内容高度 */
  min-height: 320px;
}

/* iframe 与卡片边缘齐平，视觉上「长」在页面里而不是嵌在一个盒子里 */
.obs-panel :deep(.el-card__body) {
  padding: 0;
}

.obs-frame {
  width: 100%;
  height: 640px; /* 兜底：同源测量不可用时使用 */
  border: 0;
  display: block;
  overflow: hidden;
}

.obs-tips {
  margin-top: var(--space-4);
}

.obs-tip-list {
  margin: 0;
  padding-left: 18px;
  line-height: 1.9;
}

.obs-tip-list code {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--el-fill-color-light);
  font-size: var(--admin-font-size-table);
}

.obs-warn {
  margin-bottom: 0;
}
</style>
