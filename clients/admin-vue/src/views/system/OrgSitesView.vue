<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >组织与点位<HelpTip
                content="组织树 · 设备归属 · 点位场地合同。"
                aria-label="组织与点位说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button :icon="Refresh" :loading="loading" @click="loadAll">刷新</el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" v-stable-tabs>
      <el-tab-pane label="组织树" name="org">
        <div class="org-toolbar">
          <el-input
            v-model="orgKeyword"
            clearable
            placeholder="组织名称 / 编号 / 设备编号"
            data-testid="org-tree-keyword-filter"
            style="width: 280px"
          />
          <el-button
            v-hasPermi="['ops:org:edit']"
            size="small"
            type="primary"
            @click="openNode(null)"
          >
            新增顶级组织
          </el-button>
        </div>
        <el-tree
          :data="filteredOrgTree"
          node-key="nodeId"
          :props="{ label: 'name', children: 'children' }"
          default-expand-all
        >
          <template #default="{ data }">
            <div class="tree-node">
              <span class="tree-name">{{ data.name }}</span>
              <el-tag size="small" :type="data.enabled ? 'success' : 'info'" effect="plain">
                {{ displayLabel('enable_status', data.enabled ? 'ACTIVE' : 'INACTIVE') }} ·
                {{ data.deviceIds.length }} 台
              </el-tag>
              <div class="tree-actions">
                <el-button
                  v-hasPermi="['ops:org:edit']"
                  size="small"
                  link
                  @click.stop="openEditNode(data)"
                >
                  编辑
                </el-button>
                <el-button
                  v-hasPermi="['ops:org:edit']"
                  size="small"
                  link
                  @click.stop="openNode(data)"
                >
                  新增子级
                </el-button>
                <el-button
                  v-hasPermi="['ops:org:edit']"
                  size="small"
                  link
                  @click.stop="openAssign(data)"
                >
                  分配设备
                </el-button>
                <el-button
                  v-hasPermi="['ops:org:edit']"
                  size="small"
                  link
                  @click.stop="toggleNode(data)"
                >
                  {{ displayLabel('enable_status', data.enabled ? 'INACTIVE' : 'ACTIVE') }}
                </el-button>
                <el-button
                  v-hasPermi="['ops:org:edit']"
                  size="small"
                  link
                  type="danger"
                  @click.stop="removeNode(data)"
                >
                  删除
                </el-button>
              </div>
            </div>
          </template>
        </el-tree>
        <el-empty
          v-if="!loading && !filteredOrgTree.length"
          :description="
            orgKeyword.trim()
              ? `没有匹配「${orgKeyword.trim()}」的组织`
              : '暂无组织，点击「新增顶级组织」创建'
          "
        />
      </el-tab-pane>

      <el-tab-pane label="场地合同" name="contracts">
        <div class="org-toolbar">
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:org:edit']"
            type="danger"
            :loading="contractBatchLoading"
            @click="batchDeleteContracts"
          >
            批量删除
          </el-button>
          <el-button
            v-hasPermi="['ops:org:edit']"
            size="small"
            type="primary"
            @click="openContract(null)"
          >
            新增合同
          </el-button>
        </div>
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="crud.search()">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="contractKeyword"
              clearable
              placeholder="柜机 / 设备ID / 场地 / 地址 / 场地主 / 电话 / 合同号"
              data-testid="site-contract-keyword-filter"
              @keyup.enter="crud.search()"
              @clear="crud.search()"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="crud.search()">查询</el-button>
            <el-button @click="resetContracts">重置</el-button>
          </el-form-item>
        </el-form>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="crud"
              row-key="contractId"
              selectable
              :actions="rowActions"
              :action-width="300"
              actions-testid="site"
              :empty-text="
                contractKeyword.trim()
                  ? `没有匹配「${contractKeyword.trim()}」的场地合同`
                  : '暂无场地合同'
              "
              :show-refresh="false"
              :csv="contractCsv"
              @action="onAction"
            >
              <el-table-column prop="deviceName" label="柜机" min-width="140" />
              <el-table-column prop="deviceId" label="设备ID" min-width="110" />
              <el-table-column label="场地" min-width="140" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-ellipsis" :title="row.siteName || ''">{{ row.siteName }}</span>
                </template>
              </el-table-column>
              <el-table-column label="地址" min-width="150" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-ellipsis" :title="row.address || ''">{{ row.address }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="landlordName" label="场地主" width="100" />
              <el-table-column
                label="联系电话"
                width="120"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">{{ row.landlordPhone || '暂无' }}</template>
              </el-table-column>
              <el-table-column
                label="月费"
                width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ yuanText(row.monthlyFeeCents) }}</template>
              </el-table-column>
              <el-table-column
                label="起租"
                width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ row.startDate || '暂无' }}</template>
              </el-table-column>
              <el-table-column
                label="到期"
                width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ row.endDate || '不限' }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" :type="contractStatusType(row.status)">
                    {{ contractStatusLabel(row.status) }}
                  </el-tag>
                </template>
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

      <el-tab-pane label="费用账单" name="bills">
        <div class="rule-help">
          <span>费用账单口径</span>
          <HelpTip
            content="租金按合同月费×分账出账；流量费按柜机「流量费(分/天) × 当月天数」出账。本页面是人工回退台账（常规由每日自动扣钱包，日扣成功后费用行直接记结清），标记已付仅改台账、不自动打款/扣款。账期留空时按系统配置偏移推算。"
            aria-label="费用账单口径"
          />
        </div>
        <div class="org-toolbar">
          <el-radio-group v-model="feeBillKind" size="small" @change="onFeeBillKindChange">
            <el-radio-button value="SITE_RENT">场地租金</el-radio-button>
            <el-radio-button value="DATA_FEE">流量费</el-radio-button>
          </el-radio-group>
          <el-date-picker
            v-model="billMonthFilter"
            type="month"
            value-format="YYYY-MM"
            placeholder="账期（可空=配置默认）"
            clearable
            style="width: 180px"
            @change="onBillFilterChange"
          />
          <!-- P3-10（2026-11-12）：与设备租赁页同族，改字典驱动。
               此筛选器同时服务 site_rent_bill_status 与 device_data_fee_bill_status，
               两族词表逐字一致（待付/已付/已作废），用前者即可。 -->
          <el-select
            v-model="billStatusFilter"
            clearable
            placeholder="状态"
            style="width: 120px"
            @change="onBillFilterChange"
          >
            <el-option
              v-for="item in billStatusOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
          <el-select
            v-if="feeBillKind === 'SITE_RENT'"
            v-model="billOverdue"
            clearable
            placeholder="逾期"
            style="width: 150px"
            @change="onBillFilterChange"
          >
            <el-option label="仅逾期（账期已过）" value="1" />
          </el-select>
          <el-input
            v-model="billKeyword"
            clearable
            placeholder="场地 / 柜机 / 设备ID / 商户 / 账单号"
            data-testid="fee-bill-keyword-filter"
            style="width: 280px"
            @keyup.enter="onBillFilterChange"
            @clear="onBillFilterChange"
          />
          <el-button type="primary" :loading="loading" @click="onBillFilterChange">查询</el-button>
          <el-button
            v-hasPermi="['ops:org:edit']"
            :loading="saving"
            @click="openGenerateBill(null)"
          >
            批量出账
          </el-button>
        </div>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <el-table
              v-if="feeBillKind === 'SITE_RENT'"
              v-loading="loading"
              :data="rentBills"
              stripe
              border
              :empty-text="
                billKeyword.trim()
                  ? `没有匹配「${billKeyword.trim()}」的场地租金账单`
                  : '暂无场地租金账单'
              "
            >
              <el-table-column
                prop="billMonth"
                label="账期"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column label="场地" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-ellipsis" :title="row.siteName || ''">{{ row.siteName }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="deviceId" label="设备ID" min-width="100" />
              <el-table-column
                label="收款方"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ rentPartyLabel(row.partyType) }}</template>
              </el-table-column>
              <el-table-column label="对方ID" width="100">
                <template #default="{ row }">{{ row.partyId || '—' }}</template>
              </el-table-column>
              <el-table-column
                label="份额"
                width="80"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ bpsText(row.shareBps) }}</template>
              </el-table-column>
              <el-table-column
                label="月费基数"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ yuanText(row.baseFeeCents) }}</template>
              </el-table-column>
              <el-table-column
                label="应付"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" :type="billStatusType(row.status)">
                    {{ billStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="付款凭证" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.paidVoucherNo || '—' }}</template>
              </el-table-column>
              <el-table-column label="实际付款时间" min-width="170" class-name="col-status">
                <template #default="{ row }">{{
                  row.paidAt ? formatDateTime(row.paidAt) : '—'
                }}</template>
              </el-table-column>
              <el-table-column
                v-if="showRentBillActionColumn"
                label="操作"
                width="160"
                align="center"
                fixed="right"
                class-name="col-action"
                label-class-name="col-action"
              >
                <template #default="{ row }">
                  <el-button
                    v-if="row.status === 'UNPAID'"
                    v-hasPermi="['ops:org:edit']"
                    size="small"
                    type="success"
                    @click="markBillPaid(row)"
                  >
                    标记已付
                  </el-button>
                  <el-button
                    v-if="row.status === 'UNPAID'"
                    v-hasPermi="['ops:org:edit']"
                    size="small"
                    type="danger"
                    link
                    @click="voidBill(row)"
                  >
                    作废
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
            <el-table
              v-else
              v-loading="loading"
              :data="dataFeeBills"
              stripe
              border
              :empty-text="
                billKeyword.trim()
                  ? `没有匹配「${billKeyword.trim()}」的流量费账单`
                  : '暂无流量费账单'
              "
            >
              <el-table-column
                prop="billMonth"
                label="账期"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column prop="deviceName" label="柜机" min-width="120" />
              <el-table-column prop="deviceId" label="设备ID" min-width="110" />
              <el-table-column label="商户" width="120">
                <template #default="{ row }">{{ row.merchantId || '—' }}</template>
              </el-table-column>
              <el-table-column
                label="应付"
                width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" :type="billStatusType(row.status)">
                    {{ dataFeeBillStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column
                v-if="showDataFeeBillActionColumn"
                label="操作"
                width="160"
                align="center"
                fixed="right"
                class-name="col-action"
                label-class-name="col-action"
              >
                <template #default="{ row }">
                  <el-button
                    v-if="row.status === 'UNPAID'"
                    v-hasPermi="['ops:org:edit']"
                    size="small"
                    type="success"
                    @click="markDataFeePaid(row)"
                  >
                    标记已付
                  </el-button>
                  <el-button
                    v-if="row.status === 'UNPAID'"
                    v-hasPermi="['ops:org:edit']"
                    size="small"
                    type="danger"
                    link
                    @click="voidDataFeeBill(row)"
                  >
                    作废
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>
        <PagePager
          :hydrated="billsHydrated"
          v-model:current-page="billPage"
          v-model:page-size="billSize"
          :total="billTotal"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadBills"
          @size-change="onBillSizeChange"
        />
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="nodeVisible" :title="nodeForm.nodeId ? '编辑组织' : '新增组织'">
      <el-form label-position="top">
        <el-form-item label="组织名称">
          <el-input v-model="nodeForm.name" placeholder="如：华南区 / 深圳分公司" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="nodeForm.nodeType" style="width: 100%">
            <el-option
              v-for="opt in nodeTypeOptionsWithCurrent"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="nodeVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveNode">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="assignVisible" :title="`分配设备到 ${assignNode?.name || ''}`">
      <el-select
        v-model="assignDeviceIds"
        multiple
        filterable
        placeholder="选择柜机"
        style="width: 100%"
      >
        <el-option
          v-for="d in deviceOptions"
          :key="d.deviceId"
          :label="d.deviceName || d.deviceId"
          :value="d.deviceId"
        />
      </el-select>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveAssign">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="contractVisible"
      :title="contractForm.contractId ? '编辑合同' : '新增合同'"
      class="dialog-wide"
    >
      <el-form label-position="top">
        <el-form-item label="柜机">
          <el-select
            v-model="contractForm.deviceId"
            filterable
            placeholder="选择柜机"
            style="width: 100%"
            :disabled="!!contractForm.contractId"
          >
            <el-option
              v-for="d in deviceOptions"
              :key="d.deviceId"
              :label="d.deviceName || d.deviceId"
              :value="d.deviceId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="场地名称">
          <el-input v-model="contractForm.siteName" />
        </el-form-item>
        <el-form-item label="地址">
          <!-- 与设备投放地址同一套录入方式：省/市/区级联 + 详细地址 -->
          <AddressPicker v-model="contractForm.address" />
        </el-form-item>
        <div class="form-grid">
          <el-form-item label="场地主">
            <el-input v-model="contractForm.landlordName" />
          </el-form-item>
          <el-form-item label="联系电话">
            <el-input
              v-model="contractForm.landlordPhone"
              placeholder="脱敏显示时不改即保留原号码；改号填完整号码，清空填空"
            />
          </el-form-item>
        </div>
        <div class="form-grid">
          <el-form-item label="合同开始">
            <el-date-picker
              v-model="contractForm.startDate"
              type="date"
              value-format="YYYY-MM-DD"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="合同到期">
            <el-date-picker
              v-model="contractForm.endDate"
              type="date"
              value-format="YYYY-MM-DD"
              style="width: 100%"
            />
          </el-form-item>
        </div>
        <el-form-item>
          <template #label>
            月费(元)
            <HelpTip content="用于「租金账单」出账；不会自动打款。" aria-label="月费用途说明" />
          </template>
          <el-input-number
            v-model="contractForm.monthlyFeeYuan"
            :min="0"
            :step="10"
            style="width: 100%"
          />
          <div class="field-hint">不会自动打款</div>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="contractForm.remark" type="textarea" :rows="2" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="contractVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveContract">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="rentSplitVisible"
      :title="`租金分账 · ${rentSplitSiteName}`"
      destroy-on-close
      class="dialog-wide rent-split-dialog"
    >
      <div class="rule-help">
        <span>租金分账口径</span>
        <HelpTip
          content="出账时先从场地月费扣除各方固定金额，剩余部分按份额拆分（每个生效期段内份额合计须为 100%，可按生效起止分期配置）。分账合计恒等于场地月费。标记已付不会自动打款。"
          aria-label="租金分账口径"
        />
      </div>
      <div class="rent-sum" :class="{ 'is-ok': rentShareSumOk, 'is-bad': !rentShareSumOk }">
        各生效期段份额合计 <strong>{{ rentSegmentText }}</strong>
        <span v-if="rentShareSumOk">（每段已满 100%，可保存）</span>
        <span v-else>（每段须等于 100%，请检查各规则生效期）</span>
      </div>
      <div v-for="(r, idx) in rentRules" :key="idx" class="rent-card">
        <div class="rent-card__head">
          <span class="rent-card__title">第 {{ idx + 1 }} 方</span>
          <el-button link type="danger" @click="rentRules.splice(idx, 1)">删除</el-button>
        </div>
        <div class="rent-card__grid">
          <div class="rent-field">
            <label>角色</label>
            <el-select v-model="r.partyType" style="width: 100%">
              <el-option label="场地主" value="LANDLORD" />
              <el-option label="平台" value="PLATFORM" />
              <el-option label="商户" value="MERCHANT" />
              <el-option label="加盟" value="FRANCHISE" />
              <el-option label="其他" value="OTHER" />
            </el-select>
          </div>
          <div class="rent-field">
            <label>对方 ID（可选）</label>
            <el-input v-model="r.partyId" clearable placeholder="商户号 / 账号标识，平台可空" />
          </div>
          <div class="rent-field">
            <label>份额 %</label>
            <el-input-number
              v-model="r.sharePct"
              :min="0"
              :max="100"
              :step="1"
              :precision="2"
              controls-position="right"
              style="width: 100%"
            />
          </div>
          <div class="rent-field">
            <label>固定金额（元/期）</label>
            <el-input-number
              v-model="r.fixedYuan"
              :min="0"
              :step="1"
              :precision="2"
              controls-position="right"
              style="width: 100%"
            />
          </div>
          <div class="rent-field">
            <label>生效起</label>
            <el-date-picker
              v-model="r.effectiveFrom"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="不限"
              style="width: 100%"
            />
          </div>
          <div class="rent-field">
            <label>生效止</label>
            <el-date-picker
              v-model="r.effectiveTo"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="不限"
              style="width: 100%"
            />
          </div>
          <div class="rent-field">
            <label>状态</label>
            <el-select v-model="r.status" style="width: 100%">
              <el-option label="生效" value="ACTIVE" />
              <el-option :label="displayLabel('enable_status', 'INACTIVE')" value="INACTIVE" />
            </el-select>
          </div>
        </div>
      </div>
      <el-button size="small" @click="addRentRule">加一方</el-button>
      <template #footer>
        <el-button @click="rentSplitVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="!rentShareSumOk || rentSplitLoading"
          @click="saveRentSplit"
          >保存分账</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="rentPayVisible" title="登记线下付款" width="620px">
      <el-form label-width="110px">
        <el-form-item label="场地"
          >{{ rentPayTarget?.siteName }} · {{ rentPayTarget?.billMonth }}</el-form-item
        >
        <el-form-item label="应付金额">{{ yuanText(rentPayTarget?.amountCents) }}</el-form-item>
        <SettlementPayeePicker
          :model-value="rentPaySelection"
          :categories="['SITE']"
          :site-contract-id="rentPayTarget?.contractId"
          @update:model-value="rentPaySelection = $event"
        />
        <el-form-item label="付款凭证号" required>
          <el-input
            v-model="rentPayForm.voucherNo"
            maxlength="128"
            placeholder="银行流水号/转账凭证号"
          />
        </el-form-item>
        <el-form-item label="实际付款时间" required>
          <el-date-picker
            v-model="rentPayForm.paidAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="rentPayForm.remark" type="textarea" :rows="2" maxlength="500"
        /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rentPayVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitRentPay">确认登记</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="generateVisible" :title="generateDialogTitle">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        :title="generateDialogHint"
        style="margin-bottom: 12px"
      />
      <el-form label-position="top">
        <el-form-item label="账期（可留空，按系统配置默认账期）">
          <el-date-picker
            v-model="generateMonth"
            type="month"
            value-format="YYYY-MM"
            placeholder="默认账期见服务配置"
            clearable
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="generateVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitGenerateBills"
          >生成账单</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Delete, Edit, Refresh, Share, Tickets } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import {
  bpsText,
  yuanToCents,
  yuanText,
  centsToYuanFixed,
  centsToYuanNumber
} from '@/utils/display'; // 租金/流量费缺失显未统计，不假 ¥0.00
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import AddressPicker from '@/components/AddressPicker.vue';
import SettlementPayeePicker from '@/components/SettlementPayeePicker.vue';
import PagePager from '@/components/PagePager.vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import type {
  DeviceDataFeeBillDto,
  OrgNodeDto,
  SiteContractDto,
  SiteRentBillDto
} from '@aicabinet/shared-types';
import { displayLabel } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { useDictOptions } from '@/composables/useDictOptions';
import { firstBadRentSplitSegment, rentSplitSegments } from '@/utils/site-rent-split';

