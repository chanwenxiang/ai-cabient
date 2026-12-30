<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >商户与分账<HelpTip
                content="当前商户份额以「仅记账」入商户钱包；微信真实分账未启用时不调用微信分账接口。商户列表按服务端默认顺序，暂不支持按商户编号排序。"
                aria-label="商户与分账说明"
            /></span>
            <span class="hint">功能包关闭后对应小程序入口与 API 一并失效</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="tab === 'merchants' || (tab === 'splits' && canSplit)"
            v-hasPermi="['ops:merchant:export']"
            @click="onExport"
            >{{ exportButtonLabel }}</el-button
          >
          <!-- 刷新保留在页头：除重查当前 tab 列表外还需同步组织树全量数据 / 分账状态等共享数据；
               CrudTable 内建刷新只查列表，故两个表格均 :show-refresh="false" -->
          <el-button
            :icon="Refresh"
            :loading="
              crudMerchants.loading || crudSplits.loading || loadingMerchants || loadingStatus
            "
            @click="refresh"
          >
            刷新
          </el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" v-stable-tabs @tab-change="onTabChange">
      <el-tab-pane label="组织树" name="org">
        <div class="rule-help">
          <span>组织与抽成口径</span>
          <HelpTip
            content="上级商户可见全部下级货柜。组织树展示各级平台抽成；子商户按自身抽成比例结算，上级通过组织归属汇总经营数据（非自动再抽成）。"
            aria-label="组织与抽成口径"
          />
        </div>
        <div class="org-toolbar">
          <el-input
            v-model="orgTreeKeyword"
            clearable
            placeholder="商户名称 / 编号"
            data-testid="merchant-org-tree-keyword-filter"
            style="width: 280px"
          />
          <el-button v-if="canEdit" type="primary" @click="openOrgEdit()">新建商户</el-button>
          <el-button :icon="Refresh" :loading="loadingMerchants" @click="loadMerchants"
            >刷新</el-button
          >
        </div>
        <el-tree
          v-if="filteredMerchantTree.length || loadingMerchants || !merchantsHydrated"
          v-loading="loadingMerchants"
          :data="filteredMerchantTree"
          node-key="merchantId"
          default-expand-all
          :indent="20"
          :expand-on-click-node="false"
          :props="{ label: 'label', children: 'children' }"
          class="org-tree"
        >
          <template #default="{ data }">
            <div class="org-node">
              <div class="org-node__meta">
                <strong>{{ data.merchantName || data.merchantId }}</strong>
                <small
                  >{{ data.merchantId }} · 设备 {{ reportCountText(data.deviceCount) }} · 平台抽成
                  {{ bpsText(data.platformRateBps) }}</small
                >
                <small v-if="data.parentMerchantId" class="org-cascade"
                  >上级 {{ data.parentMerchantId }} · 级联保留 {{ cascadeKeepPct(data) }}</small
                >
              </div>
              <div class="org-node__actions">
                <el-button v-if="canEdit" link type="primary" @click.stop="openOrgEdit(data)"
                  >编辑</el-button
                >
                <el-button v-if="canEdit" link @click.stop="openAssignDevices(data)"
                  >挂载货柜</el-button
                >
              </div>
            </div>
          </template>
        </el-tree>
        <InlineNotice
          v-if="merchantsError && !loadingMerchants"
          type="error"
          :closable="false"
          show-icon
          :title="`商户组织加载失败：${merchantsError}`"
        />
        <el-empty
          v-else-if="merchantsHydrated && !loadingMerchants"
          :description="
            orgTreeKeyword.trim()
              ? `没有匹配「${orgTreeKeyword.trim()}」的商户组织`
              : '暂无商户组织'
          "
          :image-size="64"
        />
        <div v-else class="muted">组织树{{ UI_COPY.loading }}</div>
      </el-tab-pane>

      <el-tab-pane label="商户列表" name="merchants">
        <div class="rule-help">
          <span>功能包口径</span>
          <HelpTip
            content="功能包按商户独立控制（关闭父商户不会自动级联到子商户）；与角色权限同时生效。改价为包内细粒度写开关。"
            aria-label="功能包口径"
          />
        </div>
        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="crudMerchants.search()"
        >
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="merchantKeyword"
              clearable
              placeholder="商户编号 / 名称"
              @keyup.enter="crudMerchants.search()"
              @clear="crudMerchants.search()"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="crudMerchants.search()">查询</el-button>
            <el-button @click="resetMerchantFilters">重置</el-button>
          </el-form-item>
        </el-form>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="crudMerchants"
              pref-key="merchants"
              row-key="merchantId"
              selectable
              :show-refresh="false"
              :actions="merchantScopeActions"
              :action-width="200"
              :empty-text="
                merchantKeyword.trim() ? `没有匹配「${merchantKeyword.trim()}」的商户` : '暂无商户'
              "
              @action="onMerchantScopeAction"
            >
              <el-table-column
                prop="merchantId"
                label="商户编号"
                min-width="120"
                class-name="col-text"
              >
                <template #default="{ row }">
                  <span class="cell-id">{{ row.merchantId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="商户" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.merchantName || '无' }}</template>
              </el-table-column>
              <el-table-column
                label="抽成"
                width="96"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">{{ bpsText(row.platformRateBps) }}</template>
              </el-table-column>
              <el-table-column
                label="现场作业"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-switch
                    :model-value="row.packFieldEnabled !== false"
                    :disabled="!canEdit || togglingMerchantId === row.merchantId"
                    :aria-label="`${row.merchantName}功能包：现场作业`"
                    title="功能包：柜机 / 补货任务 / 待办；采购入库入口同补货任务权"
                    @change="(v: boolean) => toggleFlag(row, 'packField', v)"
                  />
                </template>
              </el-table-column>
              <el-table-column
                label="经营工具"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-switch
                    :model-value="row.packBizEnabled !== false"
                    :disabled="!canEdit || togglingMerchantId === row.merchantId"
                    :aria-label="`${row.merchantName}功能包：经营工具`"
                    title="功能包：订单钱包；点位定价 / 结算 / 争议 / 经营分析（小程序在「我的」）"
                    @change="(v: boolean) => toggleFlag(row, 'packBiz', v)"
                  />
                </template>
              </el-table-column>
              <el-table-column
                label="团队设置"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-switch
                    :model-value="row.packTeamEnabled !== false"
                    :disabled="!canEdit || togglingMerchantId === row.merchantId"
                    :aria-label="`${row.merchantName}功能包：团队与设置`"
                    title="功能包：商户设置 / 团队成员"
                    @change="(v: boolean) => toggleFlag(row, 'packTeam', v)"
                  />
                </template>
              </el-table-column>
              <el-table-column
                label="商户改价"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-switch
                    :model-value="row.allowMerchantPricingEdit"
                    :disabled="
                      !canEdit ||
                      row.packBizEnabled === false ||
                      togglingMerchantId === row.merchantId
                    "
                    :aria-label="`${row.merchantName}允许修改价格`"
                    :title="`${row.merchantName}：允许修改价格`"
                    @change="(v: boolean) => toggleFlag(row, 'pricing', v)"
                  />
                </template>
              </el-table-column>
              <el-table-column
                prop="deviceCount"
                label="设备数"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column
                label="商户状态"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" effect="plain">{{
                    displayLabel('merchant_status', row.status, '未知')
                  }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="联系人" min-width="100" class-name="col-text">
                <template #default="{ row }">
                  <span
                    class="cell-ellipsis"
                    :title="row.alertContactName || row.contactName || ''"
                    >{{ row.alertContactName || row.contactName || '暂无' }}</span
                  >
                </template>
              </el-table-column>
              <el-table-column
                label="电话"
                width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{
                  row.contactPhone || row.alertContactPhone || '暂无'
                }}</template>
              </el-table-column>
              <el-table-column label="备注" min-width="100" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-ellipsis" :title="row.remark || ''">{{
                    row.remark || '暂无'
                  }}</span>
                </template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="运营配置" name="ops-config">
        <div class="rule-help">
          <span>理货策略</span>
          <HelpTip
            content="组织级备货/理货策略，变更前请通知理货员。开启「盘点/补货拍照」后，盘点接口必须带 photoEvidenceUrl；「并发订单上限」>0 时开门建会话会拦截超限。"
            aria-label="理货策略口径"
          />
        </div>
        <el-form inline class="filter-bar">
          <el-form-item label="商户">
            <el-select
              v-model="opsConfigMerchantId"
              filterable
              placeholder="选择商户"
              style="width: 280px"
              @change="loadOpsConfig"
            >
              <el-option
                v-for="m in merchants"
                :key="m.merchantId"
                :label="`${m.merchantName} (${m.merchantId})`"
                :value="m.merchantId"
              />
            </el-select>
          </el-form-item>
        </el-form>
        <div v-loading="opsConfigLoading" style="min-height: 120px">
          <el-form
            v-if="opsConfig"
            label-width="auto"
            style="max-width: 640px"
            :disabled="!canEdit"
          >
            <el-form-item label="缺货阈值%">
              <el-input-number v-model="opsConfig.stockoutThresholdPct" :min="1" :max="100" />
              <HelpTip
                content="仅对有货道柜生效（按货道货量占容量的比例判缺货）；开门柜按每个商品的「低库存阈值」判缺货/低库存，不受此项影响。"
                aria-label="缺货阈值说明"
              />
            </el-form-item>
            <el-form-item label="使用备货单">
              <el-switch v-model="opsConfig.useStockingList" />
            </el-form-item>
            <el-form-item label="补货输入">
              <el-radio-group v-model="opsConfig.replenishInputType">
                <el-radio value="ADD_QTY">补充数量</el-radio>
                <el-radio value="AFTER_QTY">补后数量</el-radio>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="盘点拍照">
              <el-switch v-model="opsConfig.photoStocktake" />
            </el-form-item>
            <el-form-item label="补货拍照">
              <el-switch v-model="opsConfig.photoReplenish" />
            </el-form-item>
            <el-form-item label="进行中订单上限">
              <el-radio-group v-model="opsConfig.maxInflightOrders">
                <el-radio :value="0">0</el-radio>
                <el-radio :value="1">1</el-radio>
                <el-radio :value="2">2</el-radio>
              </el-radio-group>
            </el-form-item>
            <el-form-item>
              <el-button
                v-if="canEdit"
                type="primary"
                :loading="savingOpsConfig"
                @click="saveOpsConfig"
                >保存配置</el-button
              >
            </el-form-item>
          </el-form>
          <el-empty
            v-else-if="!opsConfigLoading && opsConfigMerchantId"
            description="暂无运营配置"
            :image-size="64"
          />
        </div>
        <el-divider content-position="left">商户侧推荐岗位</el-divider>
        <div v-if="hasPerm('ops:merchant:update')" class="org-toolbar">
          <el-button type="primary" size="small" @click="openRoleTplCreate">新增推荐岗位</el-button>
        </div>
        <InlineNotice
          v-if="roleTemplatesError"
          type="error"
          :closable="false"
          show-icon
          :title="`推荐岗位加载失败：${roleTemplatesError}`"
        />
        <el-table :data="roleTemplates" stripe border empty-text="暂无推荐岗位">
          <el-table-column
            prop="templateName"
            label="岗位"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="templateKey"
            label="编码"
            width="160"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{
              row.templateKey || row.templateCode || row.code || '暂无'
            }}</template>
          </el-table-column>
          <el-table-column
            prop="description"
            label="说明"
            min-width="200"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="关联角色"
            min-width="200"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ roleHintLabel(row.permissionHint) }}</template>
          </el-table-column>
          <el-table-column
            label="权限数"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              {{ countPermissionHints(row) }}
            </template>
          </el-table-column>
          <el-table-column
            v-if="hasPerm('ops:merchant:update')"
            label="操作"
            width="140"
            align="center"
            class-name="col-actions"
            label-class-name="col-actions"
            fixed="right"
          >
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click="openRoleTplEdit(row)"
                >编辑</el-button
              >
              <el-button link type="danger" size="small" @click="deleteRoleTpl(row)"
                >删除</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <el-dialog
          v-model="roleTplDialog"
          :title="roleTplForm.editing ? '编辑推荐岗位' : '新增推荐岗位'"
          width="560px"
          destroy-on-close
        >
          <el-form label-width="88px">
            <el-row :gutter="12">
              <el-col :span="12">
                <el-form-item label="岗位编码" required>
                  <el-input
                    v-model="roleTplForm.templateKey"
                    :disabled="roleTplForm.editing"
                    placeholder="如 store_manager"
                    maxlength="64"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="岗位名称" required>
                  <el-input
                    v-model="roleTplForm.templateName"
                    placeholder="如 店长"
                    maxlength="64"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <el-row :gutter="12">
              <el-col :span="16">
                <el-form-item label="说明">
                  <el-input
                    v-model="roleTplForm.description"
                    placeholder="岗位职责说明"
                    maxlength="255"
                  />
                </el-form-item>
              </el-col>
              <el-col :span="8">
                <el-form-item label="排序">
                  <el-input-number
                    v-model="roleTplForm.sortOrder"
                    :min="0"
                    :max="9999"
                    :controls="false"
                    style="width: 100%"
                  />
                </el-form-item>
              </el-col>
            </el-row>
            <el-form-item label="关联角色">
              <el-select
                v-model="roleTplForm.permissionHint"
                filterable
                allow-create
                default-first-option
                placeholder="选择关联的商户团队角色（将同步到商户小程序团队管理）"
                style="width: 100%"
              >
                <el-option
                  v-for="opt in ROLE_OPTIONS"
                  :key="opt.value"
                  :label="opt.label"
                  :value="opt.value"
                />
                <!-- 历史值兜底：V125 遗留的权限码串原值保留，只换成中文说明，避免回显裸英文 -->
                <el-option
                  v-if="legacyHintOption"
                  :key="legacyHintOption.value"
                  :label="legacyHintOption.label"
                  :value="legacyHintOption.value"
                />
              </el-select>
            </el-form-item>
          </el-form>
          <template #footer>
            <el-button @click="roleTplDialog = false">取消</el-button>
            <el-button type="primary" :loading="roleTplSaving" @click="saveRoleTpl">保存</el-button>
          </template>
        </el-dialog>
      </el-tab-pane>

      <el-tab-pane label="分账明细" name="splits">
        <InlineNotice
          v-if="!canSplit"
          class="status-banner"
          type="warning"
          :closable="false"
          show-icon
          title="当前账号无分账明细权限（ops:merchant:split），下方为空不代表没有分账"
        />
        <InlineNotice
          v-else-if="psStatusError"
          class="status-banner"
          type="error"
          :closable="false"
          show-icon
          :title="`真实分账状态加载失败（${psStatusError}），提交入口已暂停，请刷新重试`"
        />
        <el-alert
          v-if="psStatus"
          class="status-banner"
          :type="psStatus.apiReady ? 'success' : 'warning'"
          :closable="false"
          show-icon
        >
          <template #title>
            {{ psStatus.note }}
            <span class="status-meta">
              真实分账开关={{ psStatus.enabled ? '已开启' : '未开启' }} · 分账接口={{
                psStatus.apiReady ? '就绪' : '未就绪'
              }}
              · 微信支付配置={{ wechatConfigLabel(psStatus.wechatPayConfigured) }}
            </span>
          </template>
        </el-alert>
        <div class="rule-help">
          <span>仅记账 / 记账模式</span>
          <HelpTip
            content="「仅记账」表示商户份额已入商户钱包，不调用微信分账，可用「确认完结」移出待跟进。微信真实分账未启用时不要重复提交；须待服务商进件、商户接收方与交易号联调完成并由运维开启后，才走真实分账。"
            aria-label="仅记账 / 记账模式"
          />
        </div>

        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="onSplitFilterChange"
        >
          <el-form-item label="商户" class="filter-item-grow">
            <el-input
              v-model="splitMerchantKeyword"
              clearable
              placeholder="商户名称 / 编号"
              @keyup.enter="onSplitFilterChange"
              @clear="onSplitFilterChange"
            />
          </el-form-item>
          <el-form-item label="设备" class="filter-item-sm">
            <el-input
              v-model="splitDeviceId"
              clearable
              placeholder="设备ID"
              data-testid="split-device-filter"
              @keyup.enter="onSplitFilterChange"
              @clear="onSplitFilterChange"
            />
          </el-form-item>
          <el-form-item label="订单" class="filter-item-sm">
            <el-input
              v-model="splitKeyword"
              clearable
              placeholder="订单号"
              data-testid="split-keyword-filter"
              @keyup.enter="onSplitFilterChange"
              @clear="onSplitFilterChange"
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <el-select v-model="status" clearable placeholder="全部" @change="onSplitFilterChange">
              <!-- 工作台「分账异常」下钻口径：FAILED/WECHAT_FAILED/LEDGER_ONLY，须与计数同源 -->
              <el-option label="分账异常（失败/仅记账）" value="EXCEPTION" />
              <el-option
                v-for="item in dictOptions('split_status')"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" @click="onSplitFilterChange">查询</el-button>
            <el-button @click="resetSplitFilter">重置</el-button>
            <el-button
              v-if="canSplit && selectedLedgerCount > 0"
              type="success"
              :loading="acting"
              @click="batchConfirmLedger"
              >批量确认完结 ({{ selectedLedgerCount }})</el-button
            >
          </el-form-item>
        </el-form>

        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="crudSplits"
              pref-key="splits"
              row-key="splitId"
              selectable
              :show-refresh="false"
              :actions="showSplitActionColumn ? splitActions : undefined"
              :action-width="110"
              :empty-text="
                splitMerchantKeyword.trim() || splitDeviceId.trim() || splitKeyword.trim()
                  ? '没有匹配当前筛选的分账明细'
                  : '暂无分账明细'
              "
              @action="onSplitAction"
            >
              <el-table-column label="分账编号" min-width="150" class-name="col-text">
                <template #default="{ row }"
                  ><span class="cell-id">{{ displayBizNo(row.splitId) }}</span></template
                >
              </el-table-column>
              <el-table-column label="订单" min-width="130" class-name="col-text">
                <template #default="{ row }">
                  <button
                    v-if="row.orderId"
                    type="button"
                    class="link-cell mono"
                    @click="goOrder(row.orderId)"
                  >
                    {{ displayBizNo(row.orderId) }}
                  </button>
                  <span v-else class="muted">无</span>
                </template>
              </el-table-column>
              <el-table-column label="商户" min-width="140" class-name="col-text">
                <template #default="{ row }">
                  <div>{{ row.merchantName || '无' }}</div>
                  <small v-if="row.merchantId" class="muted">{{ row.merchantId }}</small>
                </template>
              </el-table-column>
              <el-table-column label="商户收入" width="110" align="center" class-name="col-money">
                <template #default="{ row }">{{ moneyText(row.merchantCents) }}</template>
              </el-table-column>
              <el-table-column label="平台抽成" width="110" align="center" class-name="col-money">
                <template #default="{ row }">{{ moneyText(row.platformCents) }}</template>
              </el-table-column>
              <el-table-column label="订单总额" width="110" align="center" class-name="col-money">
                <template #default="{ row }">{{ moneyText(row.grossCents) }}</template>
              </el-table-column>
              <el-table-column
                label="设备"
                min-width="100"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">{{ row.deviceId || '暂无' }}</template>
              </el-table-column>
              <el-table-column
                label="结算批次"
                min-width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{
                  row.settlementBatchNo ? displayBizNo(row.settlementBatchNo) : '暂无'
                }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" :type="splitTagType(row.status)">
                    {{ dictLabel('split_status', row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="失败原因" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.failureReason || '无' }}</template>
              </el-table-column>
              <el-table-column
                align="center"
                label="创建时间"
                width="150"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
                </template>
              </el-table-column>
              <el-table-column
                align="center"
                label="结算时间"
                width="150"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span v-if="row.settledAt" class="cell-datetime">{{
                    formatDateTime(row.settledAt)
                  }}</span>
                  <span v-else class="muted">暂无</span>
                </template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="submitDialog" title="提交微信分账" destroy-on-close>
      <p class="dialog-hint">
        分账 <code>{{ current?.splitId }}</code> · 订单 {{ current?.orderId }}。<br />
        余额支付须填微信交易号；微信支付可留空，由系统关联原支付单。
      </p>
      <el-form label-position="top">
        <el-form-item label="微信交易号">
          <el-input
            v-model="wxTransactionId"
            clearable
            placeholder="余额支付订单必填；微信支付订单可留空"
            maxlength="128"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="submitDialog = false">取消</el-button>
        <el-button type="primary" :loading="acting" @click="confirmSubmit">确认提交</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="orgDialog"
      :title="orgForm.editing ? '编辑商户组织' : '新建商户'"
      destroy-on-close
    >
      <p class="dialog-hint">
        上级商户可见全部下级货柜。平台抽成按百分比填写（如 10 表示 10%，填 0
        表示平台不抽成、不向微信发分账请求，商户份额整笔入可提现钱包）。非营业状态会拦截消费者开门购物（运维/补货开门不受影响）。
      </p>
      <el-form label-position="top">
        <el-form-item v-if="orgForm.editing" label="商户编号">
          <el-input v-model="orgForm.merchantId" disabled />
        </el-form-item>
        <el-form-item v-else label="商户编号">
          <el-input :model-value="'保存后由系统自动生成 12 位数字编号'" disabled />
        </el-form-item>
        <el-form-item label="名称" required>
          <el-input v-model="orgForm.merchantName" placeholder="组织 / 商户名称" />
        </el-form-item>
        <el-form-item label="状态" required>
          <el-select v-model="orgForm.status" style="width: 100%">
            <el-option
              v-for="item in dictOptions('merchant_status')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="联系电话">
          <el-input v-model="orgForm.contactPhone" placeholder="如 0755-88880001" maxlength="32" />
        </el-form-item>
        <el-form-item label="法人姓名（提现资质）">
          <el-input v-model="orgForm.legalPerson" placeholder="营业执照法人姓名" maxlength="64" />
        </el-form-item>
        <el-form-item label="营业执照照片（提现资质）">
          <div class="license-field">
            <el-upload
              :show-file-list="false"
              accept="image/jpeg,image/png,image/webp,image/gif,.jpg,.jpeg,.png,.webp,.gif"
              :http-request="onLicenseUpload"
              :disabled="licenseUploading"
            >
              <el-button :loading="licenseUploading" type="primary" plain>上传执照照片</el-button>
            </el-upload>
            <el-image
              v-if="orgForm.businessLicenseUrl"
              :src="orgForm.businessLicenseUrl"
              :preview-src-list="[orgForm.businessLicenseUrl]"
              fit="cover"
              class="license-thumb"
            />
          </div>
          <el-input
            v-model="orgForm.businessLicenseUrl"
            placeholder="上传后自动填入图片地址（也可手动粘贴）"
            maxlength="255"
            class="license-url-input"
          />
        </el-form-item>
        <el-form-item label="上级商户">
          <el-select
            v-model="orgForm.parentMerchantId"
            clearable
            filterable
            placeholder="无上级（根节点）"
            style="width: 100%"
          >
            <el-option
              v-for="m in parentOptions"
              :key="m.merchantId"
              :label="`${m.merchantName}（${m.merchantId}）`"
              :value="m.merchantId"
              :disabled="m.merchantId === orgForm.merchantId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="平台抽成（%，0=不抽成）">
          <el-input-number
            :model-value="bpsToPercentNumber(orgForm.platformRateBps)"
            :min="0"
            :max="100"
            :step="0.01"
            :precision="2"
            style="width: 100%"
            @update:model-value="
              (v: number | undefined) => (orgForm.platformRateBps = percentToBps(v))
            "
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="orgDialog = false">取消</el-button>
        <el-button type="primary" :loading="orgSaving" @click="saveOrg">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="assignDialog" title="挂载货柜到商户" class="dialog-wide" destroy-on-close>
      <div v-loading="assignDevicesLoading">
        <p class="dialog-hint">
          将设备归属到 <strong>{{ assignTarget?.merchantName || assignTarget?.merchantId }}</strong
          >。已投放他商户的柜会先解绑再绑定；返厂/退役柜不可挂载。换商户请在设备详情走「解绑 →
          绑定」。
        </p>
        <el-select
          v-model="assignDeviceIds"
          multiple
          filterable
          collapse-tags
          collapse-tags-tooltip
          placeholder="选择货柜"
          style="width: 100%"
          :disabled="assignDevicesLoading"
        >
          <el-option
            v-for="d in assignableDevices"
            :key="d.deviceId"
            :label="assignDeviceLabel(d)"
            :value="d.deviceId"
            :disabled="isLifecycleBlockedForAssign(d)"
          />
        </el-select>
        <el-empty
          v-if="!assignDevicesLoading && !allDevices.length"
          description="暂无可用货柜，请先在设备管理中创建设备"
          :image-size="64"
          style="margin-top: 12px"
        />
      </div>
      <template #footer>
        <el-button @click="assignDialog = false">取消</el-button>
        <el-button
          type="primary"
          :loading="assignSaving"
          :disabled="assignDevicesLoading || !allDevices.length"
          @click="saveAssignDevices"
          >保存归属</el-button
        >
      </template>
    </el-dialog>

    <!-- 商户治理：后端资质审核 + 退出四步清算此前无前端入口，运营无法审核资质/推进退出 -->
    <el-dialog
      v-model="governanceDlg"
      :title="`商户治理 · ${governanceMerchant?.merchantName || governanceMerchant?.merchantId || ''}`"
      class="dialog-wide"
      destroy-on-close
    >
      <div v-loading="governanceLoading">
        <div v-if="governanceError" class="muted">加载失败：{{ governanceError }}</div>
        <template v-else-if="governance">
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="资质状态">
              {{ qualificationLabel(governance.qualificationStatus) }}
              <span v-if="governance.qualificationRejectReason" class="muted">
                （驳回原因：{{ governance.qualificationRejectReason }}）
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="资质审核时间">
              {{
                governance.qualificationReviewedAt
                  ? formatDateTime(governance.qualificationReviewedAt)
                  : '未审核'
              }}
            </el-descriptions-item>
            <el-descriptions-item label="法人姓名">
              {{ governance.legalPerson || '未填写' }}
            </el-descriptions-item>
            <el-descriptions-item label="营业执照照片">
              <el-image
                v-if="governance.businessLicenseUrl"
                :src="governance.businessLicenseUrl"
                :preview-src-list="[governance.businessLicenseUrl]"
                fit="cover"
                class="license-thumb"
              />
              <span v-else class="muted">未上传（审核通过前须补齐）</span>
            </el-descriptions-item>
            <el-descriptions-item label="退出状态">
              {{ exitLabel(governance.exitStatus) }}
            </el-descriptions-item>
            <el-descriptions-item label="观察期截止">
              {{
                governance.exitObservationEndsAt
                  ? formatDateTime(governance.exitObservationEndsAt)
                  : '—'
              }}
            </el-descriptions-item>
            <el-descriptions-item label="钱包余额 / 冻结">
              {{ moneyText(governance.exitWalletBalanceCents) }} /
              {{ moneyText(governance.exitWalletFrozenCents) }}
            </el-descriptions-item>
            <el-descriptions-item label="押金 / 净额 / 欠款">
              {{ moneyText(governance.exitDepositBalanceCents) }} /
              {{ moneyText(governance.exitNetCents) }} /
              {{ moneyText(governance.exitDebtCents) }}
            </el-descriptions-item>
          </el-descriptions>
          <div v-if="canGovernanceEdit" class="governance-actions">
            <el-button
              type="primary"
              :loading="governanceActing"
              :disabled="
                governance.qualificationStatus === 'APPROVED' ||
                !governance.businessLicenseUrl ||
                !governance.legalPerson
              "
              @click="reviewQualification(true)"
            >
              资质通过
            </el-button>
            <el-button
              type="danger"
              plain
              :loading="governanceActing"
              :disabled="governance.qualificationStatus === 'REJECTED'"
              @click="reviewQualification(false)"
            >
              资质驳回
            </el-button>
            <el-button
              type="warning"
              plain
              :loading="governanceActing"
              :disabled="(governance.exitStatus || 'NONE') !== 'NONE'"
              @click="governanceExitStep('freeze', '冻结退出')"
            >
              退出①冻结
            </el-button>
            <el-button
              type="warning"
              plain
              :loading="governanceActing"
              :disabled="governance.exitStatus !== 'EXIT_FROZEN'"
              @click="governanceExitStep('observe', '进入观察期')"
            >
              退出②观察期
            </el-button>
            <el-button
              type="warning"
              plain
              :loading="governanceActing"
              :disabled="governance.exitStatus !== 'EXIT_OBSERVING'"
              @click="governanceExitStep('settle', '退出清算')"
            >
              退出③清算
            </el-button>
            <el-button
              type="danger"
              plain
              :loading="governanceActing"
              :disabled="governance.exitStatus !== 'EXIT_SETTLED'"
              @click="governanceExitStep('disable-team', '停用团队账号')"
            >
              退出④停用团队
            </el-button>
          </div>
          <p
            v-if="
              canGovernanceEdit &&
              governance.qualificationStatus !== 'APPROVED' &&
              (!governance.businessLicenseUrl || !governance.legalPerson)
            "
            class="muted"
          >
            资质资料不完整（缺{{ !governance.businessLicenseUrl ? '营业执照' : ''
            }}{{ !governance.businessLicenseUrl && !governance.legalPerson ? '、' : ''
            }}{{ !governance.legalPerson ? '法人姓名' : '' }}），补齐前不能审核通过。
          </p>
          <p v-if="!canGovernanceEdit" class="muted">
            无 ops:merchant:governance:edit 权限，仅可查看治理状态。
          </p>
        </template>
      </div>
      <template #footer>
        <el-button @click="governanceDlg = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- G2-11 ⑦：按商户反查授权账号（此前只有「账号 → 商户」单向读面，缩权/交接没有反查入口） -->
    <el-dialog
      v-model="scopeDlg"
      :title="`已授权账号 · ${scopeMerchant?.merchantName || scopeMerchant?.merchantId || ''}`"
      class="dialog-wide"
      destroy-on-close
    >
      <div class="rule-help">
        <span>授权回收口径</span>
        <HelpTip
          content="只能回收「直接绑定」；继承来的访问要改上级授权。商户范围按组织树实时级联：绑定父商户即覆盖其全部下级（含以后新增的下级）。因此某家商户的可见权可能来自上级绑定——本清单列出的是直接绑定到该商户的账号，要从根本上收回某人的访问，请回到「运营账号 → 商户范围」调整其父级授权。"
          aria-label="授权回收口径"
        />
      </div>
      <div v-loading="scopeLoading">
        <el-table
          :data="scopeUsers"
          size="small"
          :empty-text="scopeError ? `加载失败：${scopeError}` : '暂无直接授权账号'"
        >
          <el-table-column label="账号" min-width="160">
            <template #default="{ row }">
              <span>{{ row.name || '（账号已不存在）' }}</span>
              <span class="muted"> · {{ row.userId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="手机号" width="130">
            <template #default="{ row }">{{ row.phoneNumber || '—' }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag v-if="row.status" size="small" effect="plain">{{
                accountStatusLabel(row.status)
              }}</el-tag>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="授权人 / 时间" min-width="200">
            <template #default="{ row }">
              <span v-if="row.createdAt" class="cell-datetime">
                {{ row.createdByName || row.createdBy }} ·
                {{ formatDateTime(row.createdAt) }}
              </span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            v-if="canRevokeMerchantScope"
            label="操作"
            width="90"
            align="center"
            class-name="col-status"
            fixed="right"
          >
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                :loading="revokingUserId === row.userId"
                @click="revokeScopeUser(row)"
                >回收</el-button
              >
            </template>
          </el-table-column>
        </el-table>
      </div>
      <template #footer>
        <el-button @click="scopeDlg = false">关闭</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { bpsText, bpsToPercentNumber, centsToYuanFixed, percentToBps } from '@/utils/display';
import { reportCountText } from '@/utils/report-metrics';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleCheck, Refresh, RefreshRight, Setting, Upload, User } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox, type UploadRequestOptions } from 'element-plus';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { validateImageFile } from '@/utils/upload-validate';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useListCsv } from '@/composables/useListCsv';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import type {
  MerchantDto,
  PageResult,
  ProfitSharingStatus,
  RevenueSplit
} from '@aicabinet/shared-types';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { runFundReviewBatch } from '@/utils/money-ui-contracts';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

