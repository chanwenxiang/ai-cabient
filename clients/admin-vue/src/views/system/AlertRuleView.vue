<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >告警规则<HelpTip
                content="与「参数配置」同源；仅白名单键会被调度读取，不可再新建任意自定义键。"
                aria-label="告警规则说明"
            /></span>
            <span class="hint">仅白名单键可配置</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection && canDelete"
            type="danger"
            :loading="batchLoading"
            @click="batchDelete"
          >
            批量删除
          </el-button>
          <el-button v-if="canEdit" :loading="testingAlert" @click="onTestAlertChannels">
            测试发送
          </el-button>
          <el-button v-if="canEdit" type="primary" @click="openCreate">新增</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="分组 / 配置键 / 说明（超管电话、值班也可搜）"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div v-if="readinessIssues.length" class="empty-search-hint readiness-alert" role="alert">
      <div class="readiness-alert__title">
        告警未就绪（{{ readinessIssues.length }}
        项）：相关告警可能发不出、无人接，或聊天渠道全失败时不会电话升级
      </div>
      <div v-for="issue in readinessIssues" :key="issue">· {{ issue }}</div>
      <div v-if="escalationOff" class="readiness-alert__action">
        开启位置：本页「告警升级链」分组的「告警升级链」开关（ops.alert.escalation_enabled），编辑为开；列表无此行时先定位再新增该配置。是否开启由运营拍板，本页不自动打开。
        <el-button link type="primary" @click="locateEscalationSwitch">定位升级链总开关</el-button>
      </div>
    </div>

    <div v-if="emptySearchHint" class="empty-search-hint">
      {{ emptySearchHint }}
      <el-button
        v-if="emptySearchTargetKey && canEdit"
        link
        type="primary"
        @click="openCreateForKey(emptySearchTargetKey)"
        >新增该配置</el-button
      >
      <el-button link type="primary" @click="reset">清空关键词</el-button>
    </div>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="configKey"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          :action-width="140"
          actions-testid="alert-rule"
          empty-text="暂无告警规则"
          :csv="csvOptions"
          @action="onRowAction"
        >
          <el-table-column
            label="分组"
            width="140"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.group }}</template>
          </el-table-column>
          <el-table-column label="规则说明" min-width="220" class-name="col-text">
            <template #default="{ row }">{{ row.description || '暂无' }}</template>
          </el-table-column>
          <el-table-column label="配置键" min-width="200" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.configKey }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="单位/提示"
            width="110"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ ruleUnitHint(row.configKey) }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="当前值"
            min-width="160"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <template v-if="isBooleanKey(row.configKey)">
                <el-tag
                  :type="
                    booleanDisplay(row.configValue) === '开'
                      ? 'success'
                      : booleanDisplay(row.configValue) === '关'
                        ? 'info'
                        : 'warning'
                  "
                  size="small"
                >
                  {{ booleanDisplay(row.configValue) }}
                </el-tag>
              </template>
              <span v-else>{{ displayValue(row) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="更新时间"
            width="150"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              row.updatedAt ? formatDateTime(row.updatedAt) : '暂无'
            }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="creating ? '新增告警规则' : '编辑告警规则'"
      class="dialog-wide"
      destroy-on-close
    >
      <el-form label-width="auto">
        <div class="form-group-title">规则标识</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="分组" required>
              <!-- 内置键分组固定不可改（此前可改但保存不落库，假保存）；自定义键改组会真落库 -->
              <el-select
                v-model="form.group"
                filterable
                style="width: 100%"
                :disabled="creating || !!builtinGroupOf(form.configKey)"
              >
                <el-option v-for="g in groupOptions" :key="g" :label="g" :value="g" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="配置键" required>
              <el-select
                v-if="creating"
                v-model="form.configKey"
                filterable
                style="width: 100%"
                placeholder="从白名单中选择配置项"
                @change="onCreateKeyChange"
              >
                <el-option
                  v-for="k in creatableBuiltinKeys"
                  :key="k"
                  :label="alertKeyLabel(k)"
                  :value="k"
                >
                  <span>{{ alertKeyLabel(k) }}</span>
                  <span class="option-key">{{ k }}</span>
                </el-option>
              </el-select>
              <el-input
                v-else
                :model-value="`${alertKeyLabel(form.configKey)}（${form.configKey}）`"
                disabled
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">取值与说明</div>
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="当前值" required>
              <el-switch
                v-if="isBooleanKey(form.configKey)"
                v-model="formEnabled"
                active-text="开"
                inactive-text="关"
              />
              <el-input
                v-else
                v-model="form.configValue"
                type="textarea"
                :rows="3"
                :placeholder="
                  isSecretKey(form.configKey)
                    ? '已配置时显示掩码 ******，保持不变即不修改；输入新值覆盖'
                    : form.configKey === 'ops.alert.oncall_roster'
                      ? 'JSON 数组，如 [{&quot;name&quot;:&quot;张三&quot;,&quot;phone&quot;:&quot;13800000000&quot;,&quot;days&quot;:[1,2,3,4,5],&quot;startHour&quot;:9,&quot;endHour&quot;:18}]；已配置时号码脱敏，保持不变即不修改，改动请填完整号码；清空填 []'
                      : isPhoneKey(form.configKey)
                        ? '已配置时显示脱敏号（如 138****1234），保持不变即不修改；改号请填完整手机号；清空表示不回落'
                        : form.configKey === 'ops.exception.alert.low_severity_mode'
                          ? 'DIGEST=摘要聚合 / OFF=不发 / IMMEDIATE=即时'
                          : form.configKey === 'ops.alert.escalation_types'
                            ? '英文大写告警类型码、英文逗号分隔；留空=不升级任何类型，开启升级链时必填'
                            : '请输入（渠道/联系方式类清空表示停用该渠道）'
                "
              />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="规则说明">
              <el-input
                v-model="form.description"
                placeholder="展示在列表中的说明（留空保留原说明）"
              />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Delete, EditPen } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import {
  ALERT_GROUP_META_KEY,
  alertSearchTargetKey,
  isAlertOwnedConfigKey,
  matchesAlertKeySearch
} from '@/utils/alert-config-keys';
import { collectEscalationReadinessIssues } from '@/utils/alert-escalation-readiness';

