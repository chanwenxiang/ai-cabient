<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >线长钱包<HelpTip
                content="与商户分账解耦；地推任务完成后赏金幂等入账，收益实时入账后可自助提现。打款模式与通道状态见下方。"
                aria-label="线长钱包说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <template v-if="tab === 'withdraws' && auth.hasPerm('ops:line-withdraw:review')">
            <el-button
              type="success"
              plain
              :disabled="!wdHasSelection || wdBatchLoading !== ''"
              :loading="wdBatchLoading === 'approve'"
              @click="batchReviewWithdraws(true)"
              >批量通过</el-button
            >
            <el-button
              type="danger"
              plain
              :disabled="!wdHasSelection || wdBatchLoading !== ''"
              :loading="wdBatchLoading === 'reject'"
              @click="batchReviewWithdraws(false)"
              >批量驳回</el-button
            >
          </template>
          <el-button v-hasPermi="['ops:line-manager:edit']" type="primary" @click="openCreate"
            >新建线长</el-button
          >
          <el-button
            :icon="Refresh"
            :loading="tab === 'withdraws' ? withdrawsLoading : managersLoading"
            @click="reload"
            >刷新</el-button
          >
        </div>
      </div>
    </template>

    <div class="payout-status">
      <!-- 真实出款=常态用 info；记账打款与模式未知都是需要警惕的异常态，保持 warning。
           未知（未加载/读取失败/字段缺失）不得洗成真实出款。 -->
      <InlineNotice
        :type="payoutModeKind(payoutMode) === 'real' ? 'info' : 'warning'"
        :closable="false"
        show-icon
      >
        <template #title>
          <span class="payout-note"
            >{{ payoutModeLabel
            }}<HelpTip :content="payoutModeHelp" aria-label="打款模式与提现口径"
          /></span>
        </template>
      </InlineNotice>
      <div v-if="readinessItems.length" class="payout-readiness">
        <span class="payout-readiness__label">通道就绪</span>
        <span
          v-for="item in readinessItems"
          :key="item.key"
          class="payout-readiness__item"
          :class="item.ready ? 'is-ready' : 'is-not-ready'"
          >{{ item.label }}{{ item.ready ? '已就绪' : '未就绪' }}</span
        >
      </div>
    </div>

    <el-tabs v-model="tab" class="line-tabs" @tab-change="onTab">
      <el-tab-pane label="线长成员" name="managers">
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchManagers">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="keyword"
              clearable
              placeholder="姓名 / 手机 / 编号 / 组织"
              data-testid="line-manager-keyword-filter"
              @keyup.enter="searchManagers"
              @clear="searchManagers"
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <el-select v-model="mStatus" clearable placeholder="全部" @change="searchManagers">
              <el-option
                v-for="item in dictOptions('line_manager_status')"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="searchManagers">查询</el-button>
          </el-form-item>
        </el-form>

        <div class="table-scroll">
          <el-table
            :data="managers"
            v-loading="managersLoading"
            stripe
            border
            row-key="managerId"
            class="report-table"
            empty-text=" "
          >
            <template #empty
              ><el-empty
                v-if="managersHydrated && !managersLoading"
                :description="keyword.trim() ? `没有匹配「${keyword.trim()}」的线长` : '暂无线长'"
            /></template>
            <el-table-column prop="managerId" label="经理编号" width="100" class-name="col-text">
              <template #default="{ row }">
                <span class="cell-id">{{ row.managerId }}</span>
              </template>
            </el-table-column>
            <el-table-column label="姓名" width="110" class-name="col-text">
              <template #default="{ row }">{{ row.managerName || '无' }}</template>
            </el-table-column>
            <el-table-column
              label="手机"
              width="120"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">{{ maskPhoneDisplay(row.phone) || '—' }}</template>
            </el-table-column>
            <el-table-column
              prop="orgName"
              label="组织"
              min-width="110"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              prop="userId"
              label="绑定用户"
              width="110"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              label="微信 OpenID"
              min-width="140"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">{{ maskOpenid(row.wxOpenid) }}</template>
            </el-table-column>
            <el-table-column
              label="余额(元)"
              width="100"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.balanceCents) }}</template>
            </el-table-column>
            <el-table-column
              label="冻结(元)"
              width="100"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.frozenCents) }}</template>
            </el-table-column>
            <el-table-column
              label="绑柜"
              min-width="160"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ (row.deviceIds || []).join(', ') || '无' }}</template>
            </el-table-column>
            <el-table-column
              label="佣金比例"
              width="100"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                {{ bpsText(row.commissionRateBps) }}
              </template>
            </el-table-column>
            <el-table-column
              prop="commissionFixedCents"
              label="固定分/单"
              width="100"
              class-name="col-text"
              label-class-name="col-text"
            />
            <el-table-column
              prop="status"
              label="状态"
              width="90"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                  {{ displayLabel('line_manager_status', row.status, '未知状态') }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              label="创建时间"
              width="170"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column
              label="操作"
              width="140"
              align="center"
              class-name="col-action"
              fixed="right"
            >
              <template #default="{ row }">
                <TableActions
                  :actions="managerRowActions(row)"
                  :max-primary="2"
                  @action="(key) => onManagerRowAction(key, row)"
                />
              </template>
            </el-table-column>
          </el-table>
        </div>
        <PagePager
          :hydrated="managersHydrated"
          v-model:current-page="mPage"
          v-model:page-size="mSize"
          :total="mTotal"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadManagers"
          @size-change="onManagerSizeChange"
        />
      </el-tab-pane>

      <el-tab-pane label="提现审核" name="withdraws">
        <InlineNotice
          v-if="focusWithdrawId"
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          data-testid="line-withdraw-focus"
          :title="`定位提现单 ${focusWithdrawId}：已按单号过滤并高亮该行；清空关键词可查看全部提现`"
        />
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchWithdraws">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="withdrawKeyword"
              clearable
              placeholder="单号 / 业务单号 / 线长姓名 / 线长编号"
              data-testid="line-withdraw-keyword-filter"
              @keyup.enter="searchWithdraws"
              @clear="searchWithdraws"
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <el-select v-model="wStatus" clearable placeholder="全部" @change="searchWithdraws">
              <el-option
                v-for="item in withdrawStatusOptions"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="searchWithdraws">查询</el-button>
          </el-form-item>
        </el-form>

        <div class="table-scroll">
          <el-table
            ref="wdTableRef"
            :data="withdraws"
            v-loading="withdrawsLoading"
            stripe
            border
            row-key="requestId"
            :row-class-name="withdrawRowClassName"
            class="report-table"
            empty-text=" "
            @selection-change="onWdSelectionChange"
          >
            <template #empty
              ><el-empty
                v-if="withdrawsHydrated && !withdrawsLoading"
                :description="
                  withdrawKeyword.trim()
                    ? `没有匹配「${withdrawKeyword.trim()}」的提现申请`
                    : '暂无提现申请'
                "
            /></template>
            <el-table-column
              type="selection"
              width="48"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              prop="requestId"
              label="单号"
              width="80"
              class-name="col-text"
              label-class-name="col-text"
            />
            <el-table-column
              prop="requestNo"
              label="业务单号"
              min-width="160"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">
                <span class="cell-id">{{ displayBizNo(row.requestNo) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              prop="managerName"
              label="线长"
              width="100"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              label="手机"
              width="120"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">{{ maskPhoneDisplay(row.phone) || '—' }}</template>
            </el-table-column>
            <el-table-column
              label="收款方"
              min-width="160"
              class-name="col-text"
              label-class-name="col-text"
            >
              <!-- V307 收款方快照（只读对账用）：户名 + 掩码账号 + 开户行 -->
              <template #default="{ row }">
                <template v-if="row.payeeAccountName || row.payeeAccountNoMask">
                  <div class="payee-cell">
                    <span class="payee-cell__name">{{ row.payeeAccountName || '—' }}</span>
                    <span class="payee-cell__meta">
                      {{
                        row.payeeAccountType === 'COMPANY' ||
                        row.payeeAccountType === 'PAYEE_TYPE_COMPANY'
                          ? '对公'
                          : row.payeeAccountType === 'PERSONAL' ||
                              row.payeeAccountType === 'PAYEE_TYPE_PERSONAL'
                            ? '对私'
                            : '账户类型未知'
                      }}
                      {{ row.payeeAccountNoMask || '' }}
                      {{ row.payeeBankName || '' }}
                    </span>
                  </div>
                </template>
                <template v-else>—</template>
              </template>
            </el-table-column>
            <el-table-column
              label="金额(元)"
              width="100"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
            </el-table-column>
            <el-table-column
              label="手续费"
              width="90"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{
                row.feeCents == null
                  ? '未统计'
                  : yuan(row.feeCents) + (Number(row.feeCents) === 0 ? '（免收）' : '')
              }}</template>
            </el-table-column>
            <el-table-column
              prop="status"
              label="状态"
              width="120"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ withdrawStatusLabel(row.status) }}</template>
            </el-table-column>
            <el-table-column
              label="通道"
              width="120"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{
                displayLabel('pay_channel', row.payChannel, '未知')
              }}</template>
            </el-table-column>
            <el-table-column
              prop="payoutRef"
              label="回执"
              min-width="140"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ displayBizNo(row.payoutRef, '无') }}</template>
            </el-table-column>
            <el-table-column
              label="渠道对账"
              min-width="150"
              class-name="col-status"
              label-class-name="col-status"
            >
              <!-- V307 渠道对账字段：真实出款后的渠道单号 + 我方幂等键（渠道侧商户单号） -->
              <template #default="{ row }">
                <template v-if="row.channelOrderNo || row.idemKey">
                  <div class="payee-cell">
                    <span class="payee-cell__name">{{ displayBizNo(row.channelOrderNo) }}</span>
                    <span v-if="row.idemKey" class="payee-cell__meta">{{
                      displayBizNo(row.idemKey)
                    }}</span>
                  </div>
                </template>
                <template v-else>—</template>
              </template>
            </el-table-column>
            <el-table-column
              prop="payoutMessage"
              label="打款说明"
              min-width="140"
              class-name="col-text"
              label-class-name="col-text"
            />
            <el-table-column
              prop="reviewRemark"
              label="审核备注"
              min-width="120"
              class-name="col-text"
              label-class-name="col-text"
            />
            <el-table-column
              label="申请时间"
              width="170"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column
              label="打款时间"
              width="170"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ formatDateTime(row.paidAt) }}</template>
            </el-table-column>
            <el-table-column
              v-if="showWithdrawActionColumn"
              label="操作"
              width="260"
              align="center"
              class-name="col-action"
              fixed="right"
            >
              <template #default="{ row }">
                <!-- §12 #90：行级在途守卫，防同一行「确认弹窗未开/已关、响应未回」期间连点重复出账 -->
                <template v-if="canReviewWithdraw(row)">
                  <el-button
                    link
                    type="success"
                    :disabled="withdrawRowBusy(row)"
                    @click="review(row, true)"
                    >通过并打款</el-button
                  >
                  <el-button
                    link
                    type="danger"
                    :disabled="withdrawRowBusy(row)"
                    @click="review(row, false)"
                    >驳回</el-button
                  >
                </template>
                <template v-else-if="canRetryWithdrawPayout(row)">
                  <el-button
                    link
                    type="primary"
                    :disabled="withdrawRowBusy(row)"
                    @click="payout(row)"
                    >重试打款</el-button
                  >
                  <el-button
                    v-if="canCancelFailedWithdraw(row)"
                    link
                    type="danger"
                    :disabled="withdrawRowBusy(row)"
                    @click="cancelFailed(row)"
                    >取消解冻</el-button
                  >
                </template>
              </template>
            </el-table-column>
          </el-table>
        </div>
        <PagePager
          :hydrated="withdrawsHydrated"
          v-model:current-page="wPage"
          v-model:page-size="wSize"
          :total="wTotal"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadWithdraws"
          @size-change="onWithdrawSizeChange"
        />
      </el-tab-pane>

      <el-tab-pane label="地推任务" name="promo">
        <div class="org-toolbar" style="margin-bottom: 12px">
          <el-input
            v-model="promoKeyword"
            clearable
            placeholder="任务 / 标题 / 线路编码 / 线长编号"
            data-testid="line-promo-keyword-filter"
            style="width: 300px"
            @keyup.enter="searchPromo"
            @clear="searchPromo"
          />
          <el-button type="primary" size="small" @click="searchPromo">查询</el-button>
          <el-button
            v-hasPermi="['ops:line-manager:edit']"
            type="primary"
            size="small"
            @click="openPromoCreate"
            >新建任务</el-button
          >
          <el-button size="small" @click="loadPromoTasks">刷新</el-button>
        </div>
        <el-table
          v-loading="promoLoading"
          :data="promoTasks"
          stripe
          border
          row-key="taskId"
          empty-text=" "
        >
          <template #empty>
            <el-empty
              v-if="promoHydrated && !promoLoading"
              :description="
                promoKeyword.trim()
                  ? `没有匹配「${promoKeyword.trim()}」的地推任务`
                  : '暂无地推任务'
              "
            />
          </template>
          <el-table-column
            type="selection"
            width="48"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column prop="taskId" label="编号" width="70" />
          <el-table-column prop="managerId" label="线长ID" width="90" />
          <el-table-column prop="title" label="任务" min-width="140" />
          <el-table-column prop="routeCode" label="线路" width="100" />
          <el-table-column label="进度" width="110">
            <template #default="{ row }">{{ row.doneQty }}/{{ row.targetQty }}</template>
          </el-table-column>
          <el-table-column
            label="奖金(元)"
            width="100"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuan(row.bountyCents) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="90">
            <template #default="{ row }">{{ promoStatusLabel(row.status) }}</template>
          </el-table-column>
          <el-table-column label="截止" width="110">
            <template #default="{ row }">{{ row.dueDate || '' }}</template>
          </el-table-column>
        </el-table>
        <PagePager
          :hydrated="promoHydrated"
          v-model:current-page="promoPage"
          v-model:page-size="promoSize"
          :total="promoTotal"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @current-change="loadPromoTasks"
          @size-change="onPromoSizeChange"
        />
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="createVisible" title="新建线长" class="dialog-wide" destroy-on-close>
      <el-form label-width="auto">
        <div class="form-group-title">身份信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="姓名" required>
              <el-input v-model="form.managerName" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="手机号" required>
              <el-input v-model="form.phone" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="所属组织">
              <el-input v-model="form.orgName" placeholder="如 城东地推组" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="关联用户编号">
              <el-input v-model="form.userId" placeholder="可不填，填商户小程序里的用户编号" />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="微信收款账号">
              <el-input
                v-model="form.wxOpenid"
                placeholder="用于提现到微信零钱，可从提现记录复制"
              />
              <HelpTip
                content="该账号在微信侧的收款标识，提现打款到对应零钱账户"
                aria-label="微信收款账号说明"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">佣金计提</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="佣金比例(%)">
              <el-input-number
                v-model="commissionPercent"
                :min="0"
                :max="50"
                :step="0.1"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
              <div class="field-hint">按成交金额计提，如填 2 表示抽 2%</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="每单固定佣金(元)">
              <el-input-number
                v-model="commissionFixedYuan"
                :min="0"
                :max="1000"
                :step="0.5"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
              <div class="field-hint">每完成一单额外给固定金额，不填按 0 计</div>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="create">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="bindVisible" title="绑柜" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="线长"
          >{{ bindTarget?.managerName }} · {{ maskPhoneDisplay(bindTarget?.phone) }}</el-form-item
        >
        <el-form-item label="设备" required>
          <el-select
            v-model="bindDeviceId"
            filterable
            clearable
            placeholder="从设备列表选择"
            style="width: 100%"
          >
            <el-option
              v-for="d in deviceOptions"
              :key="d.deviceId"
              :label="`${d.deviceName || '未命名设备'}（编号 ${d.deviceId}）`"
              :value="d.deviceId"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="bindVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="confirmBind">确定</el-button>
      </template>
    </el-dialog>

    <!-- G2-13 发现修复：解绑此前无 UI 入口（后端 DELETE 存在、前端无调用点） -->
    <el-dialog v-model="unbindDlgVisible" title="解绑柜机" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="线长"
          >{{ unbindTarget?.managerName }} ·
          {{ maskPhoneDisplay(unbindTarget?.phone) }}</el-form-item
        >
        <el-form-item label="柜机" required>
          <el-select v-model="unbindDeviceId" placeholder="选择要解绑的柜机" style="width: 100%">
            <el-option v-for="d in unbindTarget?.deviceIds || []" :key="d" :label="d" :value="d" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="unbindDlgVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="confirmUnbind">确认解绑</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="identityDlgVisible" title="线长身份核验" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="线长"
          >{{ identityTarget?.managerName }} ·
          {{ maskPhoneDisplay(identityTarget?.phone) }}</el-form-item
        >
        <el-form-item label="实名姓名" required>
          <el-input v-model="identityForm.realName" placeholder="须与身份证姓名一致" />
        </el-form-item>
        <el-form-item label="身份证号" required>
          <el-input v-model="identityForm.idCard" placeholder="仅用于本次二要素核验，系统不留存" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="identityDlgVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitIdentityVerify"
          >核验并保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="accountsDlgVisible" title="收款账户" class="dialog-wide" destroy-on-close>
      <el-alert
        v-if="!accountsTarget?.identityVerifiedAt"
        type="warning"
        :closable="false"
        class="scope-alert"
        title="该线长尚未完成身份核验：配置对私账户前请先核验（户名必须与实名姓名一致）"
      />
      <el-form v-if="!accountsTarget?.identityVerifiedAt" label-width="auto" inline>
        <el-form-item label="实名姓名">
          <el-input v-model="identityForm.realName" placeholder="与身份证一致" />
        </el-form-item>
        <el-form-item label="身份证号">
          <el-input v-model="identityForm.idCard" placeholder="仅本次核验使用，不留存" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="submitIdentityVerify"
            >核验并保存</el-button
          >
        </el-form-item>
      </el-form>
      <el-table :data="payoutAccounts" size="small" v-loading="accountsLoading">
        <el-table-column label="类型" width="90">
          <template #default="{ row }">{{
            row.accountType === 'PAYEE_TYPE_COMPANY' ? '对公' : '对私'
          }}</template>
        </el-table-column>
        <el-table-column prop="channel" label="通道" width="90" />
        <el-table-column prop="accountName" label="户名" min-width="140" />
        <el-table-column prop="accountNoMask" label="账号" min-width="150" />
        <el-table-column label="默认" width="70">
          <template #default="{ row }">{{ row.isDefault ? '是' : '' }}</template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="90" />
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="!row.isDefault && row.status === 'ACTIVE'"
              link
              type="primary"
              @click="setPayoutDefault(row)"
              >设默认</el-button
            >
            <el-button
              v-if="row.status === 'ACTIVE'"
              link
              type="danger"
              @click="disablePayoutAccount(row)"
              >停用</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-divider />
      <el-form label-width="auto" inline>
        <el-form-item label="通道">
          <el-select v-model="payoutForm.channel" style="width: 120px">
            <el-option label="支付宝" value="ALIPAY" />
          </el-select>
        </el-form-item>
        <el-form-item label="户名">
          <el-input v-model="payoutForm.accountName" style="width: 200px" />
        </el-form-item>
        <el-form-item label="支付宝账号">
          <el-input
            v-model="payoutForm.accountNo"
            style="width: 220px"
            placeholder="16 位支付宝用户 ID（UID）"
          />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="payoutForm.asDefault">设为默认</el-checkbox>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" @click="submitPayoutCreate"
            >新增账户</el-button
          >
        </el-form-item>
      </el-form>
    </el-dialog>

    <ResizableDrawer
      v-model="ledgerVisible"
      title="钱包流水"
      storage-key="admin.drawer.lineManager.ledger"
      :default-width="520"
      :min-width="420"
    >
      <el-table v-loading="!ledgerHydrated" :data="ledgers" size="small" stripe empty-text=" ">
        <template #empty>
          <el-empty v-if="ledgerHydrated" description="暂无流水" :image-size="64" />
        </template>
        <el-table-column
          label="类型"
          width="130"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{
            displayLabel('wallet_entry_type', row.entryType, '未知')
          }}</template>
        </el-table-column>
        <el-table-column
          label="变动(元)"
          width="100"
          align="center"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column
          label="余额后"
          width="100"
          align="center"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.balanceAfter) }}</template>
        </el-table-column>
        <el-table-column
          label="冻结后"
          width="100"
          align="center"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.frozenAfter) }}</template>
        </el-table-column>
        <el-table-column
          label="关联"
          width="110"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{
            displayLabel('wallet_ref_type', row.refType, '未知')
          }}</template>
        </el-table-column>
        <el-table-column
          prop="remark"
          label="备注"
          min-width="140"
          class-name="col-text"
          label-class-name="col-text"
        />
        <el-table-column
          label="时间"
          width="160"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </ResizableDrawer>

    <ResizableDrawer
      v-model="kpiVisible"
      :title="`线路业绩 · ${kpiTitle}`"
      storage-key="admin.drawer.lineManager.kpi"
      :default-width="560"
      :min-width="420"
    >
      <div v-loading="!kpiHydrated" class="kpi-box">
        <p>成交总额 {{ yuan(kpi?.gmvCents) }} · 佣金 {{ yuan(kpi?.commissionCents) }}</p>
        <p>
          绑柜 {{ reportCountText(kpi?.deviceCount) }} · 有数天数
          {{ reportCountText(kpi?.activeDays) }}
        </p>
        <el-table :data="kpi?.dailies || []" size="small" stripe max-height="360">
          <el-table-column prop="bizDate" label="日期" width="120" />
          <el-table-column label="成交总额" width="100">
            <template #default="{ row }">{{ yuan(row.gmvCents) }}</template>
          </el-table-column>
          <el-table-column label="佣金" width="100">
            <template #default="{ row }">{{ yuan(row.commissionCents) }}</template>
          </el-table-column>
          <el-table-column prop="orderCount" label="单量" width="80" />
          <el-table-column
            label="客单价"
            width="100"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{
                row.orderCount != null && row.orderCount > 0 && row.gmvCents != null
                  ? yuan(Math.round(Number(row.gmvCents) / Number(row.orderCount)))
                  : '未统计'
              }}
            </template>
          </el-table-column>
          <el-table-column label="佣金率" width="90">
            <template #default="{ row }">
              {{ reportRateText(row.commissionCents, row.gmvCents) }}
            </template>
          </el-table-column>
        </el-table>
      </div>
    </ResizableDrawer>

    <el-dialog v-model="promoVisible" title="新建地推任务" class="dialog-wide" destroy-on-close>
      <el-form label-width="auto">
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="线长编号" required>
              <el-input-number v-model="promoForm.managerId" :min="1" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="任务标题" required>
              <el-input v-model="promoForm.title" placeholder="如 城东片区新柜铺设" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="线路">
              <!-- 2026-12-21：手输改线路下拉（选项=线路管理 routeName）；
                   接口失败/无权限时 allow-create 退化为原手输「线路编号或片区名」 -->
              <el-select
                v-model="promoForm.routeCode"
                filterable
                clearable
                allow-create
                default-first-option
                :loading="routeOptionsLoading"
                placeholder="选择线路或输入片区名"
                style="width: 100%"
              >
                <el-option
                  v-for="r in routeOptions"
                  :key="r.id"
                  :label="r.routeName"
                  :value="r.routeName"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="目标数量">
              <el-input-number v-model="promoForm.targetQty" :min="0" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="奖金(元)">
              <el-input-number
                v-model="bountyYuan"
                :min="0"
                :step="1"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
              <div class="field-hint">任务变为「已完成」后，赏金入账线长钱包（幂等，不重复发）</div>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="promoVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="savePromo">创建</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import PagePager from '@/components/PagePager.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import HelpTip from '@/components/HelpTip.vue';