import InlineNotice from '@/components/InlineNotice.vue';
const route = useRoute();
const { router, goPath } = useNavAccess();
const auth = useAuthStore();
/** 模板里直接调 hasPerm(...)：Vue 只暴露 setup 顶层的绑定，不能直接写 auth.hasPerm */
const hasPerm = (perm: string) => auth.hasPerm(perm);
const canEdit = computed(() => auth.hasPerm('ops:merchant:edit'));
const canSplit = computed(() => auth.hasPerm('ops:merchant:split'));

const tab = ref('org');
const loadSeq = createLoadSeq();
const loadingMerchants = ref(false);
let loadingMerchantsInflight = 0;
const merchantsHydrated = ref(false);
const merchantsError = ref('');
const psStatusError = ref('');
const roleTemplatesError = ref('');
const scopeError = ref('');
const togglingMerchantId = ref('');
const loadingStatus = ref(false);
let loadingStatusInflight = 0;
const acting = ref(false);
const status = ref('');
const merchants = ref<MerchantDto[]>([]);
const merchantKeyword = ref('');
/** 组织树关键词：按商户名称/编号/上级编号过滤，保留命中节点的祖先链。 */
const orgTreeKeyword = ref('');
/** 分账明细按商户名称/编号筛选（支持从销售报表等深链带入，旧 merchantId 参数兼容） */
const splitMerchantKeyword = ref('');

