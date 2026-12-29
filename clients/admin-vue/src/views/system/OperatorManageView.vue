<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >运营账号<HelpTip
                content="按手机号筛选；可分配角色与商户数据范围。列表按服务端默认顺序，暂不支持按用户编号排序。"
                aria-label="运营账号说明"
            /></span>
            <span class="hint">绑定后仅可见对应设备</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:rbac:assign:add']" type="primary" @click="openCreate"
            >新增账号</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="phone"
          clearable
          placeholder="账号名称 / 手机号 / 用户编号"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilter">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="userId"
          selectable
          :actions="rowActions"
          :action-width="120"
          empty-text="暂无运营账号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="userId" label="用户编号" width="100" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.userId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="账号" min-width="120" class-name="col-text">
            <template #default="{ row }">{{ row.name || '未命名' }}</template>
          </el-table-column>
          <el-table-column label="手机号" width="140" class-name="col-text">
            <template #default="{ row }">{{ row.phoneNumber || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                {{ displayLabel('merchant_status', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="角色"
            min-width="160"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tooltip
                v-if="(row.roleNames || []).length"
                :content="roleTip(row)"
                placement="top"
                :show-after="200"
                :disabled="(row.roleNames || []).length < 2"
              >
                <div class="tag-cell">
                  <el-tag
                    v-for="name in row.roleNames"
                    :key="name"
                    size="small"
                    effect="plain"
                    class="role-tag"
                  >
                    {{ name }}
                  </el-tag>
                </div>
              </el-tooltip>
              <span v-else class="muted">未分配</span>
            </template>
          </el-table-column>
          <el-table-column label="部门" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <el-tooltip
                v-if="row.primaryDeptName || (row.deptNames || []).length"
                :content="deptTip(row)"
                placement="top"
                :show-after="200"
                :disabled="deptTipParts(row).length < 2"
              >
                <div class="tag-cell">
                  <el-tag
                    v-if="row.primaryDeptName"
                    size="small"
                    type="primary"
                    effect="plain"
                    class="role-tag"
                  >
                    主·{{ row.primaryDeptName }}
                  </el-tag>
                  <el-tag
                    v-for="name in (row.deptNames || []).filter(
                      (n: string) => n !== row.primaryDeptName
                    )"
                    :key="name"
                    size="small"
                    effect="plain"
                    class="role-tag"
                  >
                    {{ name }}
                  </el-tag>
                </div>
              </el-tooltip>
              <span v-else class="muted">未归属</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="数据范围"
            min-width="180"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tooltip
                v-if="(row.merchantNames || row.merchantIds || []).length"
                :content="scopeTip(row)"
                placement="top"
                :show-after="200"
                :disabled="(row.merchantNames || row.merchantIds || []).length < 2"
              >
                <div class="tag-cell">
                  <el-tag
                    v-for="(name, idx) in row.merchantNames || row.merchantIds"
                    :key="(row.merchantIds || [])[idx] || name"
                    size="small"
                    type="warning"
                    effect="plain"
                    class="role-tag"
                  >
                    {{ name }}
                  </el-tag>
                </div>
              </el-tooltip>
              <!-- 批次1口径修复：空商户范围=未绑定（门户 403），不是全局；超管不在本列表 -->
              <el-tag v-else size="small" type="info" effect="plain">未绑定商户</el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="formDlg"
      :title="form.userId ? '编辑账号' : '新增账号'"
      class="dialog-wide"
      destroy-on-close
    >
      <InlineNotice
        v-if="(!form.userId && rolesLoadState !== 'ready') || deptsLoadState !== 'ready'"
        :type="rolesLoadState === 'failed' || deptsLoadState === 'failed' ? 'error' : 'warning'"
        :closable="false"
        show-icon
        :title="formAuxLoadTip"
        style="margin-bottom: 12px"
      >
        <el-button
          v-if="!form.userId && rolesLoadState === 'failed'"
          link
          type="primary"
          @click="loadRoles"
          >重新加载角色</el-button
        >
        <el-button v-if="deptsLoadState === 'failed'" link type="primary" @click="loadDepartments">
          重新加载部门
        </el-button>
      </InlineNotice>
      <el-form label-width="auto" class="account-form" autocomplete="off">
        <div class="form-group-title">基本信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="姓名" required>
              <el-input v-model="form.name" name="ops-acc-name" autocomplete="off" maxlength="64" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="手机号" required>
              <el-input
                v-model="form.phoneNumber"
                type="tel"
                name="ops-acc-phone"
                autocomplete="off"
                maxlength="11"
                inputmode="numeric"
                :placeholder="form.userId ? '留空保持原手机号；换绑请输入新号' : '11位手机号'"
                @input="form.phoneNumber = form.phoneNumber.replace(/\D/g, '')"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="form.userId && form.phoneNumber" :span="12">
            <el-form-item label="换绑验证码" required>
              <div style="display: flex; gap: var(--space-2); width: 100%">
                <el-input
                  v-model="form.phoneSmsCode"
                  maxlength="6"
                  placeholder="新手机号收到的验证码"
                />
                <el-button :loading="phoneSmsSending" @click="sendPhoneSmsCode"
                  >发送验证码</el-button
                >
              </div>
            </el-form-item>
          </el-col>
          <el-col v-if="form.userId && form.phoneNumber" :span="12">
            <el-form-item label="您的当前密码" required>
              <el-input
                v-model="form.currentPassword"
                type="password"
                show-password
                autocomplete="current-password"
                placeholder="换绑须输入操作者本人登录密码"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="!form.userId" :span="12">
            <el-form-item label="密码">
              <p class="form-tip">
                系统自动生成随机临时密码（无默认口令），保存后一次性展示并尝试短信下发；首次登录须修改密码。
              </p>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="状态">
              <el-radio-group v-model="form.status">
                <el-radio value="ACTIVE">正常</el-radio>
                <el-radio value="INACTIVE" :disabled="form.userId === Number(auth.userId)"
                  >停用</el-radio
                >
              </el-radio-group>
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">
          角色与组织<HelpTip
            content="新建默认不勾选任何角色。超级管理员不在此列出。两类补货员共用补货小程序现场作业，靠「商户范围」区分可见柜机/任务；后台仅做调度与仓库。选补货相关角色后请务必绑定商户。"
            aria-label="角色说明"
          />
        </div>
        <el-form-item v-if="!form.userId" label="角色">
          <el-row :gutter="16" class="role-cols">
            <el-col :span="12">
              <div class="role-group-title">平台角色（可登后台；补货员另须绑商户登小程序）</div>
              <el-checkbox-group v-model="form.roleIds" :disabled="rolesLoadState !== 'ready'">
                <el-checkbox
                  v-for="r in createOpsRoles"
                  :key="r.roleId"
                  :value="r.roleId"
                  :title="r.roleKey"
                  style="display: block; margin: 6px 0"
                >
                  {{ r.roleName }}
                </el-checkbox>
              </el-checkbox-group>
            </el-col>
            <el-col :span="12">
              <div class="role-group-title">商户团队角色（须绑定商户，登补货/商户小程序）</div>
              <el-checkbox-group v-model="form.roleIds" :disabled="rolesLoadState !== 'ready'">
                <el-checkbox
                  v-for="r in createMerchantRoles"
                  :key="r.roleId"
                  :value="r.roleId"
                  :title="r.roleKey"
                  style="display: block; margin: 6px 0"
                >
                  {{ r.roleName }}
                </el-checkbox>
              </el-checkbox-group>
            </el-col>
          </el-row>
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="所属部门">
              <el-select
                v-model="form.deptIds"
                :disabled="deptsLoadState !== 'ready'"
                multiple
                filterable
                clearable
                placeholder="可多选；审批按全部部门指派"
                style="width: 100%"
              >
                <el-option
                  v-for="d in activeDepartments"
                  :key="d.deptId"
                  :label="d.deptName"
                  :value="d.deptId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="主部门">
              <el-select
                v-model="form.primaryDeptId"
                :disabled="deptsLoadState !== 'ready'"
                clearable
                placeholder="可选，主要用于审批与组织归属"
                style="width: 100%"
              >
                <el-option
                  v-for="d in primaryDeptOptions"
                  :key="d.deptId"
                  :label="d.deptName"
                  :value="d.deptId"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="formDlg = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="formSaveBlocked" @click="saveForm"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="resetPwdDlg" title="重置密码" destroy-on-close width="420px">
      <el-alert type="info" :closable="false" show-icon class="role-hint">
        <template #title>
          {{ resetPwdTarget?.name || resetPwdTarget?.phoneNumber || '目标账号' }}
          <HelpTip
            content="确认后由系统随机生成临时密码；重置完成后在弹窗中一次性展示，并尝试短信下发给该账号本人。首次登录须先修改密码。"
            aria-label="重置密码说明"
          />
        </template>
      </el-alert>
      <div class="reset-pwd-tip">
        系统将生成随机临时密码并作废旧登录会话；已开启初始密码短信时会同时发送到该账号手机号。
      </div>
      <template #footer>
        <el-button @click="resetPwdDlg = false">取消</el-button>
        <el-button type="primary" :loading="resetPwdSaving" @click="submitResetPassword"
          >确认重置</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="roleDlg" title="分配角色" class="dialog-wide" destroy-on-close>
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        class="role-hint"
        title="请勿误绑超级管理员"
        description="超级管理员仅在下方单独列出。平台补货员与商户补货员共用小程序现场补货；保存角色后若涉及补货，请立即配置「商户范围」。"
      />
      <InlineNotice
        v-if="rolesLoadState !== 'ready'"
        :type="rolesLoadState === 'failed' ? 'error' : 'warning'"
        :closable="false"
        show-icon
        :title="
          rolesLoadState === 'failed'
            ? '角色列表加载失败：当前勾选不可见，为防误改该账号角色，加载成功前不可保存。'
            : '角色列表加载中，加载完成前不可保存。'
        "
        style="margin-bottom: 12px"
      >
        <el-button v-if="rolesLoadState === 'failed'" link type="primary" @click="loadRoles">
          重新加载
        </el-button>
      </InlineNotice>
      <el-row :gutter="16" class="role-cols">
        <el-col :span="12">
          <div class="role-group-title">平台角色</div>
          <el-checkbox-group v-model="roleIds" :disabled="rolesLoadState !== 'ready'">
            <el-checkbox
              v-for="r in assignOpsRoles"
              :key="r.roleId"
              :value="r.roleId"
              :title="r.roleKey"
              class="assign-admin-role"
            >
              {{ r.roleName }}
            </el-checkbox>
          </el-checkbox-group>
        </el-col>
        <el-col :span="12">
          <div class="role-group-title">商户团队角色</div>
          <el-checkbox-group v-model="roleIds" :disabled="rolesLoadState !== 'ready'">
            <el-checkbox
              v-for="r in assignMerchantRoles"
              :key="r.roleId"
              :value="r.roleId"
              :title="r.roleKey"
              class="role-checkbox"
            >
              {{ r.roleName }}
            </el-checkbox>
          </el-checkbox-group>
        </el-col>
      </el-row>
      <el-empty
        v-if="rolesLoadState === 'ready' && !activeRoles.length"
        description="暂无可分配角色"
        :image-size="64"
      />
      <div v-if="canAssignAdminRole" class="role-group-title danger">超级管理员（谨慎）</div>
      <el-checkbox-group
        v-if="canAssignAdminRole"
        v-model="roleIds"
        :disabled="rolesLoadState !== 'ready'"
      >
        <el-checkbox
          v-for="r in assignAdminRoles"
          :key="r.roleId"
          :value="r.roleId"
          :title="r.roleKey"
          class="assign-admin-role"
        >
          {{ r.roleName }}
        </el-checkbox>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="roleDlg = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="rolesLoadState !== 'ready'"
          @click="saveRoles"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="merchantDlg"
      title="商户范围（设备数据范围）"
      class="dialog-wide"
      destroy-on-close
    >
      <div v-loading="merchantScopeLoading" class="scope-dlg-body">
        <div class="rule-help">
          <span>数据范围说明</span>
          <HelpTip
            content="勾选商户后，该账号可见这些商户及其全部下级商户的设备与订单/补货/看板数据（下级由商户层级自动带入，无需勾选，本列表不显示下级）。级联是实时的：父商户下以后新增的下级商户会自动纳入，不会回写到本清单；要收回某家商户的直接授权，可在「商户与分账 → 商户列表 → 已授权账号」按商户反查后逐条回收。不勾选任何商户 = 无任何商户范围，该账号登录商户门户会被拒（403「账号未绑定任何商户」）；超级管理员不能进商户门户，请使用运营后台。可再通过「货柜范围」限定到部分柜机。"
            aria-label="数据范围说明"
          />
        </div>
        <InlineNotice
          v-if="merchantScopeState === 'failed'"
          type="error"
          :closable="false"
          show-icon
          :title="`商户范围加载失败：${merchantScopeError || '请重试'}。为防误清空该账号商户范围，加载成功前不可保存。`"
          style="margin-bottom: 12px"
        >
          <el-button
            link
            type="primary"
            :disabled="!scopeTarget"
            @click="scopeTarget && openMerchants(scopeTarget)"
          >
            重新加载
          </el-button>
        </InlineNotice>
        <!-- G2-11 ⑪：商户目录超 100 家后服务端截断曾静默少列；改为服务端关键字搜索 + total 提示 -->
        <div class="merchant-search-bar">
          <el-input
            v-model="merchantSearch"
            clearable
            :prefix-icon="Search"
            placeholder="输入商户名称或编号关键字查找"
            style="width: 260px"
            @keyup.enter="searchMerchantCatalog"
            @clear="searchMerchantCatalog"
          />
          <el-button :loading="merchantCatalogLoading" @click="searchMerchantCatalog"
            >查找</el-button
          >
          <span v-if="merchantCatalogTotal !== null" class="muted merchant-total-hint">
            共 {{ merchantCatalogTotal }} 家，当前显示 {{ merchants.length }} 家<template
              v-if="merchantCatalogTotal > merchants.length"
            >
              ，未显示的请输入关键字查找</template
            >
          </span>
        </div>
        <el-checkbox-group v-if="merchants.length" v-model="merchantIds" class="merchant-group">
          <el-checkbox v-for="m in merchants" :key="m.merchantId" :label="m.merchantId">
            {{ m.merchantName }}
            <span class="muted">· 编号 {{ m.merchantId }} · {{ m.deviceCount ?? 0 }} 台设备</span>
          </el-checkbox>
        </el-checkbox-group>
        <el-empty
          v-else-if="!merchantScopeLoading"
          :description="merchantSearch ? '没有匹配的商户' : '暂无商户可分配'"
          :image-size="64"
        />
        <template v-if="selectedOutsideCurrent.length">
          <div class="merchant-outside-title">
            已选（不在当前列表，{{ selectedOutsideCurrent.length }} 家）
          </div>
          <el-checkbox-group v-model="merchantIds" class="merchant-group">
            <el-checkbox
              v-for="m in selectedOutsideCurrent"
              :key="m.merchantId"
              :label="m.merchantId"
            >
              {{ m.merchantName || '商户' }}
              <span class="muted">· 编号 {{ m.merchantId }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </template>
      </div>
      <template #footer>
        <el-button @click="merchantDlg = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="merchantScopeLoading || merchantScopeState !== 'ready'"
          @click="saveMerchants"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="deviceDlg" title="货柜范围" class="dialog-wide" destroy-on-close>
      <div v-loading="deviceScopeLoading" class="scope-dlg-body">
        <div class="rule-help">
          <span>人员货柜范围</span>
          <HelpTip
            content="全部 = 商户范围内的所有柜；勾选柜机 = 仅限选中的设备；线路 = 按设备的线路编号筛选。"
            aria-label="人员货柜范围"
          />
        </div>
        <InlineNotice
          v-if="deviceScopeState === 'failed'"
          type="error"
          :closable="false"
          show-icon
          :title="`货柜范围加载失败：${deviceScopeError || '请重试'}。为防误改成「全部货柜」，加载成功前不可保存。`"
          style="margin-bottom: 12px"
        >
          <el-button
            link
            type="primary"
            :disabled="!scopeTarget"
            @click="scopeTarget && openDevices(scopeTarget)"
          >
            重新加载
          </el-button>
        </InlineNotice>
        <el-radio-group
          v-model="deviceScopeMode"
          :disabled="deviceScopeState !== 'ready'"
          style="margin: var(--space-3) 0"
        >
          <el-radio value="ALL">全部货柜</el-radio>
          <el-radio value="DEVICE_IDS">勾选柜机</el-radio>
          <el-radio value="ROUTE">线路</el-radio>
        </el-radio-group>
        <el-checkbox-group
          v-if="deviceScopeMode === 'DEVICE_IDS' && deviceScopeChoices.length"
          v-model="deviceIds"
          class="merchant-group"
        >
          <el-checkbox v-for="d in deviceScopeChoices" :key="d.deviceId" :label="d.deviceId">
            {{ d.deviceName || '未命名设备' }}
            <span class="muted">· 编号 {{ d.deviceId }}</span>
          </el-checkbox>
        </el-checkbox-group>
        <el-empty
          v-else-if="
            deviceScopeMode === 'DEVICE_IDS' && !deviceScopeLoading && !deviceScopeChoices.length
          "
          :description="
            deviceScopeCandidates !== null ? '该账号的商户范围内没有可分配货柜' : '暂无货柜可分配'
          "
          :image-size="64"
        />
        <el-select
          v-if="deviceScopeMode === 'ROUTE'"
          v-model="routeCodes"
          multiple
          filterable
          allow-create
          default-first-option
          placeholder="选择或输入线路编码"
          style="width: 100%"
        >
          <el-option v-for="r in availableRoutes" :key="r" :label="r" :value="r" />
        </el-select>
      </div>
      <template #footer>
        <el-button @click="deviceDlg = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="deviceScopeLoading || deviceScopeState !== 'ready'"
          @click="saveDevices"
          >保存</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  Delete,
  EditPen,
  Key,
  Monitor,
  OfficeBuilding,
  Search,
  Unlock
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useAuthStore } from '@/stores/auth';
import type { PageResult } from '@aicabinet/shared-types';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { displayLabel } from '@aicabinet/shared-dict';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

