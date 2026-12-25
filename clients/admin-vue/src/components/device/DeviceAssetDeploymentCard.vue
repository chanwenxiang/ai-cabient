<script setup lang="ts">
import { centsToYuanNumber, yuanToCents } from '@/utils/display';
import { computed } from 'vue';
import AddressPicker from '@/components/AddressPicker.vue';
import HelpTip from '@/components/HelpTip.vue';
import type { DeviceAssetForm } from '@/composables/device/useDeviceAsset';
import { dictOptions } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';

/** 父组件拥有 reactive 表单；字段级编辑走 defineModel（同 Warehouse*Dialogs） */
const asset = defineModel<DeviceAssetForm>('asset', { required: true });

defineProps<{
  canEditDevice: boolean;
  canRegenerateDeviceId: boolean;
  assetSaving: boolean;
  /** 资产接口加载失败（R2-A8）：表单是空的，保存会清掉所属仓库等字段 ⇒ 禁用保存 */
  assetLoadFailed?: boolean;
  geoConfigured: boolean;
  hardwareResetLoading: boolean;
  regenerateIdLoading: boolean;
  lifeLoading: string;
  bindDialogVisible: boolean;
  bindMerchantId: string;
  bindMerchantsLoading: boolean;
  bindMerchantOptions: Array<{ merchantId: string; merchantName?: string }>;
  warehouseOptions: Array<{ warehouseId: string; warehouseName?: string }>;
  /** 将邑柜厂商 SN（绑定表）；平台拿不到 IMEI 时用它兜底展示序列号 */
  deviceSnFallback?: string;
  lifecycleLabel: (status?: string | null) => string;
  canLifecycle: (action: string) => boolean;
  lifecycleDisabledReason: (action: string) => string;
}>();

const emit = defineEmits<{
  save: [];
  'reset-hardware': [];
  'regenerate-id': [];
  'open-bind': [];
  'run-lifecycle': [action: string, confirm?: boolean];
  'confirm-bind': [];
  'update:bindDialogVisible': [value: boolean];
  'update:bindMerchantId': [value: string];
}>();

/**
 * 「分」是存储单位不是运营语言：押金/流量费在表单里以「元」编辑，
 * 写回时四舍五入到分（避免 19.9 × 100 = 1989.99… 的浮点尾数）。
 */
const depositYuan = computed({
  get: () =>
    asset.value.depositCents == null ? undefined : centsToYuanNumber(asset.value.depositCents),
  set: (v?: number) => {
    // 非法/空输入落 undefined（=未设置），不能像旧写法那样把 NaN 存进 depositCents
    asset.value.depositCents = v == null ? undefined : (yuanToCents(v) ?? undefined);
  }
});
const dataFeeYuan = computed({
  get: () =>
    asset.value.dataFeeCents == null ? undefined : centsToYuanNumber(asset.value.dataFeeCents),
  set: (v?: number) => {
    asset.value.dataFeeCents = v == null ? undefined : (yuanToCents(v) ?? undefined);
  }
});
</script>