function wechatConfigLabel(value?: string | null) {
  if (value === 'CONFIGURED') return '已配置';
  if (value === 'MOCK') return '联调模拟';
  if (value === 'MISSING') return '未配置';
  return '未知';
}
/** 工作台分账异常深链：tab=splits&status=EXCEPTION&deviceId&keyword=orderId，筛选框可见可清除 */
const splitDeviceId = ref('');
const splitKeyword = ref('');

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// 页面含多个 tab 且组织树全量数据并行初始化，列表首查须跟随当前激活 tab，
// 因此两个 crud 均 autoLoad:false，由 onMounted / onTabChange / refresh 显式触发。
const crudMerchants = useCrudTable<MerchantDto>({
  rowKey: (r) => r.merchantId,
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (merchantKeyword.value.trim()) q.set('q', merchantKeyword.value.trim());
    return api.request<PageResult<MerchantDto>>(AdminEndpoints.merchantsList(q), 'GET');
  },
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
  errorMessage: '商户列表加载失败'
});

const crudSplits = useCrudTable<RevenueSplit>({
  rowKey: (r) => r.splitId,
  autoLoad: false,
  fetchPage: async (params) => {
    // 无分账权限时与原 loadSplits 一致：不请求，直接给空页（由壳置 hydrated）
    if (!canSplit.value) return { items: [], total: 0 };
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (status.value) q.set('status', status.value);
    if (splitMerchantKeyword.value.trim())
      q.set('merchantKeyword', splitMerchantKeyword.value.trim());
    if (splitDeviceId.value.trim()) q.set('deviceId', splitDeviceId.value.trim());
    if (splitKeyword.value.trim()) q.set('keyword', splitKeyword.value.trim());
    return api.request<PageResult<RevenueSplit>>(AdminEndpoints.merchantsRevenueSplits(q), 'GET');
  },
  errorMessage: '分账明细加载失败'
});