import TableActions, { type TableAction } from '@/components/TableActions.vue';
import { Refresh, View, TrendCharts, Link, Wallet, Money, User } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { useAdminListTable } from '@/composables/useAdminListTable';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { useDictOptions } from '@/composables/useDictOptions';
import { bpsText, yuanText as yuan, yuanToCents, centsToYuanNumber } from '@/utils/display';
import { maskPhoneDisplay } from '@/utils/phone-mask'; // 钱包/佣金/KPI 缺失显未统计，不假 ¥0.00
import {
  payoutModeConfirmText,
  payoutModeKind,
  payoutModeLabel as resolvePayoutModeLabel,
  type PayoutModeInfo
} from '@/utils/payout-mode';
import { reportCountText, reportRateText, sumKnown } from '@/utils/report-metrics';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import {
  buildLineWithdrawReviewBody,
  canCancelFailedLineWithdraw,
  canReviewLineWithdraw,
  canRetryLineWithdrawPayout,
  runFundReviewBatch
} from '@/utils/money-ui-contracts';

const loadSeq = createLoadSeq();

interface Manager {
  managerId: number;
  managerName: string;
  phone: string;
  orgName?: string;
  userId?: number;
  wxOpenid?: string;
  balanceCents?: number;
  frozenCents?: number;
  deviceIds?: string[];
  commissionRateBps?: number;
  commissionFixedCents?: number;
  identityVerifiedAt?: string;
  status?: string;
  createdAt?: string;
}

