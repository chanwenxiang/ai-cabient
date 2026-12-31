<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >商户提现<HelpTip
                content="手续费以系统参数为准；到账金额 = 申请金额 − 手续费。具体打款模式、通道就绪状态与费率口径见下方状态区和「提现费率」。"
                aria-label="商户提现说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <template v-if="tab === 'withdraws' && auth.hasPerm('ops:merchant-withdraw:review')">
            <el-button
              type="success"
              plain
              :disabled="!wdCrud.hasSelection || wdBatchLoading !== ''"
              :loading="wdBatchLoading === 'approve'"
              @click="batchReviewWithdraws(true)"
              >批量通过</el-button
            >
            <el-button
              type="danger"
              plain
              :disabled="!wdCrud.hasSelection || wdBatchLoading !== ''"
              :loading="wdBatchLoading === 'reject'"
              @click="batchReviewWithdraws(false)"
              >批量驳回</el-button
            >
          </template>
          <!-- 刷新保留在页头：除重查当前 tab 列表外还需同步刷新打款模式提示；
               CrudTable 内建刷新只查列表，故两个表格均 :show-refresh="false" -->
          <el-button
            :icon="Refresh"
            :loading="tab === 'withdraws' ? wdCrud.loading : walletsCrud.loading"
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

    <el-tabs v-model="tab" v-stable-tabs @tab-change="onTab">
      <el-tab-pane label="商户钱包" name="wallets">
        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="walletsCrud.search()"
        >
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="keyword"
              clearable
              placeholder="商户编号 / 名称 / 手机"
              @keyup.enter="walletsCrud.search()"
            />
          </el-form-item>
          <el-form-item>
            <el-checkbox v-model="onlyNegative" @change="walletsCrud.search()"
              >只看欠款</el-checkbox
            >
          </el-form-item>
          <el-form-item>
            <el-button type="primary" @click="walletsCrud.search()">查询</el-button>
          </el-form-item>
          <el-form-item>
            <!-- 后端双码 AND（ops:finance:export + ops:merchant-withdraw:list），按钮同口径 -->
            <el-button
              v-hasPermi.all="['ops:finance:export', 'ops:merchant-withdraw:list']"
              plain
              :loading="arrearsExporting"
              @click="exportArrearsCsv"
              >导出欠款名单</el-button
            >
          </el-form-item>
        </el-form>

        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="walletsCrud"
              pref-key="wallets"
              row-key="merchantId"
              selectable
              :actions="walletRowActions"
              :action-width="130"
              empty-text="暂无商户钱包"
              :show-refresh="false"
              @action="onWalletAction"
            >
              <el-table-column
                prop="merchantId"
                label="商户编号"
                min-width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column
                prop="merchantName"
                label="名称"
                min-width="140"
                class-name="col-text"
                label-class-name="col-text"
              />
              <el-table-column
                label="联系电话"
                width="130"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">{{
                  maskPhoneDisplay(row.contactPhone) || '暂无'
                }}</template>
              </el-table-column>
              <el-table-column
                label="余额(元)"
                width="110"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">{{ yuan(row.balanceCents) }}</template>
              </el-table-column>
              <el-table-column
                label="冻结(元)"
                width="110"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">{{ yuan(row.frozenCents) }}</template>
              </el-table-column>
              <el-table-column
                label="可用(元)"
                width="110"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">{{ yuan(row.availableCents) }}</template>
              </el-table-column>
              <el-table-column
                label="账龄(天)"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span v-if="(row.balanceCents ?? 0) < 0">
                    {{ row.arrearsAgeDays == null ? '不可判' : row.arrearsAgeDays }}
                  </span>
                  <span v-else>—</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="status"
                label="状态"
                width="90"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{
                  displayLabel('merchant_status', row.status, '暂无')
                }}</template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane
        v-if="auth.hasPerm('ops:merchant-withdraw:review')"
        label="调账审批"
        name="adjust"
      >
        <!-- MA-166：大额调账审批实例此前无处审批（永久 PENDING）；此处提供通过/驳回入口。
             调账资金发起时已即时生效（事后留痕），驳回不自动冲回、仅留痕提示人工处理。 -->
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="调账发起时已入账；审批仅留痕，驳回不会自动冲回，请人工评估余额处理。"
          class="adjust-note"
        />
        <el-empty
          v-if="adjustLoadFailed"
          :image-size="64"
          description="调账审批待办加载失败：当前空表不代表「没有待审批」"
        >
          <el-button size="small" @click="loadAdjustTasks">重试</el-button>
        </el-empty>
        <el-table :data="adjustTasks" v-loading="adjustLoading" size="default">
          <el-table-column prop="instanceId" label="实例" width="180" />
          <el-table-column prop="title" label="标题" min-width="220" />
          <el-table-column prop="nodeName" label="当前节点" width="120" />
          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <el-button size="small" type="primary" @click="reviewAdjust(row, true)"
                >通过</el-button
              >
              <el-button size="small" type="danger" @click="reviewAdjust(row, false)"
                >驳回</el-button
              >
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="提现审核" name="withdraws">
        <InlineNotice
          v-if="focusWithdrawId"
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          data-testid="merchant-withdraw-focus"
          :title="`定位提现单 ${focusWithdrawId}：已按单号关键词筛选到当前记录`"
        />
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="wdCrud.search()">
          <el-form-item label="关键词">
            <el-input
              v-model="wdKeyword"
              clearable
              placeholder="单号 / 业务单号 / 商户编号或名称 / 收款方"
              style="width: 300px"
              @keyup.enter="wdCrud.search()"
              @clear="wdCrud.search()"
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <el-select v-model="wdStatus" clearable placeholder="全部" @change="wdCrud.search()">
              <el-option
                v-for="item in withdrawStatusOptions"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="wdCrud.search()">查询</el-button>
            <el-button @click="resetWdFilters">重置</el-button>
          </el-form-item>
        </el-form>

        <div class="table-scroll">
          <CrudTable
            :table="wdCrud"
            pref-key="withdrawals"
            row-key="requestId"
            selectable
            :actions="wdRowActionsFn"
            :empty-text="wdKeyword.trim() ? '无匹配提现单，请调整关键词' : '暂无提现申请'"
            :show-refresh="false"
            @action="onWdAction"
          >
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
              prop="merchantId"
              label="商户编号"
              width="120"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              prop="merchantName"
              label="商户"
              min-width="120"
              class-name="col-text"
              label-class-name="col-text"
            />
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
                      {{ row.payeeAccountType === 'COMPANY' ? '对公' : '对私' }}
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
                  ? '—'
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
              width="100"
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
              <!-- V307 渠道对账字段：真实出款后的渠道单号/批次号 + 我方幂等键（渠道侧商户单号） -->
              <template #default="{ row }">
                <template v-if="row.channelOrderNo || row.channelBatchNo || row.idemKey">
                  <div class="payee-cell">
                    <span class="payee-cell__name">{{
                      displayBizNo(row.channelOrderNo || row.channelBatchNo)
                    }}</span>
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
          </CrudTable>
        </div>
      </el-tab-pane>

      <!-- 按商户提现费率覆盖（2026-10-16 拍板：默认 6‰、不写死、可按商户配）：
           写入 sys_config key merchant.withdraw.fee_bps.{商户号}，后端读路径 merchantFeeBpsFor 已支持 -->
      <el-tab-pane v-if="auth.hasPerm('ops:config:edit')" label="提现费率" name="fee">
        <div class="rule-help">
          <span>提现费率口径</span>
          <HelpTip :content="feeRuleHelp" aria-label="提现费率口径" />
        </div>
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="loadFeePolicy">
          <el-form-item label="商户编号" class="filter-item-grow">
            <!-- 商户号手输易错：改下拉选商户目录；目录接口失败时 allow-create 仍可手输兜底 -->
            <el-select
              v-model="feeMerchantId"
              filterable
              clearable
              allow-create
              default-first-option
              :loading="merchantOptionsLoading"
              placeholder="选择商户号（如 100000000001）"
              @change="(v: string) => v && loadFeePolicy()"
            >
              <el-option
                v-for="m in merchantOptions"
                :key="m.merchantId"
                :label="`${m.merchantName || m.merchantId}（${m.merchantId}）`"
                :value="m.merchantId"
              />
            </el-select>
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" :loading="feeLoading" @click="loadFeePolicy">查询</el-button>
          </el-form-item>
        </el-form>

        <template v-if="feeLoaded">
          <el-descriptions :column="1" border class="mb">
            <el-descriptions-item label="全局费率">
              {{ feeGlobalBps }} 万分比（{{ bpsText(feeGlobalBps) }}）
              <span class="muted">
                + 固定 {{ yuan(feeFlatCents) }} · 单笔封顶
                {{ feeCapCents > 0 ? yuan(feeCapCents) : '不封顶' }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="本商户覆盖">
              <span v-if="feeOverrideBps == null" class="muted">未配置（走全局）</span>
              <span v-else>{{ feeOverrideBps }} 万分比（{{ bpsText(feeOverrideBps) }}）</span>
            </el-descriptions-item>
            <el-descriptions-item label="生效费率">
              {{ feeEffectiveBps }} 万分比 · 提现 {{ yuan(SAMPLE_WITHDRAW_CENTS) }} 示例：手续费
              {{ yuan(feeExampleCents) }}，到账
              {{ yuan(SAMPLE_WITHDRAW_CENTS - feeExampleCents) }}
            </el-descriptions-item>
          </el-descriptions>

          <el-form label-width="150px" style="max-width: 560px">
            <el-form-item label="覆盖费率（万分比）">
              <el-input-number
                v-model="feeDraftBps"
                :min="0"
                :max="1000"
                :step="10"
                controls-position="right"
                style="width: 200px"
              />
              <span class="muted" style="margin-left: 8px">0 = 该商户免收；40 = 4‰</span>
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="feeSaving" @click="saveFeeOverride">
                保存覆盖
              </el-button>
              <el-button
                v-if="feeOverrideBps != null"
                type="danger"
                plain
                :loading="feeSaving"
                @click="clearFeeOverride"
              >
                清除覆盖（回到全局）
              </el-button>
            </el-form-item>
          </el-form>
        </template>
        <el-empty
          v-else-if="!feeLoading"
          description="输入商户编号后查询当前费率"
          :image-size="72"
        />
      </el-tab-pane>
    </el-tabs>

    <ResizableDrawer
      v-model="ledgerVisible"
      title="钱包流水"
      storage-key="admin.drawer.withdraw.ledger"
      :default-width="520"
      :min-width="420"
    >
      <el-table v-loading="!ledgerHydrated" :data="ledgers" size="small" stripe empty-text=" ">
        <template #empty>
          <el-empty v-if="ledgerHydrated" description="暂无流水" :image-size="64" />
        </template>
        <el-table-column
          label="类型"
          width="120"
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
          label="关联单号"
          min-width="140"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <span v-if="row.refId">
              <small class="muted">{{
                displayLabel('wallet_ref_type', row.refType, '关联')
              }}</small>
              {{ displayBizNo(row.refId) }}
            </span>
            <span v-else class="muted">暂无</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="remark"
          label="备注"
          min-width="120"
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

    <el-dialog
      v-model="adjustVisible"
      title="商户调账"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
    >
      <div v-if="adjustTarget" class="dialog-merchant">
        <div class="dialog-merchant__name">
          {{ adjustTarget.merchantName || adjustTarget.merchantId }}
        </div>
        <div class="dialog-merchant__id">商户 {{ adjustTarget.merchantId }}</div>
        <div class="dialog-balance">
          <span
            >当前余额 <b>{{ yuan(adjustTarget.balanceCents) }}</b></span
          >
          <span
            >可用 <b>{{ yuan(adjustTarget.availableCents) }}</b></span
          >
        </div>
      </div>
      <el-form label-position="top" @submit.prevent="submitAdjust">
        <el-form-item label="调整金额（元，负数扣减）" required>
          <el-input-number
            v-model="adjustForm.amount"
            :precision="2"
            :step="10"
            :min="-1000000"
            :max="1000000"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="adjustForm.remark" maxlength="100" placeholder="选填" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="adjustVisible = false">取消</el-button>
        <el-button type="primary" :loading="adjustSaving" @click="submitAdjust">确认调账</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="withdrawVisible"
      title="代商户提现"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
    >
      <div v-if="withdrawTarget" class="dialog-merchant">
        <div class="dialog-merchant__name">
          {{ withdrawTarget.merchantName || withdrawTarget.merchantId }}
        </div>
        <div class="dialog-merchant__id">商户 {{ withdrawTarget.merchantId }}</div>
        <div class="dialog-balance">
          <span
            >可用余额 <b>{{ yuan(withdrawTarget.availableCents) }}</b></span
          >
          <span
            >冻结 <b>{{ yuan(withdrawTarget.frozenCents) }}</b></span
          >
          <!-- CB-035：T+1 待结算透出——解锁时刻可配（默认次日零点） -->
          <span v-if="(withdrawTarget.pendingSettleCents ?? 0) > 0">
            待结算（T+1 可提） <b>{{ yuan(withdrawTarget.pendingSettleCents) }}</b></span
          >
        </div>
      </div>
      <el-form label-position="top" @submit.prevent="submitWithdraw">
        <el-form-item label="提现金额（元）" required>
          <el-input-number
            v-model="withdrawForm.amount"
            :precision="2"
            :step="10"
            :min="1"
            :max="10000000"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="withdrawVisible = false">取消</el-button>
        <el-button type="warning" :loading="withdrawSaving" @click="submitWithdraw"
          >确认提现</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import {
  CircleCheck,
  CircleClose,
  Coin,
  List,
  Money,
  Refresh,
  RefreshRight,
  Unlock
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { csvFileName } from '@/utils/csv';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { useDictOptions } from '@/composables/useDictOptions';
import { yuanText as yuan, yuanToCents, bpsText } from '@/utils/display';
import { maskPhoneDisplay } from '@/utils/phone-mask';
import { sumKnown } from '@/utils/report-metrics';
import {
  payoutModeConfirmText,
  payoutModeKind,
  payoutModeLabel as resolvePayoutModeLabel,
  type PayoutModeInfo
} from '@/utils/payout-mode';
import {
  buildMerchantWithdrawReviewBody,
  canCancelFailedMerchantWithdraw,
  canRetryMerchantWithdrawPayout,
  canReviewMerchantWithdraw,
  runFundReviewBatch
} from '@/utils/money-ui-contracts';

// loadSeq 仅剩打款模式提示在用；两个列表的分页/多选/竞态已由 useCrudTable 收口
const loadSeq = createLoadSeq();

interface SystemConfigRow {
  configKey: string;
  configValue: string;
  description?: string | null;
  updatedAt?: string | null;
}

interface WalletRow {
  merchantId: string;
  merchantName?: string;
  contactPhone?: string;
  status?: string;
  balanceCents?: number;
  frozenCents?: number;
  availableCents?: number;
  /** CB-035：已入账但未到 T+1 可提现日的金额（与提现闸门同口径） */
  pendingSettleCents?: number;
  /** CB-086：欠款起算日（yyyy-MM-dd）；余额非负/账龄不可判为 null */
  arrearsSince?: string | null;
  /** CB-086：连续欠款天数；余额非负/账龄不可判为 null */
  arrearsAgeDays?: number | null;
}

interface LedgerRow {
  ledgerId?: number;
  merchantId?: string;
  entryType?: string;
  amountCents?: number;
  balanceAfter?: number;
  frozenAfter?: number;
  refType?: string;
  refId?: string;
  remark?: string;
  createdAt?: string;
}

interface Withdraw {
  requestId: number;
  requestNo: string;
  merchantId: string;
  merchantName?: string;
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

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
// 审批待办深链 ?tab=withdraws&requestId=：此前不读 query，落商户钱包 tab 找不到提现单。
const WITHDRAW_TABS = ['wallets', 'adjust', 'withdraws', 'fee'] as const;
function tabFromRoute(): string {
  const q = typeof route.query.tab === 'string' ? route.query.tab : '';
  return (WITHDRAW_TABS as readonly string[]).includes(q) ? q : 'wallets';
}
const tab = ref(tabFromRoute());
const focusWithdrawId = ref(
  typeof route.query.requestId === 'string' ? route.query.requestId.trim() : ''
);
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
    '记账打款=审核通过仅标记成功、不向渠道真实转账；真实出款需所选通道（微信零钱/支付宝）就绪。手续费按系统参数「全局档」计，单个商户可在「提现费率」页覆盖；已成立的提现单按申请时费率快照计，调价不追溯。销售款结算 T+1，次日出账时间起可申请提现；审核通过后由所选通道随即发起，本系统逐单审核打款、无批量出款截单时点。';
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
// —— 按商户提现费率覆盖（写 sys_config key merchant.withdraw.fee_bps.{商户号}）——
// 命名带单位：BPS = 万分比，CENTS = 分，避免读代码时猜单位
const FEE_GLOBAL_BPS_KEY = 'merchant.withdraw.fee_bps';
const FEE_FLAT_CENTS_KEY = 'merchant.withdraw.fee_cents';
const FEE_CAP_CENTS_KEY = 'merchant.withdraw.fee_cap_cents';
const FEE_BPS_OVERRIDE_PREFIX = 'merchant.withdraw.fee_bps.';
const FEE_OVERRIDE_DESC =
  '按商户覆盖的提现手续费万分比（40=4‰，0=该商户免收）；未配置则走全局 merchant.withdraw.fee_bps';
const SAMPLE_WITHDRAW_CENTS = 100000; // 示例提现额 ¥1000
const feeMerchantId = ref('');
const feeLoading = ref(false);
const feeLoaded = ref(false);
/** 商户目录下拉（merchantsCatalog size=500，同 DeviceListView 先例）；失败时 allow-create 手输兜底 */
type MerchantOption = { merchantId: string; merchantName?: string };
const merchantOptions = ref<MerchantOption[]>([]);
const merchantOptionsLoading = ref(false);
const merchantCatalogLoaded = ref(false);
async function loadMerchants() {
  if (merchantCatalogLoaded.value) return;
  merchantOptionsLoading.value = true;
  try {
    const data = await api.request<{ items?: MerchantOption[] }>(
      AdminEndpoints.merchantsCatalog,
      'GET'
    );
    merchantOptions.value = data.items || [];
    merchantCatalogLoaded.value = true;
  } catch {
    // 目录拉取失败不阻塞费率查询：el-select allow-create 仍可手输商户号
  } finally {
    merchantOptionsLoading.value = false;
  }
}
/**
 * R2-A10：面板读数属于哪个商户。改了「商户编号」但没重新查询时，
 * 「保存覆盖/清除覆盖」会拿着 A 的读数去写 B —— 两个写动作前都要比对。
 */
const feeLoadedMerchantId = ref<string | null>(null);
watch(feeMerchantId, (v) => {
  if ((feeLoadedMerchantId.value ?? '') !== v.trim()) {
    feeLoaded.value = false;
  }
});
const feeSaving = ref(false);
const feeGlobalBps = ref(0);
const feeFlatCents = ref(0);
const feeCapCents = ref(0);
const feeOverrideBps = ref<number | null>(null);
const feeDraftBps = ref(0);
const feeEffectiveBps = computed(() => feeOverrideBps.value ?? feeGlobalBps.value);
// 与后端 WithdrawFeeCalculator 同式：固定 + 金额×bps/10000，再按封顶取小（0=不封顶）。
// 🔴 封顶必须参与示例，否则运营配了封顶后这里的到账额会比真实到账额高，等于给商户报错数。
const feeExampleCents = computed(() => {
  const raw =
    feeFlatCents.value + Math.floor((SAMPLE_WITHDRAW_CENTS * feeEffectiveBps.value) / 10000);
  return feeCapCents.value > 0 ? Math.min(raw, feeCapCents.value) : raw;
});
const feeRuleHelp = computed(() => {
  const globalRule = feeLoaded.value
    ? `当前全局档 ${feeGlobalBps.value} 万分比（${bpsText(feeGlobalBps.value)}），固定费 ${yuan(feeFlatCents.value)}，封顶 ${feeCapCents.value > 0 ? yuan(feeCapCents.value) : '不封顶'}。`
    : '全局费率、固定费与封顶以系统参数中的当前值为准。';
  return `手续费在提现申请时快照：到账 = 申请额 − 固定费 − 申请额 × 万分比，再受封顶约束。${globalRule}此处只配单个商户的降档或免收；单笔与单日限额也以系统参数为准，调价不追溯已成立提现单。`;
});
const keyword = ref('');
// 工作台「待审提现」下钻 ?tab=withdraws&status=PENDING_REVIEW：此前不读 status，
// 落到全部提现列表，计数与列表对不上。
const wdStatus = ref(
  typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : ''
);
// 深链 requestId/keyword 落入提现关键词框，后端按单号等字段真筛选
const wdKeyword = ref(
  focusWithdrawId.value ||
    (typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '')
);
function resetWdFilters(): void {
  wdKeyword.value = '';
  wdStatus.value = '';
  focusWithdrawId.value = '';
  wdCrud.search();
}
const ledgerVisible = ref(false);
const ledgerHydrated = ref(false);
const ledgers = ref<LedgerRow[]>([]);
const adjustVisible = ref(false);
const adjustSaving = ref(false);
const adjustTarget = ref<WalletRow | null>(null);
const adjustForm = ref({ amount: 0, remark: '' });
const withdrawVisible = ref(false);
const withdrawSaving = ref(false);
const withdrawTarget = ref<WalletRow | null>(null);
const withdrawForm = ref({ amount: 0 });
const wdBatchLoading = ref<'approve' | 'reject' | ''>('');
// 行级资金动作（审核/重试打款/取消解冻）在途标记：后端已有状态机与锁兜底，
// 这里只是防止连点重复提交后收到「状态已变更」报错。
const wdRowBusyId = ref<number | ''>('');

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态全部内建。
// 两个 tab 的内容默认同时挂载，首查必须跟随当前激活 tab（并与打款模式提示同批初始化），
// 因此 autoLoad:false，由 onMounted(reload) / onTab 显式首查。
const walletsCrud = useCrudTable<WalletRow>({
  rowKey: (r) => r.merchantId,
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (onlyNegative.value) q.set('onlyNegative', 'true');
    return api.request<{ items: WalletRow[]; total: number }>(
      AdminEndpoints.merchantWalletsList(q),
      'GET'
    );
  }
});

const wdCrud = useCrudTable<Withdraw>({
  rowKey: (r) => r.requestId,
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (wdStatus.value) q.set('status', wdStatus.value);
    if (wdKeyword.value.trim()) q.set('keyword', wdKeyword.value.trim());
    return api.request<{ items: Withdraw[]; total: number }>(
      AdminEndpoints.merchantWithdrawsList(q),
      'GET'
    );
  }
});

const withdrawStatusOptions = useDictOptions('merchant_withdraw_status');

function canReviewWithdraw(row: Withdraw) {
  return canReviewMerchantWithdraw(row.status, auth.hasPerm('ops:merchant-withdraw:review'));
}

function canRetryWithdrawPayout(row: Withdraw) {
  return canRetryMerchantWithdrawPayout(row.status, auth.hasPerm('ops:merchant-withdraw:review'));
}

function canCancelFailedWithdraw(row: Withdraw) {
  return canCancelFailedMerchantWithdraw(row.status, auth.hasPerm('ops:merchant-withdraw:review'));
}

function walletRowActions(_row: WalletRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  // CB-086：只有负余额才有「核销」动作（后端还会校验非 ACTIVE / 无在途提现与分账）
  if ((_row.balanceCents ?? 0) < 0 && auth.hasPerm('ops:merchant-withdraw:adjust')) {
    acts.push({
      key: 'writeoff',
      label: '核销欠款',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:merchant-withdraw:adjust'
    });
  }
  return [
    ...acts,
    {
      key: 'adjust',
      label: '调账',
      icon: Coin,
      type: 'primary',
      perm: 'ops:merchant-withdraw:adjust'
    },
    { key: 'ledgers', label: '流水', icon: List },
    {
      key: 'withdraw',
      label: '代提现',
      icon: Money,
      type: 'warning',
      perm: 'ops:merchant-withdraw:adjust'
    }
  ];
}

function onWalletAction({ key, row }: { key: string; row: WalletRow }) {
  if (key === 'writeoff') void writeOffArrears(row);
  else if (key === 'adjust') openAdjust(row);
  else if (key === 'ledgers') void showLedgers(row);
  else if (key === 'withdraw') openWithdraw(row);
}

/** 审核行操作：权限内嵌在 can* 判定（状态+权限双条件），与迁移前一致 */
function wdActions(row: Withdraw): CrudRowAction[] {
  const busy = wdRowBusyId.value === row.requestId;
  if (canReviewWithdraw(row)) {
    return [
      { key: 'approve', label: '通过并打款', icon: CircleCheck, type: 'success', disabled: busy },
      { key: 'reject', label: '驳回', icon: CircleClose, type: 'danger', disabled: busy }
    ];
  }
  if (canRetryWithdrawPayout(row)) {
    const acts: CrudRowAction[] = [
      {
        key: 'payout',
        label: '重试打款',
        icon: RefreshRight,
        type: 'primary',
        disabled: busy
      }
    ];
    if (canCancelFailedWithdraw(row)) {
      acts.push({
        key: 'cancel',
        label: '取消解冻',
        icon: Unlock,
        type: 'danger',
        disabled: busy
      });
    }
    return acts;
  }
  return [];
}

/** 当前页无可操作行时传 undefined，让 CrudTable 不渲染操作列，避免终态列表整列空白 */
const wdRowActionsFn = computed<((row: Withdraw) => CrudRowAction[]) | undefined>(() =>
  wdCrud.items.some(
    (row) => canReviewWithdraw(row) || canRetryWithdrawPayout(row) || canCancelFailedWithdraw(row)
  )
    ? wdActions
    : undefined
);

function onWdAction({ key, row }: { key: string; row: Withdraw }) {
  if (key === 'approve') void review(row, true);
  else if (key === 'reject') void review(row, false);
  else if (key === 'payout') void payout(row);
  else if (key === 'cancel') void cancelFailed(row);
}

function withdrawStatusLabel(status?: string) {
  return displayLabel('merchant_withdraw_status', status, '未知状态');
}

interface AdjustTaskRow {
  taskId?: number;
  instanceId?: number;
  bizType?: string;
  bizId?: string;
  title?: string;
  nodeName?: string;
  status?: string;
}

const adjustTasks = ref<AdjustTaskRow[]>([]);
const adjustLoading = ref(false);
/** 🔴 失败态：此前静默吞成空表，运营会读成「没有待审批」 */
const adjustLoadFailed = ref(false);

async function loadAdjustTasks() {
  adjustLoading.value = true;
  try {
    // MA-167：ApprovalInboxDto 的待办键是 pendingTasks（此前误读 tasks 恒空）
    const inbox = await api.request<{ pendingTasks?: AdjustTaskRow[] }>(
      AdminEndpoints.approvalsInbox(50),
      'GET'
    );
    adjustTasks.value = (inbox.pendingTasks || []).filter(
      (t) => t.bizType === 'MERCHANT_WALLET_ADJUST' && t.status === 'PENDING'
    );
    adjustLoadFailed.value = false;
  } catch (e) {
    adjustTasks.value = [];
    adjustLoadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '调账审批待办加载失败，请重试');
  } finally {
    adjustLoading.value = false;
  }
}