interface RoleRow {
  roleId: number;
  roleKey: string;
  roleName: string;
  status?: string;
}

interface OperatorRow {
  userId: number;
  phoneNumber?: string;
  name?: string;
  status?: string;
  roleNames?: string[];
  roleIds?: number[];
  merchantIds?: string[];
  merchantNames?: string[];
  deptIds?: number[];
  deptNames?: string[];
  primaryDeptId?: number | null;
  primaryDeptName?: string | null;
}

interface DeptRow {
  deptId: number;
  deptKey: string;
  deptName: string;
  status?: string;
}

interface MerchantRow {
  merchantId: string;
  merchantName: string;
  deviceCount?: number;
}

// loadSeq 仅用于部门/角色/商户等辅助数据加载的竞态防护；主列表竞态由 useCrudTable 内建
const loadSeq = createLoadSeq();
const saving = ref(false);
const roles = ref<RoleRow[]>([]);
const merchants = ref<MerchantRow[]>([]);
const departments = ref<DeptRow[]>([]);
const phone = ref('');

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<OperatorRow>({
  rowKey: (r) => r.userId,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  errorMessage: '加载运营账号失败',
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (phone.value.trim()) q.set('keyword', phone.value.trim());
    return api.request<PageResult<OperatorRow>>(AdminEndpoints.rbacOperatorsList(q), 'GET');
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});
const formDlg = ref(false);
const resetPwdDlg = ref(false);
const resetPwdSaving = ref(false);
const resetPwdTarget = ref<OperatorRow | null>(null);
const roleDlg = ref(false);
const merchantDlg = ref(false);
const deviceDlg = ref(false);
const merchantScopeLoading = ref(false);
const deviceScopeLoading = ref(false);
/**
 * 辅助数据/范围编辑四态（loading / ready / failed，真空只在 ready 时成立）。
 * 此前角色/部门下拉无状态：加载中/失败都显示为空组，保存照常提交；
 * 商户/货柜范围只禁 loading 不禁 failed：失败后勾选为空/模式回 ALL，
 * 点保存即清空商户范围、或把货柜范围放宽成全部。
 */