// G2-11 ⑦：商户 → 已授权账号的反查抽屉。读面与「账号 → 商户」同权限双轨，
// 回收额外要 assign:merchant（与 PUT 商户范围同码）。
type MerchantScopeUserRow = {
  userId: number;
  phoneNumber?: string | null;
  name?: string | null;
  status?: string | null;
  createdBy?: number | null;
  createdByName?: string | null;
  createdAt?: string | null;
};

/** 授权账号状态中文映射 */
function accountStatusLabel(status?: string | null): string {
  const key = String(status || '').toUpperCase();
  const labels: Record<string, string> = {
    ACTIVE: '正常',
    ENABLED: '正常',
    DISABLED: '停用',
    INACTIVE: '停用',
    LOCKED: '已锁定'
  };
  return labels[key] || '未知状态';
}
type MerchantScopeUsers = {
  merchantId: string;
  merchantName?: string;
  users?: MerchantScopeUserRow[];
};
const canViewMerchantScope = computed(
  () => auth.hasPerm('ops:rbac:assign') || auth.hasPerm('ops:rbac:assign:device')
);
const canRevokeMerchantScope = computed(() => auth.hasPerm('ops:rbac:assign:merchant'));
const scopeDlg = ref(false);
const scopeMerchant = ref<MerchantDto | null>(null);
const scopeUsers = ref<MerchantScopeUserRow[]>([]);
const scopeLoading = ref(false);
const revokingUserId = ref<number | null>(null);

function merchantScopeActions(): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (canViewMerchantScope.value) {
    actions.push({
      key: 'scopeUsers',
      label: '已授权账号',
      icon: User,
      perm: ['ops:rbac:assign', 'ops:rbac:assign:device']
    });
  }
  // 商户治理读面权限与后端一致（merchant:list / onboard:list / governance:edit 任一）
  if (
    auth.hasPerm('ops:merchant:list') ||
    auth.hasPerm('ops:merchant:onboard:list') ||
    auth.hasPerm('ops:merchant:governance:edit')
  ) {
    actions.push({ key: 'governance', label: '治理', icon: Setting });
  }
  return actions;
}

function onMerchantScopeAction({ key, row }: { key: string; row: MerchantDto }) {
  if (key === 'scopeUsers') void openMerchantScope(row);
  if (key === 'governance') void openGovernance(row);
}

// ── 商户治理（资质审核 + 退出四步，后端此前无前端入口） ──
type GovernanceView = {
  merchantId: string;
  merchantStatus?: string;
  qualificationStatus?: string;
  qualificationReviewedAt?: string;
  qualificationRejectReason?: string;
  exitStatus?: string;
  exitObservationEndsAt?: string;
  exitWalletBalanceCents?: number | null;
  exitWalletFrozenCents?: number | null;
  exitDepositBalanceCents?: number | null;
  exitNetCents?: number | null;
  exitDebtCents?: number | null;
  legalPerson?: string | null;
  businessLicenseUrl?: string | null;
};
const canGovernanceEdit = computed(() => auth.hasPerm('ops:merchant:governance:edit'));
const governanceDlg = ref(false);
const governanceMerchant = ref<MerchantDto | null>(null);
const governance = ref<GovernanceView | null>(null);
const governanceLoading = ref(false);
const governanceActing = ref(false);
const governanceError = ref('');
let governanceSeq = 0;

function qualificationLabel(status?: string): string {
  const labels: Record<string, string> = {
    PENDING: '待审核',
    APPROVED: '已通过',
    REJECTED: '已驳回'
  };
  return labels[String(status || 'PENDING')] || status || '待审核';
}

function exitLabel(status?: string): string {
  const labels: Record<string, string> = {
    NONE: '未退出',
    EXIT_FROZEN: '已冻结',
    EXIT_OBSERVING: '观察期',
    EXIT_SETTLED: '已清算',
    EXIT_COMPLETED: '退出完成'
  };
  return labels[String(status || 'NONE')] || status || '未退出';
}

async function openGovernance(row: MerchantDto) {
  governanceMerchant.value = row;
  governance.value = null;
  governanceError.value = '';
  governanceDlg.value = true;
  await loadGovernance();
}

async function loadGovernance() {
  const merchant = governanceMerchant.value;
  if (!merchant) return;
  const seq = ++governanceSeq;
  governanceLoading.value = true;
  try {
    const data = await api.request<GovernanceView>(
      AdminEndpoints.merchantGovernance(merchant.merchantId),
      'GET'
    );
    // 竞态守卫：快速切换商户时慢响应不得把 A 商户治理状态盖到 B 商户弹窗
    if (seq !== governanceSeq || governanceMerchant.value?.merchantId !== merchant.merchantId) {
      return;
    }
    governance.value = data;
    governanceError.value = '';
  } catch (e) {
    if (seq !== governanceSeq) return;
    governanceError.value = errorMessage(e, '加载商户治理状态失败');
  } finally {
    if (seq === governanceSeq) governanceLoading.value = false;
  }
}

async function reviewQualification(approve: boolean) {
  const merchant = governanceMerchant.value;
  if (!merchant || governanceActing.value) return;
  if (approve && (!governance.value?.businessLicenseUrl || !governance.value?.legalPerson)) {
    ElMessage.warning('资质资料不完整（缺营业执照或法人姓名），补齐前不能审核通过');
    return;
  }
  // busy 必须在确认框前置位：确认框停留期间双击会开两个确认框、重复 POST
  governanceActing.value = true;
  let rejectReason = '';
  try {
    if (approve) {
      await ElMessageBox.confirm(
        `确认通过商户 ${merchant.merchantName || merchant.merchantId} 的资质审核？`,
        '资质审核',
        { type: 'warning', confirmButtonText: '确认通过', cancelButtonText: '取消' }
      );
    } else {
      const res = await ElMessageBox.prompt(
        '请填写资质驳回原因（商户可见口径以业务通知为准）：',
        '资质驳回',
        {
          type: 'warning',
          confirmButtonText: '确认驳回',
          cancelButtonText: '取消',
          inputPlaceholder: '驳回原因',
          inputValidator: (v: string) => (v?.trim() ? true : '驳回原因必填')
        }
      );
      rejectReason = res.value.trim();
    }
  } catch {
    governanceActing.value = false;
    return;
  }
  try {
    governance.value = await api.request<GovernanceView>(
      AdminEndpoints.merchantGovernanceQualificationReview(merchant.merchantId),
      'POST',
      approve ? { approve: true } : { approve: false, rejectReason }
    );
    ElMessage.success(approve ? '资质已通过' : '资质已驳回');
  } catch (e) {
    ElMessage.error(errorMessage(e, '资质审核失败'));
  } finally {
    governanceActing.value = false;
  }
}

async function governanceExitStep(
  step: 'freeze' | 'observe' | 'settle' | 'disable-team',
  label: string
) {
  const merchant = governanceMerchant.value;
  if (!merchant || governanceActing.value) return;
  governanceActing.value = true;
  try {
    await ElMessageBox.confirm(
      `确认对商户 ${merchant.merchantName || merchant.merchantId} 执行「${label}」？退出四步须按序推进，后端状态机校验，执行后不可回退到上一步。`,
      label,
      { type: 'warning', confirmButtonText: '确认执行', cancelButtonText: '取消' }
    );
  } catch {
    governanceActing.value = false;
    return;
  }
  try {
    governance.value = await api.request<GovernanceView>(
      AdminEndpoints.merchantGovernanceExit(merchant.merchantId, step),
      'POST'
    );
    ElMessage.success(`${label}已完成`);
    await crudMerchants.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, `${label}失败`));
  } finally {
    governanceActing.value = false;
  }
}

async function openMerchantScope(row: MerchantDto) {
  scopeMerchant.value = row;
  scopeUsers.value = [];
  scopeError.value = '';
  scopeDlg.value = true;
  await loadMerchantScopeUsers();
}