<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >资产与投放<HelpTip
                content="维护设备档案、投放位置、费用与生命周期；保存资产仅更新当前设备。"
                aria-label="资产与投放范围"
            /></span>
          </div>
        </div>
        <el-button
          v-hasPermi="['ops:device:edit']"
          type="primary"
          size="small"
          :loading="assetSaving"
          :disabled="assetLoadFailed"
          :title="assetLoadFailed ? '资产信息未加载成功，保存已禁用' : undefined"
          @click="emit('save')"
          >保存资产</el-button
        >
        <el-button
          v-if="canEditDevice && asset.imei"
          v-hasPermi="['ops:device:edit']"
          size="small"
          :loading="hardwareResetLoading"
          @click="emit('reset-hardware')"
          >解绑硬件</el-button
        >
        <el-button
          v-if="canRegenerateDeviceId"
          v-hasPermi="['ops:device:edit']"
          size="small"
          type="warning"
          :loading="regenerateIdLoading"
          @click="emit('regenerate-id')"
          >重新生成编号</el-button
        >
      </div>
    </template>
    <el-form label-width="auto" class="asset-form" @submit.prevent>
      <div class="asset-group-title">设备档案</div>
      <el-row :gutter="12">
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="设备名称">
            <el-input
              v-model="asset.deviceName"
              :disabled="!canEditDevice"
              clearable
              maxlength="64"
              placeholder="柜机名称（列表与页头显示）"
            />
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item required>
            <template #label
              >投放场景<HelpTip
                content="按办公/校园/工厂等投放场景打标，便于按场景做选品与运营。"
                aria-label="投放场景说明"
            /></template>
            <el-select
              v-model="asset.sceneType"
              :disabled="!canEditDevice"
              clearable
              placeholder="未分类"
              style="width: 100%"
            >
              <el-option
                v-for="item in dictOptions('device_scene_type')"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item>
            <template #label
              >设备序列号<HelpTip
                content="柜机联网后自动绑定；如需更换请联系平台解绑。未上报 IMEI 时将邑柜会展示厂商 SN。"
                aria-label="设备序列号说明"
            /></template>
            <div class="imei-field">
              <el-input
                v-if="asset.imei || deviceSnFallback"
                :model-value="asset.imei || deviceSnFallback"
                disabled
                placeholder="柜机心跳自动绑定"
              />
              <!-- 异步拿到 SN 后会切到输入框；ElTag 自带 appear 过渡，禁用后离场不留残影 -->
              <el-tag v-else type="info" effect="plain" disable-transitions>未绑定</el-tag>
            </div>
            <p v-if="!asset.imei && deviceSnFallback" class="form-hint muted">
              将邑厂商 SN（厂商未上报 IMEI）
            </p>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="资产方">
            <el-input
              v-model="asset.assetOwner"
              :disabled="!canEditDevice"
              clearable
              placeholder="自营/加盟商名"
            />
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="合作方式">
            <el-select
              v-model="asset.coopMode"
              :disabled="!canEditDevice"
              clearable
              placeholder="选择"
              style="width: 100%"
            >
              <el-option
                v-for="item in dictOptions('device_coop_mode')"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item required>
            <template #label
              >预授权档位<HelpTip
                content="标准档冻结¥20；含酒水/高价品选高价档，冻结下限¥100。"
                aria-label="预授权档位说明"
            /></template>
            <el-select v-model="asset.preauthTier" :disabled="!canEditDevice" style="width: 100%">
              <el-option label="标准档（饮料零食，冻结 ¥20）" value="STANDARD" />
              <el-option label="高价档（含酒水/高价品，冻结下限 ¥100）" value="HIGH" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="补货路线">
            <el-select
              v-model="asset.routeCode"
              :disabled="!canEditDevice"
              clearable
              filterable
              allow-create
              default-first-option
              placeholder="选择或输入路线"
              style="width: 100%"
            >
              <el-option
                v-for="item in dictOptions('route_code')"
                :key="item.value"
                :label="`${item.label}（${item.value}）`"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="所属仓库">
            <el-select
              v-model="asset.homeWarehouseId"
              :disabled="!canEditDevice"
              filterable
              clearable
              placeholder="未归线"
              style="width: 100%"
            >
              <el-option
                v-for="w in warehouseOptions"
                :key="w.warehouseId"
                :label="`${w.warehouseName || w.warehouseId}（${w.warehouseId}）`"
                :value="w.warehouseId"
              />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="运营标签">
            <el-input
              v-model="asset.opsTags"
              :disabled="!canEditDevice"
              clearable
              placeholder="逗号分隔"
            />
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="24" :md="16">
          <el-form-item label="备注">
            <el-input
              v-model="asset.lifecycleRemark"
              :disabled="!canEditDevice"
              clearable
              placeholder="投放/退役备注"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <div class="asset-group-title">投放位置</div>
      <el-row :gutter="12">
        <el-col :xs="24" :sm="24" :md="24">
          <el-form-item>
            <template #label
              >投放地址<HelpTip
                content="先选省/市/区，再填写详细地址，避免匹配到其他城市。"
                aria-label="投放地址填写说明"
            /></template>
            <AddressPicker
              v-model="asset.address"
              :disabled="!canEditDevice"
              :resolvable="geoConfigured"
              @update:latitude="(v) => (asset.latitude = v ?? undefined)"
              @update:longitude="(v) => (asset.longitude = v ?? undefined)"
            />
            <div v-if="!geoConfigured" class="field-hint">
              地图解析未启用，可在下方直接填写坐标。
            </div>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="纬度">
            <el-input-number
              v-model="asset.latitude"
              :disabled="!canEditDevice"
              :controls="false"
              :precision="6"
              :step="0.0001"
              style="width: 100%"
              placeholder="纬度（部署必填）"
            />
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="经度">
            <el-input-number
              v-model="asset.longitude"
              :disabled="!canEditDevice"
              :controls="false"
              :precision="6"
              :step="0.0001"
              style="width: 100%"
              placeholder="经度（部署必填）"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <div class="asset-group-title">告警通知</div>
      <el-row :gutter="12">
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item>
            <template #label
              >告警联系人<HelpTip
                content="本柜告警（如离线、故障）的联系人；留空则使用商户级告警联系人，清空保存即恢复商户级。"
                aria-label="告警联系人说明"
            /></template>
            <el-input
              v-model="asset.alertContactName"
              :disabled="!canEditDevice"
              clearable
              maxlength="32"
              placeholder="未设置（使用商户告警联系人）"
            />
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="联系电话">
            <el-input
              v-model="asset.alertContactPhone"
              :disabled="!canEditDevice"
              clearable
              type="tel"
              maxlength="20"
              placeholder="未设置（使用商户告警电话）"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <div class="asset-group-title">费用与状态</div>
      <el-row :gutter="12">
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="开门押金（元）">
            <el-input-number
              v-model="depositYuan"
              :disabled="!canEditDevice"
              :min="0"
              :precision="2"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <div class="field-hint">
              大于 0 时按此金额在顾客开门前预冻结；留空或 0 则用系统默认（20 元）
            </div>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item>
            <template #label
              >流量费（元/天）<HelpTip
                content="不分租赁/买断，每日从商户钱包扣该金额。留空或 0 表示不收，不扣款、不记欠费、不锁柜；「组织与点位 → 费用账单」的流量费台账为人工回退通道，按日额 × 当月天数出账。"
                aria-label="流量费扣费说明"
            /></template>
            <el-input-number
              v-model="dataFeeYuan"
              :disabled="!canEditDevice"
              :min="0"
              :precision="2"
              :step="1"
              controls-position="right"
              style="width: 100%"
            />
            <div class="field-hint">
              每日从商户钱包扣费；留空或 0 表示不收，不扣款、不记欠费、不锁柜。
            </div>
          </el-form-item>
        </el-col>
        <el-col :xs="24" :sm="12" :md="8">
          <el-form-item label="生命周期">
            <el-tag size="small">{{ lifecycleLabel(asset.lifecycleStatus) }}</el-tag>
            <span v-if="asset.deployedAt" class="muted asset-deployed"
              >投放 {{ formatDateTime(asset.deployedAt) }}</span
            >
          </el-form-item>
        </el-col>
      </el-row>
    </el-form>
    <div class="cmd-section-label">生命周期操作</div>
    <div class="cmd-bar">
      <el-tooltip
        :disabled="canLifecycle('BIND')"
        :content="lifecycleDisabledReason('BIND')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            :loading="lifeLoading === 'BIND'"
            :disabled="!canLifecycle('BIND')"
            @click="emit('open-bind')"
            >绑定商户</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('UNBIND')"
        :content="lifecycleDisabledReason('UNBIND')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            :loading="lifeLoading === 'UNBIND'"
            :disabled="!canLifecycle('UNBIND')"
            @click="emit('run-lifecycle', 'UNBIND')"
            >解绑</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('DEPLOY')"
        :content="lifecycleDisabledReason('DEPLOY')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            :type="canLifecycle('DEPLOY') ? 'primary' : undefined"
            plain
            :loading="lifeLoading === 'DEPLOY'"
            :disabled="!canLifecycle('DEPLOY')"
            @click="emit('run-lifecycle', 'DEPLOY')"
            >投放</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('UNDEPLOY')"
        :content="lifecycleDisabledReason('UNDEPLOY')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            plain
            :loading="lifeLoading === 'UNDEPLOY'"
            :disabled="!canLifecycle('UNDEPLOY')"
            @click="emit('run-lifecycle', 'UNDEPLOY')"
            >撤回未投放</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('RETURN')"
        :content="lifecycleDisabledReason('RETURN')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="warning"
            plain
            :loading="lifeLoading === 'RETURN'"
            :disabled="!canLifecycle('RETURN')"
            @click="emit('run-lifecycle', 'RETURN')"
            >返厂</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('RETIRE')"
        :content="lifecycleDisabledReason('RETIRE')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="danger"
            plain
            :loading="lifeLoading === 'RETIRE'"
            :disabled="!canLifecycle('RETIRE')"
            @click="emit('run-lifecycle', 'RETIRE', true)"
            >退役</el-button
          >
        </span>
      </el-tooltip>
      <el-tooltip
        :disabled="canLifecycle('INBOUND')"
        :content="lifecycleDisabledReason('INBOUND')"
        placement="top"
      >
        <span class="life-btn-wrap">
          <el-button
            v-hasPermi="['ops:device:edit']"
            plain
            :loading="lifeLoading === 'INBOUND'"
            :disabled="!canLifecycle('INBOUND')"
            @click="emit('run-lifecycle', 'INBOUND')"
            >入库</el-button
          >
        </span>
      </el-tooltip>
    </div>

    <el-dialog
      :model-value="bindDialogVisible"
      aria-label="绑定商户"
      destroy-on-close
      @update:model-value="emit('update:bindDialogVisible', $event)"
    >
      <template #title
        >绑定商户<HelpTip
          content="选择要绑定的商户。绑定成功后柜机将进入投放状态。"
          aria-label="绑定商户说明"
      /></template>
      <el-select
        :model-value="bindMerchantId"
        filterable
        clearable
        placeholder="请选择商户"
        style="width: 100%"
        :loading="bindMerchantsLoading"
        @update:model-value="emit('update:bindMerchantId', $event)"
      >
        <el-option
          v-for="m in bindMerchantOptions"
          :key="m.merchantId"
          :label="`${m.merchantName || m.merchantId}（${m.merchantId}）`"
          :value="m.merchantId"
        />
      </el-select>
      <template #footer>
        <el-button @click="emit('update:bindDialogVisible', false)">取消</el-button>
        <el-button
          type="primary"
          :loading="lifeLoading === 'BIND'"
          :disabled="!bindMerchantId"
          @click="emit('confirm-bind')"
          >确认绑定</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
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
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
.imei-field {
  display: flex;
  align-items: center;
  min-height: 32px;
}
.muted {
  color: var(--el-text-color-secondary);
}
.form-hint {
  margin: var(--space-1) 0 0;
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.field-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.4;
  margin-top: var(--space-1);
}
.asset-form {
  margin-bottom: var(--space-1);
}
.asset-group-title {
  margin: 2px 0 10px;
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
  color: var(--el-text-color-secondary);
}
.asset-group-title:not(:first-child) {
  margin-top: 14px;
  padding-top: var(--space-3);
  border-top: 1px solid var(--el-border-color-lighter);
}
.asset-deployed {
  margin-left: var(--space-2);
}
.cmd-section-label {
  margin: var(--space-1) 0 var(--space-2);
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
  color: var(--el-text-color-secondary);
}
.cmd-bar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  align-items: center;
}
.life-btn-wrap {
  display: inline-flex;
}
</style>