interface PayoutAccountRow {
  accountId: number;
  accountType: string;
  channel: string;
  accountName: string;
  accountNoMask: string;
  isDefault?: boolean;
  status: string;
  createdAt?: string;
}

interface Withdraw {
  requestId: number;
  requestNo: string;
  managerName?: string;
  phone?: string;
  amountCents: number;
  feeCents?: number | null;
  status: string;
  payChannel?: string;
  payoutRef?: string;
  payoutMessage?: string;
  reviewRemark?: string;
  createdAt?: string;
  paidAt?: string;
}

interface LedgerRow {
  entryType?: string;
  amountCents?: number;
  balanceAfter?: number;
  frozenAfter?: number;
  refType?: string;
  remark?: string;
  createdAt?: string;
}

interface KpiDaily {
  bizDate?: string;
  gmvCents?: number;
  commissionCents?: number;
  orderCount?: number;
}

interface ManagerKpi {
  gmvCents?: number;
  commissionCents?: number;
  deviceCount?: number;
  activeDays?: number;
  dailies?: KpiDaily[];
}

interface PromoTask {
  taskId?: number;
  managerId?: number;
  title?: string;
  routeCode?: string;
  doneQty?: number;
  targetQty?: number;
  bountyCents?: number;
  status?: string;
  dueDate?: string;
}

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
// 审批待办深链 ?tab=withdraws&requestId=：此前不读 query，落到线长成员 tab 找不到提现单。
const LINE_TABS = ['managers', 'promo', 'withdraws'] as const;
function tabFromRoute(): string {
  const q = typeof route.query.tab === 'string' ? route.query.tab : '';
  return (LINE_TABS as readonly string[]).includes(q) ? q : 'managers';
}
const tab = ref(tabFromRoute());
const focusWithdrawId = ref(
  typeof route.query.requestId === 'string' ? route.query.requestId.trim() : ''
);
function withdrawRowClassName({ row }: { row: Withdraw }) {
  return focusWithdrawId.value && String(row.requestId) === focusWithdrawId.value
    ? 'is-highlight-row'
    : '';
}
type PayoutMode = PayoutModeInfo;
const PAYOUT_CHANNEL_LABELS: Record<string, string> = {
  WECHAT: '微信零钱',
  ALIPAY: '支付宝'
};
const PAYOUT_CHANNEL_ORDER = ['WECHAT', 'ALIPAY'];
const payoutMode = ref<PayoutMode | null>(null);
const payoutModeLabel = computed(() => resolvePayoutModeLabel(payoutMode.value));
const payoutModeHelp = computed(() => {
  const note = payoutMode.value?.note?.trim();
  const rule =
    '记账打款=审核通过仅标记成功、不向渠道真实转账；真实出款需所选通道（微信零钱/支付宝）就绪。手续费按系统参数计，已成立的提现单按申请时费率快照计，调价不追溯。审核通过后由所选通道随即发起，本系统逐单审核打款、无批量出款截单时点；赏金入线长钱包幂等，不重复发放。';
  return note ? `${note}\n${rule}` : rule;
});
const readinessItems = computed(() =>
  Object.entries(payoutMode.value?.channelReadiness ?? {})
    .map(([key, info]) => ({
      key,
      label: PAYOUT_CHANNEL_LABELS[key] ?? key,
      ready: Boolean(info?.ready)
    }))
    .sort(
      (a, b) =>
        (PAYOUT_CHANNEL_ORDER.indexOf(a.key) + 1 || 99) -
        (PAYOUT_CHANNEL_ORDER.indexOf(b.key) + 1 || 99)
    )
);
const managersLoading = ref(false);
let managersLoadingInflight = 0;
const withdrawsLoading = ref(false);
let withdrawsLoadingInflight = 0;
const managersHydrated = ref(false);
const withdrawsHydrated = ref(false);
const saving = ref(false);
// 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示