async function loadMerchantScopeUsers() {
  const merchant = scopeMerchant.value;
  if (!merchant) return;
  const seq = loadSeq.begin('merchantScopeUsers');
  scopeLoading.value = true;
  try {
    const data = await api.request<MerchantScopeUsers>(
      AdminEndpoints.rbacMerchantUsers(merchant.merchantId),
      'GET'
    );
    if (!loadSeq.isCurrent(seq, 'merchantScopeUsers')) return;
    scopeUsers.value = data.users || [];
    scopeError.value = '';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'merchantScopeUsers')) return;
    scopeUsers.value = [];
    scopeError.value = errorMessage(e, '加载授权账号失败');
    ElMessage.error(errorMessage(e, '加载授权账号失败'));
  } finally {
    if (loadSeq.isCurrent(seq, 'merchantScopeUsers')) scopeLoading.value = false;
  }
}

async function revokeScopeUser(row: MerchantScopeUserRow) {
  const merchant = scopeMerchant.value;
  if (!merchant || !canRevokeMerchantScope.value) return;
  try {
    await ElMessageBox.confirm(
      `回收「${row.name || row.userId}」对商户 ${merchant.merchantName || merchant.merchantId} 的直接授权？只摘掉这一条绑定，不影响该账号的其它商户；其下属账号的授权也不会自动回收。`,
      '回收商户授权',
      { type: 'warning', confirmButtonText: '回收' }
    );
  } catch {
    return;
  }
  revokingUserId.value = row.userId;
  try {
    await api.request(
      AdminEndpoints.rbacUserMerchantRevoke(row.userId, merchant.merchantId),
      'DELETE'
    );
    ElMessage.success('已回收该商户授权');
    await loadMerchantScopeUsers();
  } catch (e) {
    ElMessage.error(errorMessage(e, '回收失败'));
  } finally {
    revokingUserId.value = null;
  }
}

function resetMerchantFilters() {
  merchantKeyword.value = '';
  void crudMerchants.search();
}
const psStatus = ref<ProfitSharingStatus | null>(null);
const opsConfigMerchantId = ref('');
type MerchantOpsConfig = {
  stockingType?: string;
  stockoutThresholdPct?: number;
  tallyMode?: string;
  useStockingList?: boolean;
  replenishInputType?: string;
  photoStocktake?: boolean;
  photoReplenish?: boolean;
  maxInflightOrders?: number;
};
type MerchantRoleTemplate = {
  /** 后端岗位模板主键（编辑/删除用它定位），旧字段 templateCode/code 仅作兼容回显 */
  templateKey?: string;
  templateName?: string;
  templateCode?: string;
  code?: string;
  description?: string;
  permissionHint?: string;
  sortOrder?: number;
  permissions?: unknown[];
  permissionCount?: number;
};
type AssignDeviceRow = {
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  lifecycleStatus?: string;
};
const opsConfig = ref<MerchantOpsConfig | null>(null);
/** 当前表单属于哪个商户（R2-A7：保存前比对这个，防「表单 A / 下拉 B」写错商户） */
const opsConfigLoadedMerchantId = ref<string | null>(null);
const opsConfigLoading = ref(false);
const savingOpsConfig = ref(false);
const roleTemplates = ref<MerchantRoleTemplate[]>([]);
const roleTplDialog = ref(false);
const roleTplSaving = ref(false);
const roleTplForm = ref({
  editing: false,
  templateKey: '',
  templateName: '',
  description: '',
  permissionHint: '',
  sortOrder: 0
});

function countPermissionHints(row: MerchantRoleTemplate): number | string {
  const raw = String(row.permissionHint || '').trim();
  if (!raw) return 0;
  return raw
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean).length;
}

/**
 * 商户团队角色（与后端 MerchantTeamAdminService 固定的 5 个角色同源）。
 * 选项只显示中文名：值仍是角色键，但把 `补货员（merchant_replenisher）` 这种英文后缀去掉了，
 * 运营看的是岗位不是代码。
 */
const ROLE_OPTIONS = [
  { value: 'merchant', label: '商户管理员' },
  { value: 'merchant_store_manager', label: '店长' },
  { value: 'merchant_finance', label: '财务' },
  { value: 'merchant_replenisher', label: '补货员' },
  { value: 'merchant_staff', label: '店员' },
  { value: 'merchant_service', label: '客服' }
] as const;

const ROLE_LABELS: Record<string, string> = Object.fromEntries(
  ROLE_OPTIONS.map((o) => [o.value, o.label])
);

/**
 * 关联角色显示：角色键→中文名；V125 遗留的权限码串→「历史权限串 · N 项权限」。
 * 裸权限码原样回显（如 merchant:orders:list,merchant:disputes:list）正是这次要修的问题。
 */
function roleHintLabel(value?: string): string {
  const raw = String(value || '').trim();
  if (!raw) return '未关联';
  if (ROLE_LABELS[raw]) return ROLE_LABELS[raw];
  if (raw.includes(':')) {
    const n = raw
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean).length;
    return `历史权限串 · ${n} 项权限（建议改选角色）`;
  }
  return raw; // allow-create 自定义角色键：原样展示
}

/** 编辑历史数据时，把原值挂成一个选项，保证既不显示裸英文、也不会被误清空 */
const legacyHintOption = computed(() => {
  const raw = roleTplForm.value.permissionHint.trim();
  if (!raw || ROLE_LABELS[raw] || !raw.includes(':')) return null;
  return { value: raw, label: roleHintLabel(raw) };
});

function openRoleTplCreate() {
  roleTplForm.value = {
    editing: false,
    templateKey: '',
    templateName: '',
    description: '',
    permissionHint: '',
    sortOrder: roleTemplates.value.length * 10
  };
  roleTplDialog.value = true;
}

function openRoleTplEdit(row: MerchantRoleTemplate) {
  roleTplForm.value = {
    editing: true,
    templateKey: row.templateKey || '',
    templateName: row.templateName || '',
    description: row.description || '',
    permissionHint: row.permissionHint || '',
    sortOrder: Number(row.sortOrder ?? 0)
  };
  roleTplDialog.value = true;
}

async function saveRoleTpl() {
  const key = roleTplForm.value.templateKey.trim();
  const name = roleTplForm.value.templateName.trim();
  if (!key || !name) {
    ElMessage.warning('请填写岗位编码和岗位名称');
    return;
  }
  roleTplSaving.value = true;
  try {
    const payload = {
      templateKey: key,
      templateName: name,
      description: roleTplForm.value.description.trim(),
      permissionHint: roleTplForm.value.permissionHint.trim(),
      sortOrder: Number(roleTplForm.value.sortOrder ?? 0)
    };
    if (roleTplForm.value.editing) {
      await api.request(AdminEndpoints.merchantRoleTemplate(key), 'PUT', payload);
      ElMessage.success('推荐岗位已更新');
    } else {
      await api.request(AdminEndpoints.merchantRoleTemplates, 'POST', payload);
      ElMessage.success('推荐岗位已新增');
    }
    roleTplDialog.value = false;
    await loadRoleTemplates();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    roleTplSaving.value = false;
  }
}

