<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >优惠券<HelpTip
                content="券定义与发券；面值 / 门槛等金额列居中。"
                aria-label="优惠券说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.selectedKeys.length && auth.hasPerm('ops:coupon:edit')"
            type="warning"
            @click="batchDisable"
          >
            批量停用 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button v-hasPermi="['ops:coupon:create']" type="primary" @click="openCreate"
            >新建优惠券</el-button
          >
          <el-button
            v-hasPermi="['ops:coupon:create', 'ops:coupon:issue']"
            @click="showIssue = true"
            >手动发券</el-button
          >
          <el-button v-hasPermi="['ops:coupon:create', 'ops:coupon:issue']" @click="openBatchIssue"
            >批量发券</el-button
          >
          <!-- 批次2 已发券撤销：运营端无已发券列表面，按券编号撤销（仅 UNUSED，理由必填） -->
          <el-button v-hasPermi="['ops:coupon:create', 'ops:coupon:issue']" @click="openRevoke"
            >撤销已发券</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="名称 / ID"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="statusFilter" clearable placeholder="全部" @change="search">
          <el-option :label="displayLabel('enable_status', 'ACTIVE')" value="ACTIVE" />
          <el-option :label="displayLabel('enable_status', 'INACTIVE')" value="INACTIVE" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="couponDefId"
          selectable
          :actions="rowActions"
          :action-width="100"
          actions-testid="coupon"
          empty-text="暂无优惠券"
          sort-field-label="券定义编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="couponDefId" label="券定义编号" width="100" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.couponDefId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="优惠券" min-width="150" class-name="col-text">
            <template #default="{ row }">{{ row.couponName || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="类型"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{
                displayLabel('coupon_type', row.couponType, '未知类型')
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="面值" width="96" align="center" class-name="col-money">
            <template #default="{ row }">
              <template v-if="row.couponType === 'PERCENT_OFF'">
                {{ row.discountPercent == null ? '未统计' : `${row.discountPercent}%` }}
              </template>
              <template v-else>{{ yuan(row.denominationCents) }}</template>
            </template>
          </el-table-column>
          <el-table-column label="最低消费" width="100" align="center" class-name="col-money">
            <template #default="{ row }">{{ yuan(row.minSpendCents) }}</template>
          </el-table-column>
          <el-table-column
            label="有效期"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.validityDays }}天</template>
          </el-table-column>
          <el-table-column label="绑定活动" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.activityId" :title="`活动编号 ${row.activityId}`">{{
                activityNameOf(row.activityId)
              }}</span>
              <span v-else>未绑定</span>
            </template>
          </el-table-column>
          <!-- 使用范围/成本承担方行数据一直有（CSV 也导出），此前列表看不到，运营须点编辑才知 -->
          <el-table-column label="使用范围 / 承担方" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <div>{{ scopeLabelOf(row.scopeType) }}</div>
              <div class="muted">{{ costBearerLabel(row) }}</div>
            </template>
          </el-table-column>
          <el-table-column
            label="发行/总量"
            width="110"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }"
              >{{ row.issuedCount }}/{{ row.maxIssueCount || '不限' }}</template
            >
          </el-table-column>
          <el-table-column
            label="剩余"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="!row.maxIssueCount">不限</span>
              <span v-else-if="row.issuedCount == null">未统计</span>
              <span v-else>{{
                Math.max(0, Number(row.maxIssueCount) - Number(row.issuedCount))
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="说明" width="160" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.description || ''">{{
                row.description || '暂无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                {{ displayLabel('enable_status', row.status, '未知状态') }}
              </el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="showCreate"
      :title="editingId ? '编辑优惠券' : '新建优惠券'"
      class="dialog-wide"
      destroy-on-close
    >
      <el-form :model="createForm" label-width="auto">
        <div class="form-group-title">券面信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="名称" required>
              <el-input
                v-model="createForm.couponName"
                maxlength="128"
                placeholder="如 新人首单立减 3 元"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="类型">
              <el-select v-model="createForm.couponType" style="width: 100%">
                <el-option
                  v-for="item in dictOptions('coupon_type')"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="createForm.couponType !== 'PERCENT_OFF'" :span="12">
            <el-form-item label="面值(元)" required>
              <el-input-number
                v-model="createForm.denominationYuan"
                :min="0.01"
                :step="0.5"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="createForm.couponType === 'PERCENT_OFF'" :span="12">
            <el-form-item label="折扣百分比" required>
              <el-input-number
                v-model="createForm.discountPercent"
                :min="1"
                :max="99"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="最低消费(元)">
              <el-input-number
                v-model="createForm.minSpendYuan"
                :min="0"
                :step="1"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item required>
              <template #label>
                有效天数
                <HelpTip content="自领取之日起算，到期自动失效。" aria-label="有效天数说明" />
              </template>
              <el-input-number
                v-model="createForm.validityDays"
                :min="1"
                :max="3650"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="发放总量">
              <el-input-number
                v-model="createForm.maxIssueCount"
                :min="0"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="描述">
              <el-input
                v-model="createForm.description"
                type="textarea"
                maxlength="500"
                :rows="2"
                placeholder="券的使用说明，展示给顾客"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="绑定活动">
              <el-select
                v-model="createForm.activityId"
                clearable
                filterable
                placeholder="可不选，绑定后发券从该活动预算扣"
                style="width: 100%"
              >
                <el-option
                  v-for="a in activityOptions"
                  :key="a.activityId"
                  :label="a.activityName"
                  :value="a.activityId"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">使用范围</div>
        <!-- 🔴 V319 券可用范围：迁移前 device_scope 是死字段（配了不生效），
             V319 起由后端 CouponScopeValidator 真正参与判定。 -->
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="可用范围">
              <el-select v-model="createForm.scopeType" style="width: 100%">
                <el-option
                  v-for="o in SCOPE_TYPE_OPTIONS"
                  :key="o.value"
                  :label="o.label"
                  :value="o.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="成本承担方">
              <el-select v-model="createForm.costBearer" style="width: 100%">
                <el-option label="商户承担" value="MERCHANT" />
                <el-option label="平台承担（仅自营柜机）" value="PLATFORM" />
              </el-select>
              <div v-if="createForm.costBearer === 'PLATFORM'" class="field-hint">
                平台承担只能投自营柜机，范围含非自营柜时后端将拒绝保存/启用。
              </div>
            </el-form-item>
          </el-col>
          <el-col v-if="createForm.scopeType === 'MERCHANT'" :span="12">
            <el-form-item label="适用商户" required>
              <!-- 2026-12-21：手输编号改商户下拉。目录端点要 ops:merchant:list，
                   无权限/失败时选项为空，allow-create 退化为原手输行为（保留原注释的越权顾虑） -->
              <el-select
                v-model="createForm.scopeMerchantId"
                filterable
                clearable
                allow-create
                default-first-option
                :loading="merchantOptionsLoading"
                placeholder="选择商户；无列表权限时可手动输入编号"
                style="width: 100%"
              >
                <el-option
                  v-for="m in merchantOptions"
                  :key="m.merchantId"
                  :label="`${m.merchantName || m.merchantId}（${m.merchantId}）`"
                  :value="m.merchantId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="createForm.scopeType === 'DEVICE'" :span="24">
            <el-form-item label="适用设备" required>
              <el-select
                v-model="createForm.scopeDeviceIds"
                multiple
                filterable
                allow-create
                default-first-option
                :loading="deviceOptionsLoading"
                placeholder="至少选择一台柜机（留空将被拒绝）；可搜索选择或手动输入编号"
                style="width: 100%"
              >
                <el-option
                  v-for="d in deviceOptions"
                  :key="d.deviceId"
                  :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
                  :value="d.deviceId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="createForm.scopeType === 'LINE_MANAGER'" :span="24">
            <el-form-item label="适用线长" required>
              <el-select
                v-model="createForm.scopeManagerIds"
                multiple
                filterable
                collapse-tags
                collapse-tags-tooltip
                placeholder="选择线长（按线长当前绑定的柜机实时生效）"
                style="width: 100%"
              >
                <el-option
                  v-for="m in lineManagerOptions"
                  :key="m.managerId"
                  :label="lineManagerLabel(m)"
                  :value="m.managerId"
                  :disabled="m.status !== 'ACTIVE'"
                />
              </el-select>
              <div class="field-hint">
                按线长当前 ACTIVE 绑定实时生效；线长停用或柜机解绑后立即不再命中。
              </div>
            </el-form-item>
          </el-col>
        </el-row>
        <!-- 2026-12-21 更新：商户/设备改为带选项的下拉（选项按权限加载），
             allow-create 保留手输兜底 ⇒ 无 ops:merchant:list / ops:device:list 权限时
             行为与原文本输入完全一致（越权看不到列表的原安全考量不变）。 -->
      </el-form>
      <template #footer>
        <el-button @click="showCreate = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onCreateSubmit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showIssue" title="手动发券" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="优惠券">
          <el-select v-model="issueForm.couponDefId" style="width: 100%">
            <el-option
              v-for="d in activeCoupons"
              :key="d.couponDefId"
              :label="d.couponName"
              :value="d.couponDefId"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <template #label>
            用户编号
            <HelpTip content="在「用户管理」可查到该编号。" aria-label="用户编号说明" />
          </template>
          <el-input-number
            v-model="issueForm.userId"
            :min="1"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showIssue = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onIssueSubmit">发放</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchVisible" title="批量发券" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="优惠券">
          <el-select v-model="batchForm.couponDefId" style="width: 100%">
            <el-option
              v-for="d in activeCoupons"
              :key="d.couponDefId"
              :label="d.couponName"
              :value="d.couponDefId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="用户编号">
          <el-input
            v-model="batchForm.userIdsText"
            type="textarea"
            :rows="6"
            placeholder="每行一个用户编号，也可用逗号分隔"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onBatchIssueSubmit">批量发放</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="revokeVisible" title="撤销已发券" width="520px">
      <div class="revoke-hint">
        仅未使用（UNUSED）的已发券可撤销；已使用/冻结中/已过期不可撤销。券编号为发券成功时返回的编号，理由必填并留审计。
      </div>
      <el-form label-width="auto" style="margin-top: 16px">
        <el-form-item label="券编号" required>
          <el-input-number
            v-model="revokeForm.couponId"
            :min="1"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="撤销理由" required>
          <el-input
            v-model="revokeForm.reason"
            type="textarea"
            maxlength="500"
            placeholder="撤销理由（必填，如误发/发错用户）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="revokeVisible = false">取消</el-button>
        <el-button type="danger" :loading="saving" @click="onRevokeSubmit">确认撤销</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { SwitchButton, Ticket, EditPen } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { yuanText as yuan, yuanToCents, centsToYuanFixed } from '@/utils/display'; // 面值/门槛缺失显未统计，不假 ¥0.00
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useAuthStore } from '@/stores/auth';
import { errorMessage } from '@/utils/error-message';
import { runFundReviewBatch } from '@/utils/money-ui-contracts';
import type {
  OpenApiCouponDefinitionDto,
  OpenApiPromotionActivityDto
} from '@aicabinet/shared-types';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const saving = ref(false);
const keyword = ref('');
const statusFilter = ref('');
const activeCoupons = ref<OpenApiCouponDefinitionDto[]>([]);
const activityOptions = ref<OpenApiPromotionActivityDto[]>([]);
const showCreate = ref(false);
const editingId = ref<number | null>(null);

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<OpenApiCouponDefinitionDto>({
  rowKey: (r) => r.couponDefId ?? 0,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (statusFilter.value) q.set('status', statusFilter.value);
    return api.request<{ items: OpenApiCouponDefinitionDto[]; total: number }>(
      AdminEndpoints.couponDefinitionsList(q),
      'GET'
    );
  },
  sort: { prop: 'couponDefId', mode: 'local' }
});