const managers = ref<Manager[]>([]);
const mPage = ref(1);
const mSize = ref(20);
const mTotal = ref(0);
const keyword = ref('');
const mStatus = ref('');
const withdraws = ref<Withdraw[]>([]);
const wPage = ref(1);
const wSize = ref(20);
const wTotal = ref(0);
// 工作台「线长待审提现」下钻 ?tab=withdraws&status=PENDING_REVIEW：此前不读 status
const wStatus = ref(
  typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : ''
);
/** 提现关键词：深链 requestId 直接落入关键词做服务端过滤（不再只高亮当前页）。 */
const withdrawKeyword = ref(focusWithdrawId.value);
/** 地推任务关键词（后端 keyword）。 */
const promoKeyword = ref('');

// 审计 P2-15：状态门闩/审核体一律走 money-ui-contracts（原手写与商户提现逐行重复，会改漏）
function canReviewWithdraw(row: Withdraw) {
  return canReviewLineWithdraw(row.status, auth.hasPerm('ops:line-withdraw:review'));
}

function canRetryWithdrawPayout(row: Withdraw) {
  return canRetryLineWithdrawPayout(row.status, auth.hasPerm('ops:line-withdraw:review'));
}

function canCancelFailedWithdraw(row: Withdraw) {
  return canCancelFailedLineWithdraw(row.status, auth.hasPerm('ops:line-withdraw:review'));
}

/** §12 #90：提现行级在途守卫——被操作行的按钮置灰，成败（含取消弹窗）都复位，其他行不受影响 */
const withdrawBusyIds = reactive(new Set<number>());

function withdrawRowBusy(row: Withdraw) {
  return withdrawBusyIds.has(row.requestId);
}

/** 当前页无可操作行时隐藏操作列，避免终态列表整列空白 */
const showWithdrawActionColumn = computed(() =>
  withdraws.value.some(
    (row: Withdraw) =>
      canReviewWithdraw(row) || canRetryWithdrawPayout(row) || canCancelFailedWithdraw(row)
  )
);