interface SystemConfigRow {
  configKey: string;
  /** 敏感键后端只下发掩码占位 ******，绝不下发原值；valueSet 标识是否已设置。 */
  configValue: string;
  valueSet?: boolean;
  description?: string;
  updatedAt?: string;
}

interface RuleRow extends SystemConfigRow {
  group: string;
}

/** 试发结果：detail 为空表示已投递，否则是平台给出的拒绝原因（如飞书 code=19024）。 */
interface AlertChannelProbe {
  channel: string;
  delivered: boolean;
  detail?: string | null;
}

const BUILTIN_GROUPS: Record<string, string[]> = {
  设备离线与解锁: [
    'device.offline.threshold_minutes',
    'device.offline.auto_sales_lock_minutes',
    'device.offline.manual_unlock_grace_minutes',
    'device.offline.auto_unlock_enabled',
    'device.offline.auto_unlock_stable_minutes'
  ],
  '争议 SLA': ['dispute.sla.hours', 'dispute.sla.reminder_hours', 'dispute.sla.webhook'],
  告警渠道: [
    'ops.alert.feishu_webhook',
    'ops.alert.feishu_sign_secret',
    'ops.alert.dingtalk_webhook',
    'ops.alert.wecom_webhook',
    'ops.alert.webhook',
    'ops.alert.email.enabled',
    'ops.alert.email.smtp_host',
    'ops.alert.email.smtp_port',
    'ops.alert.email.username',
    'ops.alert.email.password',
    'ops.alert.email.to'
  ],
  告警升级链: [
    'ops.alert.escalation_enabled',
    'ops.alert.escalation_types',
    'ops.alert.oncall_roster',
    'ops.alert.super_admin_phone',
    'ops.alert.escalation_phone_webhook'
  ],
  异常卡告警: [
    'ops.exception.alert.enabled',
    'ops.exception.alert.low_severity_mode',
    'ops.exception.sla.reminder_minutes',
    'ops.exception.sla.remind_interval_hours',
    'ops.exception.backlog.threshold'
  ],
  卡点扫描: [
    'ops.scan.door_open_minutes',
    'ops.scan.recognition_stuck_minutes',
    'ops.scan.settlement_stuck_minutes'
  ],
  自动处置: [
    'order.unpaid.auto_cancel_hours',
    'order.unpaid.auto_blacklist',
    'recharge.pending.auto_cancel_minutes'
  ]
};