const FEE_KIND_RENT = 'SITE_RENT';
const DICT_ORG_NODE_TYPE = 'org_node_type';
const FEE_KIND_DATA = 'DATA_FEE';

const auth = useAuthStore();
const canEditOrg = computed(() => auth.hasPerm('ops:org:edit'));
const loading = ref(false);
const loadSeq = createLoadSeq();
/** loading 在途数（loadAll/loadBills 共用；清理不受过时守卫影响，防遮罩卡死） */
let loadingInflight = 0;
const saving = ref(false);
// 工作台下钻 ?tab=bills&overdue=1：落到费用账单并预置场地租金逾期筛选
const route = useRoute();
const tab = ref(route.query.tab === 'bills' ? 'bills' : 'org');
const orgTree = ref<OrgNodeDto[]>([]);
const contractBatchLoading = ref(false);
const contractKeyword = ref('');
/** 组织树关键词：按组织名称/编号/所辖设备编号过滤，保留命中节点的祖先链。 */
const orgKeyword = ref('');
const filteredOrgTree = computed<OrgNodeDto[]>(() => {
  const kw = orgKeyword.value.trim().toLowerCase();
  if (!kw) return orgTree.value;
  const walk = (nodes: OrgNodeDto[]): OrgNodeDto[] => {
    const out: OrgNodeDto[] = [];
    for (const node of nodes) {
      const children = walk(node.children || []);
      const selfHit =
        String(node.name || '')
          .toLowerCase()
          .includes(kw) ||
        String(node.nodeId ?? '').includes(kw) ||
        (node.deviceIds || []).some((id) => String(id).toLowerCase().includes(kw));
      if (selfHit || children.length) out.push({ ...node, children });
    }
    return out;
  };
  return walk(orgTree.value);
});