async function loadActiveCoupons() {
  try {
    activeCoupons.value =
      (
        await api.request<{ items: OpenApiCouponDefinitionDto[] }>(
          AdminEndpoints.couponDefinitionsActive,
          'GET'
        )
      ).items || [];
  } catch (e) {
    activeCoupons.value = [];
    ElMessage.warning(errorMessage(e, '在售优惠券加载失败，发券下拉可能为空'));
  }
}

async function loadActivityOptions() {
  if (!auth.hasPerm('ops:promotion:list')) return; // 无活动列表权限不请求，绑定活动回显为编号
  try {
    activityOptions.value =
      (
        await api.request<{ items: OpenApiPromotionActivityDto[] }>(
          AdminEndpoints.promotionsOptions,
          'GET'
        )
      ).items || [];
  } catch (e) {
    activityOptions.value = [];
    ElMessage.warning(errorMessage(e, '活动选项加载失败，绑定活动可能只显示编号'));
  }
}

/** 列表绑定活动此前只显 activityId；活动名由既有 promotionsOptions 映射（首查时一并拉） */
function activityNameOf(activityId?: number | null) {
  if (!activityId) return '未绑定';
  const hit = activityOptions.value.find((a) => a.activityId === activityId);
  return hit?.activityName || `活动 ${activityId}`;
}