/** 已退役键：短信升级级已删（CB-102），存量行不再展示，避免填了以为生效。 */
const LEGACY_HIDDEN_KEYS = new Set([
  'ops.alert.escalation_sms_webhook',
  'ops.alert.escalation_sms_aliyun_template'
]);

const CUSTOM_GROUP_PREFIX = '自定义';
const GROUP_META_KEY = ALERT_GROUP_META_KEY;

/** 配置键 → 业务中文名（弹窗下拉展示用）。键名仍是唯一标识，故两者一并保留。 */
const ALERT_KEY_LABELS: Record<string, string> = {
  'device.offline.threshold_minutes': '离线判定阈值（无心跳时长）',
  'device.offline.auto_sales_lock_minutes': '离线自动锁售时长',
  'device.offline.manual_unlock_grace_minutes': '手动解锁宽限期',
  'device.offline.auto_unlock_enabled': '离线自动解锁',
  'device.offline.auto_unlock_stable_minutes': '离线稳定判定时长',
  'dispute.sla.hours': '争议处理时限',
  'dispute.sla.reminder_hours': '争议超时提醒提前量',
  'dispute.sla.webhook': '争议超时通知地址',
  'ops.alert.feishu_webhook': '飞书告警地址',
  'ops.alert.feishu_sign_secret': '飞书签名密钥',
  'ops.alert.dingtalk_webhook': '钉钉告警地址',
  'ops.alert.wecom_webhook': '企业微信告警地址',
  'ops.alert.email.enabled': '邮件告警开关',
  'ops.alert.email.smtp_host': '邮件告警 SMTP 服务器',
  'ops.alert.email.smtp_port': '邮件告警 SMTP 端口',
  'ops.alert.email.username': '邮件告警发件账号',
  'ops.alert.email.password': '邮件告警发件密码',
  'ops.alert.email.to': '邮件告警收件人',
  'ops.alert.webhook': '通用告警回调地址',
  'ops.alert.escalation_enabled': '告警升级链',
  'ops.alert.escalation_types': '触发升级的告警类型',
  'ops.alert.oncall_roster': '值班人员名单（为空时 P0 回落超管手机号）',
  'ops.alert.super_admin_phone': '超管回落手机号（值班表为空时 P0 打此号）',
  'ops.alert.escalation_phone_webhook': '电话升级通道地址',
  'ops.exception.alert.enabled': '异常卡告警开关',
  'ops.exception.alert.low_severity_mode': '低级异常告警模式',
  'ops.exception.sla.reminder_minutes': '异常卡临期提醒提前量',
  'ops.exception.sla.remind_interval_hours': '异常卡超时催办间隔',
  'ops.exception.backlog.threshold': '异常卡积压告警阈值（0=关闭）',
  'ops.scan.door_open_minutes': '开门超时阈值',
  'ops.scan.recognition_stuck_minutes': '识别卡住阈值',
  'ops.scan.settlement_stuck_minutes': '结算卡住阈值',
  'order.unpaid.auto_cancel_hours': '未支付订单自动取消时长',
  'order.unpaid.auto_blacklist': '未支付订单超时自动拉黑',
  'recharge.pending.auto_cancel_minutes': '充值待处理自动取消时长'
};

function alertKeyLabel(key: string) {
  return ALERT_KEY_LABELS[key] || key;
}