async function reviewAdjust(row: AdjustTaskRow, approve: boolean) {
  if (!row.bizId) return;
  const action = approve ? '通过' : '驳回';
  try {
    await ElMessageBox.confirm(
      approve
        ? '确认通过该调账审批？（资金已入账，通过仅为留痕完结）'
        : '确认驳回？资金不会自动冲回，请人工评估余额处理。',
      `调账审批${action}`,
      { type: 'warning', confirmButtonText: `确认${action}`, cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.merchantWalletAdjustReview(String(row.bizId)), 'POST', {
      approve,
      remark: `运营台${action}`
    });
    ElMessage.success(`已${action}`);
    void loadAdjustTasks();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : `${action}失败`);
  }
}

function onTab() {
  const query: Record<string, string> = {};
  if (tab.value !== 'wallets') query.tab = tab.value;
  if (focusWithdrawId.value) query.requestId = focusWithdrawId.value;
  if (wdStatus.value) query.status = wdStatus.value;
  void router.replace({ query });
  reload();
}

function applyRouteTab() {
  const next = tabFromRoute();
  const nextFocus = typeof route.query.requestId === 'string' ? route.query.requestId.trim() : '';
  const nextStatus =
    typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : '';
  const changed =
    next !== tab.value || nextFocus !== focusWithdrawId.value || nextStatus !== wdStatus.value;
  tab.value = next;
  focusWithdrawId.value = nextFocus;
  wdStatus.value = nextStatus;
  if (nextFocus) wdKeyword.value = nextFocus;
  return changed;
}
watch(
  () => [route.query.tab, route.query.requestId, route.query.status] as const,
  () => {
    if (applyRouteTab()) reload();
  }
);
onActivated(() => {
  if (applyRouteTab()) reload();
});