function costBearerLabel(row: OpenApiCouponDefinitionDto) {
  const v = (row as { costBearer?: string }).costBearer;
  return v === 'PLATFORM' ? '平台承担' : v === 'MERCHANT' ? '商户承担' : '承担方未知';
}

const showIssue = ref(false);
const batchVisible = ref(false);
const batchForm = ref<{ couponDefId: number | null; userIdsText: string }>({
  couponDefId: null,
  userIdsText: ''
});

async function batchDisable() {
  const targets = crud.items.filter(
    (r) =>
      r.couponDefId != null && crud.selectedKeys.includes(r.couponDefId) && r.status === 'ACTIVE'
  );
  if (!targets.length) return ElMessage.warning('请勾选已启用的优惠券');
  try {
    await ElMessageBox.confirm(`确认停用选中的 ${targets.length} 张优惠券？`, '批量停用', {
      type: 'warning'
    });
  } catch {
    return;
  }
  // 审查一致性：串行逐条隔离，单条失败不中断整批，并汇总成功/失败数。
  const { ok, failures } = await runFundReviewBatch(
    targets,
    (r) => String(r.couponDefId),
    (r) => api.request(AdminEndpoints.couponDefinitionStatus(r.couponDefId ?? 0, 'INACTIVE'), 'PUT')
  );
  if (failures.length) {
    ElMessage.warning(
      `已停用 ${ok} 张；${failures.length} 张失败（${failures.slice(0, 3).join('；')}${
        failures.length > 3 ? ' 等' : ''
      }）`
    );
  } else {
    ElMessage.success(`已停用 ${targets.length} 张优惠券`);
    crud.clearSelection();
  }
  await crud.load();
  await loadActiveCoupons();
}

const createForm = ref<{
  couponName: string;
  couponType: string;
  denominationYuan: number;
  minSpendYuan: number;
  discountPercent: number | null;
  validityDays: number;
  maxIssueCount: number;
  description: string;
  activityId: number | null;
  // ---- V319 券可用范围 ----
  /** ALL=全平台 / DEVICE=指定柜机 / MERCHANT=指定商户 / LINE_MANAGER=指定线长 */
  scopeType: 'ALL' | 'DEVICE' | 'MERCHANT' | 'LINE_MANAGER';
  /** MERCHANT 范围时选中的商户 ID */
  scopeMerchantId: string | null;
  /** DEVICE 范围时选中的柜机 ID 集合（空 = 不限制） */
  scopeDeviceIds: string[];
  /** CB-106：LINE_MANAGER 范围时选中的线长 ID 集合（字符串保存，避免 19 位雪花 ID 丢精度） */
  scopeManagerIds: string[];
  /** 促销成本承担方 PLATFORM/MERCHANT（平台承担仅自营柜） */
  costBearer: 'PLATFORM' | 'MERCHANT';
}>({
  couponName: '',
  couponType: 'AMOUNT_OFF',
  denominationYuan: 1,
  minSpendYuan: 0,
  discountPercent: null,
  validityDays: 30,
  maxIssueCount: 0,
  description: '',
  activityId: null,
  scopeType: 'ALL',
  scopeMerchantId: null,
  scopeDeviceIds: [],
  scopeManagerIds: [],
  costBearer: 'MERCHANT'
});

/**
 * V319 范围类型的中文标签。🔴 刻意不在模板里内联字符串 ——
 * 后端枚举是英文码，界面上暴露英文码会让运营以为要填代码。
 */
const SCOPE_TYPE_OPTIONS = [
  { value: 'ALL', label: '全平台通用' },
  { value: 'MERCHANT', label: '指定商户（该商户名下所有柜机）' },
  { value: 'DEVICE', label: '指定柜机' },
  { value: 'LINE_MANAGER', label: '指定线长（所选线长当前绑定的柜机）' }
] as const;

interface LineManagerOption {
  managerId: string;
  managerName?: string;
  orgName?: string;
  status?: string;
}
const lineManagerOptions = ref<LineManagerOption[]>([]);

