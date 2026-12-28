<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >参数配置<HelpTip
                content="系统键值配置；支持导入导出。告警族键只在告警规则页维护，本页不再重复展示与写入。"
                aria-label="参数配置说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:config:edit']" type="primary" @click="openCreate"
            >新增</el-button
          >
        </div>
      </div>
    </template>

    <el-card class="brand-card" shadow="never">
      <template #header>
        <div class="brand-card-head">
          <span>品牌外观</span>
          <HelpTip
            content="用于登录页、侧栏与浏览器标题；保存后刷新页面即可生效。"
            aria-label="品牌外观说明"
          />
        </div>
      </template>
      <el-form label-width="auto" class="brand-form" @submit.prevent="saveBrand">
        <el-form-item label="品牌标志">
          <div class="brand-logo-row">
            <div class="brand-logo-preview">
              <img v-if="brandForm.logoUrl" :src="brandForm.logoUrl" alt="品牌标志" />
              <span v-else>{{ brandMarkPreview }}</span>
            </div>
            <el-upload
              v-if="auth.hasPerm('ops:config:edit')"
              :show-file-list="false"
              accept="image/jpeg,image/png,image/webp,image/gif"
              :http-request="uploadBrandLogo"
              :disabled="brandLogoUploading"
            >
              <el-button :loading="brandLogoUploading">上传标志</el-button>
            </el-upload>
            <el-button
              v-if="brandForm.logoUrl && auth.hasPerm('ops:config:edit')"
              link
              type="danger"
              @click="brandForm.logoUrl = ''"
              >清除</el-button
            >
          </div>
        </el-form-item>
        <el-form-item label="主标题" required>
          <el-input v-model="brandForm.title" maxlength="64" placeholder="例如：AI开门柜" />
        </el-form-item>
        <el-form-item label="副标题">
          <el-input v-model="brandForm.subtitle" maxlength="64" placeholder="例如：运营管理系统" />
        </el-form-item>
        <el-form-item label="侧栏标题">
          <el-input
            v-model="brandForm.sidebarTitle"
            maxlength="64"
            placeholder="例如：AI开门柜运营"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            v-hasPermi="['ops:config:edit']"
            type="primary"
            :loading="brandSaving"
            @click="saveBrand"
            >保存品牌</el-button
          >
        </el-form-item>
      </el-form>
    </el-card>

    <el-card class="brand-card" shadow="never">
      <template #header>
        <div class="brand-card-head">
          <span>将邑接入（租户级）</span>
          <span class="hint">⚠️ 影响租户全部柜机</span>
          <HelpTip
            content="一次下发覆盖租户下全部柜子的上报/WS 地址；对厂商云共享状态生效，所有柜机随之切换。"
            aria-label="将邑接入说明"
          />
        </div>
      </template>
      <el-form label-width="auto" class="brand-form" @submit.prevent="saveJiangyiDomain">
        <el-form-item label="http地址" required>
          <el-input
            v-model="jiangyiForm.domain"
            maxlength="256"
            placeholder="设备请求地址，须含 /jiangyi/api 尾段，如 https://gate.example.com/jiangyi/api"
            clearable
          />
        </el-form-item>
        <el-form-item label="WebSocket 地址">
          <el-input
            v-model="jiangyiForm.socketUrl"
            maxlength="256"
            placeholder="留空自动推导为 wss://<域名>/websocket/device/"
            clearable
          />
        </el-form-item>
        <el-form-item>
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="primary"
            :loading="jiangyiSaving"
            @click="saveJiangyiDomain"
            >下发到将邑云</el-button
          >
          <span v-if="jiangyiPushedAt" class="hint">
            最近下发：{{ formatDateTime(jiangyiPushedAt) }}
          </span>
        </el-form-item>
      </el-form>
    </el-card>

    <el-card class="brand-card" shadow="never">
      <template #header>
        <div class="brand-card-head">
          <span>风控自动拉黑</span>
          <HelpTip
            content="统计最近 7 天内纠纷次数；达到阈值后自动拉黑。数值单位是次数，不是天数。"
            aria-label="风控自动拉黑阈值说明"
          />
        </div>
      </template>
      <el-form label-width="auto" class="brand-form" @submit.prevent="saveRiskRuntimeConfig">
        <el-form-item label="7天纠纷拉黑阈值">
          <el-input-number
            v-model="riskRuntimeConfig.maxDisputesPer7Days"
            :min="1"
            :precision="0"
            :disabled="!canEditRiskConfig || riskRuntimeConfigSaving || riskConfigLoadFailed"
            controls-position="right"
          />
          <span class="runtime-config-unit">次 / 7 天</span>
          <span v-if="riskConfigLoadFailed" class="runtime-config-source">
            当前阈值加载失败（上方数字不是现行值），请刷新页面重试，加载成功前不可保存
          </span>
          <span v-else class="runtime-config-source">
            {{ riskRuntimeConfig.source === 'DATABASE' ? '后台配置' : '启动配置' }} · 默认
            {{ riskRuntimeConfig.defaultMaxDisputesPer7Days }} 次
          </span>
        </el-form-item>
        <el-form-item>
          <el-button
            v-if="canEditRiskConfig"
            type="primary"
            :disabled="riskConfigLoadFailed"
            :loading="riskRuntimeConfigSaving"
            @click="saveRiskRuntimeConfig"
            >保存并运行期生效</el-button
          >
        </el-form-item>
      </el-form>
    </el-card>

    <!-- 危险配置双人复核与破窗（紧急）：保存危险键返回 409 后在此待批，另一管理员批准才生效。
         超管常驻可见本卡（无待复核单也展示破窗步骤），避免紧急时找不到破窗入口；
         破窗按钮仍只在「本人申请 + 超管 + 无可用复核人」时出现在待复核单行内（后端同口径校验）。 -->
    <el-card
      v-if="pendingChangeRequests.length || auth.isSuperAdmin || pendingLoadFailed"
      id="config-break-glass"
      class="brand-card"
      shadow="never"
    >
      <template #header>
        <div class="brand-card-head">
          <span>危险配置复核与破窗（紧急）· 待复核 {{ pendingChangeRequests.length }} 单</span>
          <HelpTip
            content="危险配置保存后不立即生效，须另一管理员批准；申请人不能批准/驳回自己的变更。无可用复核人时，超级管理员申请人可在此对本人待复核单破窗（二次确认+TOTP+理由，1 小时后生效、窗口内可撤回）。"
            aria-label="双人复核与破窗说明"
          />
          <el-button
            link
            type="primary"
            :loading="pendingChangeLoading"
            @click="loadPendingChangeRequests"
            >刷新</el-button
          >
        </div>
      </template>
      <!-- 即时提示：行内警告块替代常驻 el-alert（横幅棘轮只降不升，2026-12-25） -->
      <div v-if="pendingLoadFailed" class="reviewer-warning">
        待复核单加载失败：当前列表不是完整状态（不代表无待复核单），请点右上角刷新重试。
      </div>
      <div v-if="reviewerAvailabilityUnknown" class="reviewer-warning">
        复核人可用状态查询失败：是否有可用复核人未知，破窗是否开放以提交时后端校验为准。
      </div>
      <div v-if="reviewerWarning" class="reviewer-warning">{{ reviewerWarning }}</div>
      <div v-if="!pendingChangeRequests.length && !pendingLoadFailed" class="reviewer-warning">
        当前无待复核单。破窗入口在此：先在下方保存危险配置生成待复核单；若当时无可用复核人，
        超级管理员（申请人本人）会在该单行内看到「破窗」按钮，填写理由并通过 TOTP 二次确认后 1
        小时延迟生效，窗口内可撤回。有可用复核人时破窗不开放，请走双人复核批准。
      </div>
      <el-table
        v-if="pendingChangeRequests.length"
        v-loading="pendingChangeLoading"
        :data="pendingChangeRequests"
        border
        size="small"
      >
        <el-table-column label="复核单" width="90" class-name="col-text">
          <template #default="{ row }">#{{ row.requestId }}</template>
        </el-table-column>
        <el-table-column label="配置键" min-width="200" class-name="col-text">
          <template #default="{ row }">
            <span class="cell-id">{{ row.configKey }}</span>
            <el-tag v-if="row.action === 'DELETE'" type="danger" size="small">删除</el-tag>
            <el-tag v-if="row.status === 'BREAK_GLASS_PENDING'" type="warning" size="small">
              破窗待生效 {{ row.effectiveAt ? formatDateTime(row.effectiveAt) : '' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="变更" min-width="220" class-name="col-text">
          <template #default="{ row }">
            {{ row.oldValue ?? '（未配置）' }} →
            {{ row.action === 'DELETE' ? '（删除）' : (row.newValue ?? '（空）') }}
          </template>
        </el-table-column>
        <el-table-column label="申请人" width="100" class-name="col-text">
          <template #default="{ row }">{{ row.requesterId }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="168" class-name="col-text">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column
          label="操作"
          width="280"
          align="center"
          class-name="col-action"
          fixed="right"
        >
          <template #default="{ row }">
            <el-tag
              v-if="row.status === 'PENDING' && String(row.requesterId) === auth.userId"
              size="small"
              type="info"
              >本人申请，待他人复核</el-tag
            >
            <el-button
              v-if="row.status === 'PENDING' && String(row.requesterId) !== auth.userId"
              v-hasPermi="['ops:config:edit']"
              link
              type="primary"
              :loading="reviewingId === row.requestId"
              @click="onReviewChangeRequest(row, true)"
              >批准</el-button
            >
            <el-button
              v-if="row.status === 'PENDING' && String(row.requesterId) !== auth.userId"
              v-hasPermi="['ops:config:edit']"
              link
              type="danger"
              :loading="reviewingId === row.requestId"
              @click="onReviewChangeRequest(row, false)"
              >驳回</el-button
            >
            <el-button
              v-if="String(row.requesterId) === auth.userId"
              link
              type="warning"
              :loading="reviewingId === row.requestId"
              @click="onWithdrawChangeRequest(row)"
              >撤回</el-button
            >
            <el-button
              v-if="
                row.status === 'PENDING' &&
                String(row.requesterId) === auth.userId &&
                auth.isSuperAdmin &&
                (reviewerWarning || reviewerAvailabilityUnknown)
              "
              link
              type="danger"
              :loading="reviewingId === row.requestId"
              @click="onBreakGlassChangeRequest(row)"
              >破窗（紧急）</el-button
            >
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="配置键 / 值 / 说明（告警键、破窗、危险配置也可搜）"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item v-if="flagGroups.length" label="功能分组" class="filter-item-sm">
        <el-select
          v-model="groupFilter"
          clearable
          placeholder="全部分组"
          @change="onGroupFilterChange"
        >
          <el-option v-for="g in flagGroups" :key="g" :label="g" :value="g" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div v-if="alertKeySearchHint" class="reviewer-warning">
      {{ alertKeySearchHint }}在「告警规则」页维护（本页不重复展示告警族键）。
      <el-button link type="primary" @click="goAlertRules">去告警规则填写</el-button>
    </div>
    <div v-if="breakGlassSearchHint" class="reviewer-warning">
      <template v-if="auth.isSuperAdmin || pendingChangeRequests.length">
        破窗（紧急）入口在上方「危险配置复核与破窗（紧急）」卡：保存危险配置生成待复核单后，
        无可用复核人时超管申请人在单行内点「破窗（紧急）」（理由+TOTP，1 小时后生效）。
        <el-button link type="primary" @click="scrollToBreakGlassCard">定位到复核卡</el-button>
      </template>
      <template v-else>
        危险配置复核与破窗（紧急）仅超级管理员可见：普通账号无待复核单时不展示复核卡，
        也不能破窗；紧急变更请联系超级管理员处理（保存危险配置后由另一管理员复核批准）。
      </template>
    </div>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="configKey"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          actions-testid="system-config"
          empty-text="暂无参数"
          :csv="csvOptions"
          @action="onRowAction"
        >
          <el-table-column label="配置键" min-width="200" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.configKey }}</span>
              <el-tooltip
                v-if="flagByKey[row.configKey]?.deprecated"
                :content="flagByKey[row.configKey]?.deprecatedNote || '已废弃，请勿使用'"
                placement="top"
              >
                <el-tag type="danger" size="small" class="flag-deprecated-tag">已废弃</el-tag>
              </el-tooltip>
            </template>
          </el-table-column>
          <el-table-column label="功能分组" min-width="130">
            <template #default="{ row }">{{ groupOf(row.configKey) || '—' }}</template>
          </el-table-column>
          <el-table-column label="说明" min-width="160" class-name="col-text">
            <template #default="{ row }">{{ row.description || '无说明' }}</template>
          </el-table-column>
          <el-table-column label="配置值" min-width="200" class-name="col-text">
            <template #default="{ row }">{{ row.configValue || '无' }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="更新时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.updatedAt) }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <!-- F1 策略版本：某配置键的变更历史（旧值/新值/操作人），可回滚到任一历史版本 -->
    <el-drawer v-model="historyVisible" :title="`变更历史 · ${historyKey}`" size="680px">
      <el-table v-loading="historyLoading" :data="historyRows" border size="small">
        <el-table-column label="变更时间" width="150" class-name="col-text">
          <template #default="{ row }">
            <span>{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作人" width="100" class-name="col-text">
          <template #default="{ row }">
            <span>{{ row.operatorName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="变更前" class-name="col-text">
          <template #default="{ row }">
            <span>{{ historyValueText(row.oldValue) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="变更后" class-name="col-text">
          <template #default="{ row }">
            <span>{{ historyValueText(row.newValue, true) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="操作"
          width="90"
          align="center"
          class-name="col-action"
          fixed="right"
        >
          <template #default="{ row }">
            <el-button
              v-hasPermi="['ops:config:edit']"
              link
              type="primary"
              :disabled="row.oldValue === null || String(row.oldValue).includes('****')"
              :title="
                String(row.oldValue ?? '').includes('****')
                  ? '旧值已脱敏存储，不可直接回滚，请手工重新配置'
                  : ''
              "
              :loading="rollingBackId === row.historyId"
              @click="onRollback(row)"
              >回滚</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty
        v-if="!historyLoading && !historyRows.length"
        :description="historyLoadFailed ? '变更历史加载失败，请关闭后重试' : '暂无变更记录'"
      />
    </el-drawer>

    <el-dialog v-model="dialogVisible" :title="creating ? '新增参数' : '编辑参数'" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="配置键" required>
          <el-input
            v-model="form.configKey"
            :disabled="!creating"
            placeholder="例如 consumer.service_phone"
          />
        </el-form-item>
        <el-form-item label="配置值" required>
          <el-select
            v-if="valueOptions.length"
            v-model="form.configValue"
            filterable
            allow-create
            default-first-option
            style="width: 100%"
            placeholder="选择或输入"
          >
            <el-option
              v-for="opt in valueOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
          <el-input v-else v-model="form.configValue" type="textarea" :rows="3" />
        </el-form-item>
        <el-form-item v-if="flagByKey[form.configKey.trim()]" label="取值提示">
          <span class="hint">
            类型 {{ flagByKey[form.configKey.trim()].type }}
            <template v-if="flagByKey[form.configKey.trim()].unit">
              · 单位 {{ flagByKey[form.configKey.trim()].unit }}</template
            >
            · 默认 {{ flagByKey[form.configKey.trim()].default || '空' }}
          </span>
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="form.description" placeholder="留空保留原说明" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button v-hasPermi="['ops:config:edit']" type="primary" :loading="saving" @click="save"
          >保存</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Clock, Delete, EditPen } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { UploadRequestOptions } from 'element-plus';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { useBrandStore } from '@/stores/brand';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { registerUnsavedGuard } from '@/utils/unsaved-guard';
import { validateImageFile } from '@/utils/upload-validate';
import { parseMaxDisputes } from '@/utils/risk-admin-guards';
import {
  alertSearchTargetKey,
  isAlertKeySearchQuery,
  isAlertOwnedConfigKey,
  isBreakGlassSearchQuery,
  matchesAlertKeySearch
} from '@/utils/alert-config-keys';

const BRAND_KEYS = {
  title: 'ops.brand.title',
  subtitle: 'ops.brand.subtitle',
  sidebarTitle: 'ops.brand.sidebar_title',
  logoUrl: 'ops.brand.logo_url'
} as const;
interface SystemConfigRow {
  configKey: string;
  configValue: string;
  description?: string;
  updatedAt?: string;
}

/** 危险配置双人复核单（后端 ChangeRequestView，old/new 已脱敏）。 */
interface ConfigChangeRequestRow {
  requestId: number;
  configKey: string;
  action: string;
  oldValue?: string | null;
  newValue?: string | null;
  reason?: string | null;
  requesterId?: number | null;
  status: string;
  createdAt?: string;
  breakGlass?: boolean;
  breakGlassReason?: string | null;
  effectiveAt?: string | null;
}

/** 功能开关注册表（后端 ops/feature-flags.json）——只读元数据，用于分组筛选与类型化控件。 */
interface FeatureFlagOption {
  value: string;
  label: string;
}
interface FeatureFlagMeta {
  key: string;
  group: string;
  type: string;
  default: string;
  description: string;
  unit?: string;
  options?: FeatureFlagOption[];
  deprecated?: boolean;
  deprecatedNote?: string;
}
interface FeatureFlagCatalog {
  version: number;
  groups: string[];
  flags: FeatureFlagMeta[];
}

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const brandStore = useBrandStore();
const saving = ref(false);
const brandSaving = ref(false);
const brandLogoUploading = ref(false);
const keyword = ref('');
/** 全量配置（未做关键词/分组过滤）：品牌表单回显与 valueOfKey 依赖它 */
const items = ref<SystemConfigRow[]>([]);
/** key -> 开关元数据；面板据此分组筛选、按 type 渲染控件、标注废弃项 */
const flagByKey = ref<Record<string, FeatureFlagMeta>>({});
const flagGroups = ref<string[]>([]);
const groupFilter = ref('');
const dialogVisible = ref(false);
const creating = ref(false);
const form = reactive({ configKey: '', configValue: '', description: '' });
const brandForm = reactive({
  title: 'AI开门柜',
  subtitle: '运营管理系统',
  sidebarTitle: 'AI开门柜运营',
  logoUrl: ''
});

/*
 * 品牌表单未保存守卫（2026-10-14 审计补齐，utils/unsaved-guard）：
 * 基线=最近一次「载入/保存成功」时的表单快照；脏=当前快照偏离基线。
 * 守卫负责路由切换确认与关标签页 beforeunload（main.ts 已装路由级）。
 */
const brandFormSnapshot = () =>
  JSON.stringify({
    title: brandForm.title,
    subtitle: brandForm.subtitle,
    sidebarTitle: brandForm.sidebarTitle,
    logoUrl: brandForm.logoUrl
  });
const brandBaseline = ref(brandFormSnapshot());
const brandDirty = computed(() => brandFormSnapshot() !== brandBaseline.value);
const destroyBrandUnsavedGuard = registerUnsavedGuard(() => brandDirty.value, route.path);
onUnmounted(destroyBrandUnsavedGuard);

const brandMarkPreview = computed(() => {
  const t = brandForm.title.trim();
  return t ? t.slice(-1) : '柜';
});

const ENUM_VALUE_OPTIONS: Record<string, { value: string; label: string }[]> = {
  'refund.default_policy': [
    { value: 'AUTO_REFUND', label: 'AUTO_REFUND — 自助退款' },
    { value: 'DISPUTE_ONLY', label: 'DISPUTE_ONLY — 仅申诉' }
  ]
};

const valueOptions = computed(() => {
  const key = form.configKey.trim();
  // 注册表是权威清单：枚举候选优先取它，前端不再各维护一份（下面的常量只作兜底）
  const fromCatalog = flagByKey.value[key]?.options;
  if (fromCatalog && fromCatalog.length > 0) {
    return fromCatalog.map((o) => ({ value: o.value, label: `${o.value} — ${o.label}` }));
  }
  return ENUM_VALUE_OPTIONS[key] || [];
});

const filtered = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  const g = groupFilter.value;
  const rows = items.value.filter((row) => {
    // 批次3 双写合并：告警族键只在告警规则页维护，本页排除（判据单源 alert-config-keys）
    if (isAlertOwnedConfigKey(row.configKey)) return false;
    if (g && flagByKey.value[row.configKey]?.group !== g) return false;
    if (!q) return true;
    return [row.configKey, row.configValue, row.description].some((x) =>
      String(x || '')
        .toLowerCase()
        .includes(q)
    );
  });
  return sortByPrimaryKey(rows, 'configKey', 'asc');
});

/**
 * 关键词命中告警族键时指路：该族键只在告警规则页维护，本页搜到 0 条不等于键不存在。
 * 判据走 alert-config-keys 单源别名：键未种子入库、说明为空时搜 oncall_roster/
 * 超管电话/值班同样指路（此前只认已入库行 + 超管/值班两个词，其余告警键 0 条空白）。
 */
const alertSearchTarget = computed(() => alertSearchTargetKey(keyword.value));
const alertKeySearchHint = computed(() => {
  const q = keyword.value.trim();
  if (!q) return '';
  if (alertSearchTarget.value) return `配置键 ${alertSearchTarget.value} `;
  const hit = items.value.find(
    (row) =>
      isAlertOwnedConfigKey(row.configKey) &&
      matchesAlertKeySearch(row.configKey, q, row.description || '')
  );
  if (hit) return `配置键 ${hit.configKey} `;
  if (isAlertKeySearchQuery(q)) return '相关告警键 ';
  return '';
});

/** 搜「破窗/危险配置/双人复核/break-glass」时指路到复核卡（入口不在配置列表里）。 */
const breakGlassSearchHint = computed(() => isBreakGlassSearchQuery(keyword.value));

function goAlertRules() {
  // 带目标键名定位（如超管电话 -> ops.alert.super_admin_phone）；泛词（值班/超管）带原词，
  // 告警页按别名展示整组。把口语词原样带过去曾在告警页过滤成 0 条。
  void router.push({
    name: 'alert-rules',
    query: { keyword: alertSearchTarget.value || keyword.value.trim() }
  });
}

function scrollToBreakGlassCard() {
  document
    .getElementById('config-break-glass')
    ?.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

function groupOf(key: string) {
  return flagByKey.value[key]?.group || '';
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / CSV / 刷新全部内建。
// 本页无服务端分页：fetchPage 拉全量配置 → 客户端按关键词/功能分组过滤（随查询生效）→ 前端切片成一页。
async function fetchPage(params: CrudPageParams) {
  items.value = await api.request<SystemConfigRow[]>(AdminEndpoints.systemConfigs, 'GET');
  syncBrandFormFromItems();
  syncJiangyiFormFromItems();
  const rows = filtered.value;
  const start = params.page * params.size;
  return { items: rows.slice(start, start + params.size), total: rows.length };
}

const crud = useCrudTable<SystemConfigRow>({
  rowKey: (r) => r.configKey,
  fetchPage,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false
});

/** 功能分组为客户端过滤（fetchPage 内生效），切换分组触发重查并回到第一页 */
function onGroupFilterChange() {
  void crud.search();
}

const csvOptions: CrudCsvOptions = {
  filePrefix: '参数配置',
  exportPerm: 'ops:config:export',
  importPerm: 'ops:config:import',
  headers: ['配置键', '配置值', '说明', '更新时间'],
  toRows: (picked) =>
    picked.map((row) => [
      row.configKey,
      row.configValue,
      row.description || '',
      formatDateTime(row.updatedAt)
    ]),
  templateSample: ['demo.config.key', 'value', '说明', ''],
  onImportRows: async (rows) => {
    let ok = 0;
    const failures: string[] = [];
    for (const row of rows) {
      const configKey = (row['配置键'] || row.configKey || '').trim();
      const configValue = (row['配置值'] || row.configValue || '').trim();
      if (!configKey) {
        failures.push('(空键)：配置键为空，已跳过');
        continue;
      }
      if (isAlertOwnedConfigKey(configKey)) {
        failures.push(configKey + '：告警族键请在告警规则页维护，参数页导入已拒绝');
        continue;
      }
      // 🔴 逐行隔离：原实现中途失败就整批抛错 ⇒ 已写配置不报、列表也不刷新
      try {
        await api.request(AdminEndpoints.systemConfigs, 'PUT', {
          configKey,
          configValue,
          description: (row['说明'] || row.description || '').trim()
        });
        ok++;
      } catch (e) {
        failures.push(`${configKey}：${e instanceof Error ? e.message : '导入失败'}`);
      }
    }
    await crud.load();
    if (failures.length) {
      ElMessage.warning(
        `已导入 ${ok} 条；${failures.length} 条失败（${failures.slice(0, 3).join('；')}${
          failures.length > 3 ? ' 等' : ''
        }）`
      );
    }
    return ok;
  }
};

function rowActions(_row: SystemConfigRow): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:config:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:config:delete' },
    // F1 策略版本：能看配置就能看它的变更历史（后端同权限 ops:config:list）
    { key: 'history', label: '历史', icon: Clock, type: 'info', perm: 'ops:config:list' }
  ];
}

const showActionColumn = computed(
  () =>
    auth.hasPerm('ops:config:edit') ||
    auth.hasPerm('ops:config:delete') ||
    auth.hasPerm('ops:config:list')
);

async function onRowAction({ key, row }: { key: string; row: SystemConfigRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') await onDelete(row);
  else if (key === 'history') await openHistory(row);
}

/** F1 策略版本：变更历史抽屉。 */
interface SystemConfigHistoryRow {
  historyId: number;
  configKey: string;
  oldValue: string | null;
  newValue: string | null;
  operatorId: number;
  operatorName: string;
  createdAt: string;
}

const historyVisible = ref(false);
const historyLoading = ref(false);
const historyLoadFailed = ref(false);
const historyKey = ref('');
const historyRows = ref<SystemConfigHistoryRow[]>([]);
const rollingBackId = ref<number | null>(null);

async function openHistory(row: SystemConfigRow) {
  historyKey.value = row.configKey;
  historyVisible.value = true;
  historyLoading.value = true;
  historyLoadFailed.value = false;
  historyRows.value = [];
  try {
    historyRows.value = await api.request<SystemConfigHistoryRow[]>(
      AdminEndpoints.systemConfigHistory(row.configKey),
      'GET'
    );
  } catch (e: unknown) {
    historyLoadFailed.value = true;
    ElMessage.error(errorMessage(e, '加载变更历史失败'));
  } finally {
    historyLoading.value = false;
  }
}

function historyValueText(v: string | null, del = false) {
  if (v === null) return del ? '（已删除）' : '（未配置）';
  return v === '' ? '（空值）' : v;
}

/**
 * 回滚到某版本的**变更前值**（撤销那一次变更）。
 * 该版本若是配置首次创建（oldValue 为 null），后端会拒绝——按钮已禁用，这里再兜一层。
 */
async function onRollback(row: SystemConfigHistoryRow) {
  if (row.oldValue === null) return;
  try {
    await ElMessageBox.confirm(
      `确认把「${historyKey.value}」回滚到该次变更之前的值：${historyValueText(row.oldValue)}？`,
      '回滚配置',
      { type: 'warning' }
    );
  } catch (e: unknown) {
    if (isUserDismiss(e)) return;
    throw e;
  }
  rollingBackId.value = row.historyId;
  try {
    await api.request(AdminEndpoints.systemConfigRollback(historyKey.value), 'POST', {
      historyId: row.historyId
    });
    ElMessage.success('已回滚');
    await crud.load();
    await openHistory({ configKey: historyKey.value } as SystemConfigRow);
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '回滚失败'));
  } finally {
    rollingBackId.value = null;
  }
}

async function onDelete(row: SystemConfigRow) {
  try {
    await ElMessageBox.confirm(
      `确认删除参数「${row.configKey}」？系统默认项删除后可能被重新初始化。`,
      '删除参数',
      { type: 'warning' }
    );
    // 上方确认框即危险键删除的显式确认，传 confirm=true 后危险键进双人复核（409）
    await api.request(`${AdminEndpoints.systemConfig(row.configKey)}?confirm=true`, 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e: unknown) {
    const requestId = dualReviewRequestId(e);
    if (requestId) {
      ElMessage.warning(
        `该危险配置删除已提交双人复核（复核单 #${requestId}），须另一管理员在上方待复核区批准后才生效`
      );
      await loadPendingChangeRequests();
    } else if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '删除失败'));
    }
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  router.replace({ query });
}

function applyRouteQuery() {
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    return true;
  }
  return false;
}

/**
 * 拉取功能开关注册表。它只影响「怎么分组展示」，不影响配置读写本身，
 * 所以单独 try —— 清单挂了也不能连累主表；但必须提示，不能静默退化成「没有分组」。
 */
async function loadFeatureFlags() {
  try {
    const catalog = await api.request<FeatureFlagCatalog>(
      AdminEndpoints.systemConfigFeatureFlags,
      'GET'
    );
    flagGroups.value = catalog.groups || [];
    const map: Record<string, FeatureFlagMeta> = {};
    for (const flag of catalog.flags || []) {
      map[flag.key] = flag;
    }
    flagByKey.value = map;
  } catch (e) {
    ElMessage.warning(e instanceof Error ? e.message : '功能开关清单加载失败（仍可编辑参数）');
  }
}

function valueOfKey(key: string, fallback = '') {
  return items.value.find((r) => r.configKey === key)?.configValue ?? fallback;
}

function syncBrandFormFromItems() {
  // 列表分页/搜索/刷新都会重拉全量：未保存的品牌编辑不得被回填覆盖（守卫基线也不能被重置）
  if (brandDirty.value) return;
  brandForm.title = valueOfKey(BRAND_KEYS.title, 'AI开门柜') || 'AI开门柜';
  brandForm.subtitle = valueOfKey(BRAND_KEYS.subtitle, '运营管理系统') || '运营管理系统';
  brandForm.sidebarTitle = valueOfKey(BRAND_KEYS.sidebarTitle, 'AI开门柜运营') || 'AI开门柜运营';
  brandForm.logoUrl = valueOfKey(BRAND_KEYS.logoUrl, '');
  // 载入即基线：未编辑过不算脏
  brandBaseline.value = brandFormSnapshot();
}

// ---------- 将邑接入（租户级 setDomain，2026-10-20） ----------
// 作用域=商户（租户）：一次下发覆盖租户下全部柜子的上报/WS 地址，与单设备无关——
// 所以放系统参数设置，不埋在设备卡片（BOUND 设备的卡片不显示接入表单）。
// 最近下发值由后端落 SystemConfig 三键（jiangyi.tenant.*），此处只做回显与提交。
const jiangyiForm = reactive({ domain: '', socketUrl: '' });
const jiangyiSaving = ref(false);
const jiangyiPushedAt = ref('');
const jiangyiBaseline = ref('');
const jiangyiDirty = computed(
  () => jiangyiBaseline.value !== '' && JSON.stringify(jiangyiForm) !== jiangyiBaseline.value
);

function syncJiangyiFormFromItems() {
  jiangyiPushedAt.value = valueOfKey('jiangyi.tenant.pushedAt', '');
  if (jiangyiDirty.value) return;
  jiangyiForm.domain = valueOfKey('jiangyi.tenant.domain', '');
  jiangyiForm.socketUrl = valueOfKey('jiangyi.tenant.socketUrl', '');
  jiangyiBaseline.value = JSON.stringify(jiangyiForm);
}

async function saveJiangyiDomain() {
  const domain = jiangyiForm.domain.trim();
  if (!domain) {
    ElMessage.warning('请填写设备请求 http 地址');
    return;
  }
  if (!domain.endsWith('/jiangyi/api')) {
    ElMessage.warning('地址必须含 /jiangyi/api 尾段，否则设备切过来全 404');
    return;
  }
  // 🔴 租户级下发：影响该租户全部柜机（页面自己标了「⚠️ 覆盖全部柜子」），此前点保存即提交
  try {
    await ElMessageBox.confirm(
      `将把设备请求地址下发到本租户全部柜机：${domain}。地址切错会让所有柜机 404，确认下发？`,
      '确认租户级下发',
      { type: 'warning', confirmButtonText: '确认下发', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  jiangyiSaving.value = true;
  try {
    const result = await api.request<{ domain: string; socketUrl: string; pushedAt: string }>(
      AdminEndpoints.jiangyiTenantDomain,
      'POST',
      { domain, socketUrl: jiangyiForm.socketUrl.trim() || undefined }
    );
    jiangyiForm.domain = result.domain;
    jiangyiForm.socketUrl = result.socketUrl;
    jiangyiPushedAt.value = result.pushedAt;
    jiangyiBaseline.value = JSON.stringify(jiangyiForm);
    ElMessage.success('已下发到将邑云（租户级，覆盖全部柜子；设备将随下次开机切换）');
  } catch (e) {
    // R4-A26：此处**不再 rethrow**——上面已弹一次 toast，抛出去会被 PageErrorBoundary 的
    // onErrorCaptured 当"页面交互异常"再弹一次（双 toast，2026-11-12 核查坐实）。
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e));
  } finally {
    jiangyiSaving.value = false;
  }
}

interface RiskRuntimeConfig {
  maxDisputesPer7Days: number;
  defaultMaxDisputesPer7Days: number;
  source: 'DATABASE' | 'STARTUP';
  updatedAt?: string;
}
const riskRuntimeConfig = reactive<RiskRuntimeConfig>({
  maxDisputesPer7Days: 3,
  defaultMaxDisputesPer7Days: 3,
  source: 'STARTUP'
});
const riskRuntimeConfigSaving = ref(false);
const riskConfigLoadFailed = ref(false);
const canEditRiskConfig = computed(() => auth.hasPerm('ops:config:edit'));

async function loadRiskRuntimeConfig() {
  try {
    const result = await api.request<RiskRuntimeConfig>(AdminEndpoints.riskRuntimeConfig, 'GET');
    Object.assign(riskRuntimeConfig, result);
    riskConfigLoadFailed.value = false;
  } catch (e) {
    riskConfigLoadFailed.value = true;
    ElMessage.error(errorMessage(e, '风控运行配置加载失败'));
  }
}

async function saveRiskRuntimeConfig() {
  const value = parseMaxDisputes(riskRuntimeConfig.maxDisputesPer7Days);
  if (value == null) {
    ElMessage.warning('纠纷阈值必须为正整数');
    return;
  }
  riskRuntimeConfigSaving.value = true;
  try {
    const result = await api.request<RiskRuntimeConfig>(AdminEndpoints.riskRuntimeConfig, 'PUT', {
      maxDisputesPer7Days: value
    });
    Object.assign(riskRuntimeConfig, result);
    ElMessage.success('已保存，运行期生效');
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    riskRuntimeConfigSaving.value = false;
  }
}

async function upsertBrandKey(configKey: string, configValue: string, description: string) {
  await api.request(AdminEndpoints.systemConfigs, 'PUT', {
    configKey,
    configValue: configValue ?? '',
    description
  });
}

async function saveBrand() {
  const title = brandForm.title.trim();
  if (!title) {
    ElMessage.warning('请填写主标题');
    return;
  }
  brandSaving.value = true;
  try {
    await upsertBrandKey(BRAND_KEYS.title, title, '运营后台品牌标题（登录页主标题）');
    await upsertBrandKey(
      BRAND_KEYS.subtitle,
      brandForm.subtitle.trim() || '运营管理系统',
      '运营后台副标题（登录页副文案）'
    );
    await upsertBrandKey(
      BRAND_KEYS.sidebarTitle,
      brandForm.sidebarTitle.trim() || `${title}运营`,
      '侧栏展开时的品牌文案'
    );
    await upsertBrandKey(
      BRAND_KEYS.logoUrl,
      brandForm.logoUrl.trim(),
      '品牌标志图片地址（留空则用标题末字）'
    );
    brandStore.applyLocal({
      title,
      subtitle: brandForm.subtitle.trim() || '运营管理系统',
      sidebarTitle: brandForm.sidebarTitle.trim() || `${title}运营`,
      logoUrl: brandForm.logoUrl.trim()
    });
    ElMessage.success('品牌已保存');
    // 保存成功即新基线：守卫不再拦
    brandBaseline.value = brandFormSnapshot();
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    brandSaving.value = false;
  }
}

async function uploadBrandLogo(options: UploadRequestOptions) {
  const file = options.file as File;
  if (!file) return;
  const check = validateImageFile(file);
  if (!check.ok) {
    ElMessage.warning(check.message);
    return;
  }
  brandLogoUploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const formData = new FormData();
    formData.append('file', file);
    const res = await authFetch(`${base}${AdminEndpoints.systemConfigBrandLogo}`, {
      method: 'POST',
      body: formData
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const uploaded = json.data as { url?: string };
    if (!uploaded?.url) throw new Error('上传失败：未返回地址');
    brandForm.logoUrl = uploaded.url;
    options.onSuccess?.(uploaded as never);
    ElMessage.success('标志已上传，请点击保存品牌');
  } catch (e) {
    options.onError?.(e as never);
    ElMessage.error(e instanceof Error ? e.message : '上传失败');
  } finally {
    brandLogoUploading.value = false;
  }
}

/** 关键词/分组为客户端过滤（fetchPage 内生效），查询/回车/清空触发重查 */
function search() {
  syncRouteQuery();
  void crud.search();
}

function reset() {
  keyword.value = '';
  groupFilter.value = '';
  syncRouteQuery();
  void crud.search();
}

function openCreate() {
  creating.value = true;
  form.configKey = '';
  form.configValue = '';
  form.description = '';
  editingOldValue.value = null;
  dialogVisible.value = true;
}

function openEdit(row: SystemConfigRow) {
  creating.value = false;
  form.configKey = row.configKey;
  form.configValue = row.configValue;
  form.description = row.description || '';
  editingOldValue.value = row.configValue;
  dialogVisible.value = true;
}

/**
 * DC-9（2026-10-19 拍板）：资金阈值族敏感键——保存前强制二次确认。
 * 与后端 SystemConfigService.FUND_GUARDED_KEYS 同步维护（后端另有强制留痕 + 值校验兜底）。
 */
const FUND_SENSITIVE_KEYS = [
  'refund.self.max_cents',
  'recharge.max_cents',
  'balance.refund.max_cents',
  'balance.refund.min_cents',
  'refund.auto_approve.max_cents',
  'merchant.withdraw.min_cents',
  'merchant.withdraw.max_cents',
  'merchant.withdraw.daily_limit_cents',
  'merchant.withdraw.review_threshold_cents',
  'merchant.withdraw.fee_cents',
  'merchant.withdraw.fee_bps',
  'merchant.withdraw.fee_cap_cents',
  'line.withdraw.min_cents',
  'line.withdraw.max_cents',
  'line.withdraw.daily_limit_cents',
  'line.withdraw.review_threshold_cents',
  'line.withdraw.fee_cents',
  'line.withdraw.fee_bps',
  'line.withdraw.fee_cap_cents'
];

const editingOldValue = ref<string | null>(null);

/** 敏感资金键保存前的二次确认；用户取消则中断保存。 */
async function confirmFundKeyChange() {
  const oldText = editingOldValue.value === null ? '（新增）' : editingOldValue.value;
  try {
    await ElMessageBox.confirm(
      `「${form.configKey.trim()}」是资金阈值配置。\n旧值：${oldText || '（未配置）'}\n新值：${form.configValue.trim()}\n变更将强制留痕（版本历史 + 审计日志）。确认保存？`,
      '修改资金阈值',
      { type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '再想想' }
    );
  } catch {
    return false;
  }
  return true;
}

async function save() {
  if (!form.configKey.trim()) {
    ElMessage.warning('请填写配置键');
    return;
  }
  if (isAlertOwnedConfigKey(form.configKey.trim())) {
    ElMessage.warning('告警族键请在告警规则页维护，参数页不再重复写入');
    return;
  }
  if (FUND_SENSITIVE_KEYS.includes(form.configKey.trim()) && !(await confirmFundKeyChange())) {
    return;
  }
  const existingRow = items.value.find((r) => r.configKey === form.configKey.trim());
  if (
    (creating.value && existingRow) ||
    (existingRow && existingRow.configValue && !form.configValue.trim())
  ) {
    try {
      await ElMessageBox.confirm(
        creating.value && existingRow
          ? `配置键「${form.configKey.trim()}」已存在，保存将覆盖现值，确认继续？`
          : `即将清空「${form.configKey.trim()}」的现值（清空后按代码默认/停用处理），确认保存？`,
        '确认覆盖参数',
        { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }
      );
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.systemConfigs, 'PUT', {
      configKey: form.configKey.trim(),
      configValue: form.configValue.trim(),
      description: form.description.trim()
    });
    ElMessage.success('已保存');
    dialogVisible.value = false;
    await crud.load();
    if (form.configKey.startsWith('ops.brand.')) {
      await brandStore.load();
    }
  } catch (e) {
    const requestId = dualReviewRequestId(e);
    if (requestId) {
      // 危险键未直接生效：已落待复核单，提示单号并刷新待复核区，避免误以为保存失败重提
      ElMessage.warning(
        `该危险配置已提交双人复核（复核单 #${requestId}），须另一管理员在上方待复核区批准后才生效`
      );
      dialogVisible.value = false;
      await loadPendingChangeRequests();
    } else {
      ElMessage.error(e instanceof Error ? e.message : '保存失败');
    }
  } finally {
    saving.value = false;
  }
}

const pendingChangeRequests = ref<ConfigChangeRequestRow[]>([]);
const pendingChangeLoading = ref(false);
/** 无可用复核人预警文案（提交时预警；为空表示有复核人或查询失败不误报）。 */
const reviewerWarning = ref('');
const pendingLoadFailed = ref(false);
const reviewerAvailabilityUnknown = ref(false);
const reviewingId = ref<number | null>(null);

async function loadPendingChangeRequests() {
  pendingChangeLoading.value = true;
  try {
    pendingChangeRequests.value = await api.request<ConfigChangeRequestRow[]>(
      AdminEndpoints.systemConfigChangeRequestsPending,
      'GET'
    );
    pendingLoadFailed.value = false;
    try {
      const availability = await api.request<{ warning?: string | null }>(
        changeRequestEndpoint('reviewer-availability'),
        'GET'
      );
      reviewerWarning.value = availability.warning || '';
      reviewerAvailabilityUnknown.value = false;
    } catch {
      reviewerWarning.value = '';
      reviewerAvailabilityUnknown.value = true;
    }
  } catch {
    // 加载失败不得假报无待复核单；保留旧列表并显式提示（无权限时同样提示，不阻断主流程）
    pendingLoadFailed.value = true;
  } finally {
    pendingChangeLoading.value = false;
  }
}

/** 保存/删除危险键的 409 双人复核信号：消息含「双人复核」与 requestId。 */
function dualReviewRequestId(e: unknown): string {
  const message = e instanceof Error ? e.message : '';
  if (!message.includes('双人复核')) return '';
  const m = /requestId\s*=\s*(\d+)/.exec(message);
  return m ? m[1] : '未知';
}

async function onReviewChangeRequest(row: ConfigChangeRequestRow, approve: boolean) {
  const verb = approve ? '批准' : '驳回';
  let note = '';
  try {
    const result = await ElMessageBox.prompt(
      `确认${verb}危险配置「${row.configKey}」的变更（复核单 #${row.requestId}）？${approve ? '批准后立即生效。' : ''}申请人不能${verb}自己的变更。`,
      `${verb}配置变更`,
      { type: 'warning', confirmButtonText: `确认${verb}`, inputPlaceholder: '复核备注（可选）' }
    );
    note = result.value?.trim() || '';
  } catch {
    return;
  }
  reviewingId.value = row.requestId;
  try {
    await api.request(
      approve
        ? AdminEndpoints.systemConfigChangeRequestApprove(row.requestId)
        : AdminEndpoints.systemConfigChangeRequestReject(row.requestId),
      'POST',
      { note }
    );
    ElMessage.success(approve ? '已批准并生效' : displayLabel('balance_refund_status', 'REJECTED'));
    await loadPendingChangeRequests();
    if (approve) await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, `${verb}失败`));
    await loadPendingChangeRequests();
  } finally {
    reviewingId.value = null;
  }
}

function changeRequestEndpoint(suffix: string) {
  return AdminEndpoints.systemConfigChangeRequestsPending.replace(/\/pending$/, `/${suffix}`);
}

async function onWithdrawChangeRequest(row: ConfigChangeRequestRow) {
  try {
    await ElMessageBox.confirm(
      `确认撤回危险配置「${row.configKey}」的变更（复核单 #${row.requestId}）？撤回后不会生效。`,
      '撤回复核单',
      { type: 'warning', confirmButtonText: '确认撤回' }
    );
  } catch {
    return;
  }
  reviewingId.value = row.requestId;
  try {
    await api.request(changeRequestEndpoint(`${row.requestId}/withdraw`), 'POST', {});
    ElMessage.success('已撤回');
    await loadPendingChangeRequests();
  } catch (e) {
    ElMessage.error(errorMessage(e, '撤回失败'));
    await loadPendingChangeRequests();
  } finally {
    reviewingId.value = null;
  }
}

async function onBreakGlassChangeRequest(row: ConfigChangeRequestRow) {
  let reason = '';
  let totpCode = '';
  try {
    const reasonResult = await ElMessageBox.prompt(
      `破窗将绕过双人复核（当前无可用复核人）：配置「${row.configKey}」在 1 小时延迟后生效，` +
        '窗口内可撤回，全程强审计并告警通知。请填写破窗原因（必填）。',
      '超级管理员破窗',
      { type: 'warning', confirmButtonText: '下一步', inputPlaceholder: '破窗原因（必填）' }
    );
    reason = reasonResult.value?.trim() || '';
    if (!reason) {
      ElMessage.warning('破窗原因必填');
      return;
    }
    const codeResult = await ElMessageBox.prompt(
      '请输入双因子认证动态码（TOTP）二次确认。未绑定 2FA 的账号不能破窗。',
      'TOTP 二次确认',
      { type: 'warning', confirmButtonText: '确认破窗', inputPlaceholder: '6 位动态码' }
    );
    totpCode = codeResult.value?.trim() || '';
  } catch {
    return;
  }
  reviewingId.value = row.requestId;
  try {
    await api.request(changeRequestEndpoint(`${row.requestId}/break-glass`), 'POST', {
      totpCode,
      reason
    });
    ElMessage.success('破窗已受理：1 小时后生效，窗口内可撤回');
    await loadPendingChangeRequests();
  } catch (e) {
    ElMessage.error(errorMessage(e, '破窗失败'));
    await loadPendingChangeRequests();
  } finally {
    reviewingId.value = null;
  }
}

// 首查前需先应用路由查询参数（applyRouteQuery），故 crud 配 autoLoad: false，由这里显式首查
onMounted(() => {
  applyRouteQuery();
  void crud.load();
  void loadFeatureFlags();
  void loadRiskRuntimeConfig();
  void loadPendingChangeRequests();
});

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  // 关键词来自路由变更：同步后重查（crud.search 自带回到第一页）
  await crud.search();
}

watch(
  () => route.query.keyword,
  () => {
    void reloadFromRouteQuery();
  }
);

onActivated(() => {
  void reloadFromRouteQuery();
  void loadPendingChangeRequests();
});
</script>

<style scoped>
/* 复核人不足/破窗等即时警告（替代常驻 el-alert；2026-12-25 横幅棘轮） */
.reviewer-warning {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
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
.brand-card {
  margin-bottom: var(--space-4);
  border: 1px solid var(--el-border-color-lighter);
}
.brand-card-head {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  font-weight: 600;
}
.brand-form {
  max-width: 560px;
}
.runtime-config-unit {
  margin-left: var(--space-3);
  color: var(--el-text-color-primary);
}
.runtime-config-source {
  margin-left: var(--space-3);
  color: var(--el-text-color-secondary);
}
.brand-logo-row {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.brand-logo-preview {
  width: 56px;
  height: 56px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  overflow: hidden;
  color: #fff;
  font-size: var(--admin-font-size-display-md);
  font-weight: 700;
  background: linear-gradient(145deg, #14b8a6, var(--app-primary, #0f766e));
}
.brand-logo-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.flag-deprecated-tag {
  margin-left: 6px;
}
</style>
