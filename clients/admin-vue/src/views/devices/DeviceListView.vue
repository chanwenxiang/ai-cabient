<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >设备管理<HelpTip
                content="「可购买」=在线且未锁机；「未锁机」只表示没锁营业，离线仍买不了。可批量锁机或解锁。"
                aria-label="设备状态与批量操作口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="danger"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'LOCK'"
            @click="batchCommand('LOCK')"
            >批量锁机</el-button
          >
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="success"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'UNLOCK'"
            @click="batchCommand('UNLOCK')"
            >批量解锁</el-button
          >
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="warning"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'MAINTENANCE'"
            @click="batchMaintenanceLock"
            >维修锁机</el-button
          >
          <el-button
            v-hasPermi="['ops:device:edit']"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'DEPLOY'"
            @click="batchLifecycle('DEPLOY')"
            >批量投放</el-button
          >
          <el-button
            v-hasPermi="['ops:device:edit']"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'UNDEPLOY'"
            @click="batchLifecycle('UNDEPLOY')"
            >批量未投放</el-button
          >
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="danger"
            plain
            :disabled="!crud.hasSelection || !!batchCmdLoading"
            :loading="batchCmdLoading === 'RETIRE'"
            @click="batchRetire"
            >批量退役</el-button
          >
          <el-button v-hasPermi="['ops:device:create']" type="primary" @click="openCreate"
            >新建设备</el-button
          >
        </div>
      </div>
    </template>

    <fieldset class="ops-board" aria-label="设备运营状态看板">
      <button
        v-for="tile in boardTiles"
        :key="tile.key"
        type="button"
        class="ops-board__tile"
        :class="{
          active: boardTab === tile.key,
          warn: tile.warn && boardCounts[tile.key] > 0
        }"
        @click="selectBoard(tile.key)"
      >
        <span class="ops-board__label">{{ tile.label }}</span>
        <span class="ops-board__value">{{ formatBoardCount(tile.key) }}</span>
        <span v-if="tile.hint" class="ops-board__hint">{{
          boardHydrated ? tile.hint : UI_COPY.loading
        }}</span>
      </button>
    </fieldset>

    <el-alert
      v-if="attentionKnown && attentionCount > 0 && boardTab === 'ALL'"
      type="warning"
      :closable="false"
      show-icon
      class="ops-banner"
      :title="`需关注 ${attentionCount} 台：离线 ${boardCounts.OFFLINE} · 已锁机 ${boardCounts.LOCKED}（点击看板筛选）`"
    />

    <el-tabs v-model="boardTab" class="status-tabs" @tab-change="onBoardTab">
      <el-tab-pane :label="boardTabLabel('ALL', '全部')" name="ALL" />
      <el-tab-pane
        :label="boardTabLabel('ONLINE', displayLabel('online_status', 'ONLINE'))"
        name="ONLINE"
      />
      <el-tab-pane
        :label="boardTabLabel('OFFLINE', displayLabel('online_status', 'OFFLINE'))"
        name="OFFLINE"
      />
      <el-tab-pane
        :label="boardTabLabel('UNKNOWN', displayLabel('online_status', 'UNKNOWN'))"
        name="UNKNOWN"
      />
      <el-tab-pane :label="boardTabLabel('CAN_BUY', '可购买')" name="CAN_BUY" />
      <el-tab-pane :label="boardTabLabel('ON_SALE', '未锁机')" name="ON_SALE" />
      <el-tab-pane :label="boardTabLabel('LOCKED', '已锁机')" name="LOCKED" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          placeholder="编号 / 名称 / 商户 / IMEI / 标签 / 地址…"
          clearable
          @keyup.enter="search"
        />
      </el-form-item>
      <el-form-item label="生命周期" class="filter-item-sm">
        <el-select v-model="lifecycleFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('device_lifecycle')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="合作方式" class="filter-item-sm">
        <el-select v-model="coopFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('device_coop_mode')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="路线" class="filter-item-sm">
        <el-select v-model="routeFilter" clearable filterable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('route_code')"
            :key="item.value"
            :label="`${item.label}（${item.value}）`"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="deviceId"
          manage-table="device_info"
          selectable
          :actions="rowActions"
          :action-width="140"
          actions-testid="device"
          empty-text="暂无设备"
          sort-field-label="设备编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="deviceId" label="设备编号" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <!-- 2026-10-16 编号规则：编号本体即 EG+12 位（EG 由系统生成，非展示层拼接） -->
              <span class="cell-id">{{ row.deviceId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <button type="button" class="link-cell" @click="goDetail(row)">
                <img
                  class="device-thumb"
                  :src="'/admin/device-default.png'"
                  alt=""
                  aria-hidden="true"
                />
                <span>{{ row.deviceName || '无' }}</span>
              </button>
            </template>
          </el-table-column>
          <el-table-column label="类型" min-width="100" class-name="col-text">
            <template #default="{ row }">{{ dictLabel('device_type', row.deviceType) }}</template>
          </el-table-column>
          <el-table-column label="投放场景" width="110" align="center" class-name="col-text">
            <template #default="{ row }">
              {{ row.sceneType ? dictLabel('device_scene_type', row.sceneType) : '未分类' }}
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
              <el-tag :type="row.onlineStatus === 'ONLINE' ? 'success' : 'info'" size="small">
                {{ dictLabel('online_status', row.onlineStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="锁机"
            width="100"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.salesLocked ? 'danger' : 'success'" size="small">
                {{ row.salesLocked ? '已锁机' : '未锁机' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="能否购买"
            width="100"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                :type="!row.salesLocked && row.onlineStatus === 'ONLINE' ? 'success' : 'info'"
                size="small"
              >
                {{
                  row.salesLocked
                    ? '不可买'
                    : row.onlineStatus === 'ONLINE'
                      ? '可购买'
                      : row.onlineStatus === 'OFFLINE'
                        ? '离线不可买'
                        : '状态未知不可买'
                }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="生命周期"
            width="96"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ lifecycleLabel(row.lifecycleStatus) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="柜内温度"
            width="90"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span
                :class="
                  row.currentTempC != null &&
                  row.targetTempC != null &&
                  Math.abs(row.currentTempC - row.targetTempC) > 2
                    ? 'temp-warn'
                    : ''
                "
                >{{ row.currentTempC != null ? `${row.currentTempC}°C` : '暂无' }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="锁机原因" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span
                v-if="row.salesLocked && row.salesLockReason"
                class="cell-ellipsis"
                :title="salesLockReasonText(row.salesLockReason)"
                >{{ salesLockReasonText(row.salesLockReason) }}</span
              >
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="固件"
            width="88"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.firmwareVersion || ''">{{
                row.firmwareVersion || '暂无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="地址" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.address || ''">{{
                row.address || '暂无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="IMEI" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.imei">{{ row.imei }}</span>
              <span v-else-if="row.jiangyiSn" class="muted" :title="`厂商 SN：${row.jiangyiSn}`"
                >厂商未提供</span
              >
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="资产方" min-width="100" class-name="col-text">
            <template #default="{ row }">{{ row.assetOwner || '无' }}</template>
          </el-table-column>
          <el-table-column label="路线" width="90" class-name="col-text">
            <template #default="{ row }">{{ row.routeCode || '无' }}</template>
          </el-table-column>
          <el-table-column label="商户" min-width="120" class-name="col-text">
            <template #default="{ row }">{{ row.merchantName || row.merchantId || '无' }}</template>
          </el-table-column>
          <el-table-column label="所属仓库" min-width="140" class-name="col-text">
            <template #default="{ row }">{{ warehouseLabel(row.homeWarehouseId) }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="退款方式"
            min-width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                :type="
                  effectivePolicy(row) === 'DISPUTE_ONLY'
                    ? 'warning'
                    : effectivePolicy(row) === 'AUTO_REFUND'
                      ? 'success'
                      : 'info'
                "
                size="small"
              >
                {{ policyLabel(effectivePolicy(row)) }}
              </el-tag>
              <span v-if="!row.refundPolicy" class="inherit-hint">全局默认</span>
            </template>
          </el-table-column>
          <el-table-column label="最近开门" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.activeSessionId" class="mono">{{
                displayBizNo(row.activeSessionId)
              }}</span>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="开门状态"
            min-width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              {{
                row.activeSessionState ? dictLabel('session_state', row.activeSessionState) : '无'
              }}
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="更新时间"
            min-width="168"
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

    <el-dialog
      v-model="createVisible"
      title="新建设备"
      destroy-on-close
      append-to-body
      align-center
    >
      <el-form label-width="auto">
        <el-form-item>
          <template #label>
            <span
              >设备编号<HelpTip
                content="创建后由系统自动分配 EG 编号（EG+12 位数字，无序、不可修改）；柜机首次联网时将自动绑定 IMEI / 主板 SN。"
                aria-label="设备编号分配规则"
            /></span>
          </template>
        </el-form-item>
        <el-form-item label="设备名称">
          <el-input v-model="createForm.deviceName" placeholder="可选…" />
        </el-form-item>
        <el-form-item label="设备类型">
          <el-select
            v-model="createForm.deviceType"
            clearable
            placeholder="可选"
            style="width: 100%"
          >
            <el-option
              v-for="item in dictOptions('device_type')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item required>
          <template #label>
            <span
              >投放场景<HelpTip
                content="必选：用于按场景选品与运营，创建后仍可在「资产与投放」修改。"
                aria-label="投放场景用途"
            /></span>
          </template>
          <el-select
            v-model="createForm.sceneType"
            placeholder="请选择投放场景"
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
        <el-form-item required>
          <template #label>
            <span
              >预授权档位<HelpTip
                content="必选：饮料零食柜选标准档（冻结¥20）；含酒水/高价品选高价档（冻结下限¥100）。创建后可在资产与投放修改。"
                aria-label="预授权档位用途"
            /></span>
          </template>
          <el-select v-model="createForm.preauthTier" style="width: 100%">
            <el-option label="标准档（饮料零食，冻结 ¥20）" value="STANDARD" />
            <el-option label="高价档（含酒水/高价品，冻结下限 ¥100）" value="HIGH" />
          </el-select>
        </el-form-item>
        <el-form-item label="商户">
          <el-select
            v-model="createForm.merchantId"
            filterable
            clearable
            placeholder="可选"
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
        <el-form-item label="所属仓库">
          <el-select
            v-model="createForm.homeWarehouseId"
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
        <el-form-item label="点位地址">
          <!-- 地址在坐标之前：先选省/市/区，点「解析坐标」即把经纬度填到下面，不必再手敲 -->
          <AddressPicker
            v-model="createForm.address"
            :resolvable="geoConfigured"
            @update:latitude="(v) => (createForm.latitude = v ?? undefined)"
            @update:longitude="(v) => (createForm.longitude = v ?? undefined)"
          />
        </el-form-item>
        <el-form-item>
          <template #label>
            <span
              >点位坐标<HelpTip
                content="选择商户即视为柜机已部署，此时经纬度必填：补货签到靠坐标做地理围栏，缺坐标的柜机无法校验签到位置。"
                aria-label="点位坐标填写口径"
            /></span>
          </template>
          <div style="display: flex; gap: var(--space-2); width: 100%">
            <el-input-number
              v-model="createForm.latitude"
              :controls="false"
              :precision="6"
              :step="0.0001"
              :min="-90"
              :max="90"
              style="width: 100%"
              placeholder="纬度"
            />
            <el-input-number
              v-model="createForm.longitude"
              :controls="false"
              :precision="6"
              :step="0.0001"
              :min="-180"
              :max="180"
              style="width: 100%"
              placeholder="经度"
            />
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="createSaving" @click="saveCreate">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="policyVisible"
      title="设置退款方式"
      destroy-on-close
      append-to-body
      align-center
    >
      <el-form label-position="top">
        <el-form-item label="设备">
          <el-input :model-value="policyForm.deviceLabel" disabled />
        </el-form-item>
        <el-form-item label="退款方式">
          <el-select
            v-model="policyForm.refundPolicy"
            placeholder="请选择"
            style="width: 100%"
            teleported
          >
            <el-option label="跟随全局默认" value="INHERIT" />
            <el-option label="消费者可自助退款" value="AUTO_REFUND" />
            <el-option label="仅可申诉，运营审核后退款" value="DISPUTE_ONLY" />
          </el-select>
          <p class="policy-hint">{{ policyHint }}</p>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="policyVisible = false">取消</el-button>
        <el-button
          v-hasPermi="['ops:device:edit']"
          type="primary"
          :loading="policySaving"
          @click="savePolicy"
          >保存</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Setting, View } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import AddressPicker from '@/components/AddressPicker.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import type {
  OpenApiAdminDeviceDto,
  OpenApiPageResultAdminDeviceDto
} from '@aicabinet/shared-types';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { salesLockReasonText } from '@/utils/display';

type BoardTab = 'ALL' | 'ONLINE' | 'OFFLINE' | 'UNKNOWN' | 'CAN_BUY' | 'ON_SALE' | 'LOCKED';

interface MerchantOption {
  merchantId: string;
  merchantName?: string;
}

const router = useRouter();
const route = useRoute();
const auth = useAuthStore();
const keyword = ref('');
const lifecycleFilter = ref('');
const coopFilter = ref('');
const routeFilter = ref('');
const boardTab = ref<BoardTab>('ALL');
const batchCmdLoading = ref('');
const policyVisible = ref(false);
const policySaving = ref(false);
const createVisible = ref(false);
const createSaving = ref(false);
/** 高德是否已配置：决定要不要显示「解析坐标」（未配置时仍可手填经纬度） */
const geoConfigured = ref(false);
interface WarehouseOption {
  warehouseId: string;
  warehouseName?: string;
}

const merchantOptions = ref<MerchantOption[]>([]);
const warehouseOptions = ref<WarehouseOption[]>([]);
const createForm = reactive({
  deviceName: '',
  deviceType: '',
  sceneType: '',
  preauthTier: 'STANDARD',
  merchantId: '',
  homeWarehouseId: '',
  /** 点位坐标：填了商户即视为部署，此时经纬度必填（后端 createDevice 亦 fail-closed） */
  latitude: undefined as number | undefined,
  longitude: undefined as number | undefined,
  address: ''
});
const boardCounts = reactive({
  ALL: 0,
  ONLINE: 0,
  OFFLINE: 0,
  UNKNOWN: 0,
  CAN_BUY: 0,
  ON_SALE: 0,
  LOCKED: 0
});
/**
 * 每个看板计数是否真正取到过：请求失败时保留旧值，但从未成功过的计数不得以 0 冒充
 * （此前 refreshBoardCounts finally 无条件 boardHydrated=true，全失败也显一排假 0）。
 */
const boardCountKnown = reactive<Record<BoardTab, boolean>>({
  ALL: false,
  ONLINE: false,
  OFFLINE: false,
  UNKNOWN: false,
  CAN_BUY: false,
  ON_SALE: false,
  LOCKED: false
});
const attentionOverlapKnown = ref(false);
/** 离线且已锁机的交集，用于「需关注」去重：|离线 ∪ 已锁机| = 离线 + 已锁机 − 交集 */
const attentionOverlap = ref(0);
/** 避免首屏看板/Tab 在请求完成前误显「0」 */
const boardHydrated = ref(false);
const boardTiles: { key: BoardTab; label: string; hint?: string; warn?: boolean }[] = [
  { key: 'ALL', label: '全部设备' },
  { key: 'ONLINE', label: displayLabel('online_status', 'ONLINE'), hint: '心跳正常' },
  { key: 'OFFLINE', label: displayLabel('online_status', 'OFFLINE'), hint: '需巡检', warn: true },
  {
    key: 'UNKNOWN',
    label: displayLabel('online_status', 'UNKNOWN'),
    hint: '状态未上报',
    warn: true
  },
  { key: 'CAN_BUY', label: '可购买', hint: '在线且未锁' },
  { key: 'ON_SALE', label: '未锁机', hint: '含离线柜' },
  { key: 'LOCKED', label: '已锁机', hint: '禁止开门', warn: true }
];
const policyForm = reactive({
  deviceId: '',
  deviceLabel: '',
  refundPolicy: 'INHERIT'
});

const attentionCount = computed(() =>
  Math.max(boardCounts.OFFLINE + boardCounts.LOCKED - attentionOverlap.value, 0)
);
/** 需关注横幅只在离线/锁机/交集三数都取到时才报数，缺一即不报（不拿假 0 拼总数） */
const attentionKnown = computed(
  () => boardCountKnown.OFFLINE && boardCountKnown.LOCKED && attentionOverlapKnown.value
);

function formatBoardCount(key: BoardTab) {
  return boardCountKnown[key] ? String(boardCounts[key]) : '暂无';
}

function boardTabLabel(key: BoardTab, label: string) {
  return boardCountKnown[key] ? `${label} (${boardCounts[key]})` : `${label} (…)`;
}

function boardQuery(tab: BoardTab): { online?: string; salesLocked?: string } {
  switch (tab) {
    case 'ONLINE':
      return { online: 'ONLINE' };
    case 'OFFLINE':
      return { online: 'OFFLINE' };
    case 'UNKNOWN':
      return { online: 'UNKNOWN' };
    case 'CAN_BUY':
      return { online: 'ONLINE', salesLocked: 'false' };
    case 'ON_SALE':
      return { salesLocked: 'false' };
    case 'LOCKED':
      return { salesLocked: 'true' };
    default:
      return {};
  }
}

function tabFromRouteQuery(): BoardTab {
  const online = typeof route.query.online === 'string' ? route.query.online.toUpperCase() : '';
  const salesLocked = typeof route.query.salesLocked === 'string' ? route.query.salesLocked : '';
  if (online === 'ONLINE' && salesLocked === 'false') return 'CAN_BUY';
  if (online === 'ONLINE' || online === 'OFFLINE' || online === 'UNKNOWN') return online;
  if (salesLocked === 'true') return 'LOCKED';
  if (salesLocked === 'false') return 'ON_SALE';
  if (typeof route.query.tab === 'string') {
    const tab = route.query.tab.toUpperCase();
    if (
      tab === 'ONLINE' ||
      tab === 'OFFLINE' ||
      tab === 'UNKNOWN' ||
      tab === 'CAN_BUY' ||
      tab === 'ON_SALE' ||
      tab === 'LOCKED' ||
      tab === 'ALL'
    ) {
      return tab as BoardTab;
    }
  }
  return 'ALL';
}

function effectivePolicy(row: OpenApiAdminDeviceDto) {
  // 后端恒下发 effectiveRefundPolicy；缺失时是未知，不得默认自助退款（资金口径假状态）
  return row.effectiveRefundPolicy || row.refundPolicy || '';
}

function policyLabel(policy?: string | null) {
  if (policy === 'DISPUTE_ONLY') return '仅申诉审核';
  if (policy === 'AUTO_REFUND') return '自助退款';
  return '未知';
}

function lifecycleLabel(status?: string | null) {
  // 生命周期缺失不得冒充已投放（后端 normalizeLifecycle 已兜底，这里只防契约漂移）
  return status ? dictLabel('device_lifecycle', status) : '未知状态';
}

const policyHint = computed(() => {
  switch (policyForm.refundPolicy) {
    case 'AUTO_REFUND':
      return '消费者可在订单页一键退款，资金即时原路退回。';
    case 'DISPUTE_ONLY':
      return '消费者只能提交申诉，需运营核对录像后再退款。';
    default:
      return '不单独设置本柜，沿用系统「参数配置」里的全局退款默认。';
  }
});

// 首屏先把路由 query 同步进筛选状态，再交给 useCrudTable 挂载后自动加载（原 onMounted 前置逻辑）
applyRouteQuery();

// 高德是否配置：拿不到就当未配置（只影响「解析坐标」按钮是否出现，手填经纬度始终可用）
onMounted(async () => {
  void loadWarehouses();
  try {
    const data = await api.request<{ configured: boolean }>(AdminEndpoints.geoStatus, 'GET');
    geoConfigured.value = !!data.configured;
  } catch {
    geoConfigured.value = false;
  }
});

/** 当前筛选签名：异步回包写看板计数前核对，防旧筛选的计数覆盖新筛选（crud 本体会丢弃过期页，但副作用不会） */
function boardFilterSignature() {
  return [
    boardTab.value,
    keyword.value.trim(),
    lifecycleFilter.value,
    coopFilter.value,
    (routeFilter.value ?? '').trim()
  ].join('|');
}

/** 拉取一页设备；顺带同步当前 tab 的看板计数并刷新整个看板（原 load 的附带副作用） */
async function fetchPage(params: CrudPageParams) {
  const q = new URLSearchParams({
    page: String(params.page),
    size: String(params.size)
  });
  if (keyword.value.trim()) q.set('q', keyword.value.trim());
  if (lifecycleFilter.value) q.set('lifecycleStatus', lifecycleFilter.value);
  if (coopFilter.value) q.set('coopMode', coopFilter.value);
  if ((routeFilter.value ?? '').trim()) q.set('routeCode', (routeFilter.value ?? '').trim());
  const filters = boardQuery(boardTab.value);
  if (filters.online) q.set('online', filters.online);
  if (filters.salesLocked) q.set('salesLocked', filters.salesLocked);
  const tabAtRequest = boardTab.value;
  const signatureAtRequest = boardFilterSignature();
  const data = await api.request<OpenApiPageResultAdminDeviceDto>(
    AdminEndpoints.devicesList(q),
    'GET'
  );
  if (
    tabAtRequest in boardCounts &&
    signatureAtRequest === boardFilterSignature() &&
    data.total != null &&
    Number.isFinite(Number(data.total))
  ) {
    boardCounts[tabAtRequest] = Number(data.total);
    boardCountKnown[tabAtRequest] = true;
  }
  void refreshBoardCounts();
  return data;
}

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<OpenApiAdminDeviceDto>({
  rowKey: (r) => r.deviceId ?? '',
  fetchPage
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '设备',
  exportPerm: 'ops:device:export',
  headers: [
    '设备编号',
    '名称',
    '类型',
    '投放场景',
    displayLabel('online_status', 'ONLINE'),
    '锁机',
    '能否购买',
    '锁机原因',
    '柜内温度',
    '固件',
    '生命周期',
    'IMEI',
    '资产方',
    '路线',
    '商户编号',
    '商户',
    '所属仓库',
    '退款方式',
    '最近开门',
    '开门状态',
    '更新时间'
  ],
  // 选中优先由 CrudTable 内部处理（勾选了就只导选中行）
  toRows: (rows) =>
    rows.map((row) => [
      row.deviceId,
      row.deviceName,
      dictLabel('device_type', row.deviceType),
      row.sceneType ? dictLabel('device_scene_type', row.sceneType) : '未分类',
      dictLabel('online_status', row.onlineStatus),
      row.salesLocked ? '已锁机' : '未锁机',
      row.salesLocked
        ? '不可买'
        : row.onlineStatus === 'ONLINE'
          ? '可购买'
          : row.onlineStatus === 'OFFLINE'
            ? '离线不可买'
            : '状态未知不可买',
      row.salesLocked ? salesLockReasonText(row.salesLockReason) : '',
      row.currentTempC != null ? `${row.currentTempC}` : '',
      row.firmwareVersion || '',
      lifecycleLabel(row.lifecycleStatus),
      row.imei || (row.jiangyiSn ? `厂商未提供(SN:${row.jiangyiSn})` : '无'),
      row.assetOwner,
      row.routeCode,
      row.merchantId,
      row.merchantName,
      warehouseLabel(row.homeWarehouseId),
      `${policyLabel(effectivePolicy(row))}${row.refundPolicy ? '' : '(全局)'}`,
      row.activeSessionId,
      row.activeSessionState ? dictLabel('session_state', row.activeSessionState) : '无',
      formatDateTime(row.updatedAt)
    ])
};

/** 批量失败明细：只报「失败 N」运营无从处置，必须带设备编号与原因（最多列 3 台） */
function batchFailDetail(failures: string[]) {
  if (!failures.length) return '';
  const shown = failures.slice(0, 3).join('；');
  return failures.length > 3 ? `（${shown}；等 ${failures.length} 台）` : `（${shown}）`;
}

function rowActions(_row: OpenApiAdminDeviceDto): CrudRowAction[] {
  return [
    { key: 'detail', label: '详情', icon: View, type: 'primary' },
    { key: 'policy', label: '退款设置', icon: Setting, type: 'warning', perm: 'ops:device:edit' }
  ];
}

function onAction({ key, row }: { key: string; row: OpenApiAdminDeviceDto }) {
  if (key === 'detail') {
    goDetail(row);
    return;
  }
  if (key === 'policy') {
    openPolicy(row);
  }
}

async function batchLifecycle(action: 'DEPLOY' | 'UNDEPLOY') {
  if (batchCmdLoading.value) return; // 已有批量在跑：防 LOCK 与 RETIRE 等并发打同一批设备
  if (!auth.hasPerm('ops:device:edit')) {
    ElMessage.warning('无设备编辑权限');
    return;
  }
  const targets = crud.items.filter((d) =>
    crud.selectedKeys.map(String).includes(d.deviceId ?? '')
  );
  if (!targets.length) {
    ElMessage.warning('请先勾选设备');
    return;
  }
  const label = action === 'DEPLOY' ? '投放' : '未投放';
  try {
    await ElMessageBox.confirm(`将对 ${targets.length} 台执行「${label}」，确认？`, label, {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  batchCmdLoading.value = action;
  let ok = 0;
  const failures: string[] = [];
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.deviceLifecycle(row.deviceId ?? ''), 'POST', {
          action,
          remark: `batch-${action.toLowerCase()}`
        });
        ok += 1;
      } catch (e) {
        failures.push(`${row.deviceId ?? ''}：${e instanceof Error ? e.message : '失败'}`);
      }
    }
    if (failures.length === 0) ElMessage.success(`已${label} ${ok} 台`);
    else
      ElMessage.warning(
        `${label}完成：成功 ${ok}，失败 ${failures.length}${batchFailDetail(failures)}`
      );
    crud.clearSelection();
    await crud.load();
  } finally {
    batchCmdLoading.value = '';
  }
}

async function batchRetire() {
  if (batchCmdLoading.value) return; // 已有批量在跑：防 LOCK 与 RETIRE 等并发打同一批设备
  if (!auth.hasPerm('ops:device:edit')) {
    ElMessage.warning('无设备编辑权限');
    return;
  }
  const targets = crud.items.filter((d) =>
    crud.selectedKeys.map(String).includes(d.deviceId ?? '')
  );
  if (!targets.length) {
    ElMessage.warning('请先勾选设备');
    return;
  }
  let remark = '';
  try {
    const res = await ElMessageBox.prompt(
      `将对 ${targets.length} 台执行退役（需填写备注），确认？`,
      '批量退役',
      {
        type: 'warning',
        inputPlaceholder: '退役原因（必填）',
        confirmButtonText: '确认退役',
        inputValidator: (v) => (!!v && v.trim().length >= 2) || '请填写至少2字备注'
      }
    );
    remark = String(res.value || '').trim();
  } catch {
    return;
  }
  batchCmdLoading.value = 'RETIRE';
  let ok = 0;
  const failures: string[] = [];
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.deviceLifecycle(row.deviceId ?? ''), 'POST', {
          action: 'RETIRE',
          remark
        });
        ok += 1;
      } catch (e) {
        failures.push(`${row.deviceId ?? ''}：${e instanceof Error ? e.message : '失败'}`);
      }
    }
    if (failures.length === 0) ElMessage.success(`已退役 ${ok} 台`);
    else
      ElMessage.warning(
        `退役完成：成功 ${ok}，失败 ${failures.length}${batchFailDetail(failures)}`
      );
    crud.clearSelection();
    await crud.load();
  } finally {
    batchCmdLoading.value = '';
  }
}

/** 维修锁机：reasonCode=MAINTENANCE + 预计恢复时间，消费者侧展示维修文案。 */
async function batchMaintenanceLock() {
  if (batchCmdLoading.value) return; // 已有批量在跑：防 LOCK 与 RETIRE 等并发打同一批设备
  if (!auth.hasPerm('ops:device:edit')) {
    ElMessage.warning('无设备编辑权限');
    return;
  }
  const targets = crud.items.filter((d) =>
    crud.selectedKeys.map(String).includes(d.deviceId ?? '')
  );
  if (!targets.length) {
    ElMessage.warning('请先勾选设备');
    return;
  }
  let hours = 24;
  try {
    const { value } = await ElMessageBox.prompt(
      `将对 ${targets.length} 台设备维修锁机，请输入预计恢复小时数`,
      '维修锁机',
      {
        type: 'warning',
        confirmButtonText: '确认锁机',
        inputValue: '24',
        inputPattern: /^[1-9]\d*$/,
        inputErrorMessage: '请输入正整数小时'
      }
    );
    hours = Number(value);
  } catch {
    return;
  }
  const expectedRecoveryAt = new Date(Date.now() + hours * 3600_000).toISOString();
  batchCmdLoading.value = 'MAINTENANCE';
  let ok = 0;
  const failures: string[] = [];
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.deviceCommands(row.deviceId ?? ''), 'POST', {
          command: 'LOCK',
          reason: '维修停机',
          reasonCode: 'MAINTENANCE',
          expectedRecoveryAt
        });
        const idx = crud.items.findIndex((d) => d.deviceId === row.deviceId);
        if (idx >= 0) crud.items[idx] = { ...crud.items[idx], salesLocked: true };
        ok += 1;
      } catch (e) {
        failures.push(`${row.deviceId ?? ''}：${e instanceof Error ? e.message : '失败'}`);
      }
    }
    if (failures.length === 0) ElMessage.success(`已维修锁机 ${ok} 台，预计 ${hours} 小时后恢复`);
    else
      ElMessage.warning(
        `维修锁机完成：成功 ${ok}，失败 ${failures.length}${batchFailDetail(failures)}`
      );
    crud.clearSelection();
    // 与批量投放/退役一致重查：只改本地行会让看板计数与当前 tab 成员残留旧状态
    await crud.load();
  } finally {
    batchCmdLoading.value = '';
  }
}