type AuxLoadState = 'loading' | 'ready' | 'failed';
const rolesLoadState = ref<AuxLoadState>('loading');
const deptsLoadState = ref<AuxLoadState>('loading');
const merchantScopeState = ref<'idle' | AuxLoadState>('idle');
const merchantScopeError = ref('');
const deviceScopeState = ref<'idle' | AuxLoadState>('idle');
const deviceScopeError = ref('');
const scopeTarget = ref<OperatorRow | null>(null);
/** 编辑打开时的部门快照：部门选项未就绪时只许原样提交，不许改部门 */
const formDeptSnapshot = ref<{ deptIds: number[]; primaryDeptId: number | null }>({
  deptIds: [],
  primaryDeptId: null
});
const merchantIds = ref<string[]>([]);
const merchantScopeOriginal = ref<string[]>([]);
// G2-11 ⑪：商户范围对话框目录改为服务端搜索口径（size=100 + q 模糊匹配 + total 提示），
// 商户超 100 家后不再静默少列；已选但不在当前结果中的商户单独列出，保证可见可取消。
const MERCHANT_SCOPE_PAGE_SIZE = 100;
const merchantSearch = ref('');
const merchantCatalogTotal = ref<number | null>(null);
const merchantCatalogLoading = ref(false);
const selectedOutsideCurrent = computed<MerchantRow[]>(() => {
  const known = new Map(merchants.value.map((m) => [m.merchantId, m]));
  return merchantIds.value
    .filter((id) => !known.has(id))
    .map((id) => ({
      merchantId: id,
      merchantName: known.get(id)?.merchantName ?? '',
      deviceCount: undefined
    }));
});
const deviceIds = ref<string[]>([]);
const routeCodes = ref<string[]>([]);
const deviceScopeMode = ref('ALL');
const allDevices = ref<{ deviceId: string; deviceName?: string; routeCode?: string }[]>([]);
// 目标账号可分配的候选柜机（GET rbacUserDevices 的 allowedDeviceIds；null = 显式 admin 全部可勾）。
// G2-12 ⑥L2 实测修复：此前对话框列全库设备、不按目标账号商户范围过滤，勾了他商户柜机被静默交集为 0。
const deviceScopeCandidates = ref<Set<string> | null>(null);
const deviceScopeChoices = computed(() => {
  if (deviceScopeCandidates.value === null) return allDevices.value;
  const allowed = deviceScopeCandidates.value;
  return allDevices.value.filter((d) => allowed.has(d.deviceId));
});
const availableRoutes = computed(() => {
  const set = new Set<string>();
  for (const d of deviceScopeChoices.value) {
    if (d.routeCode && d.routeCode.trim()) set.add(d.routeCode.trim());
  }
  for (const r of routeCodes.value) {
    if (r && r.trim()) set.add(r.trim());
  }
  return [...set].sort();
});
const currentUserId = ref<number | null>(null);
const roleIds = ref<number[]>([]);
const form = ref({
  userId: null as number | null,
  name: '',
  phoneNumber: '',
  password: '',
  status: 'ACTIVE',
  roleIds: [] as number[],
  deptIds: [] as number[],
  primaryDeptId: null as number | null,
  phoneSmsCode: '',
  currentPassword: ''
});
const phoneSmsSending = ref(false);