// 主列表（场地合同）状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / CSV 导出 全部内建（本页无表头排序）。
// 关键词过滤原为 displayItems 本地过滤，现前移到取数处（查询/回车/清空本就会重查，语义不变）；
// 首查由 onMounted 的 loadAll 统一触发（与组织树 / 设备选项并行初始化），故关闭 autoLoad。
const crud = useCrudTable<SiteContractDto>({
  rowKey: (r) => r.contractId,
  errorMessage: '合同加载失败',
  autoLoad: false,
  fetchPage: async (params) => {
    // 🔴 后端 /site-contracts 没有 keyword 参数：原实现只过滤当前页 20 条 ⇒ 其它页的合同搜不到、
    // 分页器还显示未过滤总数（翻页即空表）。改为拉全量 → 过滤 → 按页切片（同 RoleManageView）。
    const all = await fetchAllContractPages();
    const filtered = filterContractRows(all);
    const start = params.page * params.size;
    return { items: filtered.slice(start, start + params.size), total: filtered.length };
  }
});

/** 拉全量合同（后端无关键词参数）：按页循环到取满 total，带安全上限防死循环。 */
async function fetchAllContractPages(): Promise<SiteContractDto[]> {
  // 后端 listPage 把 size 钳到 100；前端按 200 请求会让页码偏移错位漏行
  const size = 100;
  const all: SiteContractDto[] = [];
  for (let page = 0; page < 50; page += 1) {
    const q = new URLSearchParams({ page: String(page), size: String(size) });
    const data = await api.request<{ items: SiteContractDto[]; total: number }>(
      AdminEndpoints.siteContractsList(q),
      'GET'
    );
    const items = data.items || [];
    all.push(...items);
    if (!items.length || all.length >= (Number(data.total) || 0)) break;
    if (page === 49 && all.length < (Number(data.total) || 0)) {
      // 安全上限截断必须可见，不能拿不全的列表冒充全量做筛选/导出
      ElMessage.warning(`合同总数 ${data.total} 超过前端全量上限，列表仅显示前 ${all.length} 条`);
    }
  }
  return all;
}

