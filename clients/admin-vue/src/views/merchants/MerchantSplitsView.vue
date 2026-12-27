<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >商户与分账<HelpTip
                content="余额支付默认「仅记账」入商户钱包；有微信交易号时可提交分账。"
                aria-label="商户与分账说明"
            /></span>
            <span class="hint">功能包关闭后对应小程序入口与 API 一并失效</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:merchant:export']" @click="onExport">{{
            exportButtonLabel
          }}</el-button>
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
          <el-button v-if="canEdit" type="primary" @click="openOrgEdit()">新建商户</el-button>
          <el-button :icon="Refresh" :loading="loadingMerchants" @click="loadMerchants"
            >刷新</el-button
          >
        </div>
        <el-tree
          v-if="merchantTree.length || loadingMerchants || !merchantsHydrated"
          v-loading="loadingMerchants"
          :data="merchantTree"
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
                  {{ bpsText(data.platformRateBps, 1) }}</small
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
        <el-empty
          v-else-if="merchantsHydrated && !loadingMerchants"
          description="暂无商户组织"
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
              row-key="merchantId"
              selectable
              :show-refresh="false"
              :actions="canViewMerchantScope ? merchantScopeActions : undefined"
              :action-width="110"
              empty-text="暂无商户"
              sort-field-label="商户编号"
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
                <template #default="{ row }"
                  >{{ (row.platformRateBps / 100).toFixed(1) }}%</template
                >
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
                    :disabled="!canEdit"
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
                    :disabled="!canEdit"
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
                    :disabled="!canEdit"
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
                    :disabled="!canEdit || row.packBizEnabled === false"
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
          <el-form v-if="opsConfig" label-width="auto" style="max-width: 640px">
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
        <el-table :data="roleTemplates" stripe border>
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
                  />
                </el-form-item>
              </el-col>
              <el-col :span="12">
                <el-form-item label="岗位名称" required>
                  <el-input v-model="roleTplForm.templateName" placeholder="如 店长" />
                </el-form-item>
              </el-col>
            </el-row>
            <el-row :gutter="12">
              <el-col :span="16">
                <el-form-item label="说明">
                  <el-input v-model="roleTplForm.description" placeholder="岗位职责说明" />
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
              启用={{ psStatus.enabled ? '是' : '否' }} · 分账接口={{
                psStatus.apiReady ? '就绪' : '未就绪'
              }}
              · 微信商户={{ psStatus.wechatPayConfigured }}
            </span>
          </template>
        </el-alert>
        <div class="rule-help">
          <span>仅记账 / 记账模式</span>
          <HelpTip
            content="余额扣款订单通常为「仅记账」：商户份额已入钱包，不调用微信分账。可用「确认完结」移出待跟进；配置接收方并绑定微信交易号后再点「提交」走真实分账。"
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
              v-model="splitMerchantId"
              clearable
              placeholder="商户ID"
              @keyup.enter="onSplitFilterChange"
              @clear="onSplitFilterChange"
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <el-select v-model="status" clearable placeholder="全部" @change="onSplitFilterChange">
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
              row-key="splitId"
              selectable
              :show-refresh="false"
              :actions="showSplitActionColumn ? splitActions : undefined"
              :action-width="110"
              empty-text="暂无分账明细"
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
              <el-table-column label="商户" min-width="120" class-name="col-text">
                <template #default="{ row }">{{
                  row.merchantName || row.merchantId || '无'
                }}</template>
              </el-table-column>
              <el-table-column label="商户收入" width="110" align="center" class-name="col-money">
                <template #default="{ row }">¥{{ money(row.merchantCents) }}</template>
              </el-table-column>
              <el-table-column label="平台抽成" width="110" align="center" class-name="col-money">
                <template #default="{ row }">¥{{ money(row.platformCents) }}</template>
              </el-table-column>
              <el-table-column label="订单总额" width="110" align="center" class-name="col-money">
                <template #default="{ row }">¥{{ money(row.grossCents) }}</template>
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
            :model-value="(orgForm.platformRateBps || 0) / 100"
            :min="0"
            :max="100"
            :step="0.5"
            :precision="1"
            style="width: 100%"
            @update:model-value="
              (v: number | undefined) =>
                (orgForm.platformRateBps = Math.round((Number(v) || 0) * 100))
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
        <el-table :data="scopeUsers" size="small" empty-text="暂无直接授权账号">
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
import { bpsText, centsToYuanFixed } from '@/utils/display';
import { reportCountText } from '@/utils/report-metrics';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleCheck, Refresh, RefreshRight, Upload, User } from '@element-plus/icons-vue';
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
const loadingStatus = ref(false);
let loadingStatusInflight = 0;
const acting = ref(false);
const status = ref('');
const merchants = ref<MerchantDto[]>([]);
const merchantKeyword = ref('');
/** 分账明细按商户筛选（支持从销售报表等深链带入） */
const splitMerchantId = ref('');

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
  // 原表头 sortable="custom" 改为壳内工具条升/降序；默认升序，与原 useIdColumnSort 一致
  sort: { prop: 'merchantId', mode: 'local' },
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
    if (splitMerchantId.value.trim()) q.set('merchantId', splitMerchantId.value.trim());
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
  if (!canViewMerchantScope.value) return [];
  return [
    {
      key: 'scopeUsers',
      label: '已授权账号',
      icon: User,
      perm: ['ops:rbac:assign', 'ops:rbac:assign:device']
    }
  ];
}