const activeRoles = computed(() => roles.value.filter((r) => (r.status || 'ACTIVE') === 'ACTIVE'));
const isMerchantRole = (r: RoleRow) => (r.roleKey || '').startsWith('merchant');
const isAdminRole = (r: RoleRow) => r.roleKey === 'admin';
/** 新建账号：排除超管，按运营/商户分组，默认不勾选任何项 */
const createOpsRoles = computed(() =>
  activeRoles.value.filter((r) => !isAdminRole(r) && !isMerchantRole(r))
);
const createMerchantRoles = computed(() => activeRoles.value.filter((r) => isMerchantRole(r)));
const canAssignAdminRole = computed(() => auth.hasPerm('ops:admin'));
const assignOpsRoles = computed(() =>
  activeRoles.value.filter((r) => !isAdminRole(r) && !isMerchantRole(r))
);
const assignMerchantRoles = computed(() => activeRoles.value.filter((r) => isMerchantRole(r)));
const assignAdminRoles = computed(() => activeRoles.value.filter((r) => isAdminRole(r)));
const activeDepartments = computed(() =>
  departments.value.filter((d) => (d.status || 'ACTIVE') === 'ACTIVE')
);
const primaryDeptOptions = computed(() =>
  activeDepartments.value.filter((d) => form.value.deptIds.includes(d.deptId))
);
const deptSelectionChanged = computed(() => {
  const snap = formDeptSnapshot.value;
  const cur = [...form.value.deptIds].sort((a, b) => a - b);
  const orig = [...snap.deptIds].sort((a, b) => a - b);
  return (
    form.value.primaryDeptId !== snap.primaryDeptId ||
    cur.length !== orig.length ||
    cur.some((id, i) => id !== orig[i])
  );
});
/** 新建必须等角色就绪（防建成无角色账号还以为没角色可选）；改部门必须等部门就绪 */
const formSaveBlocked = computed(
  () =>
    (!form.value.userId && rolesLoadState.value !== 'ready') ||
    (deptsLoadState.value !== 'ready' && (!form.value.userId || deptSelectionChanged.value))
);
const formAuxLoadTip = computed(() => {
  const parts: string[] = [];
  if (!form.value.userId && rolesLoadState.value !== 'ready') {
    parts.push(rolesLoadState.value === 'failed' ? '角色列表加载失败' : '角色列表加载中');
  }
  if (deptsLoadState.value !== 'ready') {
    parts.push(deptsLoadState.value === 'failed' ? '部门列表加载失败' : '部门列表加载中');
  }
  return `${parts.join('；')}。未加载成功前对应选项不可改${formSaveBlocked.value ? '，且不可保存' : '（部门未改动时可保存其它字段）'}。`;
});

const statusByLabel: Record<string, string> = {
  正常: 'ACTIVE',
  停用: 'INACTIVE',
  ACTIVE: 'ACTIVE',
  INACTIVE: 'INACTIVE'
};