function lineManagerLabel(m: LineManagerOption) {
  const org = m.orgName ? ` · ${m.orgName}` : '';
  const disabled = m.status && m.status !== 'ACTIVE' ? '（已停用）' : '';
  return `${m.managerName || `线长 ${m.managerId}`}${org}${disabled}`;
}

async function loadLineManagers() {
  try {
    lineManagerOptions.value =
      (await api.request<LineManagerOption[]>(AdminEndpoints.couponLineManagerOptions(), 'GET')) ||
      [];
  } catch (e) {
    lineManagerOptions.value = [];
    ElMessage.warning(errorMessage(e, '线长选项加载失败'));
  }
}
const issueForm = ref<{ couponDefId: number | null; userId: number | null }>({
  couponDefId: null,
  userId: null
});

const typeCodeByLabel: Record<string, string> = Object.fromEntries(
  dictOptions('coupon_type').flatMap(
    (o) =>
      [
        [o.label, o.value],
        [o.value, o.value]
      ] as [string, string][]
  )
);
const CSV_HEADERS = [
  '名称',
  '类型',
  '面值(元)',
  '最低消费(元)',
  '折扣百分比',
  '有效天数',
  '总量限制',
  '描述',
  '状态',
  // 🔴 范围三列必须随 CSV 走：导入此前不带 scope，券一律静默变「全平台通用」
  '可用范围',
  '适用商户',
  '适用设备',
  '适用线长',
  // 成本承担方/绑定活动必须随 CSV 往返：此前导入不带，平台承担券静默变商户承担、活动预算脱钩
  '成本承担方',
  '绑定活动ID'
];

/** 范围标签 ↔ 码（与表单 SCOPE_TYPE_OPTIONS 同源，避免 CSV 里出现英文码）。 */
const scopeCodeByLabel: Record<string, string> = Object.fromEntries(
  SCOPE_TYPE_OPTIONS.flatMap(
    (o) =>
      [
        [o.label, o.value],
        [o.value, o.value]
      ] as [string, string][]
  )
);
function scopeLabelOf(code?: string | null) {
  if (!code) return '全平台通用';
  // 未知范围码不得显示/导出为全平台（导出再导入会把受限券放宽）
  return SCOPE_TYPE_OPTIONS.find((o) => o.value === code)?.label ?? `范围未知（${code}）`;
}

/**
 * 解析 CSV 的范围三列。返回 null = 该行不可导入（范围无法识别，或声明「指定商户」却没填商户）。
 *
 * 🔴 不可识别时**拒绝该行**，绝不静默降级为全平台——那正是本次要堵的资损向缺口。
 * 范围列整列为空（老模板）才按后端口径「空白 = ALL」处理。
 */
function parseScopeFromCsv(row: Record<string, string>): {
  scopeType: string;
  scopeMerchantId: string | null;
  scopeDeviceIds: string[];
  scopeManagerIds: string[];
} | null {
  const raw = (row['可用范围'] || '').trim();
  const merchantId = (row['适用商户'] || '').trim();
  const deviceIds = (row['适用设备'] || '')
    .split(/[;；,，]/)
    .map((s) => s.trim())
    .filter(Boolean);
  const managerIds = (row['适用线长'] || '')
    .split(/[;；,，]/)
    .map((s) => s.trim())
    .filter(Boolean);
  if (!raw) {
    // 老模板无范围列但填了范围明细：拒绝而非静默丢弃明细变全平台
    if (merchantId || deviceIds.length || managerIds.length) return null;
    return { scopeType: 'ALL', scopeMerchantId: null, scopeDeviceIds: [], scopeManagerIds: [] };
  }
  const code = scopeCodeByLabel[raw] ?? scopeCodeByLabel[raw.toUpperCase()];
  if (!code) return null;
  if (code === 'MERCHANT' && !merchantId) return null;
  if (code === 'DEVICE' && !deviceIds.length) return null;
  // 与所选范围无关的明细列填了值：拒绝整行，避免静默丢弃造成范围误解
  if (code === 'ALL' && (merchantId || deviceIds.length || managerIds.length)) return null;
  if (code === 'MERCHANT' && (deviceIds.length || managerIds.length)) return null;
  if (code === 'DEVICE' && (merchantId || managerIds.length)) return null;
  if (code === 'LINE_MANAGER' && (merchantId || deviceIds.length)) return null;
  if (code === 'LINE_MANAGER') {
    if (!managerIds.length || managerIds.some((id) => !/^[1-9]\d*$/.test(id))) {
      return null;
    }
  }
  return {
    scopeType: code,
    scopeMerchantId: code === 'MERCHANT' ? merchantId : null,
    scopeDeviceIds: code === 'DEVICE' ? deviceIds : [],
    scopeManagerIds: code === 'LINE_MANAGER' ? managerIds : []
  };
}