function onMerchantScopeAction({ key, row }: { key: string; row: MerchantDto }) {
  if (key === 'scopeUsers') void openMerchantScope(row);
}

async function openMerchantScope(row: MerchantDto) {
  scopeMerchant.value = row;
  scopeUsers.value = [];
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
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'merchantScopeUsers')) return;
    scopeUsers.value = [];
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
  status: 'ACTIVE'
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
  return roots;
});

/** 子商户相对平台：商户侧保留比例 = 100% - 本级平台抽成 */
function cascadeKeepPct(node: { platformRateBps?: number | null }) {
  // 抽成缺失 ⇒ 保留比例未知，不按抽成 0 报 100.0%
  if (node.platformRateBps == null || !Number.isFinite(Number(node.platformRateBps))) {
    return '未统计';
  }
  return `${((10000 - Number(node.platformRateBps)) / 100).toFixed(1)}%`;
}

const parentOptions = computed(() => merchants.value);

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
  headers: ['商户编号', '名称', '抽成', '现场作业', '经营工具', '团队设置', '商户改价', '设备数'],
  toRows: () => {
    const source = tab.value === 'merchants' ? crudMerchants.displayItems : merchants.value;
    return crudMerchants
      .pickSelected(source)
      .map((row) => [
        row.merchantId,
        row.merchantName,
        row.platformRateBps == null ? '' : `${(row.platformRateBps / 100).toFixed(1)}%`,
        row.packFieldEnabled === false ? '否' : '是',
        row.packBizEnabled === false ? '否' : '是',
        row.packTeamEnabled === false ? '否' : '是',
        row.allowMerchantPricingEdit ? '是' : '否',
        row.deviceCount ?? ''
      ]);
  },
  // 🔴 不传 scope 时「只导当前页」被静默当成全量（服务端还有更多页）
  scope: () => ({ total: crudMerchants.total, selected: crudMerchants.hasSelection })
});

const { onExport: exportSplits } = useListCsv({
  filePrefix: '分账明细',
  headers: ['分账编号', '订单', '商户', '商户收入', '状态', '失败原因'],
  toRows: () =>
    crudSplits.pickSelected(crudSplits.items).map((row) => [
      row.splitId,
      row.orderId,
      row.merchantName || '',
      // R11-A-N3：导出列禁带 ¥（A27 口径），保 Excel 可求和
      money(row.merchantCents),
      dictLabel('split_status', row.status),
      row.failureReason || '无'
    ]),
  // 🔴 同上：分账明细是服务端分页，导出只含当前页时必须让运营知道
  scope: () => ({ total: crudSplits.total, selected: crudSplits.hasSelection })
});

function money(cents?: number) {
  return centsToYuanFixed(cents);
}

function onExport() {
  if (tab.value === 'splits') exportSplits();
  else exportMerchants();
}