// 导出/下载模板/导入并入 CrudTable 内建工具条（选中优先导出、文件命名走共享 csvFileName）
const csvOptions: CrudCsvOptions = {
  filePrefix: '运营账号',
  exportPerm: 'ops:rbac:assign:export',
  importPerm: 'ops:rbac:assign:import',
  // 无「密码」列：建号由服务端生成随机临时密码，模板里留密码列/示例口令只会误导填写者以为自设生效
  headers: ['用户ID', '姓名', '手机号', '状态', '角色', '数据范围'],
  toRows: (rows) =>
    rows.map((row) => [
      row.userId,
      row.name,
      row.phoneNumber,
      displayLabel('merchant_status', row.status || 'ACTIVE'),
      (row.roleNames || []).join('、') || '未分配',
      (row.merchantNames || row.merchantIds || []).length
        ? (row.merchantNames || row.merchantIds || []).join('、')
        : '未绑定商户'
    ]),
  templateSample: ['', '张三', '13900000099', displayLabel('merchant_status', 'ACTIVE'), '', ''],
  onImportRows: async (rows) => {
    // 角色名→ID 映射来自角色列表：未就绪时导入会把写了角色的行静默建成无角色账号
    if (rolesLoadState.value !== 'ready') {
      ElMessage.warning('角色列表尚未加载完成或加载失败，请刷新页面后再导入');
      return 0;
    }
    let ok = 0;
    let smsSent = 0;
    const failures: string[] = [];
    const roleByName = new Map(activeRoles.value.map((r) => [r.roleName, r.roleId]));
    for (const row of rows) {
      const name = (row['姓名'] || row.name || '').trim();
      const phoneNumber = (row['手机号'] || row.phoneNumber || '').trim();
      // 建号由服务端生成随机临时密码（旧 CSV 的密码列会被忽略）；批量导入不回显明文，只统计短信派发
      if (!name || !/^1\d{10}$/.test(phoneNumber)) {
        failures.push('缺少姓名或手机号不合法的行已跳过');
        continue;
      }
      const statusRaw = row['状态'] || row.status;
      if (statusRaw && !statusByLabel[statusRaw]) {
        failures.push(`${phoneNumber}：未知状态「${statusRaw}」，已跳过该行`);
        continue;
      }
      const roleLabel = (row['角色'] || row.roleNames || '').trim();
      const roleNames = roleLabel
        ? roleLabel
            .split(/[,，、]/)
            .map((s) => s.trim())
            .filter(Boolean)
        : [];
      const unknownRoles = roleNames.filter((n) => !roleByName.has(n));
      if (unknownRoles.length) {
        failures.push(`${phoneNumber}：未知角色「${unknownRoles.join('、')}」，已跳过该行`);
        continue;
      }
      const roleIds = roleNames
        .map((n) => roleByName.get(n))
        .filter((id): id is number => id != null);
      // 🔴 逐行隔离：原实现中途失败就整批抛错 ⇒ 已建账号不报、列表也不刷新
      try {
        const created = await api.request<{ smsDispatched?: boolean | null }>(
          AdminEndpoints.rbacOperators,
          'POST',
          {
            name,
            phoneNumber,
            status: statusByLabel[row['状态'] || row.status] || 'ACTIVE',
            roleIds
          }
        );
        if (created?.smsDispatched === true) smsSent++;
        ok++;
      } catch (e) {
        failures.push(`${phoneNumber}：${e instanceof Error ? e.message : '导入失败'}`);
      }
    }
    await crud.load();
    if (ok > smsSent) {
      // 临时密码只存哈希、批量导入不回显：短信没发出的账号无人知晓口令，须逐个重置后转告
      ElMessage.warning(
        `${ok - smsSent} 个新账号的临时密码短信未发送（通道未开启/未配模板/发送失败），` +
          '请由超级管理员逐个重置密码后转告本人；首次登录须修改密码。'
      );
    }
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

function roleTip(row: OperatorRow): string {
  return (row.roleNames || []).join('、');
}

function deptTipParts(row: OperatorRow): string[] {
  const parts: string[] = [];
  if (row.primaryDeptName) parts.push(`主·${row.primaryDeptName}`);
  for (const name of row.deptNames || []) {
    if (name && name !== row.primaryDeptName) parts.push(name);
  }
  return parts;
}

function deptTip(row: OperatorRow): string {
  return deptTipParts(row).join('、');
}

function scopeTip(row: OperatorRow): string {
  return (row.merchantNames || row.merchantIds || []).join('、');
}

function rowActions(row: OperatorRow): CrudRowAction[] {
  const isSelf = row.userId === Number(auth.userId);
  const scopePerm = ['ops:rbac:assign:merchant', 'ops:rbac:assign:device', 'ops:rbac:assign'];
  const acts: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:rbac:assign:edit' },
    { key: 'roles', label: '分配角色', icon: Key, type: 'success', perm: 'ops:rbac:assign:role' },
    { key: 'merchants', label: '商户范围', icon: OfficeBuilding, overflow: true, perm: scopePerm },
    { key: 'devices', label: '货柜范围', icon: Monitor, overflow: true, perm: scopePerm }
  ];
  if (!isSelf) {
    acts.push({
      key: 'reset-password',
      label: '重置密码',
      icon: Unlock,
      type: 'warning',
      overflow: true,
      // 手动重置＝管理员知道对方密码，收窄到仅超管（与后端 ops:admin 硬校验一致）
      perm: 'ops:admin'
    });
  }
  if (row.status === 'ACTIVE' && !isSelf) {
    acts.push({
      key: 'disable',
      label: displayLabel('enable_status', 'INACTIVE'),
      icon: Delete,
      type: 'danger',
      overflow: true,
      perm: 'ops:rbac:assign:disable'
    });
  }
  if (row.status !== 'ACTIVE') {
    acts.push({
      key: 'enable',
      label: displayLabel('enable_status', 'ACTIVE'),
      icon: Unlock,
      type: 'success',
      overflow: true,
      perm: 'ops:rbac:assign:edit'
    });
  }
  return acts;
}

function onAction({ key, row }: { key: string; row: OperatorRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'roles') openRoles(row);
  else if (key === 'merchants') openMerchants(row);
  else if (key === 'devices') openDevices(row);
  else if (key === 'reset-password') openResetPassword(row);
  else if (key === 'disable') void onDisable(row);
  else if (key === 'enable') void onEnable(row);
}

async function loadDepartments() {
  const seq = loadSeq.begin('loadDepartments');
  deptsLoadState.value = 'loading';
  try {
    const depts = await api.request<DeptRow[]>(AdminEndpoints.departments, 'GET');
    if (!loadSeq.isCurrent(seq, 'loadDepartments')) return;
    departments.value = depts || [];
    deptsLoadState.value = 'ready';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadDepartments')) return;
    // 不再 softFallback 成 []：空部门与加载失败必须可区分，表单据此禁改/禁存
    departments.value = [];
    deptsLoadState.value = 'failed';
    ElMessage.warning(`部门选项加载失败：${e instanceof Error ? e.message : '请稍后重试'}`);
  }
}

async function loadRoles() {
  const seq = loadSeq.begin('loadRoles');
  rolesLoadState.value = 'loading';
  try {
    const rows = await api.request<RoleRow[]>(AdminEndpoints.rbacRoles, 'GET');
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadRoles')) return;
    roles.value = rows || [];
    rolesLoadState.value = 'ready';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadRoles')) return;
    roles.value = [];
    rolesLoadState.value = 'failed';
    ElMessage.error(e instanceof Error ? e.message : '加载角色失败');
  }
}

async function loadMerchants(q?: string): Promise<boolean> {
  const seq = loadSeq.begin('loadMerchants');
  merchantCatalogLoading.value = true;
  try {
    const keyword = q?.trim();
    const extra: Record<string, string | number> = keyword
      ? { q: keyword, size: MERCHANT_SCOPE_PAGE_SIZE }
      : { size: MERCHANT_SCOPE_PAGE_SIZE };
    const data = await api.request<{ items?: MerchantRow[]; total?: number }>(
      AdminEndpoints.merchantsCatalogPage(extra),
      'GET'
    );
    if (!loadSeq.isCurrent(seq, 'loadMerchants')) return false;
    merchants.value = data.items || [];
    merchantCatalogTotal.value = data.total ?? merchants.value.length;
    return true;
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadMerchants')) return false;
    merchants.value = [];
    merchantCatalogTotal.value = null;
    // 此前静默吞错：目录失败与「暂无商户」长得一模一样
    ElMessage.warning(`商户目录加载失败：${e instanceof Error ? e.message : '请稍后重试'}`);
    return false;
  } finally {
    if (loadSeq.isCurrent(seq, 'loadMerchants')) merchantCatalogLoading.value = false;
  }
}

async function searchMerchantCatalog() {
  const ok = await loadMerchants(merchantSearch.value);
  // 目录搜索失败后列表为空不是「无商户」：对话框内进 failed 态禁保存，重新加载恢复
  if (
    !ok &&
    !merchantCatalogLoading.value &&
    merchantDlg.value &&
    merchantScopeState.value === 'ready'
  ) {
    merchantScopeState.value = 'failed';
    merchantScopeError.value = '商户目录加载失败';
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (phone.value.trim()) query.keyword = phone.value.trim();
  router.replace({ query });
}

function applyRouteQuery() {
  // keyword 为现行定位键；phone 为旧深链兼容（旧链接按手机号跳入仍须定位）
  const qPhone =
    typeof route.query.keyword === 'string'
      ? route.query.keyword
      : typeof route.query.phone === 'string'
        ? route.query.phone
        : '';
  if (qPhone !== phone.value) {
    phone.value = qPhone;
    return true;
  }
  return false;
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function resetFilter() {
  phone.value = '';
  syncRouteQuery();
  void crud.search();
}

function openCreate() {
  if (rolesLoadState.value === 'failed') void loadRoles();
  if (deptsLoadState.value === 'failed') void loadDepartments();
  formDeptSnapshot.value = { deptIds: [], primaryDeptId: null };
  form.value = {
    userId: null,
    name: '',
    phoneNumber: '',
    password: '',
    status: 'ACTIVE',
    roleIds: [],
    deptIds: [],
    primaryDeptId: null,
    phoneSmsCode: '',
    currentPassword: ''
  };
  formDlg.value = true;
}

function openEdit(row: OperatorRow) {
  if (deptsLoadState.value === 'failed') void loadDepartments();
  formDeptSnapshot.value = {
    deptIds: [...(row.deptIds || [])],
    primaryDeptId: row.primaryDeptId ?? null
  };
  form.value = {
    userId: row.userId,
    name: row.name || '',
    // 列表给的是脱敏号（138****8007），回填必挂校验；留空=保持原号，换绑才输入
    phoneNumber: '',
    password: '',
    status: row.status || 'ACTIVE',
    roleIds: [],
    deptIds: [...(row.deptIds || [])],
    primaryDeptId: row.primaryDeptId ?? null,
    phoneSmsCode: '',
    currentPassword: ''
  };
  formDlg.value = true;
}

function openResetPassword(row: OperatorRow) {
  if (row.userId === Number(auth.userId)) {
    ElMessage.warning('不能重置当前登录账号的密码');
    return;
  }
  resetPwdTarget.value = row;
  resetPwdDlg.value = true;
}

type TempPasswordResult = { tempPassword?: string; smsDispatched?: boolean | null };

function tempPasswordSmsText(dispatched?: boolean | null): string {
  if (dispatched === true) return '短信已发送到该账号手机号';
  if (dispatched === false)
    return '短信未发送（通道未开启/未配模板/发送失败），请手动告知本人临时密码';
  return '已尝试短信发送给本人';
}

/**
 * C-02：展示新临时密码并给出「重新生成并重发短信」入口。
 * 服务端只存哈希，重发=重新生成新临时密码（旧密码立即作废）后再尝试短信；每次结果如实展示是否已派发。
 */
async function showTempPasswordResult(target: OperatorRow, res: TempPasswordResult) {
  const password = res?.tempPassword || '（生成失败，请重试）';
  const message =
    `新临时密码：${password}\n${tempPasswordSmsText(res?.smsDispatched)}；首次登录须修改密码。\n` +
    '如未收到短信，可点「重新生成并重发」——旧临时密码会立即作废。';
  try {
    await ElMessageBox.confirm(message, '密码已重置', {
      type: 'success',
      confirmButtonText: '重新生成并重发短信',
      cancelButtonText: '我已记录',
      distinguishCancelAndClose: true
    });
  } catch {
    return;
  }
  await resendTempPassword(target);
}

async function resendTempPassword(target: OperatorRow) {
  if (!target) return;
  try {
    const res = await api.request<TempPasswordResult>(
      AdminEndpoints.rbacOperatorResendTempPassword(target.userId),
      'POST'
    );
    await crud.load();
    await showTempPasswordResult(target, res);
  } catch (e) {
    ElMessage.error(errorMessage(e, '重发临时密码短信失败'));
  }
}

async function submitResetPassword() {
  const target = resetPwdTarget.value;
  if (!target) return;
  if (target.userId === Number(auth.userId)) {
    return ElMessage.warning('不能重置当前登录账号的密码');
  }
  resetPwdSaving.value = true;
  try {
    const res = await api.request<TempPasswordResult>(
      AdminEndpoints.rbacOperatorResetPassword(target.userId),
      'POST'
    );
    resetPwdDlg.value = false;
    await crud.load();
    // 一次性展示随机临时密码（服务端只存哈希；首次登录须改密）
    await showTempPasswordResult(target, res);
  } catch (e) {
    ElMessage.error(errorMessage(e, '重置密码失败'));
  } finally {
    resetPwdSaving.value = false;
  }
}

async function sendPhoneSmsCode() {
  const phone = form.value.phoneNumber.trim();
  if (!/^1\d{10}$/.test(phone)) return ElMessage.warning('请先填写正确的新手机号');
  phoneSmsSending.value = true;
  try {
    await api.request(AdminEndpoints.rbacMePhoneSmsCode(phone), 'POST');
    ElMessage.success('验证码已发送到新手机号');
  } catch (e) {
    ElMessage.error(errorMessage(e, '发送验证码失败'));
  } finally {
    phoneSmsSending.value = false;
  }
}

async function saveForm() {
  const f = form.value;
  if (!auth.hasPerm(f.userId ? 'ops:rbac:assign:edit' : 'ops:rbac:assign:add')) {
    return ElMessage.warning('当前账号无保存运营账号的权限');
  }
  if (formSaveBlocked.value) {
    return ElMessage.warning('角色/部门尚未加载完成或加载失败，请重新加载后再保存');
  }
  if (!f.name.trim()) return ElMessage.warning('请填写姓名');
  // 编辑：手机号留空=保持原号（列表只下发脱敏号）；填了就必须是合法 11 位（走换绑短信）
  const phoneTrimmed = f.phoneNumber.trim();
  if (phoneTrimmed && !/^1\d{10}$/.test(phoneTrimmed)) {
    return ElMessage.warning('请填写正确手机号，或留空保持原号');
  }
  if (!f.userId && !phoneTrimmed) return ElMessage.warning('请填写正确手机号');
  if (f.userId && phoneTrimmed && !f.phoneSmsCode.trim())
    return ElMessage.warning('换绑手机号须填写新手机号收到的验证码');
  if (f.userId && phoneTrimmed && !f.currentPassword)
    return ElMessage.warning('换绑手机号须输入您本人的当前登录密码');
  if (f.primaryDeptId != null && !f.deptIds.includes(f.primaryDeptId)) {
    return ElMessage.warning('主部门必须包含在所属部门中');
  }
  const roleIdSet = new Set(f.roleIds || []);
  const pickedMerchantRoles = createMerchantRoles.value.filter((r) => roleIdSet.has(r.roleId));
  const pickedPlatformReplenisher = createOpsRoles.value.some(
    (r) => r.roleKey === 'replenisher' && roleIdSet.has(r.roleId)
  );
  const needsMerchantBind = pickedMerchantRoles.length > 0 || pickedPlatformReplenisher;
  if (
    pickedPlatformReplenisher &&
    pickedMerchantRoles.some((r) => r.roleKey === 'merchant_replenisher')
  ) {
    return ElMessage.warning(
      '平台补货员与商户补货员一般只选其一：平台自营人选「平台补货员」，加盟商户人选「商户补货员」；二者共用小程序，靠商户范围区分'
    );
  }
  saving.value = true;
  try {
    if (f.userId) {
      await api.request(AdminEndpoints.rbacOperator(f.userId), 'PUT', {
        name: f.name.trim(),
        ...(phoneTrimmed
          ? {
              phoneNumber: phoneTrimmed,
              phoneSmsCode: f.phoneSmsCode.trim(),
              currentPassword: f.currentPassword
            }
          : {}),
        status: f.status,
        deptIds: f.deptIds,
        primaryDeptId: f.primaryDeptId
      });
      ElMessage.success('已更新');
      formDlg.value = false;
      await crud.load();
    } else {
      const created = await api.request<{
        operator: { userId: number };
        tempPassword: string;
        smsDispatched?: boolean | null;
      }>(AdminEndpoints.rbacOperators, 'POST', {
        name: f.name.trim(),
        phoneNumber: f.phoneNumber.trim(),
        status: f.status,
        roleIds: f.roleIds,
        deptIds: f.deptIds,
        primaryDeptId: f.primaryDeptId
      });
      formDlg.value = false;
      await crud.load();
      const newUserId = created?.operator?.userId;
      // 一次性展示随机临时密码（服务端只存哈希；首次登录须改密），并如实报短信是否已派发
      await ElMessageBox.alert(
        `临时密码：${created?.tempPassword || '（生成失败，请改用重置密码）'}\n` +
          `${tempPasswordSmsText(created?.smsDispatched)}；首次登录须修改密码。`,
        '账号已创建',
        { type: 'success', confirmButtonText: '我已记录' }
      ).catch(() => {});
      if (needsMerchantBind && newUserId) {
        ElMessage.info('补货相关角色须绑定商户范围后才能登录补货小程序');
        const row = crud.items.find((o) => o.userId === newUserId);
        if (row) await openMerchants(row);
      }
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function onDisable(row: OperatorRow) {
  try {
    await ElMessageBox.confirm(`确认停用账号「${row.name || row.phoneNumber}」？`, '停用账号', {
      type: 'warning'
    });
    await api.request(AdminEndpoints.rbacOperator(row.userId), 'DELETE');
    ElMessage.success('已停用');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '停用失败'));
  }
}

async function onEnable(row: OperatorRow) {
  try {
    await ElMessageBox.confirm(`确认启用账号「${row.name || row.phoneNumber}」？`, '启用账号', {
      type: 'info'
    });
    await api.request(AdminEndpoints.rbacOperator(row.userId), 'PUT', {
      name: row.name || '未命名',
      status: 'ACTIVE',
      deptIds: row.deptIds || [],
      primaryDeptId: row.primaryDeptId ?? null
    });
    ElMessage.success('已启用');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '启用失败'));
  }
}

function openRoles(row: OperatorRow) {
  if (rolesLoadState.value === 'failed') void loadRoles();
  currentUserId.value = row.userId;
  roleIds.value = [...(row.roleIds || [])];
  roleDlg.value = true;
}

async function saveRoles() {
  if (currentUserId.value == null) return;
  if (!auth.hasPerm('ops:rbac:assign:role')) {
    return ElMessage.warning('当前账号无分配角色的权限');
  }
  // fail-closed：角色列表未就绪时勾选不可见，保存等于盲改该账号角色
  if (rolesLoadState.value !== 'ready') {
    return ElMessage.warning('角色列表尚未加载完成或加载失败，请重新加载后再保存');
  }
  const selected = new Set(roleIds.value);
  if (!canAssignAdminRole.value) {
    for (const r of assignAdminRoles.value) {
      selected.delete(r.roleId);
    }
  }
  const hasMerchantReplenisher = assignMerchantRoles.value.some(
    (r) => r.roleKey === 'merchant_replenisher' && selected.has(r.roleId)
  );
  const hasOpsReplenisher = assignOpsRoles.value.some(
    (r) => r.roleKey === 'replenisher' && selected.has(r.roleId)
  );
  if (hasMerchantReplenisher && hasOpsReplenisher) {
    return ElMessage.warning(
      '平台补货员与商户补货员一般只选其一：共用小程序，靠商户范围区分自营/加盟任务'
    );
  }
  if (canAssignAdminRole.value && assignAdminRoles.value.some((r) => selected.has(r.roleId))) {
    try {
      await ElMessageBox.confirm('将授予「超级管理员」全部权限，确认继续？', '授予超级管理员', {
        type: 'warning'
      });
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.rbacUserRoles(currentUserId.value), 'PUT', [...selected]);
    ElMessage.success('角色已更新');
    roleDlg.value = false;
    const tasks: Promise<unknown>[] = [crud.load()];
    if (String(currentUserId.value) === String(auth.userId)) {
      tasks.push(auth.refreshPermissions());
    }
    await Promise.all(tasks);
    if (assignMerchantRoles.value.some((r) => selected.has(r.roleId)) || hasOpsReplenisher) {
      const row = crud.items.find((o) => o.userId === currentUserId.value);
      if (row && !(row.merchantIds || []).length) {
        ElMessage.info('补货相关角色须绑定「商户范围」后才能登录补货小程序');
        await openMerchants(row);
      }
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function openMerchants(row: OperatorRow) {
  const seq = loadSeq.begin('openMerchants');
  scopeTarget.value = row;
  currentUserId.value = row.userId;
  merchantIds.value = [];
  merchantScopeOriginal.value = [];
  // 上次搜索残留的关键字先清掉；有残留或目录未加载时按无关键字口径重新拉第一页
  const needCatalogLoad = !!merchantSearch.value || !merchants.value.length;
  merchantSearch.value = '';
  merchantCatalogTotal.value = null;
  merchantDlg.value = true;
  merchantScopeLoading.value = true;
  merchantScopeState.value = 'loading';
  merchantScopeError.value = '';
  try {
    if (needCatalogLoad && !(await loadMerchants())) {
      throw new Error('商户目录加载失败');
    }
    if (!loadSeq.isCurrent(seq, 'openMerchants')) return;
    const data = await api.request<{ merchantIds: string[] }>(
      AdminEndpoints.rbacUserMerchants(row.userId),
      'GET'
    );
    if (!loadSeq.isCurrent(seq, 'openMerchants')) return;
    merchantIds.value = [...(data.merchantIds || [])];
    merchantScopeOriginal.value = [...merchantIds.value];
    merchantScopeState.value = 'ready';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'openMerchants')) return;
    merchantScopeState.value = 'failed';
    merchantScopeError.value = e instanceof Error ? e.message : '加载商户范围失败';
    ElMessage.error(merchantScopeError.value);
  } finally {
    if (loadSeq.isCurrent(seq, 'openMerchants')) merchantScopeLoading.value = false;
  }
}

async function saveMerchants() {
  if (currentUserId.value == null) return;
  // fail-closed：范围未加载成功时 merchantIds=[]，保存即清空（二次确认也救不回误判）
  if (merchantScopeState.value !== 'ready' || merchantScopeLoading.value) {
    return ElMessage.warning('商户范围尚未加载完成或加载失败，请重新加载后再保存');
  }
  // 授予范围不设摩擦，收窄/清空必须二次确认：一个 PUT 就能关掉整个门户，
  // 而「移除本账号绑定」不会回收其名下已建成员的绑定（实测孤儿授权仍在）。
  const before = merchantScopeOriginal.value;
  const after = merchantIds.value;
  const removed = before.filter((id) => !after.includes(id));
  if (removed.length > 0 || (before.length > 0 && after.length === 0)) {
    const tip =
      after.length === 0
        ? `将清空该账号的商户范围（现 ${before.length} 家）。清空后该账号登录商户门户会被拒（403「账号未绑定任何商户」），确认继续？`
        : `将移除 ${removed.length} 家商户：该账号立即看不到这些商户的数据，其名下已建成员的商户范围不会自动收回（可到「商户与分账 → 商户列表 → 已授权账号」按商户反查后逐条回收）。确认继续？`;
    try {
      await ElMessageBox.confirm(tip, '收窄商户范围', { type: 'warning' });
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(
      AdminEndpoints.rbacUserMerchants(currentUserId.value),
      'PUT',
      merchantIds.value
    );
    ElMessage.success('商户范围已更新');
    merchantDlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function openDevices(row: OperatorRow) {
  const seq = loadSeq.begin('openDevices');
  scopeTarget.value = row;
  currentUserId.value = row.userId;
  deviceScopeMode.value = 'ALL';
  deviceIds.value = [];
  routeCodes.value = [];
  deviceScopeCandidates.value = null;
  deviceDlg.value = true;
  deviceScopeLoading.value = true;
  deviceScopeState.value = 'loading';
  deviceScopeError.value = '';
  try {
    if (!auth.hasPerm('ops:device:list')) {
      // 无权限不是「全部货柜」：进 failed 态禁保存，此前保存会把范围放宽成 ALL
      allDevices.value = [];
      deviceScopeState.value = 'failed';
      deviceScopeError.value = '当前账号无设备列表权限，无法配置柜机范围';
      ElMessage.warning(deviceScopeError.value);
      return;
    }
    if (!allDevices.value.length) {
      type DeviceListItem = { deviceId: string; deviceName?: string; routeCode?: string };
      const list = await api.request<{ items?: DeviceListItem[] }>(
        AdminEndpoints.devicesOptions,
        'GET'
      );
      if (!loadSeq.isCurrent(seq, 'openDevices')) return;
      allDevices.value = (list.items || []).map((d) => ({
        deviceId: d.deviceId,
        deviceName: d.deviceName,
        routeCode: d.routeCode
      }));
    }
    const data = await api.request<{
      scopeMode: string;
      deviceIds: string[];
      routeCodes?: string[];
      allowedDeviceIds?: string[] | null;
    }>(AdminEndpoints.rbacUserDevices(row.userId), 'GET');
    if (!loadSeq.isCurrent(seq, 'openDevices')) return;
    let mode = data.scopeMode || 'ALL';
    if (mode === 'PARTIAL') mode = 'DEVICE_IDS';
    deviceScopeMode.value = mode;
    deviceIds.value = [...(data.deviceIds || [])];
    routeCodes.value = [...(data.routeCodes || [])];
    deviceScopeCandidates.value = data.allowedDeviceIds ? new Set(data.allowedDeviceIds) : null;
    deviceScopeState.value = 'ready';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'openDevices')) return;
    deviceScopeState.value = 'failed';
    deviceScopeError.value = e instanceof Error ? e.message : '加载货柜范围失败';
    ElMessage.error(deviceScopeError.value);
  } finally {
    if (loadSeq.isCurrent(seq, 'openDevices')) deviceScopeLoading.value = false;
  }
}

async function saveDevices() {
  if (currentUserId.value == null) return;
  // fail-closed：未加载成功时模式停在默认 ALL，保存即放宽该账号货柜范围
  if (deviceScopeState.value !== 'ready' || deviceScopeLoading.value) {
    return ElMessage.warning('货柜范围尚未加载完成或加载失败，请重新加载后再保存');
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.rbacUserDevices(currentUserId.value), 'PUT', {
      userId: currentUserId.value,
      scopeMode: deviceScopeMode.value,
      deviceIds: deviceScopeMode.value === 'DEVICE_IDS' ? deviceIds.value : [],
      routeCodes: deviceScopeMode.value === 'ROUTE' ? routeCodes.value : []
    });
    ElMessage.success('货柜范围已更新');
    deviceDlg.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function reload() {
  await Promise.all([loadRoles(), loadMerchants(), loadDepartments(), crud.load()]);
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () => [route.query.keyword, route.query.phone] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

watch(
  () => [...form.value.deptIds],
  (ids) => {
    if (form.value.primaryDeptId != null && !ids.includes(form.value.primaryDeptId)) {
      form.value.primaryDeptId = null;
    }
  }
);

onMounted(() => {
  applyRouteQuery();
  reload();
});
// 首次 activated 紧随 onMounted（reload 已拉过全部辅助数据），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reloadFromRouteQuery();
  // keep-alive 缓存页恢复时角色/部门/商户只在 onMounted 拉过一次：先去别处新增/停用后再切回本页（未刷新）
  // 时下拉仍是旧缓存 ⇒ 新增项选不到。恢复时无条件重拉（全量小接口，各自有 loadSeq 竞态防护）。
  void loadRoles();
  void loadDepartments();
  void loadMerchants();
});
</script>

<style scoped>
.form-tip {
  margin: 0;
  font-size: var(--admin-font-size-table, 13px);
  color: var(--el-text-color-secondary, #909399);
  line-height: 1.5;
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
.role-tag {
  margin: 0 var(--space-1) var(--space-1) 0;
}
.tag-cell {
  display: inline-flex;
  flex-wrap: wrap;
  justify-content: center;
  align-items: center;
  max-width: 100%;
  vertical-align: middle;
  line-height: 1.4;
}
.muted {
  color: var(--el-text-color-secondary);
}
.scope-alert {
  margin-bottom: var(--space-3);
}
.rule-help {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.merchant-group {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  max-height: 360px;
  overflow: auto;
}
.scope-dlg-body {
  min-height: 120px;
}
.role-hint {
  margin-bottom: var(--space-3);
}
.reset-pwd-tip {
  font-size: 13px;
  line-height: 1.7;
  color: var(--el-text-color-regular);
}
.account-form :deep(.el-input__wrapper),
.reset-pwd-form :deep(.el-input__wrapper) {
  background-color: var(--el-fill-color-blank);
}
.account-form :deep(.el-input__inner),
.reset-pwd-form :deep(.el-input__inner) {
  background-color: transparent !important;
  box-shadow: none !important;
  caret-color: var(--el-text-color-primary);
  transition: background-color 99999s ease-out;
}
.account-form :deep(.el-input__inner::placeholder),
.reset-pwd-form :deep(.el-input__inner::placeholder) {
  color: var(--el-text-color-placeholder);
  -webkit-text-fill-color: var(--el-text-color-placeholder);
  opacity: 1;
}
.account-form :deep(.el-input__inner:-webkit-autofill),
.account-form :deep(.el-input__inner:-webkit-autofill:hover),
.account-form :deep(.el-input__inner:-webkit-autofill:focus),
.account-form :deep(input.el-input__inner:-webkit-autofill),
.reset-pwd-form :deep(.el-input__inner:-webkit-autofill),
.reset-pwd-form :deep(.el-input__inner:-webkit-autofill:hover),
.reset-pwd-form :deep(.el-input__inner:-webkit-autofill:focus),
.reset-pwd-form :deep(input.el-input__inner:-webkit-autofill) {
  -webkit-text-fill-color: var(--el-text-color-primary) !important;
  caret-color: var(--el-text-color-primary);
  box-shadow: 0 0 0 1000px var(--el-fill-color-blank) inset !important;
  transition: background-color 99999s ease-out;
}
.role-group-title {
  margin: var(--space-3) 0 var(--space-1);
  font-size: var(--admin-font-size-table);
  font-weight: 600;
  color: var(--el-text-color-regular);
}
.role-group-title.danger {
  color: var(--el-color-danger);
}
/* 弹窗分组标题（基本信息 / 角色与组织）；组间距放在标题上，与商品建档弹窗同口径 */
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
/* 角色勾选改两列后，左右两列的组标题对齐（首列标题不再额外上间距） */
.role-cols .role-group-title:first-child {
  margin-top: var(--space-1);
}
/* G2-11 ⑪：商户范围对话框搜索条 + total 提示 */
.merchant-search-bar {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: var(--space-1) 0 var(--space-2);
}
.merchant-total-hint {
  font-size: var(--admin-font-size-sm);
}
.merchant-outside-title {
  margin: var(--space-3) 0 var(--space-1);
  font-size: var(--admin-font-size-table);
  font-weight: 600;
  color: var(--el-text-color-regular);
}
.assign-admin-role,
.role-checkbox {
  display: block;
  margin: var(--space-2) 0;
}
</style>