// 导出/下载模板/导入并入 CrudTable 内建工具条（选中优先导出、文件命名走共享 csvFileName）
const csvOptions: CrudCsvOptions = {
  filePrefix: '优惠券',
  exportPerm: 'ops:coupon:export',
  importPerm: 'ops:coupon:import',
  headers: CSV_HEADERS,
  toRows: (rows) =>
    rows.map((row) => [
      row.couponName,
      displayLabel('coupon_type', row.couponType, '未知类型'),
      centsToYuanFixed(row.denominationCents),
      centsToYuanFixed(row.minSpendCents), // 缺失导空串，不假 0.00
      row.discountPercent ?? '',
      row.validityDays,
      row.maxIssueCount ?? '',
      row.description || '',
      displayLabel('enable_status', row.status, '未知状态'),
      scopeLabelOf(row.scopeType),
      row.scopeMerchantId || '',
      (row.scopeDeviceIds || []).join(';'),
      (row.scopeManagerIds || []).join(';'),
      (row as { costBearer?: string }).costBearer === 'PLATFORM'
        ? '平台承担'
        : (row as { costBearer?: string }).costBearer === 'MERCHANT'
          ? '商户承担'
          : (row as { costBearer?: string }).costBearer || '',
      row.activityId == null ? '' : String(row.activityId)
    ]),
  templateSample: [
    '示例优惠券',
    '满减券',
    '5',
    '0',
    '',
    '30',
    '100',
    '示例描述',
    displayLabel('enable_status', 'INACTIVE'),
    '全平台通用',
    '',
    '',
    '',
    '商户承担',
    ''
  ],
  onImportRows: async (rows) => {
    // 先全量严格校验再提交：任一行非法整批不导入（旧实现逐行边导边跳，半批成功后
    // 用户整表重导即重复建券；数值列 Number(...)||默认值 还把非法值静默改成 90/30/0）。
    type ImportPayload = {
      lineNo: number;
      name: string;
      wantsActive: boolean;
      body: Record<string, unknown>;
    };
    const payloads: ImportPayload[] = [];
    const rejected: string[] = [];
    const cell = (row: Record<string, string>, ...keys: string[]) => {
      for (const k of keys) {
        if (row[k] != null) return String(row[k]).trim();
      }
      return '';
    };
    const hasCol = (row: Record<string, string>, ...keys: string[]) => keys.some((k) => k in row);
    // 金额（元）：非负、最多两位小数；返回分，非法 null。空串由调用方按列语义处理。
    const parseYuanCents = (raw: string): number | null => {
      if (!/^\d+(\.\d{1,2})?$/.test(raw)) return null;
      const cents = yuanToCents(raw);
      return cents != null && cents <= 2147483647 ? cents : null;
    };
    const parseIntStrict = (raw: string, min: number, max: number): number | null => {
      if (!/^\d+$/.test(raw)) return null;
      const n = Number(raw);
      return Number.isSafeInteger(n) && n >= min && n <= max ? n : null;
    };

    rows.forEach((row, idx) => {
      const lineNo = idx + 2; // 第 1 行是表头
      const name = cell(row, '名称', 'couponName');
      const fail = (reason: string) =>
        rejected.push(`第${lineNo}行${name ? `「${name}」` : ''}：${reason}`);
      if (name.length > 128) return fail('名称不能超过 128 字');
      if (cell(row, '描述', 'description').length > 500) return fail('描述不能超过 500 字');
      if (!name) {
        // 整行皆空（尾部空行）跳过；有数据却没名称必须报行号，不得静默丢弃
        if (Object.values(row).some((v) => String(v ?? '').trim())) fail('名称不能为空');
        return;
      }
      const typeRaw = cell(row, '类型', 'couponType');
      const couponType = typeCodeByLabel[typeRaw] ?? typeCodeByLabel[typeRaw.toUpperCase()];
      if (!couponType) return fail(`类型无法识别「${typeRaw || '空'}」`);
      const isPercent = couponType === 'PERCENT_OFF';

      const denominationRaw = cell(row, '面值(元)', 'denominationYuan');
      let denominationCents = 0;
      if (isPercent) {
        if (denominationRaw && parseYuanCents(denominationRaw) !== 0) {
          return fail('折扣券面值须为空或 0');
        }
      } else {
        const v = denominationRaw ? parseYuanCents(denominationRaw) : null;
        if (v == null || v <= 0)
          return fail(`面值(元)非法「${denominationRaw || '空'}」（须为大于 0、最多两位小数）`);
        denominationCents = v;
      }
      const minSpendRaw = cell(row, '最低消费(元)', 'minSpendYuan');
      const minSpendCents = minSpendRaw ? parseYuanCents(minSpendRaw) : 0;
      if (minSpendCents == null) return fail(`最低消费(元)非法「${minSpendRaw}」`);

      const discountRaw = cell(row, '折扣百分比', 'discountPercent');
      let discountPercent: number | null = null;
      if (isPercent) {
        discountPercent = parseIntStrict(discountRaw, 1, 99);
        if (discountPercent == null)
          return fail(`折扣百分比非法「${discountRaw || '空'}」（须为 1~99 整数）`);
      } else if (discountRaw && discountRaw !== '0') {
        return fail('非折扣券折扣百分比须为空或 0');
      }
      const validityRaw = cell(row, '有效天数', 'validityDays');
      const validityDays = parseIntStrict(validityRaw, 1, 3650);
      if (validityDays == null)
        return fail(`有效天数非法「${validityRaw || '空'}」（须为 1~3650 整数）`);
      const maxIssueRaw = cell(row, '总量限制', 'maxIssueCount');
      const maxIssueCount = maxIssueRaw ? parseIntStrict(maxIssueRaw, 0, 2147483647) : 0;
      if (maxIssueCount == null)
        return fail(`总量限制非法「${maxIssueRaw}」（须为非负整数，空=不限）`);

      const statusRaw = cell(row, '状态', 'status');
      const activeLabel = displayLabel('enable_status', 'ACTIVE');
      const inactiveLabel = displayLabel('enable_status', 'INACTIVE');
      let wantsActive: boolean;
      if (statusRaw.toUpperCase() === 'ACTIVE' || statusRaw === activeLabel) wantsActive = true;
      else if (statusRaw.toUpperCase() === 'INACTIVE' || statusRaw === inactiveLabel)
        wantsActive = false;
      else if (!statusRaw && !hasCol(row, '状态', 'status')) wantsActive = false;
      else return fail(`状态无法识别「${statusRaw || '空'}」`);

      // 成本承担方：老模板无此列按商户承担（与后端默认一致）；有列却为空/无法识别整行拒绝，
      // 绝不把平台承担静默降级为商户承担（资损向）。
      const bearerRaw = cell(row, '成本承担方', 'costBearer');
      let costBearer: 'PLATFORM' | 'MERCHANT';
      if (!hasCol(row, '成本承担方', 'costBearer')) costBearer = 'MERCHANT';
      else if (bearerRaw === '平台承担' || bearerRaw.toUpperCase() === 'PLATFORM')
        costBearer = 'PLATFORM';
      else if (bearerRaw === '商户承担' || bearerRaw.toUpperCase() === 'MERCHANT')
        costBearer = 'MERCHANT';
      else return fail(`成本承担方无法识别「${bearerRaw || '空'}」（须为 平台承担/商户承担）`);

      // 绑定活动ID 以字符串传输防雪花 ID 丢精度；空=不绑定，非空须正整数
      const activityRaw = cell(row, '绑定活动ID', 'activityId');
      if (activityRaw && !/^[1-9]\d*$/.test(activityRaw)) {
        return fail(`绑定活动ID非法「${activityRaw}」`);
      }

      const scope = parseScopeFromCsv(row);
      if (!scope) {
        return fail('可用范围无法识别，或所选范围缺少对应明细/填了无关明细列');
      }
      payloads.push({
        lineNo,
        name,
        wantsActive,
        body: {
          couponName: name,
          couponType,
          denominationCents,
          minSpendCents,
          discountPercent,
          validityDays,
          maxIssueCount,
          description: cell(row, '描述', 'description'),
          activityId: activityRaw || null,
          scopeType: scope.scopeType,
          scopeMerchantId: scope.scopeMerchantId,
          scopeDeviceIds: scope.scopeDeviceIds,
          scopeManagerIds: scope.scopeManagerIds,
          costBearer
        }
      });
    });

    if (rejected.length) {
      throw new Error(
        `导入已取消（未导入任何行），共 ${rejected.length} 行校验失败：` +
          `${rejected.slice(0, 10).join('；')}${rejected.length > 10 ? ' 等' : ''}。修正后重新导入整表即可。`
      );
    }
    if (!payloads.length) return 0;

    // 提交阶段逐行隔离并汇总：后端无批次幂等，半批失败时必须明示已导入行，
    // 提示只补失败行、切勿整表重导（否则已导入行重复建券）。
    let ok = 0;
    const failures: string[] = [];
    for (const item of payloads) {
      try {
        const created = await api.request<OpenApiCouponDefinitionDto>(
          AdminEndpoints.couponDefinitions,
          'POST',
          item.body
        );
        if (!created?.couponDefId) {
          failures.push(
            `第${item.lineNo}行「${item.name}」创建响应缺少券编号，状态未知，请到列表核对`
          );
          continue;
        }
        if (!item.wantsActive) {
          try {
            await api.request(
              AdminEndpoints.couponDefinitionStatus(created.couponDefId, 'INACTIVE'),
              'PUT'
            );
          } catch (e) {
            failures.push(
              `第${item.lineNo}行「${item.name}」已创建但停用失败（当前为启用，请手动停用）：${errorMessage(e, '停用失败')}`
            );
            ok++;
            continue;
          }
        }
        ok++;
      } catch (e) {
        failures.push(`第${item.lineNo}行「${item.name}」：${errorMessage(e, '导入失败')}`);
      }
    }
    await crud.load();
    await loadActiveCoupons();
    if (failures.length) {
      throw new Error(
        `已导入 ${ok}/${payloads.length} 条；失败 ${failures.length} 条：${failures.slice(0, 10).join('；')}` +
          `${failures.length > 10 ? ' 等' : ''}。请只修正并导入失败行，切勿整表重导（已导入行会重复建券）。`
      );
    }
    return ok;
  }
};