function reload() {
  void loadPayoutMode();
  if (tab.value === 'withdraws') void wdCrud.load();
  else if (tab.value === 'adjust') void loadAdjustTasks();
  else if (tab.value === 'fee') {
    void loadMerchants();
    if ((feeMerchantId.value ?? '').trim()) void loadFeePolicy();
  } else void walletsCrud.load();
}

async function loadFeePolicy() {
  const merchantId = (feeMerchantId.value ?? '').trim();
  if (!merchantId) {
    ElMessage.warning('请输入商户编号');
    return;
  }
  const seq = loadSeq.begin('loadFeePolicy');
  feeLoading.value = true;
  try {
    const rows = await api.request<SystemConfigRow[]>(AdminEndpoints.systemConfigs, 'GET');
    if (!loadSeq.isCurrent(seq, 'loadFeePolicy')) return;
    const readConfigNumber = (key: string): number | null => {
      const raw = rows.find((r) => r.configKey === key)?.configValue;
      if (raw == null || raw.trim() === '') return null;
      const n = Number(raw.trim());
      return Number.isFinite(n) && n >= 0 ? n : null;
    };
    feeGlobalBps.value = readConfigNumber(FEE_GLOBAL_BPS_KEY) ?? 0;
    feeFlatCents.value = readConfigNumber(FEE_FLAT_CENTS_KEY) ?? 0;
    feeCapCents.value = readConfigNumber(FEE_CAP_CENTS_KEY) ?? 0;
    feeOverrideBps.value = readConfigNumber(FEE_BPS_OVERRIDE_PREFIX + merchantId);
    feeDraftBps.value = feeOverrideBps.value ?? feeGlobalBps.value;
    feeLoaded.value = true;
    feeLoadedMerchantId.value = merchantId;
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadFeePolicy')) return;
    feeLoaded.value = false;
    ElMessage.error(errorMessage(e, '读取费率配置失败'));
  } finally {
    feeLoading.value = false;
  }
}