/** 关键词本地过滤：覆盖页面展示的柜机/设备ID/场地/地址/场地主/电话/备注 + 合同号。 */
function filterContractRows(rows: SiteContractDto[]): SiteContractDto[] {
  const kw = contractKeyword.value.trim().toLowerCase();
  if (!kw) return rows;
  const hit = (v: unknown) =>
    String(v ?? '')
      .toLowerCase()
      .includes(kw);
  return rows.filter(
    (r) =>
      hit(r.deviceName) ||
      hit(r.deviceId) ||
      hit(r.siteName) ||
      hit(r.address) ||
      hit(r.landlordName) ||
      hit(r.landlordPhone) ||
      hit(r.remark) ||
      hit(r.contractId)
  );
}

const contractCsv: CrudCsvOptions = {
  filePrefix: '场地合同',
  exportPerm: 'ops:org:export',
  headers: ['柜机', '设备ID', '场地', '地址', '场地主', '月费(元)', '起租', '到期', '状态'],
  toRows: (rows) =>
    rows.map((r) => [
      r.deviceName || '',
      r.deviceId,
      r.siteName,
      r.address || '',
      r.landlordName || '',
      centsToYuanFixed(r.monthlyFeeCents),
      r.startDate || '',
      r.endDate || '',
      contractStatusLabel(r.status)
    ])
};

function rowActions(_row: SiteContractDto): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: Edit, perm: 'ops:org:edit' },
    { key: 'rentSplit', label: '租金分账', icon: Share, perm: 'ops:org:edit' },
    { key: 'bill', label: '出账', icon: Tickets, perm: 'ops:org:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:org:edit' }
  ];
}

function onAction({ key, row }: { key: string; row: SiteContractDto }) {
  if (key === 'edit') openContract(row);
  else if (key === 'rentSplit') void openRentSplit(row);
  else if (key === 'bill') openGenerateBill(row);
  else if (key === 'delete') void removeContract(row);
}

const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const nodeVisible = ref(false);
const nodeForm = ref<{
  nodeId: number | null;
  name: string;
  nodeType: string;
  parentId: number | null;
}>({
  nodeId: null,
  name: '',
  nodeType: '',
  parentId: null
});

// 组织类型下拉来自 org_node_type 字典（后台「字典管理」可配，禁用项自动消失）。
const nodeTypeOptions = useDictOptions(DICT_ORG_NODE_TYPE);
// 编辑态兜底：节点当前值若已不在字典 ACTIVE 项内（被禁用/删除的历史值），
// 必须把它补进选项，否则 el-select 会静默落到第一项 —— 用户只是改个名字，类型却被悄悄改掉。
const nodeTypeOptionsWithCurrent = computed(() => {
  const opts = nodeTypeOptions.value;
  const current = nodeForm.value.nodeType;
  if (current && !opts.some((o) => o.value === current)) {
    return [{ value: current, label: `${current}（已停用）` }, ...opts];
  }
  return opts;
});
// 默认值取自字典：优先 BRANCH，字典里没有则取首项（不再硬编码）。
const defaultNodeType = () =>
  nodeTypeOptions.value.some((o) => o.value === 'BRANCH')
    ? 'BRANCH'
    : (nodeTypeOptions.value[0]?.value ?? '');