function rowActions(row: OpenApiCouponDefinitionDto): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  if (auth.hasPerm('ops:coupon:edit')) {
    acts.push({ key: 'edit', label: '编辑', icon: EditPen, type: 'primary' });
  }
  if (
    (auth.hasPerm('ops:coupon:create') || auth.hasPerm('ops:coupon:issue')) &&
    row.status === 'ACTIVE'
  ) {
    acts.push({ key: 'issue', label: '发券', icon: Ticket, type: 'primary' });
  }
  if (auth.hasPerm('ops:coupon:edit')) {
    acts.push({
      key: 'toggle',
      label: displayLabel('enable_status', row.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'),
      icon: SwitchButton,
      type: row.status === 'ACTIVE' ? 'warning' : 'success'
    });
  }
  return acts;
}

function onAction({ key, row }: { key: string; row: OpenApiCouponDefinitionDto }) {
  if (key === 'edit') {
    openEdit(row);
  } else if (key === 'issue') {
    issueForm.value.couponDefId = row.couponDefId ?? null;
    showIssue.value = true;
  } else if (key === 'toggle') {
    void onToggleStatus(row);
  }
}

function openCreate() {
  editingId.value = null;
  createForm.value = {
    couponName: '',
    couponType: 'AMOUNT_OFF',
    denominationYuan: 1,
    minSpendYuan: 0,
    discountPercent: null,
    validityDays: 30,
    maxIssueCount: 0,
    description: '',
    activityId: null,
    scopeType: 'ALL',
    scopeMerchantId: null,
    scopeDeviceIds: [],
    scopeManagerIds: [],
    costBearer: 'MERCHANT'
  };
  void loadActivityOptions();
  void loadLineManagers();
  void loadScopeMerchantOptions();
  void loadDeviceOptions();
  showCreate.value = true;
}