const createVisible = ref(false);
const bindVisible = ref(false);
const bindTarget = ref<Manager | null>(null);
const bindDeviceId = ref('');
const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const ledgerVisible = ref(false);
const ledgerHydrated = ref(false);
const ledgers = ref<LedgerRow[]>([]);
const kpiVisible = ref(false);
const kpiHydrated = ref(false);
const kpiTitle = ref('');
const kpi = ref<ManagerKpi | null>(null);
const promoTasks = ref<PromoTask[]>([]);
const promoPage = ref(1);
const promoSize = ref(20);
const promoTotal = ref(0);
const promoLoading = ref(false);
const promoHydrated = ref(false);
const promoVisible = ref(false);
const promoForm = reactive({
  managerId: 1,
  title: '',
  routeCode: '',
  targetQty: 10,
  bountyCents: 0
});
/* 地推奖金同样按「元」录入、按「分」存储（后端契约不变） */
const bountyYuan = computed({
  get: () => centsToYuanNumber(promoForm.bountyCents),
  set: (v: number | undefined) => {
    promoForm.bountyCents = v == null ? 0 : (yuanToCents(v) ?? 0);
  }
});
const form = reactive({
  managerName: '',
  phone: '',
  orgName: '',
  wxOpenid: '',
  userId: '',
  commissionRateBps: 200,
  commissionFixedCents: 0
});
/* 录入按业务口径（百分比 / 元），存储仍是后端契约（万分比 / 分）：
   佣金列表列本来就按 % 展示（commissionRateBps/100），表单若直接填 200 会与列表显示对不上。 */
const commissionPercent = computed({
  get: () => (Number(form.commissionRateBps) || 0) / 100,
  set: (v: number | undefined) => {
    form.commissionRateBps = v == null ? 0 : Math.round(v * 100);
  }
});
const commissionFixedYuan = computed({
  get: () => centsToYuanNumber(form.commissionFixedCents),
  set: (v: number | undefined) => {
    form.commissionFixedCents = v == null ? 0 : (yuanToCents(v) ?? 0);
  }
});
const wdBatchLoading = ref<'approve' | 'reject' | ''>('');

const {
  tableRef: wdTableRef,
  hasSelection: wdHasSelection,
  onSelectionChange: onWdSelectionChange,
  pickSelected: pickWdSelected,
  clearSelection: clearWdSelection
} = useAdminListTable<Withdraw>((r) => r.requestId);

const withdrawStatusOptions = useDictOptions('line_withdraw_status');

function maskOpenid(v?: string | null): string {
  if (!v) return '—';
  return v.length <= 8 ? '****' : `${v.slice(0, 4)}****${v.slice(-4)}`;
}
function withdrawStatusLabel(s?: string) {
  return displayLabel('line_withdraw_status', s, '未知状态');
}

function promoStatusLabel(s?: string) {
  const code = String(s || '').toUpperCase();
  return (
    ({ OPEN: '进行中', DONE: '已完成', CANCELLED: '已取消' } as Record<string, string>)[code] ||
    '未知状态'
  );
}

async function loadManagers() {
  const seq = loadSeq.begin('loadManagers');
  managersLoading.value = true;
  managersLoadingInflight += 1;
  try {
    const q = new URLSearchParams({ page: String(mPage.value - 1), size: String(mSize.value) });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (mStatus.value) q.set('status', mStatus.value);
    const res = await api.request<{ items: Manager[]; total: number }>(
      AdminEndpoints.lineManagersList(q),
      'GET'
    );
    // R11-A-N2：成功路径也须判代际（守卫只挂 catch 会放旧响应回写列表）
    if (!loadSeq.isCurrent(seq, 'loadManagers')) return;
    managers.value = res.items || [];
    mTotal.value = Number(res.total || 0);
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadManagers')) return;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    managersLoadingInflight = Math.max(0, managersLoadingInflight - 1);
    if (managersLoadingInflight === 0) managersLoading.value = false;
    if (loadSeq.isCurrent(seq, 'loadManagers')) managersHydrated.value = true;
  }
}

async function loadWithdraws() {
  const seq = loadSeq.begin('loadWithdraws');
  withdrawsLoading.value = true;
  withdrawsLoadingInflight += 1;
  try {
    const q = new URLSearchParams({ page: String(wPage.value - 1), size: String(wSize.value) });
    if (wStatus.value) q.set('status', wStatus.value);
    if (withdrawKeyword.value.trim()) q.set('keyword', withdrawKeyword.value.trim());
    const res = await api.request<{ items: Withdraw[]; total: number }>(
      AdminEndpoints.lineWithdrawsList(q),
      'GET'
    );
    // R11-A-N2：成功路径也须判代际（守卫只挂 catch 会放旧响应回写列表并清勾选）
    if (!loadSeq.isCurrent(seq, 'loadWithdraws')) return;
    withdraws.value = res.items || [];
    wTotal.value = Number(res.total || 0);
    clearWdSelection();
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadWithdraws')) return;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    withdrawsLoadingInflight = Math.max(0, withdrawsLoadingInflight - 1);
    if (withdrawsLoadingInflight === 0) withdrawsLoading.value = false;
    if (loadSeq.isCurrent(seq, 'loadWithdraws')) {
      withdrawsHydrated.value = true;
    }
  }
}

function searchManagers() {
  mPage.value = 1;
  loadManagers();
}
function onManagerSizeChange() {
  mPage.value = 1;
  loadManagers();
}
function searchWithdraws() {
  wPage.value = 1;
  loadWithdraws();
}
function onWithdrawSizeChange() {
  wPage.value = 1;
  loadWithdraws();
}
function searchPromo() {
  promoPage.value = 1;
  loadPromoTasks();
}
function onPromoSizeChange() {
  promoPage.value = 1;
  loadPromoTasks();
}
function onTab() {
  const query: Record<string, string> = {};
  if (tab.value !== 'managers') query.tab = tab.value;
  if (focusWithdrawId.value) query.requestId = focusWithdrawId.value;
  if (wStatus.value) query.status = wStatus.value;
  void router.replace({ query });
  if (tab.value === 'managers') loadManagers();
  else if (tab.value === 'promo') loadPromoTasks();
  else loadWithdraws();
}

function applyRouteTab() {
  const next = tabFromRoute();
  const nextFocus = typeof route.query.requestId === 'string' ? route.query.requestId.trim() : '';
  const nextStatus =
    typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : '';
  const changed =
    next !== tab.value || nextFocus !== focusWithdrawId.value || nextStatus !== wStatus.value;
  tab.value = next;
  focusWithdrawId.value = nextFocus;
  wStatus.value = nextStatus;
  // 深链单号落关键词服务端过滤；无深链时不覆盖运营手输的提现关键词
  if (nextFocus) withdrawKeyword.value = nextFocus;
  return changed;
}
watch(
  () => [route.query.tab, route.query.requestId, route.query.status] as const,
  () => {
    if (applyRouteTab()) onTab();
  }
);
onActivated(() => {
  if (applyRouteTab()) onTab();
});
function reload() {
  void loadPayoutMode();
  onTab();
}

async function loadPayoutMode() {
  const seq = loadSeq.begin('loadPayoutMode');
  try {
    const mode = await api.request<PayoutMode>(AdminEndpoints.lineWithdrawsPayoutMode, 'GET');
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadPayoutMode')) return;
    payoutMode.value = mode;
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadPayoutMode')) return;
    payoutMode.value = {
      unknown: true,
      note: '无法读取打款模式；无法确认审核通过后是真实转账还是仅记账，请刷新页面确认后再审核'
    };
  }
}

function openCreate() {
  form.managerName = '';
  form.phone = '';
  form.orgName = '';
  form.wxOpenid = '';
  form.userId = '';
  form.commissionRateBps = 200;
  form.commissionFixedCents = 0;
  createVisible.value = true;
}