const auth = useAuthStore();
const saving = ref(false);
const batchLoading = ref(false);
const testingAlert = ref(false);
// 参数配置页搜告警族键（如 super_admin_phone）会带关键词跳来，首查即按该词过滤定位。
const route = useRoute();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
/** 全量派生规则（未做关键词过滤），供「新增」白名单键排除已存在键使用 */
const rows = ref<RuleRow[]>([]);
/** 首查是否已落地：空结果指路只在查完后出现，避免加载中误报「未配置」 */
const listLoaded = ref(false);
const customGroupMap = ref<Record<string, string>>({});

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / CSV / 刷新全部内建。
// 本页无服务端分页：fetchPage 拉全量配置 → 客户端按关键词过滤（随查询生效）→ 前端切片成一页。
async function fetchPage(params: CrudPageParams) {
  const all = await api.request<SystemConfigRow[]>(AdminEndpoints.systemConfigs, 'GET');
  const byKey = new Map(all.map((r) => [r.configKey, r]));
  const meta = byKey.get(GROUP_META_KEY);
  let map: Record<string, string> = {};
  if (meta?.configValue) {
    try {
      map = JSON.parse(meta.configValue) as Record<string, string>;
    } catch {
      map = {};
    }
  }
  customGroupMap.value = map;

  const out: RuleRow[] = [];
  const seen = new Set<string>();
  for (const [group, keys] of Object.entries(BUILTIN_GROUPS)) {
    for (const key of keys) {
      const row = byKey.get(key);
      if (row) {
        out.push({ ...row, group });
        seen.add(key);
      }
    }
  }
  for (const row of all) {
    if (seen.has(row.configKey) || LEGACY_HIDDEN_KEYS.has(row.configKey)) continue;
    if (!isAlertRelated(row.configKey)) continue;
    out.push({ ...row, group: resolveGroup(row.configKey) });
  }
  rows.value = out;
  listLoaded.value = true;

  // 别名口径与参数页指路单源（alert-config-keys）：搜超管电话/值班电话/值班能命中
  // 超管回落手机号与值班名单，不再因中文名不含连续口语词过滤成 0 条。
  const kw = keyword.value.trim();
  const filtered = kw
    ? out.filter((row) =>
        matchesAlertKeySearch(
          row.configKey,
          kw,
          `${row.group || ''} ${row.description || ''} ${alertKeyLabel(row.configKey)}`
        )
      )
    : out;
  const start = params.page * params.size;
  return { items: filtered.slice(start, start + params.size), total: filtered.length };
}