async function saveFeeOverride() {
  const merchantId = (feeMerchantId.value ?? '').trim();
  if (!merchantId) {
    ElMessage.warning('请输入商户编号');
    return;
  }
  if (feeLoadedMerchantId.value !== merchantId) {
    ElMessage.warning('当前费率面板与商户编号不一致，请先点「查询」读取该商户费率再保存');
    return;
  }
  feeSaving.value = true;
  try {
    await api.request(AdminEndpoints.systemConfigs, 'PUT', {
      configKey: FEE_BPS_OVERRIDE_PREFIX + merchantId,
      configValue: String(feeDraftBps.value ?? 0),
      description: FEE_OVERRIDE_DESC
    });
    ElMessage.success(
      `已保存：${merchantId} 提现费率 ${feeDraftBps.value} 万分比（下一笔申请起生效）`
    );
    await loadFeePolicy();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    feeSaving.value = false;
  }
}

async function clearFeeOverride() {
  const merchantId = (feeMerchantId.value ?? '').trim();
  if (!merchantId) return;
  if (feeLoadedMerchantId.value !== merchantId) {
    ElMessage.warning('当前费率面板与商户编号不一致，请先点「查询」读取该商户费率再操作');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认清除 ${merchantId} 的费率覆盖？清除后该商户回到全局费率。`,
      '清除覆盖',
      { type: 'warning' }
    );
  } catch (e) {
    if (isUserDismiss(e)) return;
    ElMessage.error(errorMessage(e, '操作中断'));
    return;
  }
  feeSaving.value = true;
  try {
    await api.request(AdminEndpoints.systemConfig(FEE_BPS_OVERRIDE_PREFIX + merchantId), 'DELETE');
    ElMessage.success('已清除覆盖（该商户走全局费率）');
    await loadFeePolicy();
  } catch (e) {
    ElMessage.error(errorMessage(e, '清除失败'));
  } finally {
    feeSaving.value = false;
  }
}

async function loadPayoutMode() {
  const seq = loadSeq.begin('loadPayoutMode');
  try {
    const mode = await api.request<PayoutMode>(AdminEndpoints.merchantWithdrawsPayoutMode, 'GET');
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

// CB-086：欠款名单筛选与导出
const onlyNegative = ref(false);
const arrearsExporting = ref(false);

async function exportArrearsCsv() {
  arrearsExporting.value = true;
  try {
    // 空名单也会下载成功（只有表头），运营分不清「平台没欠款」和「这些商户不归你管」，
    // 所以先按 CSV 同源口径问一次总数再提示。探测失败不阻断下载。
    const total = await probeArrearsCount();
    if (total === 0) {
      ElMessage.warning(
        '当前没有可导出的欠款商户（名单只有表头）；若你是线长，也可能是欠款商户不在你的范围内'
      );
    }
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.merchantWalletsArrearsCsv,
        csvFileName('merchant-wallet-arrears')
      ),
      '已导出欠款商户'
    );
  } catch (e) {
    ElMessage.error(errorMessage(e, '导出失败'));
  } finally {
    arrearsExporting.value = false;
  }
}

/** 与 arrears.csv 同口径的欠款数；拿不到返回 null（区别于「确实是 0」，不打扰提示）。 */
async function probeArrearsCount(): Promise<number | null> {
  try {
    const q = new URLSearchParams({ page: '0', size: '1', onlyNegative: 'true' });
    const res = await api.request<{ total: number }>(AdminEndpoints.merchantWalletsList(q), 'GET');
    return res?.total ?? 0;
  } catch {
    return null;
  }
}

/**
 * CB-086 第 4.1 条：欠款核销（平台兜底）。金额由服务端按执行时实际负余额计算，前端不传金额。
 * 后端门槛：非 ACTIVE、无在途提现/分账；不满足会 409 并把原因带回来。
 */
async function writeOffArrears(row: WalletRow) {
  let reason = '';
  try {
    const { value } = await ElMessageBox.prompt(
      `确认核销商户 ${row.merchantId} 的欠款 ${yuan(row.balanceCents == null ? null : -row.balanceCents)}？该金额将记为平台损失并写入审计，不可撤销。`,
      '欠款核销（平台兜底）',
      {
        type: 'warning',
        confirmButtonText: '确认核销',
        cancelButtonText: '取消',
        inputPlaceholder: '核销原因（如：撤柜不再合作 / 平台兜底）',
        inputValue: '平台兜底'
      }
    );
    reason = (value || '').trim();
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.merchantWalletWriteOff(row.merchantId), 'POST', { reason });
    ElMessage.success('已核销');
    await walletsCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '核销失败'));
  }
}

// 2026-12-15 审查 P1-1：调账必须带幂等键 requestNo——后端原先每次 BizIds.nextNumeric() 新流水号，
// 网关 5xx / 浏览器超时后运营原样重试就是第二笔真实记账（两笔在审计里都合法）。
// 语义与下方代提现的 withdrawRequestNo 完全同构：键按金额绑定（金额变了必须换键，否则后端
// 回放旧流水、金额对不上会 409），成功后清键。
let adjustRequestNo = '';
let adjustRequestNoAmount = 0;

function openAdjust(row: WalletRow) {
  adjustTarget.value = row;
  adjustForm.value = { amount: 0, remark: '' };
  adjustRequestNo = '';
  adjustRequestNoAmount = 0;
  adjustVisible.value = true;
}

async function submitAdjust() {
  if (!adjustTarget.value) return;
  const amountCents = yuanToCents(adjustForm.value.amount);
  if (amountCents == null || amountCents === 0) {
    ElMessage.warning('请输入非零调整金额');
    return;
  }
  if (!adjustRequestNo || adjustRequestNoAmount !== amountCents) {
    adjustRequestNo = buildWithdrawRequestNo();
    adjustRequestNoAmount = amountCents;
  }
  const merchantName = adjustTarget.value.merchantName || adjustTarget.value.merchantId;
  const currentCents = Number(adjustTarget.value.balanceCents || 0);
  const afterCents = currentCents + amountCents;
  const operator = amountCents > 0 ? '增加' : '扣减';
  try {
    await ElMessageBox.confirm(
      `确认为商户「${merchantName}」（商户ID ${adjustTarget.value.merchantId}）调账：` +
        `当前余额 ${yuan(currentCents)}，本次${operator} ${yuan(Math.abs(amountCents))}，` +
        `调整后余额 ${yuan(afterCents)}。该操作将写入审计日志。`,
      '商户调账二次确认',
      { type: 'warning', confirmButtonText: '确认调账', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  adjustSaving.value = true;
  try {
    await api.request(AdminEndpoints.merchantWalletAdjust(adjustTarget.value.merchantId), 'POST', {
      amountCents,
      remark: adjustForm.value.remark.trim() || '运营调账',
      requestNo: adjustRequestNo
    });
    ElMessage.success('已调账');
    adjustRequestNo = '';
    adjustRequestNoAmount = 0;
    adjustVisible.value = false;
    await walletsCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '调账失败'));
  } finally {
    adjustSaving.value = false;
  }
}

async function showLedgers(row: WalletRow) {
  ledgers.value = [];
  ledgerVisible.value = true;
  try {
    ledgers.value = await api.request<LedgerRow[]>(
      AdminEndpoints.merchantWalletLedgers(row.merchantId),
      'GET'
    );
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载流水失败'));
    ledgers.value = [];
  } finally {
    ledgerHydrated.value = true;
  }
}

function openWithdraw(row: WalletRow) {
  withdrawTarget.value = row;
  withdrawForm.value = { amount: 0 };
  // 每次打开清幂等键：键只绑金额不绑商户，上次提交超时（结果未知）后换商户同金额
  // 再提会复用旧键，撞后端全局 requestNo 回放/409（误报已受理或无故失败）。
  withdrawRequestNo = '';
  withdrawRequestNoAmount = 0;
  withdrawVisible.value = true;
}

// 2026-12-12：代提现必须带幂等键 requestNo——后端按 requestNo 回放去重，不传则每次新生成，
// 「提交超时（结果未知）后再点一次」会产生第二笔真实提现。商户端同一接口始终带键。
// 键按金额绑定：金额变了必须换键（否则后端回放旧单、金额对不上）；成功后清键。
let withdrawRequestNo = '';
let withdrawRequestNoAmount = 0;

/** 纯数字（毫秒 + 6 位随机），与商户端 buildWalletWithdrawRequestNo 同口径；后端 @Size(max=64)。 */
function buildWithdrawRequestNo(): string {
  return `${Date.now()}${String(Math.floor(Math.random() * 1_000_000)).padStart(6, '0')}`;
}

async function submitWithdraw() {
  if (!withdrawTarget.value) return;
  const amountCents = yuanToCents(withdrawForm.value.amount);
  if (amountCents == null || amountCents <= 0) {
    ElMessage.warning('请输入大于 0 的提现金额');
    return;
  }
  if (!withdrawRequestNo || withdrawRequestNoAmount !== amountCents) {
    withdrawRequestNo = buildWithdrawRequestNo();
    withdrawRequestNoAmount = amountCents;
  }
  const merchantName = withdrawTarget.value.merchantName || withdrawTarget.value.merchantId;
  const availableCents = Number(withdrawTarget.value.availableCents || 0);
  try {
    await ElMessageBox.confirm(
      `确认为商户「${merchantName}」（商户ID ${withdrawTarget.value.merchantId}）发起提现：` +
        `当前可用余额 ${yuan(availableCents)}，本次提现 ${yuan(amountCents)}。`,
      '代提现二次确认',
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  withdrawSaving.value = true;
  try {
    await api.request(
      AdminEndpoints.merchantWalletWithdraw(withdrawTarget.value.merchantId),
      'POST',
      { amountCents, requestNo: withdrawRequestNo }
    );
    ElMessage.success('已提交提现');
    withdrawRequestNo = '';
    withdrawRequestNoAmount = 0;
    withdrawVisible.value = false;
    tab.value = 'withdraws';
    await wdCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '代提现失败'));
  } finally {
    withdrawSaving.value = false;
  }
}

async function review(row: Withdraw, approve: boolean) {
  const who = row.merchantName ? `${row.merchantName}（${row.merchantId}）` : row.merchantId;
  try {
    await ElMessageBox.confirm(
      approve
        ? `确认通过商户「${who}」的提现申请并打款 ${yuan(row.amountCents)}${
            row.feeCents != null
              ? `（扣手续费 ${yuan(row.feeCents)}，实付约 ${yuan(row.amountCents == null ? null : row.amountCents - row.feeCents)}）`
              : ''
          }？${payoutModeConfirmText(payoutMode.value)}`
        : `确认驳回商户「${who}」的提现申请？驳回后该申请不再打款。`,
      approve ? '通过并打款' : '驳回申请',
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    );
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '审核失败'));
    }
    return;
  }
  wdRowBusyId.value = row.requestId;
  try {
    const result = await api.request<{ status?: string; payoutMessage?: string | null }>(
      AdminEndpoints.merchantWithdrawReview(row.requestId),
      'POST',
      buildMerchantWithdrawReviewBody(approve)
    );
    // 通过≠已打款：备付拦截停在 APPROVED、渠道失败落 FAILED，此前一律报「已通过」误导运营。
    if (approve && result?.status === 'FAILED') {
      ElMessage.warning(`已通过但打款失败：${result.payoutMessage || '请查看提现单详情'}`);
    } else if (approve && result?.status === 'APPROVED') {
      ElMessage.warning(`已通过，暂未打款：${result.payoutMessage || '等待备付/重试'}`);
    } else {
      ElMessage.success(approve ? '已通过' : '已驳回');
    }
    await wdCrud.load();
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '审核失败'));
  } finally {
    wdRowBusyId.value = '';
  }
}

async function batchReviewWithdraws(approve: boolean) {
  const targets = wdCrud
    .pickSelected(wdCrud.items)
    .filter((r) =>
      canReviewMerchantWithdraw(r.status, auth.hasPerm('ops:merchant-withdraw:review'))
    );
  if (!targets.length) {
    ElMessage.warning('请先勾选待审核提现申请');
    return;
  }
  const label = approve ? '通过并打款' : '驳回';
  // 合计金额必须进确认框：批量点下去是真金白银的打款，只报条数等于让运营盲签。
  // 任一金额缺失合计未知（sumKnown→null→未统计），不按 0 低估打款总额。
  const totalCents = sumKnown(targets.map((r) => r.amountCents));
  try {
    await ElMessageBox.confirm(
      approve
        ? `确认批量通过 ${targets.length} 条提现申请并打款？合计 ${yuan(totalCents)}。${payoutModeConfirmText(payoutMode.value)}`
        : `确认批量驳回 ${targets.length} 条提现申请？合计 ${yuan(totalCents)}（驳回会解冻资金）。`,
      `批量${label}`,
      { type: 'warning', confirmButtonText: '确定', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  wdBatchLoading.value = approve ? 'approve' : 'reject';
  try {
    // 🔴 串行，不许改回 Promise.allSettled（2026-10-20 决策 C）：并行 fan-out 会让
    // 同一商户的兄弟请求互抢钱包锁（aicabinet:lock:merchant:wallet:<merchantId>），
    // 撞出来的 409 不是业务失败，运营无法归因。理由写在 runFundReviewBatch。
    const { ok, failures } = await runFundReviewBatch(
      targets,
      (row) => row.requestNo,
      (row) =>
        api.request(
          AdminEndpoints.merchantWithdrawReview(row.requestId),
          'POST',
          buildMerchantWithdrawReviewBody(approve, { batch: true })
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
    wdCrud.clearSelection();
    await wdCrud.load();
  } finally {
    wdBatchLoading.value = '';
  }
}

async function payout(row: Withdraw) {
  try {
    await ElMessageBox.confirm(
      `确认对该提现申请（${yuan(row.amountCents)}）重新打款？${payoutModeConfirmText(payoutMode.value)}`,
      '重试打款',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消'
      }
    );
    wdRowBusyId.value = row.requestId;
    const result = await api.request<{ status?: string; payoutMessage?: string | null }>(
      AdminEndpoints.merchantWithdrawPayout(row.requestId),
      'POST',
      {}
    );
    if (result?.status === 'FAILED') {
      ElMessage.warning(`打款仍失败：${result.payoutMessage || '请查看提现单详情'}`);
    } else if (result?.status === 'APPROVED') {
      ElMessage.warning(`暂未打款：${result.payoutMessage || '等待备付/重试'}`);
    } else {
      ElMessage.success('已重试打款');
    }
    await wdCrud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '打款失败'));
    }
  } finally {
    wdRowBusyId.value = '';
  }
}

async function cancelFailed(row: Withdraw) {
  try {
    await ElMessageBox.confirm(
      `确认取消该失败提现（${yuan(row.amountCents)}）并解冻资金？取消后不可再打款。`,
      '取消解冻',
      {
        type: 'warning',
        confirmButtonText: '确定解冻',
        cancelButtonText: '返回'
      }
    );
    wdRowBusyId.value = row.requestId;
    await api.request(AdminEndpoints.merchantWithdrawCancel(row.requestId), 'POST', {
      remark: '运营取消解冻'
    });
    ElMessage.success('已取消并解冻');
    await wdCrud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '取消失败'));
    }
  } finally {
    wdRowBusyId.value = '';
  }
}

onMounted(reload);
</script>

<style scoped>
.mb {
  margin-bottom: var(--space-3);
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
.rule-help {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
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
.dialog-merchant {
  padding: var(--space-3) 14px;
  margin-bottom: var(--space-4);
  border: 1px solid var(--layout-border);
  border-radius: 10px;
  background: var(--el-fill-color-light);
}
.dialog-merchant__name {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.dialog-merchant__id {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-sm);
  margin-top: 2px;
}
.dialog-balance {
  display: flex;
  gap: var(--space-5);
  margin-top: 10px;
  font-size: var(--admin-font-size-table);
  color: var(--layout-muted);
}
.dialog-balance b {
  color: var(--layout-text);
  font-variant-numeric: tabular-nums;
}
</style>