function openEdit(row: OpenApiCouponDefinitionDto) {
  editingId.value = row.couponDefId ?? null;
  createForm.value = {
    couponName: row.couponName || '',
    couponType: row.couponType || 'AMOUNT_OFF',
    denominationYuan: Number(centsToYuanFixed(row.denominationCents)) || 0,
    minSpendYuan: Number(centsToYuanFixed(row.minSpendCents)),
    discountPercent: row.discountPercent ?? null,
    validityDays: row.validityDays || 0,
    maxIssueCount: row.maxIssueCount || 0,
    description: row.description || '',
    activityId: row.activityId ?? null,
    // 🔴 编辑时必须回填范围，否则一打开就看到「全平台通用」——
    //    运营会以为范围没配过而重填一次（今天在退货那里踩过同类残留坑）。
    scopeType: (row.scopeType as 'ALL' | 'DEVICE' | 'MERCHANT' | 'LINE_MANAGER') || 'ALL',
    scopeMerchantId: row.scopeMerchantId ?? null,
    scopeDeviceIds: row.scopeDeviceIds ?? [],
    scopeManagerIds: (row.scopeManagerIds || []).map(String),
    costBearer: (row as { costBearer?: string }).costBearer === 'PLATFORM' ? 'PLATFORM' : 'MERCHANT'
  };
  void loadActivityOptions();
  void loadLineManagers();
  void loadScopeMerchantOptions();
  void loadDeviceOptions();
  showCreate.value = true;
}

/** ②③ 范围下拉选项（2026-12-21）：商户目录要 ops:merchant:list（无权限不请求，避免 403
 *  刷屏）；设备走 useDeviceOptions（内置权限守卫）。两处加载失败均留空，
 *  el-select allow-create 退化为原手输行为。 */
const merchantOptions = ref<Array<{ merchantId: string; merchantName?: string }>>([]);
const merchantOptionsLoading = ref(false);
let merchantCatalogLoaded = false;
async function loadScopeMerchantOptions() {
  if (merchantCatalogLoaded || !auth.hasPerm('ops:merchant:list')) return;
  merchantOptionsLoading.value = true;
  try {
    const data = await api.request<{
      items?: Array<{ merchantId: string; merchantName?: string }>;
    }>(AdminEndpoints.merchantsCatalog, 'GET');
    merchantOptions.value = data.items || [];
    merchantCatalogLoaded = true;
  } catch {
    merchantOptions.value = [];
  } finally {
    merchantOptionsLoading.value = false;
  }
}
const { deviceOptions, deviceOptionsLoading, loadDeviceOptions } = useDeviceOptions();

async function onCreateSubmit() {
  const form = createForm.value;
  if (!form.couponName.trim()) return ElMessage.warning('请填写名称');
  if (!form.couponType) return ElMessage.warning('请选择类型');
  if (!form.validityDays || form.validityDays < 1) {
    return ElMessage.warning('有效天数须至少为 1');
  }
  const isPercent = form.couponType === 'PERCENT_OFF';
  if (isPercent) {
    const pct = Number(form.discountPercent);
    if (!Number.isFinite(pct) || pct < 1 || pct > 99) {
      return ElMessage.warning('折扣百分比须在 1～99 之间');
    }
  } else {
    const yuan = Number(form.denominationYuan);
    if (!Number.isFinite(yuan) || yuan <= 0) {
      return ElMessage.warning('请填写大于 0 的面值');
    }
  }
  if (form.minSpendYuan != null && Number(form.minSpendYuan) < 0) {
    return ElMessage.warning('最低消费不能为负数');
  }
  // 🔴 V319：范围自洽性在提交前拦一次（后端也会 400，但那时用户已经填完一堆字段）
  if (form.scopeType === 'MERCHANT' && !(form.scopeMerchantId || '').trim()) {
    return ElMessage.warning('范围选了「指定商户」，请填写商户 ID');
  }
  if (form.scopeType === 'DEVICE' && !form.scopeDeviceIds.length) {
    return ElMessage.warning('范围选了「指定柜机」，请至少选择一台柜机');
  }
  if (form.scopeType === 'LINE_MANAGER' && !form.scopeManagerIds.length) {
    return ElMessage.warning('范围选了「指定线长」，请至少选择一位线长');
  }
  saving.value = true;
  try {
    const body = {
      couponName: form.couponName.trim(),
      couponType: form.couponType,
      denominationCents: isPercent ? 0 : (yuanToCents(form.denominationYuan) ?? 0),
      minSpendCents: yuanToCents(form.minSpendYuan) ?? 0,
      discountPercent: isPercent ? Number(form.discountPercent) : null,
      validityDays: form.validityDays,
      maxIssueCount: form.maxIssueCount || 0,
      description: form.description,
      activityId: form.activityId || null,
      scopeType: form.scopeType,
      scopeMerchantId: form.scopeType === 'MERCHANT' ? (form.scopeMerchantId || '').trim() : null,
      scopeDeviceIds: form.scopeType === 'DEVICE' ? form.scopeDeviceIds : [],
      scopeManagerIds: form.scopeType === 'LINE_MANAGER' ? form.scopeManagerIds : [],
      costBearer: form.costBearer
    };
    if (editingId.value) {
      await api.request(AdminEndpoints.couponDefinition(editingId.value), 'PUT', body);
      ElMessage.success('已更新');
    } else {
      await api.request(AdminEndpoints.couponDefinitions, 'POST', body);
      ElMessage.success('创建成功');
    }
    showCreate.value = false;
    editingId.value = null;
    await crud.load();
    await loadActiveCoupons();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    saving.value = false;
  }
}

async function onIssueSubmit() {
  if (!issueForm.value.couponDefId || !issueForm.value.userId) {
    return ElMessage.warning('请选择优惠券并填写用户编号');
  }
  try {
    await ElMessageBox.confirm(
      `确认向用户 ${issueForm.value.userId} 发放优惠券 ${issueForm.value.couponDefId}？`,
      '发券确认',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    const issued = await api.request<{ couponId?: number }>(
      AdminEndpoints.couponIssue,
      'POST',
      issueForm.value
    );
    ElMessage.success(
      issued?.couponId ? `发券成功，券编号 ${issued.couponId}（撤销时凭此编号）` : '发券成功'
    );
    showIssue.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '发券失败'));
  } finally {
    saving.value = false;
  }
}