const crud = useCrudTable<RuleRow>({
  rowKey: (r) => r.configKey,
  fetchPage,
  // 数据量为白名单键量级（24 个内置键），默认一页展示完，最接近原「整表一次渲染」
  pageSize: 50
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '告警规则',
  exportPerm: 'ops:config:export',
  headers: ['分组', '配置键', '规则说明', '当前值', '更新时间'],
  toRows: (picked) =>
    picked.map((r) => [
      r.group,
      r.configKey,
      r.description || '',
      // CSV 不导出邮箱原值（列表可见是运营需要，导出文件易外流）
      r.configKey === 'ops.alert.email.to' || r.configKey === 'ops.alert.email.username'
        ? r.valueSet || String(r.configValue ?? '').trim()
          ? '已配置（掩码）'
          : '暂无'
        : displayValue(r),
      r.updatedAt ? formatDateTime(r.updatedAt) : ''
    ])
};

const dialogVisible = ref(false);
const creating = ref(false);
const form = reactive({
  group: '告警渠道',
  configKey: '',
  configValue: '',
  description: ''
});

const canEdit = computed(() => auth.hasPerm('ops:config:edit'));
const canDelete = computed(() => auth.hasPerm('ops:config:delete'));
const showActionColumn = computed(() => canEdit.value || canDelete.value);

const formEnabled = computed({
  get: () => isTrueValue(form.configValue),
  set: (v: boolean) => {
    form.configValue = String(v);
  }
});

const groupOptions = computed(() => {
  const groups = Object.keys(BUILTIN_GROUPS);
  return form.group && !groups.includes(form.group) ? [...groups, form.group] : groups;
});

const allBuiltinKeys = computed(() => Object.values(BUILTIN_GROUPS).flat());

const creatableBuiltinKeys = computed(() => {
  const existing = new Set(rows.value.map((r) => r.configKey));
  return allBuiltinKeys.value.filter((k) => !existing.has(k));
});

/**
 * 搜索 0 条时指路而非只剩「暂无告警规则」：目标键是白名单键但尚未配置时明说可新增，
 * 其余情况提示换词/清空。关键词来自参数页/全局搜索跳转时尤其不能落到空白页。
 */
const emptySearchTargetKey = computed(() => {
  const target = alertSearchTargetKey(keyword.value);
  return target && creatableBuiltinKeys.value.includes(target) ? target : '';
});
const emptySearchHint = computed(() => {
  if (!keyword.value.trim() || !listLoaded.value || crud.loading || crud.total > 0) return '';
  if (emptySearchTargetKey.value) {
    return `配置键 ${emptySearchTargetKey.value}（${alertKeyLabel(
      emptySearchTargetKey.value
    )}）尚未配置，列表中暂无此行。`;
  }
  return `未找到与「${keyword.value.trim()}」匹配的告警规则，可换配置键/中文名再搜，或清空关键词看全部。`;
});

function onCreateKeyChange(key: string) {
  const g = builtinGroupOf(key);
  if (g) form.group = g;
}

function builtinGroupOf(key: string): string | null {
  for (const [group, keys] of Object.entries(BUILTIN_GROUPS)) {
    if (keys.includes(key)) return group;
  }
  return null;
}

function resolveGroup(key: string): string {
  return builtinGroupOf(key) || customGroupMap.value[key] || CUSTOM_GROUP_PREFIX;
}

function isAlertRelated(key: string): boolean {
  if (key === GROUP_META_KEY) return false;
  if (customGroupMap.value[key]) return true;
  // 批次3 双写合并：归属判据单源 alert-config-keys，与参数页排除判据严格互补
  return isAlertOwnedConfigKey(key);
}

/**
 * 密钥类键：签名密钥 / 密码 / Webhook（URL 内含 token）。
 * 手机号不是密钥（H-05）：后端只下发脱敏号（138****1234）且原样回传即不修改；
 * 此前把 *_phone 当密钥回填 ******，后端不认该占位（phone 非 sensitive），
 * 保存把字面量 ****** 覆盖落库，值班回落号码失效。
 */
/** 布尔开关键：_enabled/.enabled 后缀 + auto_blacklist（此前后两者是自由文本，拼错静默关）。 */
function isBooleanKey(key: string) {
  return key.endsWith('_enabled') || key.endsWith('.enabled') || key.endsWith('auto_blacklist');
}

function isTrueValue(value: unknown) {
  const v = String(value ?? '')
    .trim()
    .toLowerCase();
  return v === 'true' || v === '1';
}

function booleanDisplay(value: unknown): string {
  const v = String(value ?? '')
    .trim()
    .toLowerCase();
  if (!v) return '未配置（按默认）';
  if (v === 'true' || v === '1') return '开';
  if (v === 'false' || v === '0') return '关';
  return `值非法：${String(value)}`;
}

/** 升级链总开关是否未开启（未配置按关处理，与后端默认一致）：警告框据此给出开启位置与定位入口。 */
const escalationOff = computed(
  () =>
    listLoaded.value &&
    !isTrueValue(
      rows.value.find((r) => r.configKey === 'ops.alert.escalation_enabled')?.configValue
    )
);

/** 定位总开关行：按配置键过滤列表；无此行时空结果指路会给出「新增该配置」。不自动改值。 */
function locateEscalationSwitch() {
  keyword.value = 'ops.alert.escalation_enabled';
  search();
}

/** 升级链/渠道就绪汇总：单看每行「已保存」看不出整链是断的（总开关关/值班空/超管号空/电话通道空）。 */
const readinessIssues = computed<string[]>(() => {
  if (!listLoaded.value) return [];
  const byKey = new Map(rows.value.map((r) => [r.configKey, r]));
  const val = (k: string) => String(byKey.get(k)?.configValue ?? '').trim();
  const isSet = (k: string) => byKey.get(k)?.valueSet ?? Boolean(val(k));
  const issues: string[] = [];
  const webhookKeys = [
    'ops.alert.feishu_webhook',
    'ops.alert.dingtalk_webhook',
    'ops.alert.wecom_webhook',
    'ops.alert.webhook'
  ];
  const emailReady =
    isTrueValue(val('ops.alert.email.enabled')) &&
    [
      'ops.alert.email.smtp_host',
      'ops.alert.email.username',
      'ops.alert.email.password',
      'ops.alert.email.to'
    ].every(isSet);
  if (!webhookKeys.some(isSet) && !emailReady) {
    issues.push('飞书/钉钉/企微/通用回调/邮件均未就绪：运营告警只写站内日志，不会外发');
  } else if (isTrueValue(val('ops.alert.email.enabled')) && !emailReady) {
    issues.push('邮件告警已开启但 SMTP 主机/账号/密码/收件人未补齐，邮件发不出');
  }
  if (!isTrueValue(val('ops.alert.escalation_enabled'))) {
    issues.push(
      'P0 告警升级链总开关未开启（ops.alert.escalation_enabled）：聊天渠道全失败时不会电话升级，P0 告警可能无人接听'
    );
  }
  // 电话通道/值班无条件查（总开关关也查）：否则运营把开关打开才发现无处可打，
  // 就绪检查少报一截。判据在 collectEscalationReadinessIssues，单测钉住此意图。
  issues.push(...collectEscalationReadinessIssues(val, isSet));
  return issues;
});

function isSecretKey(key: string) {
  return /secret|password|token|webhook/.test(key);
}

/** 含手机号的键：列表/编辑只见后端脱敏号，改号须填完整号码。 */
function isPhoneKey(key: string) {
  return /phone|mobile|oncall|roster/.test(key);
}

function displayValue(row: RuleRow) {
  const v = String(row.configValue ?? '').trim();
  // 列表与 CSV 导出共用本函数：密钥只报已配置不导出原值（后端亦只下发掩码）。
  // 是否已设置以服务端 valueSet 为准，兼容旧响应时回落掩码非空判定。
  if (isSecretKey(row.configKey)) {
    return (row.valueSet ?? Boolean(v)) ? '已配置（掩码）' : '暂无';
  }
  if (isBooleanKey(row.configKey)) return booleanDisplay(row.configValue);
  if (!v) return '暂无';
  return v;
}

function ruleUnitHint(key: string) {
  if (isBooleanKey(key)) return '开关';
  if (key.includes('webhook')) return 'URL';
  if (key.endsWith('smtp_port')) return '端口';
  if (key.endsWith('backlog.threshold')) return '张';
  if (key.includes('minutes')) return '分钟';
  if (key.includes('hours')) return '小时';
  if (key.endsWith('_c') || key.includes('temp')) return '℃';
  return '暂无';
}

function rowActions(row: RuleRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:config:edit' }
  ];
  if (isCustomKey(row.configKey)) {
    acts.push({
      key: 'delete',
      label: '删除',
      icon: Delete,
      type: 'danger',
      perm: 'ops:config:delete'
    });
  }
  return acts;
}