async function batchCommand(command: 'LOCK' | 'UNLOCK') {
  if (batchCmdLoading.value) return; // 已有批量在跑：防 LOCK 与 RETIRE 等并发打同一批设备
  if (!auth.hasPerm('ops:device:edit')) {
    ElMessage.warning('无设备编辑权限');
    return;
  }
  const targets = crud.items.filter((d) =>
    crud.selectedKeys.map(String).includes(d.deviceId ?? '')
  );
  if (!targets.length) {
    ElMessage.warning('请先勾选设备');
    return;
  }
  const label = command === 'LOCK' ? '锁机' : '解锁';
  try {
    await ElMessageBox.confirm(`将对 ${targets.length} 台设备执行「${label}」，确认继续？`, label, {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  batchCmdLoading.value = command;
  let ok = 0;
  const failures: string[] = [];
  try {
    for (const row of targets) {
      try {
        const result = await api.request<{ salesLocked?: boolean }>(
          AdminEndpoints.deviceCommands(row.deviceId ?? ''),
          'POST',
          {
            command,
            reason: `batch-${command.toLowerCase()}`,
            reasonCode: command === 'LOCK' ? 'MANUAL' : undefined
          }
        );
        const idx = crud.items.findIndex((d) => d.deviceId === row.deviceId);
        if (idx >= 0) {
          crud.items[idx] = {
            ...crud.items[idx],
            salesLocked: result.salesLocked ?? command === 'LOCK'
          };
        }
        ok += 1;
      } catch (e) {
        failures.push(`${row.deviceId ?? ''}：${e instanceof Error ? e.message : '失败'}`);
      }
    }
    if (failures.length === 0) ElMessage.success(`已${label} ${ok} 台`);
    else
      ElMessage.warning(
        `${label}完成：成功 ${ok}，失败 ${failures.length}${batchFailDetail(failures)}`
      );
    crud.clearSelection();
    await crud.load();
  } finally {
    batchCmdLoading.value = '';
  }
}

function goDetail(row: OpenApiAdminDeviceDto) {
  const id = row.deviceId ?? '';
  if (!id) return;
  // 使用具名路由 + encode，避免偶发路径匹配失败被 catch-all 打回工作台
  router
    .push({
      name: 'device-detail',
      params: { id }
    })
    .catch(() => {
      router.push(`/devices/${encodeURIComponent(id)}`);
    });
}

function openPolicy(row: OpenApiAdminDeviceDto) {
  policyForm.deviceId = row.deviceId ?? '';
  policyForm.deviceLabel = row.deviceName
    ? `${row.deviceName}（${row.deviceId ?? ''}）`
    : (row.deviceId ?? '');
  policyForm.refundPolicy = row.refundPolicy || 'INHERIT';
  policyVisible.value = true;
}

async function savePolicy() {
  if (!policyForm.deviceId) {
    ElMessage.warning('缺少设备编号');
    return;
  }
  policySaving.value = true;
  try {
    const updated = await api.request<OpenApiAdminDeviceDto>(
      AdminEndpoints.device(policyForm.deviceId),
      'PATCH',
      { refundPolicy: policyForm.refundPolicy }
    );
    const idx = crud.items.findIndex((d) => d.deviceId === updated.deviceId);
    if (idx >= 0) {
      crud.items[idx] = { ...crud.items[idx], ...updated };
    } else {
      await crud.load();
    }
    ElMessage.success(
      `已保存：${policyLabel(updated.effectiveRefundPolicy || updated.refundPolicy)}`
    );
    policyVisible.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    policySaving.value = false;
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (lifecycleFilter.value) query.lifecycleStatus = lifecycleFilter.value;
  if (coopFilter.value) query.coopMode = coopFilter.value;
  if ((routeFilter.value ?? '').trim()) query.routeCode = (routeFilter.value ?? '').trim();
  const filters = boardQuery(boardTab.value);
  if (filters.online) query.online = filters.online;
  if (filters.salesLocked) query.salesLocked = filters.salesLocked;
  router.replace({ query });
}

let boardRefreshSeq = 0;

async function refreshBoardCounts() {
  // 每次翻页/筛选都会触发一轮 8 请求计数；旧轮次晚到不得覆盖新筛选的计数
  const seq = ++boardRefreshSeq;
  const specs: { key: BoardTab; online?: string; salesLocked?: string }[] = [
    { key: 'ALL' },
    { key: 'ONLINE', online: 'ONLINE' },
    { key: 'OFFLINE', online: 'OFFLINE' },
    { key: 'UNKNOWN', online: 'UNKNOWN' },
    { key: 'CAN_BUY', online: 'ONLINE', salesLocked: 'false' },
    { key: 'ON_SALE', salesLocked: 'false' },
    { key: 'LOCKED', salesLocked: 'true' }
  ];
  try {
    await Promise.all([
      ...specs.map(async (spec) => {
        try {
          const q = new URLSearchParams({ page: '0', size: '1' });
          if (keyword.value.trim()) q.set('q', keyword.value.trim());
          // 🔴 计数必须与列表同筛选：此前只带 q，看板数字与分页器 total 两套口径
          if (lifecycleFilter.value) q.set('lifecycleStatus', lifecycleFilter.value);
          if (coopFilter.value) q.set('coopMode', coopFilter.value);
          if ((routeFilter.value ?? '').trim())
            q.set('routeCode', (routeFilter.value ?? '').trim());
          if (spec.online) q.set('online', spec.online);
          if (spec.salesLocked) q.set('salesLocked', spec.salesLocked);
          const data = await api.request<OpenApiPageResultAdminDeviceDto>(
            AdminEndpoints.devicesList(q),
            'GET'
          );
          if (seq !== boardRefreshSeq) return;
          if (data.total != null && Number.isFinite(Number(data.total))) {
            boardCounts[spec.key] = Number(data.total);
            boardCountKnown[spec.key] = true;
          }
        } catch {
          /* keep previous；从未成功过的计数保持「暂无」，不显假 0 */
        }
      }),
      (async () => {
        try {
          const q = new URLSearchParams({
            page: '0',
            size: '1',
            online: 'OFFLINE',
            salesLocked: 'true'
          });
          if (keyword.value.trim()) q.set('q', keyword.value.trim());
          if (lifecycleFilter.value) q.set('lifecycleStatus', lifecycleFilter.value);
          if (coopFilter.value) q.set('coopMode', coopFilter.value);
          if ((routeFilter.value ?? '').trim())
            q.set('routeCode', (routeFilter.value ?? '').trim());
          const data = await api.request<OpenApiPageResultAdminDeviceDto>(
            AdminEndpoints.devicesList(q),
            'GET'
          );
          if (seq !== boardRefreshSeq) return;
          if (data.total != null && Number.isFinite(Number(data.total))) {
            attentionOverlap.value = Number(data.total);
            attentionOverlapKnown.value = true;
          }
        } catch {
          /* keep previous */
        }
      })()
    ]);
  } finally {
    boardHydrated.value = true;
  }
}

function selectBoard(tab: BoardTab) {
  if (boardTab.value === tab) return;
  boardTab.value = tab;
  syncRouteQuery();
  void crud.search();
}

function onBoardTab(name: string | number) {
  boardTab.value = String(name) as BoardTab;
  syncRouteQuery();
  void crud.search();
}

async function loadWarehouses(notify = false) {
  try {
    const data = await api.request<{ items?: WarehouseOption[]; total?: number }>(
      AdminEndpoints.warehouseListAll,
      'GET'
    );
    warehouseOptions.value = data.items || [];
    if (notify && data.total != null && data.total > warehouseOptions.value.length) {
      ElMessage.warning(
        `仓库共 ${data.total} 个，下拉仅显示前 ${warehouseOptions.value.length} 个`
      );
    }
  } catch {
    warehouseOptions.value = [];
    // 新建对话框里静默空下拉会让运营以为「没有仓库」；页面首载（仅供列表回填名称）不打扰
    if (notify) ElMessage.warning('所属仓库列表加载失败，下拉暂不可用');
  }
}

function warehouseLabel(id?: string | null) {
  if (!id) return '未归线';
  const w = warehouseOptions.value.find((item) => item.warehouseId === id);
  return w ? w.warehouseName || w.warehouseId : id;
}

async function loadMerchants() {
  try {
    const data = await api.request<{ items?: MerchantOption[]; total?: number }>(
      AdminEndpoints.merchantsCatalog,
      'GET'
    );
    merchantOptions.value = data.items || [];
    if (data.total != null && data.total > merchantOptions.value.length) {
      ElMessage.warning(`商户共 ${data.total} 家，下拉仅显示前 ${merchantOptions.value.length} 家`);
    }
  } catch {
    merchantOptions.value = [];
    ElMessage.warning('商户列表加载失败，下拉暂不可用（仍可先建未绑定设备）');
  }
}

function openCreate() {
  if (!auth.hasPerm('ops:device:create')) {
    ElMessage.warning('无新建设备权限');
    return;
  }
  createForm.deviceName = '';
  createForm.deviceType = '';
  createForm.sceneType = '';
  createForm.preauthTier = 'STANDARD';
  createForm.merchantId = '';
  createForm.homeWarehouseId = '';
  createForm.latitude = undefined;
  createForm.longitude = undefined;
  createForm.address = '';
  createVisible.value = true;
  void loadMerchants();
  void loadWarehouses(true);
}

async function saveCreate() {
  if (!auth.hasPerm('ops:device:create')) {
    ElMessage.warning('无新建设备权限');
    return;
  }
  if (!createForm.sceneType) {
    ElMessage.warning('请选择投放场景');
    return;
  }
  // 设备名称允许留空（后端会回退为系统自动分配的 12 位编号），但设备名是运维识别柜机的
  // 主要依据，直接落库会产出以编号命名的设备。故空名称时先与用户确认，避免误点即建。
  if (!createForm.deviceName.trim()) {
    try {
      await ElMessageBox.confirm(
        '未填写设备名称，将使用系统自动分配的 EG 编号作为设备名称。是否继续创建？',
        '确认新建设备',
        {
          type: 'warning',
          confirmButtonText: '继续创建',
          cancelButtonText: '返回填写',
          appendTo: 'body'
        }
      );
    } catch {
      return;
    }
  }
  // 坐标必填：选了商户 = 直接部署，此时必须先完成点位建档。
  // 前端拦一道只是为了让用户少跑一次 400；权威判据在后端 createDevice。
  const hasLat = typeof createForm.latitude === 'number';
  const hasLng = typeof createForm.longitude === 'number';
  if (hasLat !== hasLng) {
    ElMessage.warning('纬度与经度需成对填写');
    return;
  }
  if (hasLat && hasLng && createForm.latitude === 0 && createForm.longitude === 0) {
    ElMessage.warning('点位坐标不能为 0,0（无效坐标，地图与签到围栏都无法使用）');
    return;
  }
  if (createForm.merchantId && (!hasLat || !hasLng)) {
    ElMessage.warning('已选择商户（柜机将直接部署），必须填写点位经纬度');
    return;
  }
  createSaving.value = true;
  try {
    const created = await api.request<{ deviceId: string }>(AdminEndpoints.devices, 'POST', {
      deviceName: createForm.deviceName.trim() || undefined,
      deviceType: createForm.deviceType || undefined,
      sceneType: createForm.sceneType,
      preauthTier: createForm.preauthTier,
      merchantId: createForm.merchantId || undefined,
      latitude: createForm.latitude,
      longitude: createForm.longitude,
      address: createForm.address.trim() || undefined,
      homeWarehouseId: createForm.homeWarehouseId || undefined
    });
    ElMessage.success(`设备已创建，编号 ${created.deviceId}`);
    createVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败');
  } finally {
    createSaving.value = false;
  }
}

function search() {
  syncRouteQuery();
  void crud.search();
}
function reset() {
  keyword.value = '';
  lifecycleFilter.value = '';
  coopFilter.value = '';
  routeFilter.value = '';
  boardTab.value = 'ALL';
  syncRouteQuery();
  void crud.search();
}

function applyRouteQuery() {
  let changed = false;
  const nextTab = tabFromRouteQuery();
  if (nextTab !== boardTab.value) {
    boardTab.value = nextTab;
    changed = true;
  }
  const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (nextKeyword !== keyword.value) {
    keyword.value = nextKeyword;
    changed = true;
  }
  const nextLifecycle =
    typeof route.query.lifecycleStatus === 'string' ? route.query.lifecycleStatus : '';
  if (nextLifecycle !== lifecycleFilter.value) {
    lifecycleFilter.value = nextLifecycle;
    changed = true;
  }
  const nextCoop = typeof route.query.coopMode === 'string' ? route.query.coopMode : '';
  if (nextCoop !== coopFilter.value) {
    coopFilter.value = nextCoop;
    changed = true;
  }
  const nextRoute = typeof route.query.routeCode === 'string' ? route.query.routeCode : '';
  if (nextRoute !== routeFilter.value) {
    routeFilter.value = nextRoute;
    changed = true;
  }
  return changed;
}

onActivated(() => {
  if (applyRouteQuery()) {
    void crud.search();
  }
});
// 已在本页时再带参跳来（工作台/大屏/全局搜索二次跳转）也要重查，不只靠 onActivated
watch(
  () =>
    [
      route.query.online,
      route.query.salesLocked,
      route.query.tab,
      route.query.keyword,
      route.query.lifecycleStatus,
      route.query.coopMode,
      route.query.routeCode
    ] as const,
  () => {
    if (applyRouteQuery()) void crud.search();
  }
);
</script>

<style scoped>
.temp-warn {
  color: var(--el-color-danger);
  font-weight: 600;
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
}
.ops-board {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 10px;
  margin: 0 0 var(--space-3);
  padding: 0;
  min-width: 0;
  border: none;
}
.ops-board__tile {
  appearance: none;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--radius-tag);
  background: var(--el-fill-color-blank);
  padding: 10px var(--space-3);
  text-align: center;
  cursor: pointer;
  display: grid;
  gap: 2px;
  transition:
    border-color 0.15s ease,
    background 0.15s ease,
    box-shadow 0.15s ease;
  color: inherit;
  font: inherit;
  min-width: 0;
}
.ops-board__tile:hover,
.ops-board__tile:focus-visible {
  border-color: var(--el-color-primary-light-5);
  outline: none;
}
.ops-board__tile.active {
  border-color: var(--el-color-primary);
  background: color-mix(in srgb, var(--el-color-primary) 8%, var(--layout-card, #fff));
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--el-color-primary) 35%, var(--layout-border));
}
.ops-board__tile.warn:not(.active) {
  border-color: color-mix(in srgb, var(--el-color-warning) 45%, var(--el-border-color-lighter));
  background: color-mix(in srgb, var(--el-color-warning) 8%, var(--layout-card, #fff));
}
.ops-board__tile.warn.active {
  border-color: var(--el-color-warning);
  background: color-mix(in srgb, var(--el-color-warning) 12%, var(--layout-card, #fff));
  box-shadow: inset 0 0 0 1px color-mix(in srgb, var(--el-color-warning) 40%, var(--layout-border));
}
.ops-board__label {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.ops-board__value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}
.ops-board__hint {
  font-size: var(--admin-font-size-xs);
  color: var(--el-text-color-placeholder);
}
.ops-banner {
  margin-bottom: 10px;
}
.status-tabs {
  margin: 0 0 10px;
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
  font-weight: 650;
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
}
.device-thumb {
  width: 30px;
  height: 30px;
  border-radius: var(--radius-tag);
  object-fit: cover;
  background: color-mix(in srgb, var(--brand, var(--app-primary)) 10%, #fff);
  flex: 0 0 auto;
}
.link-cell:hover {
  text-decoration: underline;
}
.inherit-hint {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.policy-hint {
  margin: var(--space-2) 0 0;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.5;
}
.form-hint {
  margin: 6px 0 0;
  font-size: var(--admin-font-size-sm);
  line-height: 1.5;
}
.mono {
  font-family: inherit;
  font-size: inherit;
}
.muted {
  color: var(--el-text-color-secondary);
}
@media (max-width: 900px) {
  .ops-board {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 560px) {
  .ops-board {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