async function deleteRoleTpl(row: MerchantRoleTemplate) {
  const key = row.templateKey;
  if (!key) return;
  try {
    await ElMessageBox.confirm(`确认删除推荐岗位「${row.templateName || key}」？`, '删除确认', {
      type: 'warning'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.merchantRoleTemplate(key), 'DELETE');
    ElMessage.success('已删除');
    await loadRoleTemplates();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

const submitDialog = ref(false);
const wxTransactionId = ref('');
const current = ref<RevenueSplit | null>(null);

const orgDialog = ref(false);
const orgSaving = ref(false);
const orgForm = ref({
  editing: false,
  merchantId: '',
  merchantName: '',
  contactPhone: '',
  // MA-165：提现资质两字段（WithdrawEligibilityService 校验要求非空，此前无编辑入口）
  legalPerson: '',
  businessLicenseUrl: '',
  // 列表已脱敏：receiverId 只能来自详情接口，保存时原样带回，避免被掩码/空值覆盖。
  wechatReceiverId: '' as string | null,
  parentMerchantId: '' as string | null,
  // 2026-10-17 拍板「平台分账先不收」：新建商户默认 0=平台不抽成，要抽成由运营显式填
  platformRateBps: 0,
  status: 'ACTIVE',
  // 编辑保存时原样带回，避免拿列表行（可能已过期/未加载）覆盖功能包与备注
  remark: '' as string | null,
  allowMerchantPricingEdit: false,
  packFieldEnabled: true,
  packBizEnabled: true,
  packTeamEnabled: true
});
const licenseUploading = ref(false);

/** MA-404：执照照片上传——成功后回填 businessLicenseUrl（替代手贴 URL 文本框）。 */
async function onLicenseUpload(options: UploadRequestOptions) {
  const file = options.file as File;
  if (!file) return;
  const check = validateImageFile(file);
  if (!check.ok) {
    ElMessage.warning(check.message);
    options.onError?.(new Error(check.message) as never);
    return;
  }
  licenseUploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const formData = new FormData();
    formData.append('file', file);
    const res = await authFetch(`${base}${AdminEndpoints.merchantsLicenseUpload}`, {
      method: 'POST',
      body: formData
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const uploaded = json.data as { url?: string };
    if (!uploaded?.url) throw new Error('上传返回缺少图片地址');
    orgForm.value.businessLicenseUrl = uploaded.url;
    ElMessage.success('执照照片已上传');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '上传失败');
  } finally {
    licenseUploading.value = false;
  }
}
const assignDialog = ref(false);
const assignSaving = ref(false);
const assignDevicesLoading = ref(false);
const assignTarget = ref<MerchantDto | null>(null);
const assignDeviceIds = ref<string[]>([]);
const allDevices = ref<
  Array<{
    deviceId: string;
    deviceName?: string;
    merchantId?: string;
    lifecycleStatus?: string;
  }>
>([]);

const assignableDevices = computed(() => allDevices.value);

function normalizeAssignLifecycle(status?: string) {
  const s = String(status || 'DEPLOYED')
    .trim()
    .toUpperCase();
  return s || 'DEPLOYED';
}

function isLifecycleBlockedForAssign(d: { lifecycleStatus?: string }) {
  const s = normalizeAssignLifecycle(d.lifecycleStatus);
  return s === 'RETURNING' || s === 'RETIRED';
}

function assignDeviceLabel(d: {
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  lifecycleStatus?: string;
}) {
  const life = displayLabel('device_lifecycle', normalizeAssignLifecycle(d.lifecycleStatus), '');
  const merchant = d.merchantId ? ` · 当前 ${d.merchantId}` : '';
  const blocked = isLifecycleBlockedForAssign(d) ? ' · 不可挂载' : '';
  return `${d.deviceName || d.deviceId}${merchant}${life ? ` · ${life}` : ''}${blocked}`;
}

async function postDeviceLifecycle(deviceId: string, action: string, merchantId?: string) {
  return api.request(AdminEndpoints.deviceLifecycle(deviceId), 'POST', {
    action,
    merchantId,
    remark: action === 'UNBIND' ? '商户页卸载货柜' : '商户页挂载货柜'
  });
}

type OrgNode = MerchantDto & { label: string; children: OrgNode[] };

const merchantTree = computed(() => {
  const map = new Map<string, OrgNode>();
  for (const m of merchants.value) {
    map.set(m.merchantId, {
      ...m,
      label: m.merchantName || m.merchantId,
      children: []
    });
  }
  const roots: OrgNode[] = [];
  for (const node of map.values()) {
    const parentId = node.parentMerchantId || '';
    if (parentId && map.has(parentId) && parentId !== node.merchantId) {
      map.get(parentId)!.children.push(node);
    } else {
      roots.push(node);
    }
  }
  const sortRec = (nodes: OrgNode[]) => {
    nodes.sort((a, b) =>
      String(a.merchantName || a.merchantId).localeCompare(
        String(b.merchantName || b.merchantId),
        'zh'
      )
    );
    nodes.forEach((n) => n.children.length && sortRec(n.children));
  };
  sortRec(roots);
  // 成环/父级缺失的节点若只挂在环上会整棵消失：未被根遍历到的节点补作根展示，运营才能看见并改上级。
  const seen = new Set<string>();
  const walk = (nodes: OrgNode[]) =>
    nodes.forEach((n) => {
      if (seen.has(n.merchantId)) return;
      seen.add(n.merchantId);
      walk(n.children);
    });
  walk(roots);
  for (const node of map.values()) {
    if (!seen.has(node.merchantId)) {
      roots.push({ ...node, children: [] });
      seen.add(node.merchantId);
    }
  }
  return roots;
});

const filteredMerchantTree = computed<OrgNode[]>(() => {
  const kw = orgTreeKeyword.value.trim().toLowerCase();
  if (!kw) return merchantTree.value;
  const walk = (nodes: OrgNode[]): OrgNode[] => {
    const out: OrgNode[] = [];
    for (const node of nodes) {
      const children = walk(node.children || []);
      const selfHit =
        String(node.merchantName || '')
          .toLowerCase()
          .includes(kw) ||
        String(node.merchantId || '')
          .toLowerCase()
          .includes(kw) ||
        String(node.parentMerchantId || '')
          .toLowerCase()
          .includes(kw);
      if (selfHit || children.length) out.push({ ...node, children });
    }
    return out;
  };
  return walk(merchantTree.value);
});

/** 子商户相对平台：商户侧保留比例 = 100% - 本级平台抽成 */
function cascadeKeepPct(node: { platformRateBps?: number | null }) {
  // 抽成缺失 ⇒ 保留比例未知，不按抽成 0 报 100.0%
  if (node.platformRateBps == null || !Number.isFinite(Number(node.platformRateBps))) {
    return '未统计';
  }
  return bpsText(10000 - Number(node.platformRateBps));
}

const parentOptions = computed(() => {
  const selfId = orgForm.value.merchantId;
  if (!orgForm.value.editing || !selfId) return merchants.value;
  const excluded = new Set<string>([selfId]);
  let grew = true;
  while (grew) {
    grew = false;
    for (const m of merchants.value) {
      if (m.parentMerchantId && excluded.has(m.parentMerchantId) && !excluded.has(m.merchantId)) {
        excluded.add(m.merchantId);
        grew = true;
      }
    }
  }
  return merchants.value.filter((m) => !excluded.has(m.merchantId));
});

const selectedLedgerCount = computed(() => {
  if (!crudSplits.hasSelection) return 0;
  return crudSplits.pickSelected(crudSplits.items).filter((r) => r.status === 'LEDGER_ONLY').length;
});

const exportButtonLabel = computed(() =>
  tab.value === 'splits' ? crudSplits.exportButtonLabel : crudMerchants.exportButtonLabel
);

// 双路线导出（页头按钮按 tab 切换数据源）：保留 useListCsv，数据源换成 crud 控制器
const { onExport: exportMerchants } = useListCsv({
  filePrefix: '商户',
  headers: [
    '商户编号',
    '名称',
    '抽成',
    '状态',
    '上级商户',
    '现场作业',
    '经营工具',
    '团队设置',
    '商户改价',
    '设备数'
  ],
  toRows: () => {
    const source = tab.value === 'merchants' ? crudMerchants.displayItems : merchants.value;
    return crudMerchants
      .pickSelected(source)
      .map((row) => [
        row.merchantId,
        row.merchantName,
        row.platformRateBps == null ? '' : bpsText(row.platformRateBps),
        displayLabel('merchant_status', row.status, '未知'),
        row.parentMerchantId || '',
        row.packFieldEnabled === false ? '否' : '是',
        row.packBizEnabled === false ? '否' : '是',
        row.packTeamEnabled === false ? '否' : '是',
        row.allowMerchantPricingEdit ? '是' : '否',
        row.deviceCount ?? ''
      ]);
  },
  // 🔴 不传 scope 时「只导当前页」被静默当成全量（服务端还有更多页）
  scope: () => ({
    total: tab.value === 'merchants' ? crudMerchants.total : merchants.value.length,
    selected: crudMerchants.hasSelection
  })
});

const { onExport: exportSplits } = useListCsv({
  filePrefix: '分账明细',
  headers: [
    '分账编号',
    '订单',
    '商户编号',
    '商户',
    '设备',
    '订单总额',
    '平台抽成',
    '商户收入',
    '结算批次',
    '状态',
    '失败原因',
    '创建时间',
    '结算时间'
  ],
  toRows: () =>
    crudSplits.pickSelected(crudSplits.items).map((row) => [
      row.splitId,
      row.orderId,
      row.merchantId || '',
      row.merchantName || '',
      row.deviceId || '',
      // R11-A-N3：导出列禁带 ¥（A27 口径），保 Excel 可求和
      money(row.grossCents),
      money(row.platformCents),
      money(row.merchantCents),
      row.settlementBatchNo || '',
      dictLabel('split_status', row.status),
      row.failureReason || '无',
      row.createdAt ? formatDateTime(row.createdAt) : '',
      row.settledAt ? formatDateTime(row.settledAt) : ''
    ]),
  // 🔴 同上：分账明细是服务端分页，导出只含当前页时必须让运营知道
  scope: () => ({ total: crudSplits.total, selected: crudSplits.hasSelection })
});

function money(cents?: number | null) {
  return cents == null || !Number.isFinite(Number(cents)) ? '' : centsToYuanFixed(cents);
}

function moneyText(cents?: number | null) {
  const v = money(cents);
  return v === '' ? '未统计' : `¥${v}`;
}

function onExport() {
  if (tab.value === 'splits') exportSplits();
  else exportMerchants();
}

function goOrder(orderId?: string) {
  const id = String(orderId || '').trim();
  if (id) goPath('/orders', { orderId: id });
  // 无关联订单时明说，勿裸跳订单全量列表冒充定位到当前分账
  else ElMessage.warning('该分账无关联订单');
}

function splitTagType(s: string) {
  if (s === 'SETTLED' || s === 'SUCCESS' || s === 'WECHAT_FINISHED') return 'success';
  if (s === 'WECHAT_FAILED' || s === 'FAILED') return 'danger';
  if (s === 'WECHAT_SUBMITTED') return 'warning';
  if (s === 'LEDGER_ONLY') return 'info';
  return 'info';
}

function splitActions(row: RevenueSplit): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (row.status === 'LEDGER_ONLY') {
    actions.push({ key: 'confirmLedger', label: '确认完结', icon: CircleCheck, type: 'success' });
  }
  // 真实分账未就绪/状态未知时不给提交入口：点了只会 409，还误导运营以为能走微信分账。
  if (psStatus.value?.apiReady && ['ACCRUED', 'WECHAT_FAILED'].includes(row.status)) {
    actions.push({ key: 'submit', label: '提交', icon: Upload, type: 'primary' });
  }
  if (
    psStatus.value?.apiReady &&
    (row.status === 'WECHAT_SUBMITTED' || row.status === 'WECHAT_FAILED')
  ) {
    actions.push({ key: 'refresh', label: '刷新', icon: RefreshRight, type: 'success' });
  }
  return actions;
}

// 整列显隐沿用原判定（canSplit + 当页存在可操作行）；无操作行时传 undefined 让壳不渲染操作列
const showSplitActionColumn = computed(
  () => canSplit.value && crudSplits.items.some((row) => splitActions(row).length > 0)
);

function syncRouteQuery() {
  const query: Record<string, string> = { tab: tab.value };
  if (tab.value === 'merchants' && merchantKeyword.value.trim()) {
    query.q = merchantKeyword.value.trim();
  }
  if (tab.value === 'splits' && status.value) query.status = status.value;
  if (tab.value === 'splits' && splitMerchantKeyword.value.trim()) {
    query.merchantKeyword = splitMerchantKeyword.value.trim();
  }
  if (tab.value === 'splits' && splitDeviceId.value.trim()) {
    query.deviceId = splitDeviceId.value.trim();
  }
  if (tab.value === 'splits' && splitKeyword.value.trim()) {
    query.keyword = splitKeyword.value.trim();
  }
  router.replace({ query });
}

async function fetchAllMerchants(): Promise<MerchantDto[]> {
  // 后端单页上限 100：旧 pageSize=500 首批只回 100 条即被「batch<pageSize」判完，>100 家商户组织树静默截断。
  const pageSize = 100;
  const all: MerchantDto[] = [];
  let apiPage = 0;
  let serverTotal = Number.POSITIVE_INFINITY;
  while (all.length < serverTotal) {
    const q = new URLSearchParams({ page: String(apiPage), size: String(pageSize) });
    const data = await api.request<PageResult<MerchantDto>>(AdminEndpoints.merchantsList(q), 'GET');
    const batch = data.items || [];
    serverTotal = data.total ?? batch.length;
    all.push(...batch);
    if (!batch.length || batch.length < pageSize) break;
    apiPage += 1;
    if (apiPage > 1000) break; // 防服务端 total 异常时无限翻页
  }
  return sortByPrimaryKey(all, 'merchantId');
}

async function loadMerchants() {
  const seq = loadSeq.begin('loadMerchants');
  loadingMerchants.value = true;
  loadingMerchantsInflight += 1;
  try {
    const rows = await fetchAllMerchants();
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadMerchants')) return;
    merchants.value = rows;
    merchantsError.value = '';
    crudMerchants.clearSelection();
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadMerchants')) return;
    merchantsError.value = e instanceof Error ? e.message : '商户加载失败';
    ElMessage.error(merchantsError.value);
  } finally {
    loadingMerchantsInflight = Math.max(0, loadingMerchantsInflight - 1);
    if (loadingMerchantsInflight === 0) loadingMerchants.value = false;
    if (loadSeq.isCurrent(seq, 'loadMerchants')) merchantsHydrated.value = true;
  }
}

async function loadStatus() {
  const seq = loadSeq.begin('loadStatus');
  if (!canSplit.value) return;
  loadingStatus.value = true;
  loadingStatusInflight += 1;
  try {
    const status = await api.request<ProfitSharingStatus>(
      AdminEndpoints.merchantsProfitSharingStatus,
      'GET'
    );
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadStatus')) return;
    psStatus.value = status;
    psStatusError.value = '';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadStatus')) return;
    psStatus.value = null;
    psStatusError.value = e instanceof Error ? e.message : '状态接口异常';
  } finally {
    loadingStatusInflight = Math.max(0, loadingStatusInflight - 1);
    if (loadingStatusInflight === 0) loadingStatus.value = false;
  }
}

function onSplitFilterChange() {
  syncRouteQuery();
  void crudSplits.search();
}

function resetSplitFilter() {
  status.value = '';
  splitMerchantKeyword.value = '';
  splitDeviceId.value = '';
  splitKeyword.value = '';
  syncRouteQuery();
  void crudSplits.search();
}

function onTabChange(name: string | number) {
  const next = String(name);
  tab.value = next;
  syncRouteQuery();
  if (next === 'merchants') {
    void crudMerchants.load();
  }
  if (next === 'splits') {
    if (!crudSplits.hydrated) void crudSplits.load();
    if (!psStatus.value) loadStatus();
  }
  if (next === 'ops-config') {
    loadRoleTemplates();
    if (!opsConfigMerchantId.value && merchants.value.length) {
      opsConfigMerchantId.value = merchants.value[0].merchantId;
      loadOpsConfig();
    }
  }
}

async function loadRoleTemplates() {
  const seq = loadSeq.begin('loadRoleTemplates');
  try {
    const templates = await api.request<MerchantRoleTemplate[]>(
      AdminEndpoints.merchantRoleTemplates,
      'GET'
    );
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadRoleTemplates')) return;
    roleTemplates.value = templates;
    roleTemplatesError.value = '';
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadRoleTemplates')) return;
    roleTemplates.value = [];
    roleTemplatesError.value = e instanceof Error ? e.message : '接口异常';
  }
}

async function loadOpsConfig() {
  const merchantId = opsConfigMerchantId.value;
  // R2-A7：begin() 必须在空值早退之后 —— 原顺序下「清空商户选择」会留下在途请求，
  // 其 finally 判过期不复位 opsConfigLoading ⇒ 加载遮罩永久卡住。
  opsConfig.value = null;
  opsConfigLoadedMerchantId.value = null;
  if (!merchantId) {
    opsConfigLoading.value = false;
    return;
  }
  const seq = loadSeq.begin('loadOpsConfig');
  opsConfigLoading.value = true;
  try {
    const cfg = await api.request<MerchantOpsConfig>(
      AdminEndpoints.merchantOpsConfig(merchantId),
      'GET'
    );
    // R2-A7：成功赋值处原先**没有** isCurrent 判断（catch/finally 都有）——选 A（慢）→ 改选 B（快）
    // → A 的响应晚到把表单盖成 A 的配置，下拉却显示 B，点保存就写错商户。
    if (!loadSeq.isCurrent(seq, 'loadOpsConfig') || merchantId !== opsConfigMerchantId.value)
      return;
    opsConfig.value = cfg;
    opsConfigLoadedMerchantId.value = merchantId;
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadOpsConfig')) return;
    ElMessage.error(e instanceof Error ? e.message : '加载运营配置失败');
  } finally {
    if (!loadSeq.isCurrent(seq, 'loadOpsConfig')) return;
    opsConfigLoading.value = false;
  }
}

async function saveOpsConfig() {
  if (!canEdit.value || !opsConfigMerchantId.value || !opsConfig.value) return;
  // R2-A7：保存前确认表单属于当前选中的商户，杜绝「表单是 A、下拉是 B」时写错商户
  if (opsConfigLoadedMerchantId.value !== opsConfigMerchantId.value) {
    ElMessage.warning('运营配置与当前商户不匹配，请重新加载后再保存');
    return;
  }
  // R3-A-R3-1：PUT 在途期间商户下拉可用 —— 响应晚到时不得把旧商户的配置盖进当前表单
  //（否则接着点保存会把 A 的参数写进 B）。捕获请求时商户号，赋值前双判。
  const seq = loadSeq.begin('saveOpsConfig');
  const merchantId = opsConfigMerchantId.value;
  savingOpsConfig.value = true;
  try {
    const saved = await api.request<MerchantOpsConfig>(
      AdminEndpoints.merchantOpsConfig(merchantId),
      'PUT',
      opsConfig.value
    );
    if (!loadSeq.isCurrent(seq, 'saveOpsConfig') || merchantId !== opsConfigMerchantId.value) {
      return;
    }
    opsConfig.value = saved;
    ElMessage.success('运营配置已保存');
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'saveOpsConfig')) return;
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    if (loadSeq.isCurrent(seq, 'saveOpsConfig')) savingOpsConfig.value = false;
  }
}