async function create() {
  if (saving.value) return;
  if (!form.managerName.trim() || !form.phone.trim()) {
    ElMessage.warning('姓名与手机必填');
    return;
  }
  if (form.userId && !/^\d+$/.test(form.userId.trim())) {
    ElMessage.warning('绑定用户须为数字用户编号');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.lineManagers, 'POST', {
      managerName: form.managerName,
      phone: form.phone,
      orgName: form.orgName || null,
      wxOpenid: form.wxOpenid || null,
      userId: form.userId ? Number(form.userId) : null,
      commissionRateBps: form.commissionRateBps,
      commissionFixedCents: form.commissionFixedCents
    });
    ElMessage.success('已创建');
    createVisible.value = false;
    await loadManagers();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败');
  } finally {
    saving.value = false;
  }
}

function openBind(row: Manager) {
  bindTarget.value = row;
  bindDeviceId.value = '';
  bindVisible.value = true;
  if (!deviceOptions.value.length) void loadDeviceOptions();
}

// ── G2-13 发现修复：解绑 UI 入口 + 线长身份核验 + 收款账户管理（CB-066） ──
const unbindDlgVisible = ref(false);
const unbindTarget = ref<Manager | null>(null);
const unbindDeviceId = ref('');
const identityDlgVisible = ref(false);
const identityTarget = ref<Manager | null>(null);
const identityForm = ref({ realName: '', idCard: '' });
const accountsDlgVisible = ref(false);
const accountsTarget = ref<Manager | null>(null);
const payoutAccounts = ref<PayoutAccountRow[]>([]);
const accountsLoading = ref(false);
const payoutForm = ref({
  accountType: 'PAYEE_TYPE_PERSONAL',
  channel: 'ALIPAY',
  accountName: '',
  accountNo: '',
  asDefault: true
});

function openUnbind(row: Manager) {
  unbindTarget.value = row;
  unbindDeviceId.value = '';
  unbindDlgVisible.value = true;
}

async function confirmUnbind() {
  if (!unbindTarget.value || !unbindDeviceId.value) {
    ElMessage.warning('请选择要解绑的柜机');
    return;
  }
  saving.value = true;
  try {
    await api.request(
      `${AdminEndpoints.lineManagerDevices(unbindTarget.value.managerId)}/${encodeURIComponent(unbindDeviceId.value)}`,
      'DELETE'
    );
    ElMessage.success('已解绑');
    unbindDlgVisible.value = false;
    await loadManagers();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  } finally {
    saving.value = false;
  }
}

function openIdentityVerify(row: Manager) {
  identityTarget.value = row;
  identityForm.value = { realName: '', idCard: '' };
  identityDlgVisible.value = true;
}

async function submitIdentityVerify() {
  if (!identityTarget.value) return;
  if (!identityForm.value.realName.trim() || !identityForm.value.idCard.trim()) {
    ElMessage.warning('请填写实名姓名与身份证号');
    return;
  }
  saving.value = true;
  try {
    await api.request(
      AdminEndpoints.lineManagerIdentityVerify(identityTarget.value.managerId),
      'POST',
      {
        realName: identityForm.value.realName.trim(),
        idCard: identityForm.value.idCard.trim()
      }
    );
    ElMessage.success('身份核验已通过');
    identityDlgVisible.value = false;
    await loadManagers();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  } finally {
    saving.value = false;
  }
}

function openAccounts(row: Manager) {
  accountsTarget.value = row;
  payoutForm.value = {
    accountType: 'PAYEE_TYPE_PERSONAL',
    channel: 'ALIPAY',
    accountName: '',
    accountNo: '',
    asDefault: true
  };
  accountsDlgVisible.value = true;
  void loadPayoutAccounts();
}

let accountsSeq = 0;
async function loadPayoutAccounts() {
  if (!accountsTarget.value) return;
  const targetId = accountsTarget.value.managerId;
  const seq = ++accountsSeq;
  accountsLoading.value = true;
  payoutAccounts.value = [];
  try {
    const data = await api.request<PayoutAccountRow[]>(
      AdminEndpoints.payoutAccountsList('LINE_MANAGER', targetId),
      'GET'
    );
    if (seq !== accountsSeq || accountsTarget.value?.managerId !== targetId) return;
    payoutAccounts.value = data;
  } catch (e: unknown) {
    if (seq !== accountsSeq) return;
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '加载收款账户失败'));
  } finally {
    if (seq === accountsSeq) accountsLoading.value = false;
  }
}

async function submitPayoutCreate() {
  if (!accountsTarget.value) return;
  if (
    payoutForm.value.accountType === 'PAYEE_TYPE_PERSONAL' &&
    !accountsTarget.value.identityVerifiedAt
  ) {
    ElMessage.warning('对私账户须先完成线长身份核验（户名须与实名姓名一致）');
    return;
  }
  if (!payoutForm.value.accountName.trim() || !payoutForm.value.accountNo.trim()) {
    ElMessage.warning('户名与账号必填');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.payoutAccountCreate, 'POST', {
      ownerType: 'LINE_MANAGER',
      ownerId: String(accountsTarget.value.managerId),
      accountType: payoutForm.value.accountType,
      channel: payoutForm.value.channel,
      accountName: payoutForm.value.accountName.trim(),
      accountNo: payoutForm.value.accountNo.trim(),
      asDefault: payoutForm.value.asDefault
    });
    ElMessage.success('收款账户已新增');
    await loadPayoutAccounts();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  } finally {
    saving.value = false;
  }
}

async function setPayoutDefault(row: PayoutAccountRow) {
  if (!accountsTarget.value) return;
  // 🔴 改默认收款账户比停用一个账户更不可逆（钱会改打到新账户），此前单击即生效；
  // 对齐同族 SettlementPayeesView 已有的确认口径
  try {
    await ElMessageBox.confirm(
      `确认把账户 ${row.accountNoMask} 设为该线长的默认收款账户？此后新发起的提现将默认打款到该账户。`,
      '设为默认收款账户',
      { type: 'warning', confirmButtonText: '设为默认', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.payoutAccountDefault(row.accountId), 'POST', {
      ownerType: 'LINE_MANAGER',
      ownerId: String(accountsTarget.value.managerId)
    });
    ElMessage.success('已设为默认');
    await loadPayoutAccounts();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  }
}

async function disablePayoutAccount(row: PayoutAccountRow) {
  if (!accountsTarget.value) return;
  try {
    await ElMessageBox.confirm(
      `确认停用该收款账户（${row.accountNoMask}）？停用只拦「新申请」，已成立的提现单照常打款。`,
      '停用收款账户',
      { type: 'warning', confirmButtonText: '确认停用', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.payoutAccountDisable(row.accountId), 'POST', {
      ownerType: 'LINE_MANAGER',
      ownerId: String(accountsTarget.value.managerId)
    });
    ElMessage.success('已停用');
    await loadPayoutAccounts();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  }
}

/** 主按钮只放全员可用的只读操作，编辑类操作收进「更多」并按权限过滤 */
function managerRowActions(_row: Manager): TableAction[] {
  const actions: TableAction[] = [
    { key: 'ledgers', label: '流水', icon: View, type: 'primary' },
    { key: 'kpi', label: '业绩', icon: TrendCharts }
  ];
  if (auth.hasPerm('ops:line-manager:edit')) {
    actions.push(
      { key: 'bind', label: '绑柜', icon: Link },
      { key: 'accounts', label: '收款账户', icon: Wallet },
      { key: 'adjust', label: '调账', icon: Wallet },
      { key: 'unbind', label: '解绑', icon: Link, divided: true },
      { key: 'identity', label: '身份核验', icon: User },
      { key: 'withdraw', label: '代提现', icon: Money, divided: true }
    );
  }
  return actions;
}

function onManagerRowAction(key: string, row: Manager) {
  if (key === 'ledgers') void showLedgers(row);
  else if (key === 'kpi') void showKpi(row);
  else if (key === 'bind') openBind(row);
  else if (key === 'adjust') void adjust(row);
  else if (key === 'withdraw') void proxyWithdraw(row);
  else if (key === 'unbind') openUnbind(row);
  else if (key === 'identity') openIdentityVerify(row);
  else if (key === 'accounts') openAccounts(row);
}

async function confirmBind() {
  if (!bindTarget.value || !bindDeviceId.value) {
    ElMessage.warning('请选择设备');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.lineManagerDevices(bindTarget.value.managerId), 'POST', {
      deviceId: bindDeviceId.value
    });
    ElMessage.success('已绑定');
    bindVisible.value = false;
    await loadManagers();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '失败');
  } finally {
    saving.value = false;
  }
}