function openBatchIssue() {
  batchForm.value = { couponDefId: null, userIdsText: '' };
  batchVisible.value = true;
}

async function onBatchIssueSubmit() {
  if (!batchForm.value.couponDefId) {
    ElMessage.warning('请选择优惠券');
    return;
  }
  // 逐行解析：非法行回显行号并整批拦截（旧实现静默过滤，运营以为全发了）；
  // 重复用户去重（同一用户重复发多张）；ID 全程字符串传输防雪花 ID 丢精度
  // （后端 List<Long> 由 Jackson 从字符串解析）。
  const invalid: string[] = [];
  const seen = new Set<string>();
  const userIds: string[] = [];
  let duplicates = 0;
  batchForm.value.userIdsText.split(/\r?\n/).forEach((line, idx) => {
    line
      .split(/[,，;；]/)
      .map((t) => t.trim())
      .filter(Boolean)
      .forEach((token) => {
        if (!/^[1-9]\d*$/.test(token)) {
          invalid.push(`第${idx + 1}行「${token}」`);
        } else if (seen.has(token)) {
          duplicates++;
        } else {
          seen.add(token);
          userIds.push(token);
        }
      });
  });
  if (invalid.length) {
    ElMessage.warning(
      `以下用户编号非法，未发放任何券：${invalid.slice(0, 10).join('、')}${invalid.length > 10 ? ' 等' : ''}`
    );
    return;
  }
  if (!userIds.length) {
    ElMessage.warning('请至少填写一个有效的用户ID');
    return;
  }
  if (userIds.length > 1000) {
    ElMessage.warning(`单次批量发券最多 1000 人，当前 ${userIds.length} 人，请分批`);
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认向 ${userIds.length} 个用户批量发放优惠券 ${batchForm.value.couponDefId}？` +
        (duplicates ? `（已自动去重 ${duplicates} 个重复编号）` : ''),
      '批量发券确认',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    // 2026-12-15 审查 P2：回显以服务端实发列表为准（后端同一事务、全成或全回滚，
    // 返回几条就是真发出几张），不再用输入行数冒充实发数。
    const issued = await api.request<unknown[]>(AdminEndpoints.couponBatchIssue, 'POST', {
      couponDefId: String(batchForm.value.couponDefId),
      userIds
    });
    ElMessage.success(`已向 ${Array.isArray(issued) ? issued.length : userIds.length} 个用户发券`);
    batchVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '发券失败'));
  } finally {
    saving.value = false;
  }
}

const revokeVisible = ref(false);
const revokeForm = ref<{ couponId: number | null; reason: string }>({ couponId: null, reason: '' });

function openRevoke() {
  revokeForm.value = { couponId: null, reason: '' };
  revokeVisible.value = true;
}

async function onRevokeSubmit() {
  if (!revokeForm.value.couponId) {
    return ElMessage.warning('请填写券编号');
  }
  const reason = revokeForm.value.reason.trim();
  if (!reason) {
    return ElMessage.warning('撤销理由必填');
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.couponUserCouponRevoke(revokeForm.value.couponId), 'POST', {
      reason
    });
    ElMessage.success('已发券已撤销');
    revokeVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '撤销失败'));
  } finally {
    saving.value = false;
  }
}

async function onToggleStatus(row: OpenApiCouponDefinitionDto) {
  const next = row.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';
  const action = displayLabel('enable_status', next);
  try {
    await ElMessageBox.confirm(`确认${action}优惠券「${row.couponName}」？`, '优惠券状态', {
      type: 'warning'
    });
    await api.request(AdminEndpoints.couponDefinitionStatus(row.couponDefId ?? 0, next), 'PUT');
    ElMessage.success(`已${action}`);
    await crud.load();
    await loadActiveCoupons();
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : `${action}失败`);
    }
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (statusFilter.value) query.status = statusFilter.value;
  router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  statusFilter.value = '';
  syncRouteQuery();
  void crud.search();
}

function applyRouteQuery() {
  let changed = false;
  // 一致性巡检深链 ?defId=<券定义编号>：后端 q 为纯数字时精确匹配 couponDefId，
  // 故落到关键词筛选首查即定位该券；此前不读 defId，跳进来是未过滤全量列表。
  const qDefId = typeof route.query.defId === 'string' ? route.query.defId.trim() : '';
  const qKeyword = qDefId || (typeof route.query.keyword === 'string' ? route.query.keyword : '');
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    changed = true;
  }
  const rawStatus = typeof route.query.status === 'string' ? route.query.status : '';
  const qStatus = ['ACTIVE', 'INACTIVE'].includes(rawStatus.toUpperCase())
    ? rawStatus.toUpperCase()
    : '';
  if (qStatus !== statusFilter.value) {
    statusFilter.value = qStatus;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () => [route.query.keyword, route.query.status, route.query.defId] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// 首查前需先应用路由查询参数，故保留显式首查（crud 已配 autoLoad: false）
onMounted(() => {
  applyRouteQuery();
  void loadActiveCoupons();
  // 列表绑定活动列要显活动名，首查即拉活动选项映射（此前只在打开建券弹窗时拉）
  void loadActivityOptions();
  void crud.load();
});
// 首次 activated 紧随 onMounted（在售券已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reloadFromRouteQuery();
  // keep-alive 缓存页恢复时重拉在售券定义：别处新建券种后切回本页，下拉不缺新券
  void loadActiveCoupons();
});
</script>

<style scoped>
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
/* 弹窗分组标题（券面信息 / 使用范围）与字段提示：与商品建档弹窗同一口径 */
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
.field-hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.muted {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
/* 撤销弹窗提示（替代常驻 el-alert；2026-12-26 横幅棘轮只降不升） */
.revoke-hint {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
</style>