function refresh() {
  loadMerchants();
  if (tab.value === 'merchants') {
    void crudMerchants.load();
  }
  if (tab.value === 'splits') {
    void crudSplits.load();
    loadStatus();
  }
  if (tab.value === 'ops-config') {
    loadOpsConfig();
    loadRoleTemplates();
  }
}

function onSplitAction({ key, row }: { key: string; row: RevenueSplit }) {
  if (key === 'submit') openSubmit(row);
  else if (key === 'refresh') doRefresh(row);
  else if (key === 'confirmLedger') confirmLedger(row);
}

function openSubmit(row: RevenueSplit) {
  current.value = row;
  wxTransactionId.value = row.wechatTransactionId || '';
  submitDialog.value = true;
}

async function confirmLedger(row: RevenueSplit) {
  if (acting.value) return;
  try {
    const { value } = await ElMessageBox.prompt(
      '确认该笔「仅记账」已完结？若商户份额尚未入钱包，确认时会按分账金额补入钱包（幂等）；确认后不再出现在工作台分账待跟进。',
      '确认仅记账完结',
      {
        inputValue: '余额支付仅记账，确认完结',
        inputValidator: (v) => !!String(v || '').trim() || '必须填写原因',
        confirmButtonText: '确认完结'
      }
    );
    acting.value = true;
    await api.request(AdminEndpoints.merchantRevenueSplitConfirmLedger(row.splitId), 'POST', {
      reason: String(value).trim()
    });
    ElMessage.success('已确认完结');
    await crudSplits.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '确认失败'));
  } finally {
    acting.value = false;
  }
}

async function batchConfirmLedger() {
  if (acting.value) return;
  const rows = crudSplits.pickSelected(crudSplits.items).filter((r) => r.status === 'LEDGER_ONLY');
  if (!rows.length) {
    ElMessage.warning('请先勾选「仅记账」明细');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `将确认完结 ${rows.length} 笔仅记账分账，并从工作台待跟进移除。继续？`,
      '批量确认完结',
      { type: 'warning', confirmButtonText: '确认完结' }
    );
  } catch {
    return;
  }
  acting.value = true;
  try {
    // 审查一致性：改为「逐条隔离」的串行批处理（复用资金批处理单源），单条失败不再中断整批，
    // 且汇总成功/失败数，避免「已成功 N 笔」实为崩溃前计数、剩余静默未发。
    const { ok, failures } = await runFundReviewBatch(
      rows,
      (r) => String(r.splitId),
      (r) =>
        api.request(AdminEndpoints.merchantRevenueSplitConfirmLedger(r.splitId), 'POST', {
          reason: '批量确认仅记账完结'
        })
    );
    if (failures.length) {
      ElMessage.warning(
        `已确认完结 ${ok} 笔；${failures.length} 笔失败（${failures.slice(0, 3).join('；')}${
          failures.length > 3 ? ' 等' : ''
        }）`
      );
    } else {
      ElMessage.success(`已确认完结 ${ok} 笔`);
      crudSplits.clearSelection();
    }
  } finally {
    await crudSplits.load();
    acting.value = false;
  }
}

async function confirmSubmit() {
  if (!current.value) return;
  acting.value = true;
  try {
    const body = wxTransactionId.value.trim()
      ? { wxTransactionId: wxTransactionId.value.trim() }
      : {};
    const updated = await api.request<RevenueSplit>(
      AdminEndpoints.merchantRevenueSplitWechatSubmit(current.value.splitId),
      'POST',
      body
    );
    submitDialog.value = false;
    // 零抽成/接收方超限等闸门会原样返回未提交状态，不能一律报「已提交」。
    if (updated?.status === 'WECHAT_SUBMITTED') {
      ElMessage.success('已提交微信分账');
    } else {
      ElMessage.warning(
        `未提交微信分账，当前状态：${dictLabel('split_status', updated?.status || '')}${
          updated?.failureReason ? `（${updated.failureReason}）` : ''
        }`
      );
    }
    await crudSplits.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '提交失败');
  } finally {
    acting.value = false;
  }
}

async function doRefresh(row: RevenueSplit) {
  if (acting.value) return;
  acting.value = true;
  try {
    const updated = await api.request<RevenueSplit>(
      AdminEndpoints.merchantRevenueSplitWechatRefresh(row.splitId),
      'POST'
    );
    ElMessage.success(
      `已刷新状态：${dictLabel('split_status', updated?.status || row.status)}${
        updated?.failureReason ? `（${updated.failureReason}）` : ''
      }`
    );
    await crudSplits.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '刷新失败');
  } finally {
    acting.value = false;
  }
}

async function toggleFlag(
  row: MerchantDto,
  kind: 'pricing' | 'packField' | 'packBiz' | 'packTeam',
  value: boolean
) {
  if (!canEdit.value || togglingMerchantId.value) return;
  togglingMerchantId.value = row.merchantId;
  try {
    // 列表行已脱敏且可能过期：开关回写前先拉详情，其余字段一律以详情为准，禁止拿列表行覆盖。
    const detail = await api.request<MerchantDto>(
      AdminEndpoints.merchantDetail(row.merchantId),
      'GET'
    );
    await api.request(AdminEndpoints.merchants, 'POST', {
      merchantId: detail.merchantId,
      merchantName: detail.merchantName,
      contactPhone: detail.contactPhone,
      platformRateBps: detail.platformRateBps,
      wechatReceiverId: detail.wechatReceiverId,
      legalPerson: detail.legalPerson,
      businessLicenseUrl: detail.businessLicenseUrl,
      status: detail.status,
      remark: detail.remark,
      parentMerchantId: detail.parentMerchantId ?? '',
      allowMerchantPricingEdit: kind === 'pricing' ? value : detail.allowMerchantPricingEdit,
      packFieldEnabled: kind === 'packField' ? value : detail.packFieldEnabled !== false,
      packBizEnabled: kind === 'packBiz' ? value : detail.packBizEnabled !== false,
      packTeamEnabled: kind === 'packTeam' ? value : detail.packTeamEnabled !== false
    });
    if (kind === 'pricing') row.allowMerchantPricingEdit = value;
    else if (kind === 'packField') row.packFieldEnabled = value;
    else if (kind === 'packBiz') row.packBizEnabled = value;
    else row.packTeamEnabled = value;
    ElMessage.success('已更新');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '更新失败');
  } finally {
    togglingMerchantId.value = '';
  }
}