const assignVisible = ref(false);
const assignNode = ref<OrgNodeDto | null>(null);
const assignDeviceIds = ref<string[]>([]);
const contractVisible = ref(false);
const rentSplitVisible = ref(false);
const rentSplitContractId = ref<number | null>(null);
/** 分账规则加载中：期间禁用保存，防止把上一份合同的规则写进当前合同 */
const rentSplitLoading = ref(false);
const rentSplitSiteName = ref('');
const generateVisible = ref(false);
const rentPayVisible = ref(false);
const rentPayTarget = ref<SiteRentBillDto | null>(null);
const rentPaySelection = ref<{ payeeId: number | null; payeeAccountId: number | null }>({
  payeeId: null,
  payeeAccountId: null
});
const rentPayForm = ref({ voucherNo: '', paidAt: '', remark: '' });
const generateContractId = ref<number | null>(null);
const generateSiteName = ref('');
const generateMonth = ref('');
const feeBillKind = ref<'SITE_RENT' | 'DATA_FEE'>(FEE_KIND_RENT);
const rentBills = ref<SiteRentBillDto[]>([]);
const dataFeeBills = ref<DeviceDataFeeBillDto[]>([]);

/** 当前页无未付账单或无编辑权限时隐藏操作列 */
const showRentBillActionColumn = computed(
  () => canEditOrg.value && rentBills.value.some((row) => row.status === 'UNPAID')
);
const showDataFeeBillActionColumn = computed(
  () => canEditOrg.value && dataFeeBills.value.some((row) => row.status === 'UNPAID')
);
const billsHydrated = ref(false);
const billPage = ref(1);
const billSize = ref(20);
const billTotal = ref(0);
const billMonthFilter = ref('');
const billStatusFilter = ref('');
/** 场地租金逾期筛选（后端 overdue=1：UNPAID 且账期早于当前月；仅场地租金生效）。 */
const billOverdue = ref(route.query.overdue === '1' ? '1' : '');
/** 费用账单关键词（场地租金/流量费共用，后端 keyword 与账期/状态/数据范围取交集）。 */
const billKeyword = ref('');
const billStatusOptions = useDictOptions('site_rent_bill_status');

const generateDialogTitle = computed(() => {
  if (feeBillKind.value === FEE_KIND_DATA) {
    return '批量出账 · 流量费';
  }
  return generateContractId.value ? `出账 · ${generateSiteName.value}` : '批量出账 · 场地租金';
});
const generateDialogHint = computed(() =>
  feeBillKind.value === FEE_KIND_DATA
    ? '将对已配置流量费(分/天 >0)的柜机按「日额 × 当月天数」生成应付台账。同柜机同账期不可重复。不会自动扣款（常规路径是每日自动扣钱包）。'
    : '将按月费 × 分账规则生成应付台账。同一合同同一账期不可重复出账。不会自动打款。'
);
type RentRuleForm = {
  partyType: string;
  partyId: string;
  /** 展示用百分比 0–100；保存时换算万分比 shareBps */
  sharePct: number;
  /** 展示用元；保存时换算分 */
  fixedYuan: number;
  effectiveFrom: string;
  effectiveTo: string;
  status: string;
};
const rentRules = ref<RentRuleForm[]>([]);
// 4-1：与后端同口径按生效期分段校验（INACTIVE 不参与）；旧版全量 ACTIVE 硬求和
// 须 100% ⇒ 两期各 100% 被前端拦死、一期 60%+另一期 40% 被前端放行后端拒。
const rentSegments = computed(() =>
  rentSplitSegments(rentRules.value).filter((s) => s.covering > 0)
);
const rentBadSegment = computed(() => firstBadRentSplitSegment(rentRules.value));
const rentShareSumOk = computed(() => rentBadSegment.value === null);
const rentSegmentText = computed(() =>
  rentSegments.value.length
    ? rentSegments.value
        .map((s) => `${s.day ? `${s.day} 起 ` : ''}${s.sumPct.toFixed(2)}%`)
        .join(' · ')
    : '无生效规则'
);

function emptyRentRule(partial?: Partial<RentRuleForm>): RentRuleForm {
  return {
    partyType: 'LANDLORD',
    partyId: '',
    sharePct: 0,
    fixedYuan: 0,
    effectiveFrom: '',
    effectiveTo: '',
    status: 'ACTIVE',
    ...partial
  };
}

function addRentRule() {
  rentRules.value.push(emptyRentRule());
}
const contractForm = ref<{
  contractId: number | null;
  deviceId: string;
  siteName: string;
  address: string;
  landlordName: string;
  landlordPhone: string;
  startDate: string;
  endDate: string;
  monthlyFeeYuan: number;
  remark: string;
}>({
  contractId: null,
  deviceId: '',
  siteName: '',
  address: '',
  landlordName: '',
  landlordPhone: '',
  startDate: '',
  endDate: '',
  monthlyFeeYuan: 0,
  remark: ''
});

onMounted(async () => {
  // 默认不写死账期：筛选可空，出账弹窗也留空 → 后端按 fee-bill 配置推算
  billMonthFilter.value = '';
  generateMonth.value = '';
  await Promise.all([loadAll(), loadDevices()]);
});
// 首次 activated 紧随 onMounted（设备选项已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  // keep-alive 缓存页恢复时重拉设备选项（站点绑定设备的选择项）：设备页新建/停用设备后切回不缺
  void loadDevices();
});

watch(tab, (name) => {
  if (name === 'bills') {
    void loadBills();
  }
});

watch(
  () => [route.query.tab, route.query.overdue] as const,
  ([tabQuery, overdueQuery]) => {
    if (tabQuery !== 'bills') return;
    const nextOverdue = overdueQuery === '1' ? '1' : '';
    const changed = nextOverdue !== billOverdue.value || tab.value !== 'bills';
    billOverdue.value = nextOverdue;
    feeBillKind.value = FEE_KIND_RENT;
    tab.value = 'bills';
    if (changed) {
      billPage.value = 1;
      void loadBills();
    }
  }
);

async function loadAll() {
  const seq = loadSeq.begin('loadAll');
  loadingInflight += 1;
  loading.value = true;
  try {
    const tree = (await api.request<OrgNodeDto[]>(AdminEndpoints.orgTree, 'GET')) || [];
    // R11-A-N2 同族：成功路径也须判代际（crud.load/loadBills 各自内部有守卫）
    if (!loadSeq.isCurrent(seq, 'loadAll')) return;
    orgTree.value = tree;
    await crud.load();
    if (tab.value === 'bills') {
      await loadBills();
    }
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadAll')) return;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    loadingInflight = Math.max(0, loadingInflight - 1);
    if (loadingInflight === 0) loading.value = false;
  }
}