// 2026-12-15 审查 P1-1：调账必须带幂等键 requestNo——后端原先每次 BizIds.nextNumeric() 新流水号，
// 网关 5xx / 浏览器超时后运营原样重试就是第二笔真实记账（两笔在审计里都合法）。
// 与下方代提现同构：prompt 流程每次重新输入金额，故按「线长 + 金额」缓存键，
// 结果未知时 10 分钟内重试复用同键，成功后清键。
const adjustKeys = new Map<string, { no: string; at: number }>();

function adjustRequestNo(managerId: string | number, amountCents: number): string {
  const key = `${managerId}:${amountCents}`;
  const cached = adjustKeys.get(key);
  if (cached && Date.now() - cached.at < PROXY_WITHDRAW_KEY_TTL_MS) {
    return cached.no;
  }
  const no = buildWithdrawRequestNo();
  adjustKeys.set(key, { no, at: Date.now() });
  return no;
}

async function adjust(row: Manager) {
  try {
    const { value } = await ElMessageBox.prompt('调账金额（元，可负）', '调账', {
      inputPattern: /^-?\d+(\.\d{1,2})?$/,
      inputErrorMessage: '请输入金额'
    });
    const amountCents = yuanToCents(value);
    if (amountCents == null || amountCents === 0) {
      ElMessage.warning('请输入非零金额');
      return;
    }
    await ElMessageBox.confirm(
      `确认对线长 ${row.managerName || row.managerId} 调账 ${yuan(amountCents)}？该操作将写入审计日志。`,
      '调账二次确认',
      { type: 'warning', confirmButtonText: '确认调账', cancelButtonText: '取消' }
    );
    await api.request(AdminEndpoints.lineManagerAdjust(row.managerId), 'POST', {
      amountCents,
      remark: '运营调账',
      requestNo: adjustRequestNo(row.managerId, amountCents)
    });
    adjustKeys.delete(`${row.managerId}:${amountCents}`);
    ElMessage.success('已调账');
    await loadManagers();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  }
}

let ledgerSeq = 0;
async function showLedgers(row: Manager) {
  const seq = ++ledgerSeq;
  ledgers.value = [];
  ledgerHydrated.value = false;
  ledgerVisible.value = true;
  try {
    const data = await api.request<LedgerRow[]>(
      AdminEndpoints.lineManagerLedgers(row.managerId),
      'GET'
    );
    if (seq !== ledgerSeq) return;
    ledgers.value = data;
  } catch (e) {
    if (seq !== ledgerSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '加载流水失败');
    ledgers.value = [];
  } finally {
    if (seq === ledgerSeq) ledgerHydrated.value = true;
  }
}

let kpiSeq = 0;
async function showKpi(row: Manager) {
  const seq = ++kpiSeq;
  kpi.value = null;
  kpiTitle.value = `${row.managerName || row.managerId}`;
  kpiVisible.value = true;
  kpiHydrated.value = false;
  try {
    const data = await api.request<ManagerKpi>(AdminEndpoints.lineManagerKpi(row.managerId), 'GET');
    if (seq !== kpiSeq) return;
    kpi.value = data;
  } catch (e) {
    if (seq !== kpiSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '加载 KPI 失败');
  } finally {
    if (seq === kpiSeq) kpiHydrated.value = true;
  }
}

async function loadPromoTasks() {
  const seq = loadSeq.begin('loadPromoTasks');
  promoLoading.value = true;
  try {
    const q = new URLSearchParams({
      page: String(promoPage.value - 1),
      size: String(promoSize.value)
    });
    if (promoKeyword.value.trim()) q.set('keyword', promoKeyword.value.trim());
    const res = await api.request<{ items: PromoTask[]; total: number }>(
      AdminEndpoints.linePromoTasksList(q),
      'GET'
    );
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadPromoTasks')) return;
    promoTasks.value = res.items || [];
    promoTotal.value = Number(res.total || 0);
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadPromoTasks')) return;
    ElMessage.error(e instanceof Error ? e.message : '加载地推任务失败');
  } finally {
    if (!loadSeq.isCurrent(seq, 'loadPromoTasks')) return;
    promoHydrated.value = true;
    promoLoading.value = false;
  }
}

function openPromoCreate() {
  const firstManagerId = managers.value[0]?.managerId;
  if (firstManagerId == null) {
    ElMessage.warning('暂无线长，请先创建线长账号');
    return;
  }
  Object.assign(promoForm, {
    managerId: firstManagerId,
    title: '',
    routeCode: '',
    targetQty: 10,
    bountyCents: 0
  });
  void loadRouteOptions();
  promoVisible.value = true;
}

/** ⑤ 线路下拉选项（2026-12-21）：GET /line-routes（线路管理页同源）。
 *  失败留空 ⇒ el-select allow-create 退化为原手输行为，不挡建任务。 */
const routeOptions = ref<Array<{ id: number; routeName: string }>>([]);
const routeOptionsLoading = ref(false);
async function loadRouteOptions() {
  if (routeOptions.value.length || !auth.hasPerm('ops:replenishment:list')) return;
  routeOptionsLoading.value = true;
  try {
    const all =
      (await api.request<Array<{ id: number; routeName: string; status?: string }>>(
        AdminEndpoints.lineRoutes,
        'GET'
      )) || [];
    routeOptions.value = all.filter((r) => (r.status || 'ACTIVE') !== 'ARCHIVED');
  } catch {
    routeOptions.value = [];
  } finally {
    routeOptionsLoading.value = false;
  }
}

async function savePromo() {
  if (!promoForm.title.trim() || !promoForm.managerId) {
    ElMessage.warning('请填写线长与标题');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.linePromoTasks, 'POST', { ...promoForm });
    ElMessage.success('已创建');
    promoVisible.value = false;
    await loadPromoTasks();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败');
  } finally {
    saving.value = false;
  }
}

// 2026-12-12：代提现必须带幂等键 requestNo（后端按 requestNo 回放去重）。
// 本页是 prompt 流程（每次点都重新输入金额），故按「线长 + 金额」缓存键：
// 结果未知（超时/网络错误）时 10 分钟内重试复用同键，成功后清键——避免「再点一次」变成第二笔真实提现。
const proxyWithdrawKeys = new Map<string, { no: string; at: number }>();
const PROXY_WITHDRAW_KEY_TTL_MS = 10 * 60 * 1000;

/** 纯数字（毫秒 + 6 位随机），与商户端 buildWalletWithdrawRequestNo 同口径；后端 @Size(max=64)。 */
function buildWithdrawRequestNo(): string {
  return `${Date.now()}${String(Math.floor(Math.random() * 1_000_000)).padStart(6, '0')}`;
}

function proxyWithdrawRequestNo(managerId: string | number, amountCents: number): string {
  const key = `${managerId}:${amountCents}`;
  const cached = proxyWithdrawKeys.get(key);
  if (cached && Date.now() - cached.at < PROXY_WITHDRAW_KEY_TTL_MS) {
    return cached.no;
  }
  const no = buildWithdrawRequestNo();
  proxyWithdrawKeys.set(key, { no, at: Date.now() });
  return no;
}