async function openOrgEdit(row?: MerchantDto) {
  if (row) {
    // 安全路2：列表行已脱敏（电话/receiverId/法人/执照），编辑必须先拉详情（ops:merchant:edit）回填，
    // 否则保存会把掩码写回覆盖真实值（服务端也会拒收掩码）。
    let detail: MerchantDto;
    try {
      detail = await api.request<MerchantDto>(AdminEndpoints.merchantDetail(row.merchantId), 'GET');
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '商户详情加载失败');
      return;
    }
    orgForm.value = {
      editing: true,
      merchantId: detail.merchantId,
      merchantName: detail.merchantName || '',
      contactPhone: detail.contactPhone || '',
      legalPerson: detail.legalPerson || '',
      businessLicenseUrl: detail.businessLicenseUrl || '',
      wechatReceiverId: detail.wechatReceiverId || '',
      parentMerchantId: detail.parentMerchantId || '',
      platformRateBps: detail.platformRateBps ?? 0,
      status: detail.status || 'ACTIVE',
      remark: detail.remark ?? null,
      allowMerchantPricingEdit: !!detail.allowMerchantPricingEdit,
      packFieldEnabled: detail.packFieldEnabled !== false,
      packBizEnabled: detail.packBizEnabled !== false,
      packTeamEnabled: detail.packTeamEnabled !== false
    };
  } else {
    orgForm.value = {
      editing: false,
      merchantId: '',
      merchantName: '',
      contactPhone: '',
      legalPerson: '',
      businessLicenseUrl: '',
      wechatReceiverId: '',
      parentMerchantId: '',
      platformRateBps: 0,
      status: 'ACTIVE',
      remark: null,
      allowMerchantPricingEdit: false,
      packFieldEnabled: true,
      packBizEnabled: true,
      packTeamEnabled: true
    };
  }
  orgDialog.value = true;
}

async function saveOrg() {
  const f = orgForm.value;
  if (!f.merchantName.trim()) {
    ElMessage.warning('请填写商户名称');
    return;
  }
  if (f.editing && !f.merchantId.trim()) {
    ElMessage.warning('缺少商户编号');
    return;
  }
  orgSaving.value = true;
  try {
    await api.request(AdminEndpoints.merchants, 'POST', {
      merchantId: f.editing ? f.merchantId.trim() : null,
      merchantName: f.merchantName.trim(),
      contactPhone: f.contactPhone.trim(),
      legalPerson: f.legalPerson.trim(),
      businessLicenseUrl: f.businessLicenseUrl.trim(),
      platformRateBps: f.platformRateBps,
      // 只用详情回填值：列表行 receiverId 已脱敏，拿它兜底会把掩码写回（服务端也会拒）。
      wechatReceiverId: f.wechatReceiverId || '',
      status: f.status || 'ACTIVE',
      remark: f.remark,
      parentMerchantId: f.parentMerchantId || '',
      allowMerchantPricingEdit: f.allowMerchantPricingEdit,
      packFieldEnabled: f.packFieldEnabled,
      packBizEnabled: f.packBizEnabled,
      packTeamEnabled: f.packTeamEnabled
    });
    ElMessage.success(f.editing ? '已保存组织' : '已创建商户（编号由系统分配）');
    orgDialog.value = false;
    await loadMerchants();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    orgSaving.value = false;
  }
}

async function openAssignDevices(row: MerchantDto) {
  assignTarget.value = row;
  assignDeviceIds.value = [];
  assignDialog.value = true;
  assignDevicesLoading.value = true;
  try {
    if (!auth.hasPerm('ops:device:list')) {
      allDevices.value = [];
      assignDeviceIds.value = [];
      ElMessage.warning('当前账号无设备列表权限，无法分配柜机');
      return;
    }
    // 每次打开都重拉：缓存的归属/生命周期过期会把已换商户的柜再抢回来。
    const page = await api.request<PageResult<AssignDeviceRow> | AssignDeviceRow[]>(
      AdminEndpoints.devicesOptions,
      'GET'
    );
    allDevices.value = Array.isArray(page) ? page : page?.items || [];
    assignDeviceIds.value = allDevices.value
      .filter((d) => d.merchantId === row.merchantId)
      .map((d) => d.deviceId);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '加载设备失败');
  } finally {
    assignDevicesLoading.value = false;
  }
}

async function saveAssignDevices() {
  if (!assignTarget.value) return;
  assignSaving.value = true;
  try {
    const targetId = assignTarget.value.merchantId;
    const selected = new Set(assignDeviceIds.value);
    let ok = 0;
    let skipped = 0;
    const errors: string[] = [];
    for (const d of allDevices.value) {
      const shouldBelong = selected.has(d.deviceId);
      const belongs = d.merchantId === targetId;
      if (shouldBelong === belongs) continue;
      if (isLifecycleBlockedForAssign(d)) {
        skipped += 1;
        errors.push(`${d.deviceId} 返厂/退役不可改归属`);
        continue;
      }
      try {
        if (shouldBelong && !belongs) {
          const status = normalizeAssignLifecycle(d.lifecycleStatus);
          if (status === 'DEPLOYED' && d.merchantId) {
            await postDeviceLifecycle(d.deviceId, 'UNBIND');
          }
          await postDeviceLifecycle(d.deviceId, 'BIND', targetId);
          ok += 1;
        } else if (!shouldBelong && belongs) {
          await postDeviceLifecycle(d.deviceId, 'UNBIND');
          ok += 1;
        }
      } catch (e) {
        errors.push(`${d.deviceId}: ${e instanceof Error ? e.message : '失败'}`);
      }
    }
    if (ok > 0) {
      ElMessage.success(`货柜归属已更新（成功 ${ok}${skipped ? `，跳过 ${skipped}` : ''}）`);
    }
    if (errors.length) {
      ElMessage.warning(errors.slice(0, 3).join('；') + (errors.length > 3 ? '…' : ''));
    }
    if (ok === 0 && errors.length === 0) {
      ElMessage.info('归属无变化');
    }
    if (errors.length) {
      // 部分失败（含先解绑后绑定失败）保留弹窗与勾选，运营可看清失败项后重试，不假装保存完成。
      allDevices.value = [];
      await loadMerchants();
      return;
    }
    assignDialog.value = false;
    allDevices.value = [];
    await loadMerchants();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    assignSaving.value = false;
  }
}

function applyRouteQuery() {
  let changed = false;
  const qTab = typeof route.query.tab === 'string' ? route.query.tab : '';
  if (qTab === 'merchants' || qTab === 'splits' || qTab === 'org' || qTab === 'ops-config') {
    if (tab.value !== qTab) {
      tab.value = qTab;
      changed = true;
    }
  } else if (!qTab && tab.value !== 'org') {
    tab.value = 'org';
    changed = true;
  }
  const rawStatus = typeof route.query.status === 'string' ? route.query.status.trim() : '';
  const knownStatuses = new Set([
    'EXCEPTION',
    'PENDING',
    ...dictOptions('split_status').map((i) => String(i.value))
  ]);
  const qStatus = knownStatuses.has(rawStatus.toUpperCase()) ? rawStatus.toUpperCase() : '';
  if (qStatus !== status.value) {
    status.value = qStatus;
    changed = true;
  }
  const qMerchantListKeyword = typeof route.query.q === 'string' ? route.query.q : '';
  if (qMerchantListKeyword !== merchantKeyword.value) {
    merchantKeyword.value = qMerchantListKeyword;
    changed = true;
  }
  const qMerchantKeyword =
    typeof route.query.merchantKeyword === 'string'
      ? route.query.merchantKeyword
      : typeof route.query.merchantId === 'string'
        ? route.query.merchantId
        : '';
  if (qMerchantKeyword !== splitMerchantKeyword.value) {
    splitMerchantKeyword.value = qMerchantKeyword;
    changed = true;
  }
  const qDeviceId = typeof route.query.deviceId === 'string' ? route.query.deviceId.trim() : '';
  if (qDeviceId !== splitDeviceId.value) {
    splitDeviceId.value = qDeviceId;
    changed = true;
  }
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '';
  if (qKeyword !== splitKeyword.value) {
    splitKeyword.value = qKeyword;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  if (tab.value === 'splits') {
    await Promise.all([crudSplits.load(), loadStatus()]);
  } else if (tab.value === 'merchants') {
    await Promise.all([loadMerchants(), crudMerchants.load()]);
  } else if (tab.value === 'ops-config') {
    loadRoleTemplates();
    await loadMerchants();
  } else {
    await loadMerchants();
  }
}

watch(
  () =>
    [
      route.query.tab,
      route.query.status,
      route.query.merchantKeyword,
      route.query.merchantId,
      route.query.deviceId,
      route.query.keyword,
      route.query.q
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// 首查依赖 tab / canSplit 初始化（两个 crud 均 autoLoad:false），按激活 tab 显式首查
onMounted(() => {
  applyRouteQuery();
  syncRouteQuery();
  loadMerchants();
  if (tab.value === 'merchants') {
    void crudMerchants.load();
  }
  if (tab.value === 'splits') {
    void crudSplits.load();
    loadStatus();
  }
  if (tab.value === 'ops-config') {
    loadRoleTemplates();
  }
});
// 首次 activated 紧随 onMounted（商户列表已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reloadFromRouteQuery();
  // keep-alive 缓存页恢复时重拉商户列表（父商户下拉/运营配置选商户均取自它）：别处新增商户后切回不缺
  void loadMerchants();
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
}
.governance-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  text-align: center;
  font: inherit;
}
.link-cell:hover {
  text-decoration: underline;
}
.link-cell.mono {
  font-family: inherit;
  font-size: inherit;
}
.status-banner {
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
.license-field {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  width: 100%;
  margin-bottom: var(--space-2);
}
.license-thumb {
  width: 72px;
  height: 72px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  cursor: zoom-in;
}
.status-meta {
  margin-left: var(--space-2);
  font-weight: 400;
  opacity: 0.85;
  font-size: var(--admin-font-size-sm);
}
.muted {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
.dialog-hint {
  margin: 0 0 var(--space-3);
  color: var(--layout-muted);
  line-height: 1.5;
}
.dialog-hint code {
  font-size: var(--admin-font-size-sm);
}
.org-toolbar {
  display: flex;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
.org-tree {
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  min-height: 240px;
}
/* 默认节点高度过矮，双行文案会叠到下一行；放开高度并保证缩进层级可见 */
.org-tree :deep(.el-tree-node__content) {
  height: auto !important;
  min-height: 48px;
  padding-top: var(--space-2);
  padding-bottom: var(--space-2);
  align-items: center;
}
.org-tree :deep(.el-tree-node__expand-icon) {
  align-self: center;
  padding: 6px;
}
.org-tree :deep(.el-tree-node__label) {
  flex: 1;
  overflow: visible;
  width: 100%;
}
.org-node {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding-right: var(--space-2);
  min-width: 0;
  width: 100%;
}
.org-node__meta {
  display: grid;
  gap: 2px;
  min-width: 0;
  line-height: 1.35;
}
.org-node__meta strong {
  font-weight: 650;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.org-node__meta small {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.3;
}
.org-node__meta .org-cascade {
  color: var(--el-color-primary);
}
.org-node__actions {
  display: flex;
  gap: var(--space-1);
  flex-shrink: 0;
}
</style>