function goOrder(orderId?: string) {
  const id = String(orderId || '').trim();
  if (id) goPath('/orders', { orderId: id });
  else goPath('/orders');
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
  if (['ACCRUED', 'WECHAT_FAILED'].includes(row.status)) {
    actions.push({ key: 'submit', label: '提交', icon: Upload, type: 'primary' });
  }
  if (row.status === 'WECHAT_SUBMITTED' || row.status === 'WECHAT_FAILED') {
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
  if (tab.value === 'splits' && status.value) query.status = status.value;
  if (tab.value === 'splits' && splitMerchantId.value.trim()) {
    query.merchantId = splitMerchantId.value.trim();
  }
  router.replace({ query });
}

async function fetchAllMerchants(): Promise<MerchantDto[]> {
  const pageSize = 500;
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
    crudMerchants.clearSelection();
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadMerchants')) return;
    ElMessage.error(e instanceof Error ? e.message : '商户加载失败');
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
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadStatus')) return;
    psStatus.value = null;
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
  splitMerchantId.value = '';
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
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadRoleTemplates')) return;
    roleTemplates.value = [];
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
  if (!opsConfigMerchantId.value || !opsConfig.value) return;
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
  try {
    const { value } = await ElMessageBox.prompt(
      '确认该笔「仅记账」已完结？商户份额应已入钱包，确认后不再出现在工作台分账待跟进。',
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
    await api.request(
      AdminEndpoints.merchantRevenueSplitWechatSubmit(current.value.splitId),
      'POST',
      body
    );
    submitDialog.value = false;
    ElMessage.success('已提交分账');
    await crudSplits.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '提交失败');
  } finally {
    acting.value = false;
  }
}

async function doRefresh(row: RevenueSplit) {
  acting.value = true;
  try {
    await api.request(AdminEndpoints.merchantRevenueSplitWechatRefresh(row.splitId), 'POST');
    ElMessage.success('已刷新状态');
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
  if (!canEdit.value) return;
  try {
    // 列表行已脱敏：开关回写前先拉详情，禁止把掩码电话/receiverId 写回。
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
      status: row.status,
      remark: row.remark,
      parentMerchantId: row.parentMerchantId ?? '',
      allowMerchantPricingEdit: kind === 'pricing' ? value : row.allowMerchantPricingEdit,
      packFieldEnabled: kind === 'packField' ? value : row.packFieldEnabled !== false,
      packBizEnabled: kind === 'packBiz' ? value : row.packBizEnabled !== false,
      packTeamEnabled: kind === 'packTeam' ? value : row.packTeamEnabled !== false
    });
    if (kind === 'pricing') row.allowMerchantPricingEdit = value;
    else if (kind === 'packField') row.packFieldEnabled = value;
    else if (kind === 'packBiz') row.packBizEnabled = value;
    else row.packTeamEnabled = value;
    ElMessage.success('已更新');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '更新失败');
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
      status: detail.status || 'ACTIVE'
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
      status: 'ACTIVE'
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
    const existing = f.editing
      ? merchants.value.find((m) => m.merchantId === f.merchantId.trim())
      : undefined;
    await api.request(AdminEndpoints.merchants, 'POST', {
      merchantId: f.editing ? f.merchantId.trim() : null,
      merchantName: f.merchantName.trim(),
      contactPhone: f.contactPhone.trim() ?? null,
      legalPerson: f.legalPerson.trim() ?? null,
      businessLicenseUrl: f.businessLicenseUrl.trim() ?? null,
      platformRateBps: f.platformRateBps,
      wechatReceiverId: f.wechatReceiverId || existing?.wechatReceiverId,
      status: f.status || 'ACTIVE',
      remark: existing?.remark,
      parentMerchantId: f.parentMerchantId || '',
      allowMerchantPricingEdit: existing?.allowMerchantPricingEdit ?? false,
      packFieldEnabled: existing?.packFieldEnabled !== false,
      packBizEnabled: existing?.packBizEnabled !== false,
      packTeamEnabled: existing?.packTeamEnabled !== false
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
    if (!allDevices.value.length) {
      const page = await api.request<PageResult<AssignDeviceRow> | AssignDeviceRow[]>(
        AdminEndpoints.devicesOptions,
        'GET'
      );
      allDevices.value = Array.isArray(page) ? page : page?.items || [];
    }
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
  if (qTab === 'merchants' || qTab === 'splits' || qTab === 'org') {
    if (tab.value !== qTab) {
      tab.value = qTab;
      changed = true;
    }
  } else if (!qTab && tab.value !== 'org') {
    tab.value = 'org';
    changed = true;
  }
  const qStatus = typeof route.query.status === 'string' ? route.query.status : '';
  if (qStatus !== status.value) {
    status.value = qStatus;
    changed = true;
  }
  const qMerchantId = typeof route.query.merchantId === 'string' ? route.query.merchantId : '';
  if (qMerchantId !== splitMerchantId.value) {
    splitMerchantId.value = qMerchantId;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  if (tab.value === 'splits') {
    await Promise.all([crudSplits.load(), loadStatus()]);
  } else {
    await loadMerchants();
  }
}

watch(
  () => [route.query.tab, route.query.status, route.query.merchantId] as const,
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