function resetContracts() {
  contractKeyword.value = '';
  void crud.search();
}

async function batchDeleteContracts() {
  const targets = crud.pickSelected(crud.displayItems);
  if (!targets.length) {
    ElMessage.warning('请先勾选合同');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认删除选中的 ${targets.length} 份场地合同？`, '批量删除', {
      type: 'warning'
    });
  } catch {
    return;
  }
  contractBatchLoading.value = true;
  const results = await Promise.allSettled(
    targets.map((row) => api.request(AdminEndpoints.siteContract(row.contractId), 'DELETE'))
  );
  contractBatchLoading.value = false;
  // 🔴 部分失败此前只报条数、原因全丢（运营无法判断是权限、并发还是数据约束）
  const failures = results.flatMap((r, i) =>
    r.status === 'rejected'
      ? [`${targets[i].contractId}：${r.reason instanceof Error ? r.reason.message : '删除失败'}`]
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
  await loadAll();
}

async function loadDevices() {
  const seq = loadSeq.begin('loadDevices');
  try {
    deviceOptions.value =
      (await api.request<{ deviceId: string; deviceName?: string }[]>(
        AdminEndpoints.devicesRef,
        'GET'
      )) || [];
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadDevices')) return;
    deviceOptions.value = [];
    // 静默清空会让分配/合同弹窗看起来「没有柜机」；显式报错区分加载失败与真无设备
    ElMessage.error(e instanceof Error ? `柜机列表加载失败：${e.message}` : '柜机列表加载失败');
  }
}

function openNode(parent: OrgNodeDto | null) {
  nodeForm.value = {
    nodeId: null,
    name: '',
    nodeType: defaultNodeType(),
    parentId: parent?.nodeId ?? null
  };
  nodeVisible.value = true;
}

function openEditNode(node: OrgNodeDto) {
  nodeForm.value = {
    nodeId: node.nodeId,
    name: node.name,
    nodeType: node.nodeType || defaultNodeType(),
    parentId: node.parentId ?? null
  };
  nodeVisible.value = true;
}

async function removeNode(node: OrgNodeDto) {
  try {
    await ElMessageBox.confirm(
      `确认删除组织「${node.name}」？需无子节点且无绑定设备。`,
      '删除组织',
      {
        type: 'warning'
      }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.orgNode(node.nodeId), 'DELETE');
    ElMessage.success('已删除');
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

async function saveNode() {
  if (!nodeForm.value.name.trim()) {
    ElMessage.warning('请填写组织名称');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.orgNodes, 'PUT', {
      nodeId: nodeForm.value.nodeId,
      parentId: nodeForm.value.parentId,
      name: nodeForm.value.name.trim(),
      nodeType: nodeForm.value.nodeType,
      sortOrder: 0
    });
    ElMessage.success('已保存');
    nodeVisible.value = false;
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function toggleNode(node: OrgNodeDto) {
  if (node.enabled) {
    try {
      await ElMessageBox.confirm(
        `确认停用组织「${node.name}」？其下 ${node.deviceIds.length} 台柜机的归属不变，但组织将标记为停用。`,
        '停用组织',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  }
  try {
    await api.request(AdminEndpoints.orgNodeToggle(node.nodeId, !node.enabled), 'POST');
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

function openAssign(node: OrgNodeDto) {
  assignNode.value = node;
  assignDeviceIds.value = [...node.deviceIds];
  assignVisible.value = true;
}

async function saveAssign() {
  if (!assignNode.value) return;
  saving.value = true;
  try {
    await api.request(AdminEndpoints.orgNodeDevices(assignNode.value.nodeId), 'PUT', {
      deviceIds: assignDeviceIds.value
    });
    ElMessage.success('设备归属已更新');
    assignVisible.value = false;
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

function openContract(row: SiteContractDto | null) {
  contractForm.value = {
    contractId: row?.contractId ?? null,
    deviceId: row?.deviceId ?? '',
    siteName: row?.siteName ?? '',
    address: row?.address ?? '',
    landlordName: row?.landlordName ?? '',
    landlordPhone: row?.landlordPhone ?? '',
    startDate: row?.startDate ?? '',
    endDate: row?.endDate ?? '',
    monthlyFeeYuan: centsToYuanNumber(row?.monthlyFeeCents),
    remark: row?.remark ?? ''
  };
  contractVisible.value = true;
}

async function saveContract() {
  if (!contractForm.value.deviceId || !contractForm.value.siteName.trim()) {
    ElMessage.warning('请选择柜机并填写场地名称');
    return;
  }
  if (contractForm.value.monthlyFeeYuan == null || contractForm.value.monthlyFeeYuan < 0) {
    ElMessage.warning('请填写月费（不能为负；免费场地填 0）');
    return;
  }
  if (
    contractForm.value.startDate &&
    contractForm.value.endDate &&
    contractForm.value.endDate < contractForm.value.startDate
  ) {
    ElMessage.warning('合同到期不能早于开始');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.siteContract(contractForm.value.deviceId), 'PUT', {
      siteName: contractForm.value.siteName.trim(),
      address: contractForm.value.address,
      landlordName: contractForm.value.landlordName,
      landlordPhone: contractForm.value.landlordPhone,
      startDate: contractForm.value.startDate || null,
      endDate: contractForm.value.endDate || null,
      monthlyFeeCents: yuanToCents(contractForm.value.monthlyFeeYuan) ?? 0,
      remark: contractForm.value.remark
    });
    ElMessage.success('合同已保存');
    contractVisible.value = false;
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeContract(row: SiteContractDto) {
  try {
    await ElMessageBox.confirm(`确认删除「${row.siteName}」场地合同？`, '删除合同', {
      type: 'warning'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.siteContract(row.contractId), 'DELETE');
    ElMessage.success('已删除');
    await loadAll();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

let rentSplitSeq = 0;
async function openRentSplit(row: SiteContractDto) {
  const seq = ++rentSplitSeq;
  rentSplitContractId.value = row.contractId;
  rentSplitSiteName.value = row.siteName;
  // 🔴 先清空再拉：加载失败/未返回时弹窗里不能留着上一份合同的规则，
  // 否则「保存分账」会把旧合同的份额写进当前合同（合计 100% 就能通过唯一校验）
  rentRules.value = [];
  rentSplitLoading.value = true;
  rentSplitVisible.value = true;
  try {
    const rules = await api.request<
      {
        partyType: string;
        partyId?: string;
        shareBps: number;
        fixedCents?: number;
        effectiveFrom?: string;
        effectiveTo?: string;
        status?: string;
      }[]
    >(AdminEndpoints.siteContractRentSplitRules(row.contractId), 'GET');
    if (seq !== rentSplitSeq) return;
    rentRules.value = (rules || []).map((r) =>
      emptyRentRule({
        partyType: r.partyType,
        partyId: r.partyId || '',
        sharePct: Number(r.shareBps || 0) / 100,
        fixedYuan: centsToYuanNumber(r.fixedCents),
        effectiveFrom: r.effectiveFrom || '',
        effectiveTo: r.effectiveTo || '',
        status: r.status || 'ACTIVE'
      })
    );
    if (!rentRules.value.length) {
      rentRules.value = [
        emptyRentRule({ partyType: 'LANDLORD', sharePct: 70 }),
        emptyRentRule({ partyType: 'PLATFORM', sharePct: 30 })
      ];
    }
  } catch (e) {
    if (seq !== rentSplitSeq) return;
    rentRules.value = [];
    ElMessage.error(e instanceof Error ? e.message : '加载分账失败');
  } finally {
    if (seq === rentSplitSeq) rentSplitLoading.value = false;
  }
}

async function saveRentSplit() {
  if (rentSplitContractId.value == null) return;
  if (rentSplitLoading.value) return;
  if (!rentShareSumOk.value) {
    const bad = rentBadSegment.value;
    ElMessage.warning(
      bad && bad.covering > 0
        ? `${bad.day ? `${bad.day} 起` : '当前'}生效份额合计 ${bad.sumPct.toFixed(2)}%，须等于 100%，请检查各规则生效期`
        : '至少须有一条生效分账规则，且每个生效期段份额合计须等于 100%'
    );
    return;
  }
  for (const r of rentRules.value) {
    if (r.sharePct == null || r.fixedYuan == null || r.fixedYuan < 0) {
      ElMessage.warning('每方份额与固定金额都须填写（固定金额可填 0）');
      return;
    }
    if (r.effectiveFrom && r.effectiveTo && r.effectiveTo < r.effectiveFrom) {
      ElMessage.warning('分账规则生效止不能早于生效起');
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.siteContractRentSplitRules(rentSplitContractId.value), 'PUT', {
      rules: rentRules.value.map((r) => ({
        partyType: r.partyType,
        partyId: r.partyId || null,
        shareBps: Math.round((Number(r.sharePct) || 0) * 100),
        fixedCents: yuanToCents(r.fixedYuan) ?? 0,
        status: r.status || 'ACTIVE',
        effectiveFrom: r.effectiveFrom || null,
        effectiveTo: r.effectiveTo || null
      }))
    });
    ElMessage.success('租金分账已保存');
    rentSplitVisible.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

function contractStatusLabel(s: string) {
  return displayLabel('site_contract_status', s, '未知');
}

function contractStatusType(s: string) {
  return (
    ({ ACTIVE: 'success', EXPIRING: 'warning', EXPIRED: 'danger' } as Record<string, string>)[s] ||
    'info'
  );
}

function rentPartyLabel(s: string) {
  return displayLabel('site_rent_party_type', s, s || '未知');
}

function billStatusLabel(s: string) {
  return displayLabel('site_rent_bill_status', s, s || '未知');
}

function dataFeeBillStatusLabel(s: string) {
  return displayLabel('device_data_fee_bill_status', s, s || '未知');
}

function billStatusType(s: string) {
  return (
    ({ UNPAID: 'warning', PAID: 'success', VOID: 'info' } as Record<string, string>)[s] || 'info'
  );
}

function onFeeBillKindChange() {
  billPage.value = 1;
  void loadBills();
}

async function loadBills() {
  const seq = loadSeq.begin('loadBills');
  loadingInflight += 1;
  loading.value = true;
  try {
    // 账单接口约定 page 从 1 起（FeeBillMonthResolver.clampPage）；合约/事件等为 0 起，勿混用
    const q = new URLSearchParams({
      page: String(billPage.value),
      size: String(billSize.value)
    });
    if (billMonthFilter.value) q.set('billMonth', billMonthFilter.value);
    if (billStatusFilter.value) q.set('status', billStatusFilter.value);
    if (billOverdue.value && feeBillKind.value !== FEE_KIND_DATA)
      q.set('overdue', billOverdue.value);
    if (billKeyword.value.trim()) q.set('keyword', billKeyword.value.trim());
    if (feeBillKind.value === FEE_KIND_DATA) {
      const data = await api.request<{ items: DeviceDataFeeBillDto[]; total: number }>(
        AdminEndpoints.deviceDataFeeBillsList(q),
        'GET'
      );
      // R11-A-N2：成功路径也须判代际（守卫只挂 catch 会放旧响应回写双列表）
      if (!loadSeq.isCurrent(seq, 'loadBills')) return;
      dataFeeBills.value = data?.items || [];
      rentBills.value = [];
      billTotal.value = Number(data?.total) || 0;
    } else {
      const data = await api.request<{ items: SiteRentBillDto[]; total: number }>(
        AdminEndpoints.siteRentBillsList(q),
        'GET'
      );
      if (!loadSeq.isCurrent(seq, 'loadBills')) return;
      rentBills.value = data?.items || [];
      dataFeeBills.value = [];
      billTotal.value = Number(data?.total) || 0;
    }
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadBills')) return;
    rentBills.value = [];
    dataFeeBills.value = [];
    billTotal.value = 0;
    ElMessage.error(e instanceof Error ? e.message : '账单加载失败');
  } finally {
    loadingInflight = Math.max(0, loadingInflight - 1);
    if (loadingInflight === 0) loading.value = false;
    if (loadSeq.isCurrent(seq, 'loadBills')) billsHydrated.value = true;
  }
}

function onBillFilterChange() {
  // 改账期/状态必须回第 1 页：停在旧页码会查出空表，假装「没账单」
  billPage.value = 1;
  void loadBills();
}

function onBillSizeChange() {
  billPage.value = 1;
  void loadBills();
}

function openGenerateBill(row: SiteContractDto | null) {
  if (row) {
    feeBillKind.value = FEE_KIND_RENT;
  }
  generateContractId.value = row?.contractId ?? null;
  generateSiteName.value = row?.siteName ?? '';
  generateVisible.value = true;
}

async function submitGenerateBills() {
  saving.value = true;
  try {
    const body = { billMonth: generateMonth.value || null };
    let created: unknown[] = [];
    if (feeBillKind.value === FEE_KIND_DATA) {
      created =
        (await api.request<unknown[]>(AdminEndpoints.deviceDataFeeBillsGenerate, 'POST', body)) ||
        [];
    } else if (generateContractId.value != null) {
      created =
        (await api.request<unknown[]>(
          AdminEndpoints.siteContractRentBillsGenerate(generateContractId.value),
          'POST',
          body
        )) || [];
    } else {
      created =
        (await api.request<unknown[]>(AdminEndpoints.siteRentBillsGenerate, 'POST', body)) || [];
    }
    // 0 张通常是「已出过账/不在租期/无生效分账」被跳过，不能报假成功
    if (created.length) {
      ElMessage.success(`账单已生成 ${created.length} 张`);
    } else {
      ElMessage.warning('未生成新账单（可能已出过账、不在租期或无可出账对象）');
    }
    generateVisible.value = false;
    if (generateMonth.value) {
      billMonthFilter.value = generateMonth.value;
    }
    tab.value = 'bills';
    await loadBills();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '出账失败');
  } finally {
    saving.value = false;
  }
}

async function markBillPaid(row: SiteRentBillDto) {
  rentPayTarget.value = row;
  rentPaySelection.value = { payeeId: null, payeeAccountId: null };
  const now = new Date();
  rentPayForm.value = {
    voucherNo: '',
    paidAt: new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16),
    remark: ''
  };
  rentPayVisible.value = true;
}

async function submitRentPay() {
  if (!rentPayTarget.value) return;
  if (!rentPaySelection.value.payeeId || !rentPaySelection.value.payeeAccountId) {
    return ElMessage.warning('请选择收款方与收款账户');
  }
  if (!rentPayForm.value.voucherNo.trim()) return ElMessage.warning('请填写付款凭证号');
  if (!rentPayForm.value.paidAt) return ElMessage.warning('请选择实际付款时间');
  saving.value = true;
  try {
    await api.request(AdminEndpoints.siteRentBillPay(rentPayTarget.value.billId), 'POST', {
      payeeId: rentPaySelection.value.payeeId,
      payeeAccountId: rentPaySelection.value.payeeAccountId,
      voucherNo: rentPayForm.value.voucherNo.trim(),
      paidAt: new Date(rentPayForm.value.paidAt).toISOString(),
      remark: rentPayForm.value.remark.trim() || null
    });
    ElMessage.success('线下付款已登记');
    rentPayVisible.value = false;
    await loadBills();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '登记失败');
  } finally {
    saving.value = false;
  }
}

async function voidBill(row: SiteRentBillDto) {
  try {
    // §12 #94：原先正文只有「确认作废该账单？」——列表里一屏十几条账单，
    // 没有点位/设备/账期/金额就无法确认点的是哪一条，而作废不可恢复。
    await ElMessageBox.confirm(
      `作废后不可恢复：点位 ${row.siteName || row.deviceId || '暂无'}｜${row.billMonth || '账期不明'} 场地租金 ${yuanText(row.amountCents)}（该笔应收不再计入对账）`,
      '作废账单',
      { type: 'warning', confirmButtonText: '确认作废', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.siteRentBillVoid(row.billId), 'POST');
    ElMessage.success('已作废');
    await loadBills();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function markDataFeePaid(row: DeviceDataFeeBillDto) {
  try {
    // §12 #94：设备+账期已带，但缺金额——「标记已付」是确认一笔应收已结清的动作
    await ElMessageBox.confirm(
      `确认将「${row.deviceName || row.deviceId} · ${row.billMonth}」流量费 ${yuanText(row.amountCents)} 标记已付？仅改台账，不会扣款。`,
      '标记已付',
      { type: 'warning', confirmButtonText: '确认标记', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.deviceDataFeeBillPay(row.billId), 'POST');
    ElMessage.success('已标记已付');
    await loadBills();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function voidDataFeeBill(row: DeviceDataFeeBillDto) {
  try {
    // §12 #94：同场地租金的作废，必须能认出是哪一台柜、哪个账期、多少钱
    await ElMessageBox.confirm(
      `作废后不可恢复：设备 ${row.deviceName || row.deviceId}｜${row.billMonth || '账期不明'} 流量费 ${yuanText(row.amountCents)}（该笔应收不再计入对账）`,
      '作废账单',
      { type: 'warning', confirmButtonText: '确认作废', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.deviceDataFeeBillVoid(row.billId), 'POST');
    ElMessage.success('已作废');
    await loadBills();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}
</script>

<style scoped>
.rule-help {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.org-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
/* 组织树区域：随内容增高，避免整页白底空荡 */
:deep(.el-tree) {
  --el-tree-node-content-height: 40px;
  padding: var(--space-1) 0 var(--space-2);
  background: transparent;
}
:deep(.el-tree-node__content) {
  height: auto;
  min-height: 40px;
  padding: var(--space-1) var(--space-2) var(--space-1) 0;
  border-radius: 8px;
}
:deep(.el-tree-node__content:hover) {
  background: var(--el-fill-color-light);
}
.tree-node {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2) 10px;
  flex: 1;
  min-width: 0;
  padding: 2px 0;
}
.tree-name {
  font-weight: 600;
}
.tree-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
  margin-left: auto;
}
.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 var(--space-3);
}
.rent-sum {
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: 8px;
  font-size: var(--admin-font-size-table);
  background: var(--el-fill-color-light);
  color: var(--layout-muted, #64748b);
}
.rent-sum strong {
  font-variant-numeric: tabular-nums;
  color: var(--layout-text, #1e293b);
}
.rent-sum.is-ok {
  background: color-mix(in srgb, var(--el-color-success) 12%, var(--layout-card, #fff));
  color: var(--el-color-success);
}
.rent-sum.is-bad {
  background: color-mix(in srgb, var(--el-color-warning) 12%, var(--layout-card, #fff));
  color: var(--el-color-warning-dark-2, #b45309);
}
.rent-card {
  margin-bottom: var(--space-3);
  padding: var(--space-3) 14px;
  border: 1px solid var(--layout-border, #e5e7eb);
  border-radius: 10px;
  background: var(--layout-card, #fff);
}
.rent-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.rent-card__title {
  font-weight: 600;
  font-size: var(--admin-font-size-table);
  color: var(--layout-text, #1e293b);
}
.rent-card__grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px var(--space-3);
}
@media (min-width: 720px) {
  .rent-card__grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
.rent-field label {
  display: block;
  margin-bottom: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted, #64748b);
}
.rent-field :deep(.el-input-number) {
  width: 100%;
}
.field-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
  color: var(--layout-muted, #64748b);
}
</style>