function isCustomKey(key: string) {
  return !builtinGroupOf(key);
}

/** 关键词为客户端过滤（fetchPage 内生效），查询/回车/清空触发重查 */
function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  void crud.search();
}

// 已在本页时再从全局搜索/参数页带词跳来：同步关键词重查（此前只读首查 query，
// 二次跳转仍停留在旧过滤结果，看起来像搜不到）。
watch(
  () => route.query.keyword,
  (value) => {
    const next = typeof value === 'string' ? value : '';
    if (next !== keyword.value) {
      keyword.value = next;
      void crud.search();
    }
  }
);

async function batchDelete() {
  // pickSelected 空选返回整页：不拦空选，「批量删除」无勾选会删整页自定义规则
  if (!crud.hasSelection) {
    ElMessage.warning('请先勾选自定义告警规则（内置键不可批量删除）');
    return;
  }
  const selected = crud.pickSelected(crud.displayItems);
  const targets = selected.filter((r) => isCustomKey(r.configKey));
  const skippedBuiltin = selected.length - targets.length;
  if (!targets.length) {
    ElMessage.warning('请先勾选自定义告警规则（内置键不可批量删除）');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除选中的 ${targets.length} 条自定义规则？${
        skippedBuiltin ? `另有 ${skippedBuiltin} 条内置键不可删，将跳过。` : ''
      }`,
      '批量删除',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  batchLoading.value = true;
  // 串行删除 + 分组映射只落一次：此前并行各自基于同一 customGroupMap 写回，后写覆盖先写，
  // 已删键的分组映射会复活。
  const results: PromiseSettledResult<void>[] = [];
  const deletedKeys: string[] = [];
  for (const row of targets) {
    try {
      await api.request(AdminEndpoints.systemConfig(row.configKey), 'DELETE');
      deletedKeys.push(row.configKey);
      results.push({ status: 'fulfilled', value: undefined });
    } catch (reason) {
      results.push({ status: 'rejected', reason });
    }
  }
  if (deletedKeys.some((k) => customGroupMap.value[k])) {
    const next = { ...customGroupMap.value };
    for (const k of deletedKeys) delete next[k];
    try {
      await persistCustomGroups(next);
    } catch (e) {
      ElMessage.warning(
        `规则已删除，但自定义分组映射更新失败：${e instanceof Error ? e.message : '未知错误'}`
      );
    }
  }
  batchLoading.value = false;
  // 🔴 部分失败此前只报条数、原因全丢
  const failures = results.flatMap((r, i) =>
    r.status === 'rejected'
      ? [`${targets[i].configKey}：${r.reason instanceof Error ? r.reason.message : '删除失败'}`]
      : []
  );
  const ok = results.length - failures.length;
  if (failures.length) {
    ElMessage.warning(
      `批量删除完成：成功 ${ok}，失败 ${failures.length}（${failures.slice(0, 3).join('；')}${
        failures.length > 3 ? ' 等' : ''
      }）`
    );
  } else {
    ElMessage.success(`批量删除完成：成功 ${ok}`);
  }
  await crud.load();
}

async function onRowAction({ key, row }: { key: string; row: RuleRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') await onDelete(row);
}

async function persistCustomGroups(next: Record<string, string>) {
  customGroupMap.value = next;
  await api.request(AdminEndpoints.systemConfigs, 'PUT', {
    configKey: GROUP_META_KEY,
    configValue: JSON.stringify(next),
    description: '告警规则页自定义分组映射（内部）'
  });
}

function openCreate() {
  openCreateForKey(creatableBuiltinKeys.value[0] || '');
}

/** 空结果指路「新增该配置」：预选目标白名单键，不让运营在下拉里再找一遍。 */
function openCreateForKey(key: string) {
  if (!creatableBuiltinKeys.value.length) {
    ElMessage.info('白名单键均已存在，请直接编辑列表项');
    return;
  }
  creating.value = true;
  const target = creatableBuiltinKeys.value.includes(key) ? key : creatableBuiltinKeys.value[0];
  form.configKey = target;
  form.group = builtinGroupOf(target) || '告警渠道';
  form.configValue = '';
  form.description = '';
  dialogVisible.value = true;
}

function openEdit(row: RuleRow) {
  creating.value = false;
  form.group = row.group || resolveGroup(row.configKey);
  form.configKey = row.configKey;
  // 密钥编辑只回填掩码占位（原样保存=不修改，输入新值=覆盖），弹窗不展示原值。
  form.configValue =
    isSecretKey(row.configKey) && (row.valueSet ?? Boolean(String(row.configValue ?? '').trim()))
      ? '******'
      : (row.configValue ?? '');
  form.description = row.description || '';
  dialogVisible.value = true;
}

async function save() {
  const configKey = form.configKey.trim();
  const configValue = String(form.configValue ?? '').trim();
  if (!configKey) {
    ElMessage.warning('请选择配置键');
    return;
  }
  if (creating.value && !builtinGroupOf(configKey)) {
    ElMessage.warning('仅允许白名单键；自定义键不会被调度读取');
    return;
  }
  // 渠道/联系方式/模式类可清空停用（后端空串=关闭/回落默认）；阈值类清空会回落默认，
  // 仍要求填值，避免误清后以为阈值还在。
  const clearable =
    isSecretKey(configKey) ||
    isPhoneKey(configKey) ||
    configKey.includes('.email.') ||
    configKey === 'ops.alert.escalation_types' ||
    configKey === 'ops.exception.alert.low_severity_mode';
  if (!configValue && !isBooleanKey(configKey) && !clearable) {
    ElMessage.warning('请填写当前值');
    return;
  }
  const value = isBooleanKey(configKey)
    ? isTrueValue(configValue)
      ? 'true'
      : 'false'
    : configValue;
  const existing = rows.value.find((r) => r.configKey === configKey);
  const wasSet = existing
    ? (existing.valueSet ?? Boolean(String(existing.configValue ?? '').trim()))
    : false;
  // 🔴 自动处置类键保存即对线上订单与设备生效；关升级链/邮件/异常告警、清空已配渠道
  // 同样是「告警变哑」的高风险动作，一律二次确认（此前关开关/清渠道无确认且清不了）。
  const disablingAlert =
    ([
      'ops.alert.escalation_enabled',
      'ops.alert.email.enabled',
      'ops.exception.alert.enabled'
    ].includes(configKey) &&
      value === 'false') ||
    (!value && wasSet && clearable);
  const isAutoAction = /auto_/.test(configKey) || (isBooleanKey(configKey) && value === 'true');
  if (isAutoAction || disablingAlert) {
    try {
      await ElMessageBox.confirm(
        disablingAlert
          ? `即将${value ? '关闭' : '清空'}「${alertKeyLabel(configKey)}」（${configKey}）。保存后该告警渠道/升级链立即停用，确认保存？`
          : `即将把「${configKey}」设为 ${value || '空'}。这是自动处置类配置，保存后立即对线上订单/设备生效，确认保存？`,
        disablingAlert ? '确认停用告警' : '确认自动处置配置',
        { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }
      );
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.systemConfigs, 'PUT', {
      configKey,
      configValue: value,
      description: form.description.trim()
    });
    // 自定义键改分组真落库（内置键分组固定，控件已禁用）
    if (!builtinGroupOf(configKey) && customGroupMap.value[configKey] !== form.group) {
      await persistCustomGroups({ ...customGroupMap.value, [configKey]: form.group });
    }
    ElMessage.success('已保存（渠道类请用「测试发送」验证真能收到）');
    dialogVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function onDelete(row: RuleRow) {
  try {
    await ElMessageBox.confirm(
      `确认删除告警规则「${row.configKey}」？系统默认项删除后可能被重新初始化。`,
      '删除告警规则',
      { type: 'warning' }
    );
    await api.request(AdminEndpoints.systemConfig(row.configKey), 'DELETE');
    if (customGroupMap.value[row.configKey]) {
      const next = { ...customGroupMap.value };
      delete next[row.configKey];
      await persistCustomGroups(next);
    }
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '删除失败');
    }
  }
}

/**
 * 试发一条测试告警到所有已配置渠道。
 *
 * 告警渠道（尤其飞书）配错时 HTTP 仍是 200，只在响应体里带业务码，所以「保存成功」
 * 不等于「收得到」。这个按钮把每个渠道的真实投递结果（含平台业务码）直接摊开，
 * 不需要任何监控栈就能确认通不通。
 */
async function onTestAlertChannels() {
  testingAlert.value = true;
  try {
    const probes = await api.request<AlertChannelProbe[]>(
      AdminEndpoints.systemConfigAlertTest,
      'POST',
      {}
    );
    if (!probes.length) {
      ElMessage.warning(
        '没有已配置的告警渠道（飞书/钉钉/企微/通用回调/邮件均未配）：请先填写并保存，告警目前只写站内日志'
      );
      return;
    }
    const channelLabels: Record<string, string> = {
      FEISHU: '飞书',
      DINGTALK: '钉钉',
      WECOM: '企业微信',
      WEBHOOK: '通用回调',
      EMAIL: '邮件'
    };
    const lines = probes.map(
      (p) =>
        `${channelLabels[p.channel] || p.channel}：${
          p.delivered ? '已投递' : `投递失败 —— ${p.detail || '未返回原因'}`
        }`
    );
    // 未配置渠道后端不试发，必须明示，不能把「已配的都通」读成「全部渠道就绪」
    const probed = new Set(probes.map((p) => p.channel));
    for (const [code, label] of Object.entries(channelLabels)) {
      if (!probed.has(code)) lines.push(`${label}：未配置（未试发）`);
    }
    lines.push('注：争议 SLA 通知地址、电话升级通道不在本次试发范围内。');
    const allOk = probes.every((p) => p.delivered);
    await ElMessageBox.alert(
      `<div style="line-height:1.9">${lines.map((l) => `<div>${escapeHtml(l)}</div>`).join('')}</div>`,
      allOk ? '测试发送：已配置渠道全部成功' : '测试发送：存在失败',
      { dangerouslyUseHTMLString: true, confirmButtonText: '知道了' }
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '测试发送失败');
  } finally {
    testingAlert.value = false;
  }
}

/** 渠道返回的业务码文案来自外部平台，拼进 HTML 前一律转义。 */
function escapeHtml(s: string) {
  return s.replaceAll(
    /[&<>"']/g,
    (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c] || c
  );
}
</script>

<style scoped>
/* 搜索 0 条指路（替代只剩空表）：与参数页 reviewer-warning 同色系 */
.empty-search-hint {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
/* 告警就绪警告：比普通空搜索提示更醒目（红边+加粗标题），避免总开关未开启被当成小字备注 */
.readiness-alert {
  border-color: var(--el-color-danger-light-5);
  border-left: 4px solid var(--el-color-danger);
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger-dark-2);
  font-size: 13px;
}
.readiness-alert__title {
  font-weight: 700;
}
.readiness-alert__action {
  margin-top: var(--space-1);
}
.form-group-title {
  margin: var(--space-1) 0 var(--space-3);
  font-weight: 600;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.form-group-title:not(:first-child) {
  margin-top: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--el-border-color-lighter);
}
.option-key {
  margin-left: var(--space-2);
  color: var(--el-text-color-placeholder);
  font-size: var(--admin-font-size-sm);
}
</style>