async function proxyWithdraw(row: Manager) {
  try {
    const { value } = await ElMessageBox.prompt('代发起提现金额（元）', '代提现', {
      inputPattern: /^\d+(\.\d{1,2})?$/,
      inputErrorMessage: '请输入金额'
    });
    const amountCents = yuanToCents(value);
    if (amountCents == null || amountCents <= 0) {
      ElMessage.warning('提现金额须大于 0');
      return;
    }
    await ElMessageBox.confirm(
      `确认代线长 ${row.managerName || row.managerId} 发起提现 ${yuan(amountCents)}？`,
      '代提现二次确认',
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '取消' }
    );
    const res = await api.request<{ status?: string }>(
      AdminEndpoints.lineManagerWithdraw(row.managerId),
      'POST',
      { amountCents, requestNo: proxyWithdrawRequestNo(row.managerId, amountCents) }
    );
    proxyWithdrawKeys.delete(`${row.managerId}:${amountCents}`);
    // 低额自动通过会当场打款：按回执状态报，不把 FAILED/PAYING 说成「已提交」了事
    if (res?.status === 'PAID') ElMessage.success('提现已打款到账（记账/渠道见打款模式）');
    else if (res?.status === 'FAILED')
      ElMessage.warning('提现打款失败，资金已解冻，请在提现审核查看原因');
    else if (res?.status === 'PAYING') ElMessage.warning('提现打款中，结果以提现审核列表为准');
    else ElMessage.success('已提交提现，待审核');
    tab.value = 'withdraws';
    wStatus.value = '';
    await loadWithdraws();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '失败'));
  }
}

async function review(row: Withdraw, approve: boolean) {
  // §12 #90：行级在途守卫（成败都复位）
  if (withdrawRowBusy(row)) return;
  withdrawBusyIds.add(row.requestId);
  try {
    await ElMessageBox.confirm(
      approve
        ? `确认通过该提现申请并打款 ${yuan(row.amountCents)}${
            row.feeCents != null && row.amountCents != null
              ? `（扣手续费 ${yuan(row.feeCents)}，实付约 ${yuan(row.amountCents - row.feeCents)}）`
              : ''
          }？${payoutModeConfirmText(payoutMode.value)}`
        : `确认驳回该提现申请？`,
      approve ? '通过并打款' : '驳回申请',
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    );
    const res = await api.request<{ status?: string }>(
      AdminEndpoints.lineWithdrawReview(row.requestId),
      'POST',
      buildLineWithdrawReviewBody(approve)
    );
    if (!approve) ElMessage.success('已驳回');
    else if (res?.status === 'PAID') ElMessage.success('已通过并打款');
    else if (res?.status === 'FAILED')
      ElMessage.warning('已通过但打款失败，资金已解冻，请查看打款说明');
    else if (res?.status === 'PENDING_REVIEW')
      ElMessage.success('初审已通过，仍待下一级审批（尚未打款）');
    else ElMessage.success('已通过，打款结果以列表状态为准');
    await loadWithdraws();
  } catch (e) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(e instanceof Error ? e.message : '失败');
  } finally {
    withdrawBusyIds.delete(row.requestId);
  }
}

async function batchReviewWithdraws(approve: boolean) {
  const selected = pickWdSelected(withdraws.value);
  const targets = selected.filter((r) => r.status === 'PENDING_REVIEW');
  if (!targets.length) {
    ElMessage.warning('请先勾选待审核提现申请');
    return;
  }
  const excluded = selected.length - targets.length;
  const label = approve ? '通过并打款' : '驳回';
  // P1-33（2026-12-04）：批量打款必须在确认框里给出**合计金额**。只报条数时，
  // 「100 条 × 5 元」和「100 条 × 500 元」在确认框里长得一模一样，运营看不出这次点下去会转出多少钱。
  const totalCents = sumKnown(targets.map((r) => r.amountCents));
  if (totalCents == null) {
    ElMessage.warning('所选提现申请有金额未统计，不能批量确认，请逐单核对');
    return;
  }
  try {
    await ElMessageBox.confirm(
      approve
        ? `确认批量通过 ${targets.length} 条线长提现申请并打款？合计 ${yuan(totalCents)}。${excluded ? `另有 ${excluded} 条非待审核已排除。` : ''}${payoutModeConfirmText(payoutMode.value)}`
        : `确认批量驳回 ${targets.length} 条线长提现申请（合计 ${yuan(totalCents)}）？${excluded ? `另有 ${excluded} 条非待审核已排除。` : ''}`,
      `批量${label}`,
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  wdBatchLoading.value = approve ? 'approve' : 'reject';
  targets.forEach((r) => withdrawBusyIds.add(r.requestId));
  try {
    // 🔴 串行，不许改回 Promise.allSettled（2026-10-20 决策 C）：与商户提现同族，
    // 并行 fan-out 会让兄弟请求互抢钱包锁，撞出的 409 不是业务失败、无法归因。
    const { ok, failures } = await runFundReviewBatch(
      targets,
      (row) => row.requestNo,
      (row) =>
        api.request(
          AdminEndpoints.lineWithdrawReview(row.requestId),
          'POST',
          buildLineWithdrawReviewBody(approve, { batch: true })
        )
    );
    if (!failures.length) {
      ElMessage.success(`已${approve ? '通过' : '驳回'} ${ok} 条`);
    } else {
      const head = failures.slice(0, 3).join('；');
      ElMessage.warning(
        `批量${label}完成：成功 ${ok}，失败 ${failures.length}：${head}` +
          (failures.length > 3 ? ` 等 ${failures.length} 条` : '')
      );
    }
    clearWdSelection();
    await loadWithdraws();
  } finally {
    targets.forEach((r) => withdrawBusyIds.delete(r.requestId));
    wdBatchLoading.value = '';
  }
}

async function payout(row: Withdraw) {
  // §12 #90：行级在途守卫（成败都复位）
  if (withdrawRowBusy(row)) return;
  withdrawBusyIds.add(row.requestId);
  try {
    await ElMessageBox.confirm(
      `确认对该提现申请（${yuan(row.amountCents)}）重新打款？`,
      '重试打款',
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    );
    await api.request(AdminEndpoints.lineWithdrawPayout(row.requestId), 'POST', {});
    ElMessage.success('已触发打款');
    await loadWithdraws();
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '失败');
    }
  } finally {
    withdrawBusyIds.delete(row.requestId);
  }
}

async function cancelFailed(row: Withdraw) {
  // §12 #90：行级在途守卫（成败都复位）
  if (withdrawRowBusy(row)) return;
  withdrawBusyIds.add(row.requestId);
  try {
    await ElMessageBox.confirm(
      `确认取消该失败提现（${yuan(row.amountCents)}）并解冻资金？取消后不可再打款。`,
      '取消解冻',
      { type: 'warning', confirmButtonText: '确定解冻', cancelButtonText: '返回' }
    );
    await api.request(AdminEndpoints.lineWithdrawCancel(row.requestId), 'POST', {
      remark: '运营取消解冻'
    });
    ElMessage.success('已取消并解冻');
    await loadWithdraws();
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '取消失败');
    }
  } finally {
    withdrawBusyIds.delete(row.requestId);
  }
}

onMounted(async () => {
  void loadPayoutMode();
  await loadDeviceOptions();
  // 深链 tab 首查对应列表（withdraws/promo），不先拉线长成员再让运营自己切
  onTab();
});
</script>

<style scoped>
.mb {
  margin-bottom: var(--space-3);
}
:deep(.is-highlight-row) > td {
  background: var(--el-color-warning-light-9) !important;
}
.payout-status {
  margin-bottom: var(--space-3);
}
.payout-readiness {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px var(--space-3);
  margin-top: 6px;
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
}
.payout-readiness__label {
  color: var(--layout-text);
}
.payout-readiness__item.is-ready {
  color: var(--app-primary);
}
.payout-readiness__item.is-not-ready {
  color: var(--el-color-danger);
}
/* V307 收款方/渠道对账列：主行关键值 + 副行补充信息 */
.payee-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  line-height: 1.35;
}
.payee-cell__name {
  color: var(--layout-text);
  font-variant-numeric: tabular-nums;
}
.payee-cell__meta {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-sm);
  font-variant-numeric: tabular-nums;
}
.page-card-head {
  display: flex;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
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
}
.line-tabs {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.field-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
/* 弹窗分组标题（身份信息 / 佣金计提），与商品建档弹窗同口径 */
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
</style>
