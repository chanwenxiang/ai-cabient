<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >争议审核<HelpTip
                content="识别争议可按低置信 / 兜底识别 / 重力错配分拣；同屏对照录像改 SKU 后一键落账或免单。列表按服务端默认顺序，暂不支持按工单号排序。"
                aria-label="争议审核口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 导出迁入 CrudTable 内建工具条（:csv + exportPerm）；刷新迁入壳内统一交互行 -->
        </div>
      </div>
    </template>

    <el-tabs v-model="categoryTab" class="status-tabs" @tab-change="onCategoryTab">
      <el-tab-pane label="全部类型" name="ALL" />
      <el-tab-pane label="识别争议" name="RECOGNITION" />
    </el-tabs>

    <!-- 客服超额度动钱待审批：后端 money-approvals 此前无前端，超额度退款/免单
         提交后无人能批、申请人也无从跟踪。仅 money-approve 权限可见。 -->
    <div v-if="canMoneyApprove || canResolveDispute" class="money-approval-block">
      <div class="money-approval-head">
        <strong>客服动钱待审批（{{ moneyApprovals.length }} 条）</strong>
        <span class="hint">通过后由申请人重试原操作消费该批准；驳回后原操作不可再执行</span>
        <el-button size="small" :loading="moneyApprovalLoading" @click="loadMoneyApprovals">
          刷新
        </el-button>
      </div>
      <p v-if="!canMoneyApprove" class="hint">
        超额度动钱申请提交后由持 ops:dispute:money-approve
        的审批人在此处理；当前账号无审批权限，看不到待审批列表（含本人申请进度），请联系审批人确认后再以相同参数重试原操作。
      </p>
      <div v-else-if="moneyApprovalError" class="hint">
        加载失败（待审批条数未统计，不代表 0 条）：{{ moneyApprovalError }}
      </div>
      <CrudTable
        v-else
        :table="moneyCrud"
        pref-key="dispute-money-approvals"
        row-key="actionId"
        :show-refresh="false"
        empty-text="暂无客服动钱待审批"
      >
        <el-table-column label="动作" width="130">
          <template #default="{ row }">{{ moneyActionLabel(row.actionType) }}</template>
        </el-table-column>
        <el-table-column label="金额" width="120" align="right" class-name="col-money">
          <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column label="工单 / 订单" min-width="220">
          <template #default="{ row }">
            {{ row.ticketId || '无工单' }} / {{ row.orderId || row.bizRef || '无订单' }}
          </template>
        </el-table-column>
        <el-table-column label="责任方" width="130">
          <template #default="{ row }">{{ responsibilityLabel(row.responsibilityParty) }}</template>
        </el-table-column>
        <el-table-column label="申请人" width="150">
          <template #default="{ row }">
            {{ row.operatorId == null ? '未知' : `申请人编号 ${row.operatorId}` }}
            <el-tag v-if="isSelfMoneyApproval(row)" size="small" type="warning">本人申请</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" align="center" class-name="col-action">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              :loading="moneyDecidingId === row.actionId"
              :disabled="moneyDecidingId != null"
              @click="decideMoneyApproval(row, true)"
            >
              通过
            </el-button>
            <el-button
              size="small"
              type="danger"
              plain
              :loading="moneyDecidingId === row.actionId"
              :disabled="moneyDecidingId != null"
              @click="decideMoneyApproval(row, false)"
            >
              驳回
            </el-button>
          </template>
        </el-table-column>
      </CrudTable>
    </div>

    <el-radio-group
      v-if="categoryTab === 'RECOGNITION'"
      v-model="reviewCodeTab"
      size="small"
      class="review-code-tabs"
      @change="onReviewCodeTab"
    >
      <el-radio-button value="ALL">全部识别</el-radio-button>
      <el-radio-button value="LOW_CONF">低置信</el-radio-button>
      <el-radio-button value="MOCK">兜底识别</el-radio-button>
      <el-radio-button value="GRAVITY_MISMATCH">重力错配</el-radio-button>
      <el-radio-button value="GRAVITY_FILL">重力回填</el-radio-button>
      <el-radio-button value="UNMAPPED">未映射</el-radio-button>
      <el-radio-button value="EMPTY">空识别</el-radio-button>
      <el-radio-button value="NEED_REVIEW">需复核</el-radio-button>
      <el-radio-button value="WHITELIST">白名单</el-radio-button>
    </el-radio-group>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="status" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('dispute_status')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="工单 / 设备编号或名称 / 会话 / 订单 / 原因 / 处理人…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
        <el-button v-hasPermi="['ops:dispute:resolve']" type="primary" @click="openCreateDispute"
          >新建争议</el-button
        >
        <!-- B4 批量：只领取/归档（关闭已解决），不结案不动钱；逐条结果 -->
        <el-button
          v-hasPermi="['ops:dispute:resolve']"
          type="primary"
          plain
          :disabled="!crud.selectedKeys.length"
          :loading="batchActing"
          @click="batchAct('claim')"
          >批量领取（{{ crud.selectedKeys.length }}）</el-button
        >
        <el-button
          v-hasPermi="['ops:dispute:resolve']"
          plain
          :disabled="!crud.selectedKeys.length"
          :loading="batchActing"
          @click="batchAct('close')"
          >批量归档（{{ crud.selectedKeys.length }}）</el-button
        >
        <el-checkbox v-model="queueMode">队列模式</el-checkbox>
      </el-form-item>
    </el-form>

    <!-- 客服代建争议单：会话号/订单号二选一；已有工单后端 409 防重复建单 -->
    <el-dialog v-model="createVisible" title="新建争议工单" width="480px">
      <el-form label-width="90px">
        <el-form-item label="会话号">
          <el-input v-model="createForm.sessionId" clearable placeholder="与订单号二选一" />
        </el-form-item>
        <el-form-item label="订单号">
          <el-input v-model="createForm.orderId" clearable placeholder="与会话号二选一" />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select v-model="createForm.category" style="width: 100%">
            <el-option label="用户申诉" value="USER_APPEAL" />
            <el-option label="识别争议" value="RECOGNITION" />
            <el-option label="录像缺失" value="VIDEO_MISSING" />
            <el-option label="支付问题" value="PAYMENT" />
            <el-option label="库存问题" value="INVENTORY" />
            <el-option label="其他" value="OTHER" />
          </el-select>
        </el-form-item>
        <el-form-item label="优先级">
          <el-select
            v-model="createForm.priority"
            clearable
            placeholder="按金额/类型自动"
            style="width: 100%"
          >
            <el-option label="P0 紧急" value="P0" />
            <el-option label="P1 高" value="P1" />
            <el-option label="P2 中" value="P2" />
            <el-option label="P3 低" value="P3" />
          </el-select>
        </el-form-item>
        <el-form-item label="原因" required>
          <el-input
            v-model="createForm.reason"
            type="textarea"
            :rows="3"
            maxlength="256"
            show-word-limit
            placeholder="争议原因（消费者可见并收到通知）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="createSubmitting" @click="submitCreateDispute"
          >创建</el-button
        >
      </template>
    </el-dialog>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          auto-refresh
          row-key="ticketId"
          manage-table="dispute_ticket"
          selectable
          :actions="rowActions"
          :action-width="168"
          :empty-text="emptyHint"
          :csv="csvOptions"
          :row-class-name="disputeRowClass"
          @action="onRowAction"
        >
          <el-table-column prop="ticketId" label="工单号" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id cell-ellipsis" :title="displayBizNo(row.ticketId)">{{
                displayBizNo(row.ticketId)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="工单" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <button
                type="button"
                class="link-cell cell-ellipsis"
                :title="row.reason || '无'"
                @click="openDetail(row)"
              >
                {{ row.reason || '无' }}
              </button>
            </template>
          </el-table-column>
          <el-table-column
            label="置信度"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="confidenceHint(row)"
                size="small"
                :type="reviewChipType(row)"
                effect="plain"
                >{{ confidenceHint(row) }}</el-tag
              >
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="用户" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <div>{{ enrichedUserDisplay(row).primary }}</div>
              <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                {{ enrichedUserDisplay(row).secondary }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="110" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.deviceId"
                type="button"
                class="link-cell cell-ellipsis"
                :title="`${enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary}（${row.deviceId}）`"
                @click="goDevice(row.deviceId)"
              >
                {{
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary
                }}
              </button>
              <div
                v-if="
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).secondary
                "
                class="muted"
              >
                {{
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).secondary
                }}
              </div>
              <span v-if="!row.deviceId" class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="会话" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.sessionId"
                type="button"
                class="link-cell mono cell-ellipsis"
                :title="String(row.sessionId)"
                @click="goSessions(row.deviceId, row.sessionId)"
              >
                {{ displayBizNo(row.sessionId, '无') }}
              </button>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="关联订单" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.orderId"
                type="button"
                class="link-cell mono cell-ellipsis"
                :title="String(row.orderId)"
                @click="goOrders(row.deviceId, row.orderId)"
              >
                {{ displayBizNo(row.orderId) }}
              </button>
              <span
                v-else
                class="muted"
                :title="
                  row.sessionId
                    ? '争议未结案前通常尚无订单；审单落账（确认/调整/免单）后才会生成订单号'
                    : '无关联会话'
                "
                >{{ row.sessionId ? '待落账' : '无' }}</span
              >
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="disputeStatusType(row.status)">
                {{ displayLabel('dispute_status', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="处理人" width="110" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.assignee" class="cell-ellipsis" :title="row.assignee">{{
                row.assignee
              }}</span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="分类" width="100" class-name="col-text">
            <template #default="{ row }">
              <span
                class="cell-ellipsis"
                :title="displayLabel('dispute_category', row.category, '未知')"
                >{{ displayLabel('dispute_category', row.category, '未知') }}</span
              >
            </template>
          </el-table-column>
          <el-table-column
            label="优先级"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="priorityMeta(row.priority)"
                size="small"
                :type="priorityMeta(row.priority)?.type"
                :effect="priorityMeta(row.priority)?.type === 'danger' ? 'dark' : 'light'"
              >
                {{ priorityMeta(row.priority)?.label }}
              </el-tag>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <!-- billedAmountCents 可空（无订单/未实际扣款时后端下发 null）：
               禁止空值只剩裸 ¥ 符号，空值显明确文案，真实 0 仍 ¥0.00 -->
          <el-table-column label="已扣金额" width="100" align="center" class-name="col-money">
            <template #default="{ row }">
              <span :class="{ muted: row.billedAmountCents == null }">{{
                yuanText(row.billedAmountCents, '未扣款')
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="建议金额" width="100" align="center" class-name="col-money">
            <template #default="{ row }">
              <span :class="{ muted: row.claimedAmountCents == null }">{{
                yuanText(row.claimedAmountCents, '暂无')
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="已退金额" width="100" align="center" class-name="col-money">
            <template #default="{ row }">
              <span :class="{ muted: row.refundedAmountCents == null }">{{
                yuanText(row.refundedAmountCents, '未退款')
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="SLA"
            width="132"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="slaState(row).label"
                size="small"
                :type="slaState(row).overdue ? 'danger' : slaState(row).urgent ? 'warning' : 'info'"
                :effect="slaState(row).overdue ? 'dark' : 'plain'"
                :title="slaState(row).dueAt ? `截止 ${formatDateTime(slaState(row).dueAt)}` : ''"
                >{{ slaState(row).label }}</el-tag
              >
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            label="证据"
            width="88"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="evidenceCount(row) > 0 ? 'success' : 'info'"
                effect="plain"
              >
                {{ evidenceCount(row) > 0 ? `${evidenceCount(row)} 件` : '无' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="创建时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="结案时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.resolvedAt) || '无' }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <ResizableDrawer
      v-if="detailVisible"
      v-model="detailVisible"
      title="争议审单工作台"
      storage-key="admin.drawer.disputes.workbench"
      :default-width="1120"
      :min-width="640"
      :max-width="1400"
      append-to-body
      destroy-on-close
      class="dispute-workbench drawer-workbench"
      @closed="onDetailClosed"
    >
      <el-alert
        v-if="resolveFeedback"
        type="success"
        title="已处理"
        :description="resolveFeedback.message"
        show-icon
        :closable="false"
        class="resolve-feedback"
      />

      <div
        v-if="queueMode && selected"
        class="queue-bar"
        style="
          display: flex;
          justify-content: space-between;
          align-items: center;
          gap: var(--space-3);
          margin-bottom: var(--space-3);
        "
      >
        <span>队列模式：处理完点「下一条」直接打开本页下一条，不用回列表</span>
        <el-button type="primary" size="small" @click="openNextInQueue">下一条</el-button>
      </div>
      <div v-if="selected" class="workbench-stack">
        <div class="workbench-grid">
          <section class="workbench-media">
            <div class="items-title">
              会话录像<HelpTip
                content="内嵌的只是第 1 路画面；柜内左右两路完整录像与「拉取柜内视频」请用下方「柜机录像」。"
                aria-label="会话录像范围"
              />
            </div>
            <div v-if="embedVideoUrl" class="video-wrap">
              <video :src="embedVideoUrl" controls playsinline class="session-video">
                <track
                  kind="captions"
                  srclang="zh"
                  label="现场录像无对白字幕"
                  src="data:text/vtt,WEBVTT"
                />
                <track
                  kind="descriptions"
                  srclang="zh"
                  label="购物过程监控录像"
                  src="data:text/vtt,WEBVTT"
                />
              </video>
            </div>
            <div v-if="embedVideoUrl && auth.hasPerm('ops:device:video')" class="hint">
              内嵌的只是第 1 路画面；柜内左右两路完整录像与「拉取柜内视频」请用下方「柜机录像」。
            </div>
            <el-empty
              v-else-if="videoAttempted && !videoLoading"
              description="暂无录像或加载失败"
              :image-size="64"
            />
            <div v-else-if="videoLoading" class="video-loading">录像{{ UI_COPY.loading }}</div>
            <div v-else class="video-loading muted">尚未加载录像</div>
            <div v-if="!embedVideoUrl && videoAttempted && !videoLoading" class="no-video-guide">
              <span>无录像结案</span>
              <HelpTip
                content="先点「重新加载录像」或「新窗口打开」再试；仍无法播放时，勾选「无录像 / 无法播放，仍结案」后处理结案。会话登记有录像时必须先观看并勾选「已对照录像核对」；两项互斥，不能同时勾选。"
                aria-label="无录像结案步骤"
              />
            </div>
            <div class="workbench-media-actions">
              <el-button
                v-if="selected.sessionId && auth.hasPerm('ops:device:video')"
                type="primary"
                size="small"
                @click="cabinetVideoDialog?.open({ sessionId: selected.sessionId })"
                >柜机录像（左右两路）</el-button
              >
              <el-button
                v-if="selected.sessionId && auth.hasPerm('ops:session:list')"
                type="warning"
                size="small"
                :loading="videoLoading"
                @click="loadEmbedVideo(selected.sessionId, true, selected.videoPreviewUrl)"
                >重新加载录像</el-button
              >
              <el-button
                v-if="selected.sessionId && auth.hasPerm('ops:session:list')"
                link
                type="primary"
                @click="playVideo(selected.sessionId, selected.videoPreviewUrl, selected.ticketId)"
                >新窗口打开</el-button
              >
              <!-- 后端 validateVideoReviewGate 按 shopping_session.video_uri 判定，两项互斥：
                   有录像只能勾「已对照录像核对」；无录像只能勾「无录像仍结案」 -->
              <el-checkbox v-if="sessionHasVideo" v-model="videoReviewed"
                >已对照录像核对</el-checkbox
              >
              <el-checkbox v-else v-model="noVideoAck">无录像 / 无法播放，仍结案</el-checkbox>
              <el-button
                v-if="
                  (selected.sessionId || selected.orderId || selected.deviceId) &&
                  canAccessPath('/exceptions')
                "
                size="small"
                @click="goExceptions(selected)"
                >异常中心</el-button
              >
              <el-button
                v-if="selected.orderId && canAccessPath('/orders')"
                size="small"
                @click="goOrders(selected.deviceId, selected.orderId)"
                >关联订单</el-button
              >
            </div>
          </section>

          <section class="workbench-meta">
            <el-alert
              v-if="selected.reviewCode === 'MOCK' || /模拟|非生产精度/.test(selected.reason || '')"
              type="warning"
              :closable="false"
              show-icon
              title="当前为兜底识别，精度有限；请对照录像人工确认后再落账。"
              class="suggest-alert"
            />
            <el-descriptions :column="2" border size="small" class="workbench-desc">
              <el-descriptions-item label="工单" :span="2">
                <span class="cell-id">{{ selected.ticketId }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="会话">
                <button
                  v-if="selected.sessionId"
                  type="button"
                  class="link-cell mono"
                  @click="goSessions(selected.deviceId, selected.sessionId)"
                >
                  {{ displayBizNo(selected.sessionId, '无') }}
                </button>
                <span v-else class="muted">暂无</span>
              </el-descriptions-item>
              <el-descriptions-item label="用户">
                {{ enrichedUserDisplay(selected).primary }}
                <span v-if="enrichedUserDisplay(selected).secondary" class="muted">
                  （{{ enrichedUserDisplay(selected).secondary }}）
                </span>
              </el-descriptions-item>
              <el-descriptions-item label="设备">
                <button
                  v-if="selected.deviceId"
                  type="button"
                  class="link-cell"
                  @click="goDevice(selected.deviceId)"
                >
                  {{
                    enrichedNameDisplay(
                      selected.deviceDisplayName,
                      selected.deviceName,
                      selected.deviceId
                    ).primary
                  }}
                  <span
                    v-if="
                      enrichedNameDisplay(
                        selected.deviceDisplayName,
                        selected.deviceName,
                        selected.deviceId
                      ).secondary
                    "
                    class="muted"
                  >
                    （{{
                      enrichedNameDisplay(
                        selected.deviceDisplayName,
                        selected.deviceName,
                        selected.deviceId
                      ).secondary
                    }}）
                  </span>
                </button>
                <span v-else class="muted">暂无</span>
              </el-descriptions-item>
              <el-descriptions-item label="原因" :span="2">
                <div class="reason-block">
                  <span>{{ selected.reason || '无' }}</span>
                  <el-tag
                    v-if="confidenceHint(selected)"
                    size="small"
                    :type="reviewChipType(selected)"
                    effect="plain"
                  >
                    {{ confidenceHint(selected) }}
                  </el-tag>
                </div>
              </el-descriptions-item>
              <el-descriptions-item
                v-if="selected.detectedClasses?.length"
                label="检出类"
                :span="2"
              >
                <div class="detected-classes">
                  {{ selected.detectedClasses.join('、') }}
                  <el-button
                    v-if="selected.reviewCode === 'UNMAPPED' || selected.detectedClasses.length"
                    link
                    type="primary"
                    @click="goVisionMapping(selected)"
                    >去映射</el-button
                  >
                </div>
              </el-descriptions-item>
              <el-descriptions-item label="已扣金额">
                <span :class="{ muted: selected.billedAmountCents == null }">{{
                  yuanText(selected.billedAmountCents, '未扣款')
                }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="建议金额">
                <span :class="{ muted: selected.claimedAmountCents == null }">{{
                  yuanText(selected.claimedAmountCents, '暂无')
                }}</span>
              </el-descriptions-item>
              <el-descriptions-item v-if="selectedAmountDiffNote" label="差额说明" :span="2">
                <span class="amount-diff">{{ selectedAmountDiffNote }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="已退金额">
                <span :class="{ muted: selected.refundedAmountCents == null }">{{
                  yuanText(selected.refundedAmountCents, '未退款')
                }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="优先级">
                <el-tag
                  v-if="priorityMeta(selected.priority)"
                  size="small"
                  :type="priorityMeta(selected.priority)?.type"
                  >{{ priorityMeta(selected.priority)?.label }}</el-tag
                >
                <span v-else class="muted">—</span>
              </el-descriptions-item>
              <el-descriptions-item label="SLA">
                <el-tag
                  v-if="slaState(selected).label"
                  size="small"
                  :type="
                    slaState(selected).overdue
                      ? 'danger'
                      : slaState(selected).urgent
                        ? 'warning'
                        : 'info'
                  "
                  :effect="slaState(selected).overdue ? 'dark' : 'plain'"
                  >{{ slaState(selected).label }}</el-tag
                >
                <span v-if="slaState(selected).dueAt" class="muted">
                  截止 {{ formatDateTime(slaState(selected).dueAt) }}</span
                >
                <span v-if="!slaState(selected).label" class="muted">—</span>
              </el-descriptions-item>
              <el-descriptions-item label="状态">
                <el-tag
                  v-if="resolveFeedback || selected.status !== 'OPEN'"
                  type="success"
                  effect="light"
                  size="small"
                >
                  {{ resolveFeedback ? '已处理' : dictLabel('dispute_status', selected.status) }}
                </el-tag>
                <el-tag v-else size="small" type="warning">
                  {{ dictLabel('dispute_status', selected.status) }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="处理人">
                <span v-if="selected.assignee">{{ selected.assignee }}</span>
                <span v-else class="muted">—</span>
              </el-descriptions-item>
              <el-descriptions-item v-if="selected.resolvedAt" label="处理时间">
                {{ formatDateTime(selected.resolvedAt) }}
              </el-descriptions-item>
              <el-descriptions-item label="关联订单" :span="2">
                <button
                  v-if="selected.orderId"
                  type="button"
                  class="link-cell mono"
                  @click="goOrders(selected.deviceId, selected.orderId)"
                >
                  {{ displayBizNo(selected.orderId) }}
                </button>
                <span
                  v-else
                  class="muted"
                  title="争议未结案前通常尚无订单；审单落账（确认/调整/免单）后才会生成订单号"
                  >待落账</span
                >
              </el-descriptions-item>
            </el-descriptions>
          </section>
        </div>

        <section class="workbench-support">
          <el-tabs v-model="detailTab" @tab-change="onDetailTab">
            <el-tab-pane label="证据与流水" name="evidence">
              <div v-if="merchantMessages.length" class="message-block">
                <div class="items-title">商户 / 消费者留言</div>
                <div
                  v-for="(msg, idx) in merchantMessages"
                  :key="`${msg.role}-${idx}`"
                  class="message-row"
                >
                  <el-tag size="small" effect="plain" type="info">{{ msg.roleLabel }}</el-tag>
                  <span class="message-content">{{ msg.content }}</span>
                  <span v-if="msg.at" class="muted">{{ formatDateTime(msg.at) }}</span>
                </div>
              </div>
              <div v-if="evidenceLoading" class="muted">证据{{ UI_COPY.loading }}</div>
              <div v-else-if="evidenceError" class="inline-error">
                <span>{{ evidenceError }}</span>
                <el-button size="small" link type="primary" @click="loadEvidence(true)"
                  >重试加载证据</el-button
                >
              </div>
              <template v-else-if="evidence">
                <div v-if="evidence.images.length" class="evidence-block">
                  <div class="items-title">证据图（点击预览大图）</div>
                  <div class="evidence-grid">
                    <figure
                      v-for="(img, idx) in evidence.images"
                      :key="img.url"
                      class="evidence-figure"
                    >
                      <el-image
                        :src="img.url"
                        :preview-src-list="evidencePreviewList"
                        :initial-index="idx"
                        fit="cover"
                        preview-teleported
                        class="evidence-thumb"
                      />
                      <figcaption class="muted">{{ img.label || img.kind }}</figcaption>
                    </figure>
                  </div>
                </div>
                <div v-if="evidence.recognitionImages.length" class="evidence-block">
                  <div class="items-title">识别图（点击预览大图）</div>
                  <div class="evidence-grid">
                    <figure
                      v-for="(img, idx) in evidence.recognitionImages"
                      :key="img.url"
                      class="evidence-figure"
                    >
                      <el-image
                        :src="img.url"
                        :preview-src-list="recognitionPreviewList"
                        :initial-index="idx"
                        fit="cover"
                        preview-teleported
                        class="evidence-thumb"
                      />
                      <figcaption class="muted">{{ img.label || img.kind }}</figcaption>
                    </figure>
                  </div>
                </div>
                <div
                  v-if="evidence.videoUrl && evidence.videoUrl !== embedVideoUrl"
                  class="evidence-block"
                >
                  <div class="items-title">证据录像</div>
                  <div class="video-wrap">
                    <video :src="evidence.videoUrl" controls playsinline class="session-video" />
                  </div>
                </div>
                <div v-if="evidence.timeline.length" class="evidence-block">
                  <div class="items-title">开门时间线</div>
                  <el-timeline>
                    <el-timeline-item
                      v-for="(item, idx) in evidence.timeline"
                      :key="idx"
                      :timestamp="item.at ? formatDateTime(item.at) : ''"
                    >
                      {{ item.label }}
                    </el-timeline-item>
                  </el-timeline>
                </div>
                <div v-if="evidence.payments.length" class="evidence-block">
                  <div class="items-title">支付流水</div>
                  <el-table :data="evidence.payments" size="small" stripe border>
                    <el-table-column label="时间" min-width="150" class-name="col-text">
                      <template #default="{ row }">{{ formatDateTime(row.at) || '—' }}</template>
                    </el-table-column>
                    <el-table-column label="类型" min-width="100" class-name="col-text">
                      <template #default="{ row }">{{
                        displayLabel('pay_channel', row.type, row.type || '—')
                      }}</template>
                    </el-table-column>
                    <el-table-column label="金额" width="110" align="center" class-name="col-money">
                      <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
                    </el-table-column>
                    <el-table-column label="状态" width="110" align="center" class-name="col-text">
                      <template #default="{ row }">{{ paymentStatusLabel(row.status) }}</template>
                    </el-table-column>
                  </el-table>
                </div>
                <el-empty
                  v-if="
                    !evidence.images.length &&
                    !evidence.recognitionImages.length &&
                    !evidence.videoUrl &&
                    !evidence.timeline.length &&
                    !evidence.payments.length &&
                    !merchantMessages.length
                  "
                  description="暂无证据"
                  :image-size="64"
                />
              </template>
            </el-tab-pane>

            <el-tab-pane label="历史聚合" name="related">
              <div v-if="relatedLoading" class="muted">历史聚合{{ UI_COPY.loading }}</div>
              <div v-else-if="relatedError" class="inline-error">
                <span>{{ relatedError }}</span>
                <el-button size="small" link type="primary" @click="loadRelated(true)"
                  >重试加载</el-button
                >
              </div>
              <template v-else-if="related">
                <div class="related-counts">
                  <el-tag size="small" type="info">同用户 {{ related.counts.sameUser }} 单</el-tag>
                  <el-tag size="small" :type="related.badCabinetSuspect ? 'danger' : 'info'"
                    >同柜 {{ related.counts.sameDevice }} 单</el-tag
                  >
                  <HelpTip
                    v-if="related.badCabinetSuspect"
                    content="疑似问题柜机：同柜历史争议偏多，请优先排查设备识别/重力状态后再裁决。"
                  />
                  <el-tag size="small" type="info">同 SKU {{ related.counts.sameSku }} 单</el-tag>
                </div>
                <div v-for="group in relatedGroups" :key="group.key" class="evidence-block">
                  <div class="items-title">{{ group.label }}（{{ group.count }}）</div>
                  <el-table
                    v-if="group.items.length"
                    :data="group.items"
                    size="small"
                    stripe
                    border
                  >
                    <el-table-column label="工单" min-width="130" class-name="col-text">
                      <template #default="{ row }">{{ row.id || '—' }}</template>
                    </el-table-column>
                    <el-table-column label="摘要" min-width="160" class-name="col-text">
                      <template #default="{ row }">
                        <span class="cell-ellipsis" :title="row.title">{{ row.title }}</span>
                      </template>
                    </el-table-column>
                    <el-table-column label="状态" width="100" align="center" class-name="col-text">
                      <template #default="{ row }">{{
                        displayLabel('dispute_status', row.status, row.status || '—')
                      }}</template>
                    </el-table-column>
                    <el-table-column label="金额" width="100" align="center" class-name="col-money">
                      <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
                    </el-table-column>
                    <el-table-column
                      label="创建时间"
                      width="160"
                      align="center"
                      class-name="col-text"
                    >
                      <template #default="{ row }">{{
                        formatDateTime(row.createdAt) || '—'
                      }}</template>
                    </el-table-column>
                  </el-table>
                  <span v-else class="muted">暂无</span>
                </div>
              </template>
            </el-tab-pane>

            <el-tab-pane label="回复消费者" name="reply">
              <!-- 后端 reply 端点要 ops:dispute:reply（非 resolve）：此前按 resolve 显入口，
                   只有 resolve 无 reply 的账号点发送必 403，有 reply 无 resolve 的反被挡在门外 -->
              <div v-if="selected.status !== 'OPEN'" class="muted">
                工单已结案/关闭，不能再回复消费者；如需继续沟通请先重开工单。
              </div>
              <div v-else-if="auth.hasPerm('ops:dispute:reply')">
                <div class="items-title">话术模板（点击预填，可编辑，不会直接发送）</div>
                <div class="reply-templates">
                  <el-button
                    v-for="tpl in DISPUTE_REPLY_TEMPLATES"
                    :key="tpl.label"
                    size="small"
                    plain
                    @click="applyReplyTemplate(tpl.content)"
                    >{{ tpl.label }}</el-button
                  >
                </div>
                <el-input
                  v-model="replyText"
                  type="textarea"
                  :rows="5"
                  :maxlength="DISPUTE_REPLY_MAX_LENGTH"
                  show-word-limit
                  placeholder="回复消费者内容（发送前可编辑）"
                />
                <div class="reply-actions">
                  <el-button
                    v-hasPermi="['ops:dispute:reply']"
                    type="primary"
                    :loading="replySending"
                    :disabled="!replyText.trim()"
                    @click="submitReply"
                    >发送回复</el-button
                  >
                </div>
              </div>
              <span v-else class="muted">无回复权限（需 ops:dispute:reply）</span>
            </el-tab-pane>
          </el-tabs>
        </section>

        <section v-if="selected.suggestedItems?.length" class="workbench-suggest">
          <div class="items-title">识别建议（只读）</div>
          <el-table
            :data="selected.suggestedItems"
            size="small"
            stripe
            border
            class="suggest-table"
          >
            <el-table-column prop="skuName" label="商品" min-width="110" class-name="col-text" />
            <el-table-column prop="skuId" label="SKU" min-width="110" class-name="col-text">
              <template #default="{ row }">
                <span class="cell-ellipsis" :title="String(row.skuId || '')">{{ row.skuId }}</span>
              </template>
            </el-table-column>
            <el-table-column
              prop="quantity"
              label="数量"
              width="72"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              label="单价"
              width="88"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuanText(row.unitPriceCents, '暂无') }}</template>
            </el-table-column>
            <el-table-column
              label="小计"
              width="88"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuanText(row.lineAmountCents, '暂无') }}</template>
            </el-table-column>
            <!-- 无「货道」列：开门柜（将邑 BOUND）订单行的 slot 恒空。 -->
          </el-table>
        </section>

        <div v-if="selected.status === 'OPEN'" class="workbench-settle">
          <div class="adjust-block">
            <div class="items-title">调整明细（落账依据）</div>
            <div class="suggest-alert">
              <span>调整后落账</span>
              <HelpTip
                content="对照左侧录像修改 SKU / 数量后，用「按调整明细落账」写回账单差额。"
                aria-label="调整明细落账说明"
              />
            </div>
            <div class="manual-lines">
              <div v-for="(line, index) in draftLines" :key="index" class="manual-line">
                <el-select v-model="line.skuId" filterable placeholder="选择商品">
                  <el-option
                    v-for="sku in skus"
                    :key="sku.skuId"
                    :label="`${sku.skuName}（${yuanText(sku.priceCents)}）`"
                    :value="sku.skuId"
                  />
                </el-select>
                <el-input-number
                  v-model="line.quantity"
                  :min="1"
                  :max="99"
                  controls-position="right"
                />
                <el-button type="danger" link @click="removeDraftLine(index)">删除</el-button>
              </div>
              <div class="manual-line-toolbar">
                <el-button size="small" @click="draftLines.push({ skuId: '', quantity: 1 })"
                  >添加商品</el-button
                >
                <el-button link type="primary" @click="resetDraftFromSuggested"
                  >从识别建议填充</el-button
                >
              </div>
            </div>
          </div>
          <div class="resolve-reason">
            <div class="items-title">裁决理由（驳回/拒绝裁决必填）</div>
            <el-input
              v-model="resolveReason"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              placeholder="维持原账单（驳回/拒绝）时必须填写理由；其他裁决可填处理说明"
            />
          </div>
          <div class="resolve-reason">
            <div class="items-title">责任方 / 原因代码（免单退款成本归属与回库判定）</div>
            <el-select v-model="resolveResponsibilityParty" aria-label="责任方">
              <el-option
                v-for="o in REFUND_RESPONSIBILITY_OPTIONS"
                :key="o.value"
                :label="`责任方：${o.label}`"
                :value="o.value"
              />
            </el-select>
            <el-select v-model="resolveReasonCode" aria-label="原因代码">
              <el-option
                v-for="o in REFUND_REASON_CODE_OPTIONS"
                :key="o.value"
                :label="o.label"
                :value="o.value"
              />
            </el-select>
            <span class="muted"> 平台/识别厂商责任不冲商户钱包；破损/过期等强制不回库 </span>
          </div>
          <div class="workbench-settle-actions">
            <el-button
              v-hasPermi="['ops:dispute:resolve']"
              type="warning"
              plain
              :loading="claiming"
              @click="claimSelected"
              >{{
                selected?.assignee
                  ? `认领工单（当前：${selected.assignee}）`
                  : '认领工单（当前未认领）'
              }}</el-button
            >
            <!-- 无已扣账单也须可驳回结案（后端 KEEP 零金额合法），否则只能被迫免单/改单动钱 -->
            <el-button
              v-hasPermi="['ops:dispute:resolve']"
              type="primary"
              :loading="resolving"
              @click="resolveSelected('KEEP')"
              >{{ displayLabel('dispute_resolution', 'KEEP') }}</el-button
            >
            <el-button
              v-hasPermi="['ops:dispute:resolve']"
              type="success"
              :loading="resolving"
              :disabled="!draftConfirmItems.length"
              @click="resolveSelected('ADJUST')"
              >{{ displayLabel('dispute_resolution', 'ADJUST') }}</el-button
            >
            <el-button
              v-hasPermi="['ops:dispute:resolve']"
              type="danger"
              plain
              :loading="resolving"
              @click="resolveSelected('WAIVE')"
              >{{ displayLabel('dispute_resolution', 'WAIVE') }}</el-button
            >
          </div>
        </div>
      </div>
    </ResizableDrawer>

    <OrderJiangyiVideoDialog ref="cabinetVideoDialog" />
  </el-card>
</template>

<script setup lang="ts">
import { yuanText, centsToYuanFixed } from '@/utils/display'; // 金额/价格缺失显未统计，不假 ¥0.00
import { computed, onActivated, onDeactivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  CircleClose,
  Link,
  RefreshLeft,
  VideoCamera,
  View,
  Warning
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import OrderJiangyiVideoDialog from '@/components/order/OrderJiangyiVideoDialog.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { disputeAmountDiffNote } from '@/utils/dispute-amount-note';
import {
  buildDisputeResolveBody,
  buildDisputeVideoAck,
  REFUND_REASON_CODE_OPTIONS,
  REFUND_RESPONSIBILITY_OPTIONS,
  type DisputeResolutionType,
  type RefundReasonCode,
  type RefundResponsibilityParty
} from '@/utils/money-ui-contracts';
import type { DisputeTicketDto, OrderLineDto, PageResult } from '@aicabinet/shared-types';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { api, postJsonKeepErrorData } from '@/api/client';
import {
  buildDisputeReplyPayload,
  DISPUTE_REPLY_MAX_LENGTH,
  DISPUTE_REPLY_TEMPLATES,
  extractApproval,
  normalizeEvidence,
  normalizeMessages,
  normalizeRelated,
  priorityMeta,
  slaState,
  validateRejectReason,
  type DisputeEvidence,
  type DisputeRelated
} from '@/utils/dispute-support';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { enrichedNameDisplay, enrichedUserDisplay } from '@/utils/display-enrichment';

interface ResolveDisputeResultDto {
  order?: { orderId?: string } | null;
  resolutionType?: string;
  originalAmountCents?: number;
  finalAmountCents?: number;
  adjustmentCents?: number;
  message?: string;
}

type SkuOption = { skuId: string; skuName: string; priceCents?: number };

/** 第六轮后端新增字段（部署窗口容错，旧响应缺失不报错） */
type DisputeRow = DisputeTicketDto & {
  /** 后端 DisputeEnriched 展示字段（userId 经 session 回填，基础 DTO 无此字段） */
  userId?: number;
  userName?: string;
  userPhone?: string;
  deviceDisplayName?: string;
  overdue?: boolean;
  merchantMessage?: string;
  merchantMessages?: unknown;
  messages?: unknown;
  merchantReply?: string;
};

const route = useRoute();
const router = useRouter();
const { auth, canAccessPath, goPath } = useNavAccess();
const cabinetVideoDialog = ref<InstanceType<typeof OrderJiangyiVideoDialog> | null>(null);
const videoLoading = ref(false);
const videoAttempted = ref(false);
const embedVideoUrl = ref('');
let embedVideoRevoke: (() => void) | null = null;
const status = ref('OPEN');
const categoryTab = ref('ALL');
const reviewCodeTab = ref('ALL');
const keyword = ref('');
const focusDisputeId = ref('');
const selected = ref<DisputeRow | null>(null);
const detailVisible = ref(false);
const resolving = ref(false);
const claiming = ref(false);
const resolveFeedback = ref<{ message: string } | null>(null);
const videoReviewed = ref(false);
const noVideoAck = ref(false);
/** 2026-12-24：后端下发统一判据（旧边缘 video_uri 非空 或将邑视频台账有可播分片）；
 *  旧响应缺字段时回退到 video_uri，避免部署窗口误判。 */
const sessionHasVideo = computed(() => {
  const required = selected.value?.videoReviewRequired;
  if (typeof required === 'boolean') return required;
  return !!(selected.value?.videoUri || '').trim();
});
const skus = ref<SkuOption[]>([]);
const draftLines = ref<{ skuId: string; quantity: number }[]>([]);

// 第六轮【售后客服】详情页签状态；detailSeq 防切单串数据（证据/聚合/详情三路共用）
const detailTab = ref('evidence');
const evidence = ref<DisputeEvidence | null>(null);
const evidenceLoading = ref(false);
const evidenceError = ref('');
const related = ref<DisputeRelated | null>(null);
const relatedLoading = ref(false);
const relatedError = ref('');
const replyText = ref('');
const replySending = ref(false);
const resolveReason = ref('');
const resolveResponsibilityParty = ref<RefundResponsibilityParty>('MERCHANT');
const resolveReasonCode = ref<RefundReasonCode>('OTHER');
const approvalFeedback = ref('');
let detailSeq = 0;

const merchantMessages = computed(() =>
  normalizeMessages(
    selected.value?.merchantMessages,
    selected.value?.messages,
    selected.value?.merchantMessage,
    selected.value?.merchantReply,
    evidence.value?.messages
  )
);
const evidencePreviewList = computed(() => evidence.value?.images.map((i) => i.url) ?? []);
const recognitionPreviewList = computed(
  () => evidence.value?.recognitionImages.map((i) => i.url) ?? []
);
const relatedGroups = computed(() => {
  const r = related.value;
  if (!r) return [];
  return [
    { key: 'sameUser', label: '同用户历史', count: r.counts.sameUser, items: r.sameUser },
    { key: 'sameDevice', label: '同柜历史', count: r.counts.sameDevice, items: r.sameDevice },
    { key: 'sameSku', label: '同 SKU 历史', count: r.counts.sameSku, items: r.sameSku }
  ];
});

function disputeRowClass({ row }: { row: DisputeRow }): string {
  return slaState(row).overdue ? 'row-sla-overdue' : '';
}

const PAYMENT_STATUS_LABELS: Record<string, string> = {
  PAID: '已支付',
  SUCCESS: '成功',
  REFUNDED: '已退款',
  PARTIAL_REFUNDED: '部分退款',
  FAILED: '失败',
  PENDING: '处理中',
  WAIVED: '已免单'
};
function paymentStatusLabel(status?: string): string {
  const raw = (status || '').trim();
  if (!raw) return '—';
  return PAYMENT_STATUS_LABELS[raw.toUpperCase()] || raw;
}

async function loadEvidence(force = false) {
  const ticketId = selected.value?.ticketId;
  if (!ticketId || evidenceLoading.value || (evidence.value && !force)) return;
  // 后端证据端点要 ops:dispute:evidence：无此权限不发必 403 的请求，直接说明（留言仍可看）
  if (!auth.hasPerm('ops:dispute:evidence')) {
    evidenceError.value = '无证据查看权限（需 ops:dispute:evidence），商户/消费者留言见上方';
    return;
  }
  const seq = detailSeq;
  evidenceLoading.value = true;
  evidenceError.value = '';
  try {
    const raw = await api.request<unknown>(AdminEndpoints.disputeEvidence(ticketId), 'GET');
    if (seq !== detailSeq || selected.value?.ticketId !== ticketId) return;
    evidence.value = normalizeEvidence(raw);
  } catch (e) {
    if (seq !== detailSeq) return;
    evidenceError.value = `证据加载失败：${errorMessage(e, '请重试')}`;
  } finally {
    if (seq === detailSeq) evidenceLoading.value = false;
  }
}

async function loadRelated(force = false) {
  const ticketId = selected.value?.ticketId;
  if (!ticketId || relatedLoading.value || (related.value && !force)) return;
  const seq = detailSeq;
  relatedLoading.value = true;
  relatedError.value = '';
  try {
    const raw = await api.request<unknown>(AdminEndpoints.disputeRelated(ticketId), 'GET');
    if (seq !== detailSeq || selected.value?.ticketId !== ticketId) return;
    related.value = normalizeRelated(raw);
  } catch (e) {
    if (seq !== detailSeq) return;
    relatedError.value = `历史聚合加载失败：${errorMessage(e, '请重试')}`;
  } finally {
    if (seq === detailSeq) relatedLoading.value = false;
  }
}

function onDetailTab(name: string | number) {
  if (name === 'evidence') void loadEvidence();
  if (name === 'related') void loadRelated();
}

/** 话术模板只预填（可编辑），绝不直接发送；已有编辑内容时先确认，避免误点模板覆盖草稿。 */
async function applyReplyTemplate(content: string) {
  if (replyText.value.trim() && replyText.value.trim() !== content.trim()) {
    try {
      await ElMessageBox.confirm('当前回复草稿将被话术模板覆盖，确认替换？', '替换回复草稿', {
        type: 'warning',
        confirmButtonText: '替换',
        cancelButtonText: '保留草稿'
      });
    } catch {
      return;
    }
  }
  replyText.value = content;
}

async function submitReply() {
  const ticketId = selected.value?.ticketId;
  const content = replyText.value.trim();
  if (!ticketId || replySending.value) return;
  if (!content) {
    ElMessage.warning('请填写回复内容');
    return;
  }
  replySending.value = true;
  try {
    // 后端 ReplyRequest 字段是 body（发 content 会恒空报「回复内容不能为空」）
    await api.request(
      AdminEndpoints.disputeReply(ticketId),
      'POST',
      buildDisputeReplyPayload(content)
    );
    ElMessage.success('回复已发送给消费者');
    replyText.value = '';
    // 发送后刷新详情消息（此前只弹成功，留言区看不到刚发的回复，易重复发送）
    const seq = detailSeq;
    try {
      const detail = await api.request<DisputeRow>(AdminEndpoints.dispute(ticketId), 'GET');
      if (seq === detailSeq && selected.value?.ticketId === ticketId) {
        selected.value = { ...selected.value, ...detail };
      }
    } catch {
      // 刷新失败不否定已发送结果
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '回复发送失败'));
  } finally {
    replySending.value = false;
  }
}

/**
 * 打开详情后补拉详情本体并合并：列表行不带商户留言等字段，
 * 此前只渲染列表行 ⇒ 商户消息「不渲染」。证据/聚合随详情一并预取，页签秒开。
 */
async function loadDetailExtras(ticketId: string) {
  const seq = detailSeq;
  void loadEvidence();
  void loadRelated();
  try {
    const detail = await api.request<DisputeRow>(AdminEndpoints.dispute(ticketId), 'GET');
    if (seq !== detailSeq || selected.value?.ticketId !== ticketId || resolveFeedback.value) {
      return;
    }
    selected.value = { ...selected.value, ...detail };
    // 详情带回识别建议且运营尚未编辑明细时，用建议回填调整行
    if (
      draftLines.value.length === 1 &&
      !draftLines.value[0].skuId &&
      detail.suggestedItems?.length
    ) {
      resetDraftFromSuggested();
    }
  } catch {
    // 详情补拉失败不拖垮工作台：列表行字段仍可审单，证据页签有独立重试
  }
}

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// 首查依赖路由查询参数（status/category/reviewCode/keyword/ticketId）先落位，故 autoLoad:false，onMounted 显式首查。
const crud = useCrudTable<DisputeRow>({
  rowKey: (r) => r.ticketId,
  errorMessage: '加载失败，请重试',
  autoLoad: false,
  fetchPage: async (params) => {
    const data = await api.request<PageResult<DisputeRow>>(
      AdminEndpoints.disputesList(buildDisputeListQuery(params.page, params.size)),
      'GET'
    );
    // 关键词若是工单号（雪花）被当成 sessionId 会空；回退按 ticketId 拉详情
    if (!(data.items || []).length && keyword.value.trim()) {
      const fallback = await tryLoadTicketByNumericKeyword(keyword.value.trim());
      // 🔴 兜底行此前绕过状态/分类/复核码筛选：状态筛 OPEN 时也能列出已结案工单，total 也与筛选集不符
      if (fallback && matchesDisputeFilters(fallback)) return { items: [fallback], total: 1 };
    }
    return data;
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '争议',
  exportPerm: 'ops:dispute:export',
  headers: [
    '工单',
    '用户',
    '用户手机',
    '设备',
    '会话',
    '关联订单',
    '状态',
    '处理人',
    '分类',
    '优先级',
    '已扣金额',
    '建议金额',
    '已退金额',
    'SLA',
    '原因',
    '创建时间',
    '结案时间'
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.ticketId,
      enrichedUserDisplay(row).primary,
      // 导出文件脱敏：明文手机号不落 CSV（页面展示口径不变）
      (row.userPhone || '').replace(/(\d{3})\d{4}(\d{4})/, '$1****$2'),
      `${enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary}（${
        row.deviceId || ''
      }）`,
      row.sessionId,
      row.orderId,
      displayLabel('dispute_status', row.status, '未知'),
      row.assignee || '',
      displayLabel('dispute_category', row.category, '未知'),
      priorityMeta(row.priority)?.label || '',
      money(row.billedAmountCents),
      row.claimedAmountCents != null ? money(row.claimedAmountCents) : '',
      row.refundedAmountCents != null ? money(row.refundedAmountCents) : '',
      slaState(row).label,
      row.reason,
      formatDateTime(row.createdAt),
      formatDateTime(row.resolvedAt)
    ])
};

/** 客服代建争议单（后台此前无建单入口）。 */
const createVisible = ref(false);
const createSubmitting = ref(false);
const createForm = ref({
  sessionId: '',
  orderId: '',
  category: 'USER_APPEAL',
  priority: '',
  reason: ''
});
function openCreateDispute() {
  createForm.value = {
    sessionId: '',
    orderId: '',
    category: 'USER_APPEAL',
    priority: '',
    reason: ''
  };
  createVisible.value = true;
}
async function submitCreateDispute() {
  const sessionId = createForm.value.sessionId.trim();
  const orderId = createForm.value.orderId.trim();
  const reason = createForm.value.reason.trim();
  if (!sessionId && !orderId) {
    ElMessage.warning('请填写会话号或订单号（二选一）');
    return;
  }
  if (!reason) {
    ElMessage.warning('请填写争议原因');
    return;
  }
  createSubmitting.value = true;
  try {
    const created = await api.request<DisputeRow>(AdminEndpoints.disputeCreate, 'POST', {
      sessionId: sessionId || undefined,
      orderId: orderId || undefined,
      category: createForm.value.category,
      priority: createForm.value.priority || undefined,
      reason
    });
    createVisible.value = false;
    ElMessage.success(`争议工单已创建：${created.ticketId}`);
    // 建后定位到该单：关键词=工单号、状态=OPEN，避免落回全量列表找不到
    status.value = 'OPEN';
    keyword.value = created.ticketId;
    await crud.search();
  } catch (e) {
    ElMessage.error(errorMessage(e, '创建争议工单失败'));
  } finally {
    createSubmitting.value = false;
  }
}

/** B4 批量/队列 */
const batchActing = ref(false);
const queueMode = ref(false);
type BatchResult = { id: string; ok: boolean; message: string };

async function batchAct(action: 'claim' | 'close') {
  const ids = crud.selectedKeys.map(String);
  if (!ids.length || batchActing.value) return;
  try {
    await ElMessageBox.confirm(
      action === 'claim'
        ? `批量领取 ${ids.length} 张工单？只领取不结案。`
        : `批量归档 ${ids.length} 张工单？仅已解决可关闭，未解决逐条拒绝。`,
      action === 'claim' ? '批量领取' : '批量归档',
      { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  batchActing.value = true;
  try {
    const results = await api.request<BatchResult[]>(
      action === 'claim' ? AdminEndpoints.disputesBatchClaim : AdminEndpoints.disputesBatchClose,
      'POST',
      { ticketIds: ids }
    );
    const ok = (results || []).filter((r) => r.ok).length;
    const failed = (results || []).filter((r) => !r.ok);
    if (!failed.length) {
      ElMessage.success(`已${action === 'claim' ? '领取' : '归档'} ${ok} 张`);
    } else {
      ElMessage.warning(
        `成功 ${ok} 张，拒绝 ${failed.length} 张：${failed
          .slice(0, 3)
          .map((r) => r.message)
          .join('；')}${failed.length > 3 ? '…' : ''}`
      );
    }
    crud.clearSelection();
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '批量处理失败');
  } finally {
    batchActing.value = false;
  }
}

let queueCursor = 0;
function openNextInQueue() {
  const currentId = selected.value?.ticketId;
  const items = crud.items;
  const idx = items.findIndex((r) => r.ticketId === currentId);
  // 结案后当前单已从 OPEN 列表移除（patchResolvedListItem），idx=-1 时旧实现跳回 items[0]
  // 从头重审。记住打开时的位置，移除后该位置即下一条；且只进 OPEN 单。
  const start = idx >= 0 ? idx + 1 : queueCursor;
  const next = items.slice(start).find((r) => r.status === 'OPEN');
  if (!next) {
    ElMessage.success('本页待处理已处理完，可翻页继续或关闭队列模式');
    return;
  }
  queueCursor = items.findIndex((r) => r.ticketId === next.ticketId);
  openDetail(next);
}

const emptyHint = computed(() => {
  if (categoryTab.value === 'RECOGNITION' && reviewCodeTab.value !== 'ALL') {
    return `当前无「${confidenceHint({ reviewCode: reviewCodeTab.value, category: 'RECOGNITION' })}」待审工单`;
  }
  return status.value === 'OPEN' ? '当前无待审核工单，可切换「已结案」查看历史' : '暂无数据';
});

const selectedAmountDiffNote = computed(() => disputeAmountDiffNote(selected.value));

const draftConfirmItems = computed(() =>
  draftLines.value
    .filter((line) => line.skuId && (line.quantity || 0) > 0)
    .map((line) => ({ skuId: line.skuId, quantity: line.quantity }))
);

function resetDraftFromSuggested() {
  const suggested = selected.value?.suggestedItems || [];
  draftLines.value = suggested
    .filter((line: OrderLineDto) => line.skuId && (line.quantity || 0) > 0)
    .map((line: OrderLineDto) => ({
      skuId: String(line.skuId),
      quantity: (() => {
        const n = Number(line.quantity);
        return Number.isFinite(n) && n > 0 ? n : 1;
      })()
    }));
  if (!draftLines.value.length) {
    draftLines.value = [{ skuId: '', quantity: 1 }];
  }
}

async function removeDraftLine(index: number) {
  try {
    await ElMessageBox.confirm('确定删除该商品行吗？', '删除商品', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  draftLines.value.splice(index, 1);
  if (!draftLines.value.length) {
    draftLines.value = [{ skuId: '', quantity: 1 }];
  }
}

async function ensureSkusLoaded() {
  if (skus.value.length) return;
  try {
    // 2026-12-15 审查 P1-2：改走争议/异常专用端点（要 ops:dispute|ops:exception:handle）。
    // 原先取商品管理端点 skusCatalogPage（要 ops:sku:list）⇒ 只授争议权限的角色下拉恒空，
    // 且 catch 静默吞掉 403，现场只看到「选不了商品」。该端点返回裸数组。
    const data = await api.request<SkuOption[] | { items?: SkuOption[] }>(
      AdminEndpoints.opsSkusOptions,
      'GET'
    );
    skus.value = Array.isArray(data) ? data : data?.items || [];
  } catch {
    skus.value = [];
  }
}

function clearEmbedVideo() {
  if (embedVideoRevoke) {
    embedVideoRevoke();
    embedVideoRevoke = null;
  }
  embedVideoUrl.value = '';
}

function onDetailClosed() {
  detailSeq++;
  evidence.value = null;
  related.value = null;
  evidenceError.value = '';
  relatedError.value = '';
  replyText.value = '';
  resolveReason.value = '';
  approvalFeedback.value = '';
  detailTab.value = 'evidence';
  resolveFeedback.value = null;
  videoReviewed.value = false;
  noVideoAck.value = false;
  videoAttempted.value = false;
  clearEmbedVideo();
  draftLines.value = [];
}

/** 录像加载代际：开单时列表行不带 videoPreviewUrl，必有一次异步详情请求，无守卫会串单。 */
let videoLoadSeq = 0;

async function loadEmbedVideo(sessionId?: string, force = false, previewUrl?: string | null) {
  if (!sessionId) return;
  if (embedVideoUrl.value && !force) return;
  // 🔴 竞态：A 单的详情响应晚于「已切到 B 单」到达时，会把 A 的录像写进 B 的工作台
  //（放行判据还要看 videoReviewed ⇒ 运营可能对着错的录像核对）。落地前校验代际与工单号。
  const seq = ++videoLoadSeq;
  const ticketId = selected.value?.ticketId;
  videoLoading.value = true;
  try {
    clearEmbedVideo();
    // 优先用服务端下发的可播地址（videoPreviewUrl：旧边缘 MinIO 预签名，或将邑柜机台账兜底）。
    // 将邑柜机从不写 shopping_session.video_uri（CB-030）⇒ 对将邑单 blob 拉流必失败，
    // 该字段是运营侧能看到将邑录像的唯一来源。地址已是短时效直链，直接喂 <video>。
    const direct = (previewUrl || '').trim();
    if (direct) {
      embedVideoUrl.value = direct;
      return;
    }
    // 列表行无签发地址（收尾D）：按单拉详情拿现签地址
    if (ticketId) {
      const detail = await api.request<DisputeTicketDto>(AdminEndpoints.dispute(ticketId), 'GET');
      if (seq !== videoLoadSeq || selected.value?.ticketId !== ticketId) return;
      const url = (detail.videoPreviewUrl || '').trim();
      if (url) {
        embedVideoUrl.value = url;
        return;
      }
    }
    throw new Error('该会话没有可播录像地址');
  } catch (e) {
    if (seq !== videoLoadSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '录像加载失败');
  } finally {
    // 过期请求不得复位 loading/attempted：那两个标志已归最新一次调用所有
    if (seq === videoLoadSeq) {
      videoAttempted.value = true;
      videoLoading.value = false;
    }
  }
}

function money(cents?: number) {
  return centsToYuanFixed(cents);
}

function evidenceCount(row: { evidence?: unknown[] | null }) {
  return Array.isArray(row.evidence) ? row.evidence.length : 0;
}

function disputeStatusType(s?: string) {
  if (s === 'OPEN') return 'warning';
  if (s === 'RESOLVED') return 'success';
  if (s === 'CLOSED') return 'info';
  return '';
}

const REVIEW_CODE_HINTS: Record<string, string> = {
  LOW_CONF: '低置信',
  MOCK: '兜底识别',
  GRAVITY_MISMATCH: '重力错配',
  GRAVITY_FILL: '重力回填',
  UNMAPPED: '未映射',
  EMPTY: '空识别',
  WHITELIST: '白名单',
  NEED_REVIEW: '需复核'
};

function confidenceHintFromCode(code: string): string {
  return REVIEW_CODE_HINTS[code] || '';
}

const RECOGNITION_HINT_RULES: Array<{
  test: (text: string, row: { category?: string }) => boolean;
  hint: string;
}> = [
  { test: (text) => /模拟|非生产精度|mock|兜底/i.test(text), hint: '兜底识别' },
  { test: (text) => /视觉与重力|重力.*不一致|错配/.test(text), hint: '重力错配' },
  { test: (text) => /仅有重力|重力信号/.test(text), hint: '重力回填' },
  { test: (text) => /低置信|置信度|阈值/.test(text), hint: '低置信' },
  { test: (text) => /未映射|检出类/.test(text), hint: '未映射' },
  { test: (text) => /未识别/.test(text), hint: '空识别' },
  { test: (text) => /白名单|视觉状态/.test(text), hint: '白名单' },
  { test: (_text, row) => row.category === 'RECOGNITION', hint: '识别争议' }
];

function confidenceHintFromRecognitionText(row: { category?: string; reason?: string }): string {
  const text = `${row.reason || ''} ${row.category || ''}`;
  if (row.category !== 'RECOGNITION' && !/识别|置信|未映射|存疑|模拟|重力/.test(text)) {
    return '';
  }
  for (const rule of RECOGNITION_HINT_RULES) {
    if (rule.test(text, row)) return rule.hint;
  }
  return '';
}

function confidenceHint(
  row?: DisputeTicketDto | null | { reviewCode?: string; category?: string; reason?: string }
) {
  if (!row) return '';
  const fromCode = confidenceHintFromCode(String(row.reviewCode || '').toUpperCase());
  if (fromCode) return fromCode;
  return confidenceHintFromRecognitionText(row);
}

function reviewChipType(row?: DisputeTicketDto | null) {
  const code = String(row?.reviewCode || '').toUpperCase();
  if (code === 'LOW_CONF' || code === 'EMPTY' || code === 'GRAVITY_MISMATCH') return 'danger';
  if (code === 'MOCK' || code === 'GRAVITY_FILL' || code === 'UNMAPPED' || code === 'WHITELIST')
    return 'warning';
  return 'info';
}

function appendDisputeVideoAction(actions: CrudRowAction[], row: DisputeTicketDto) {
  if (!row.sessionId) return;
  // 「录像」沿用会话查看权，只开第 1 路；柜机台账（左右两路 + 按需拉取）走交易视频独立授权。
  if (auth.hasPerm('ops:device:video')) {
    actions.push({
      key: 'cabinetVideo',
      label: '柜机录像',
      icon: VideoCamera,
      type: 'warning',
      overflow: true
    });
    return;
  }
  if (!auth.hasPerm('ops:session:list')) return;
  actions.push({
    key: 'video',
    label: '录像',
    icon: VideoCamera,
    type: 'warning',
    overflow: true
  });
}

function appendDisputeMappingAction(actions: CrudRowAction[], row: DisputeTicketDto) {
  if (row.reviewCode !== 'UNMAPPED' && !(row.detectedClasses && row.detectedClasses.length)) return;
  actions.push({ key: 'mapping', label: '去映射', icon: Link, overflow: true });
}

function appendDisputeStatusActions(actions: CrudRowAction[], row: DisputeTicketDto) {
  if (row.status === 'RESOLVED' && auth.hasPerm('ops:dispute:resolve')) {
    actions.push({ key: 'close', label: '关闭', icon: CircleClose, overflow: true });
  }
  if (row.status === 'CLOSED' && auth.hasPerm('ops:dispute:resolve')) {
    actions.push({ key: 'reopen', label: '重开', icon: RefreshLeft, overflow: true });
  }
}

function rowActions(row: DisputeTicketDto): CrudRowAction[] {
  const actions: CrudRowAction[] = [{ key: 'detail', label: '详情', icon: View, type: 'primary' }];
  appendDisputeVideoAction(actions, row);
  appendDisputeMappingAction(actions, row);
  // 任一定位键（会话/订单/设备）都能跳异常中心定位；只认 deviceId 会让有会话无设备的争议无入口
  if ((row.sessionId || row.orderId || row.deviceId) && canAccessPath('/exceptions')) {
    actions.push({ key: 'exception', label: '异常', icon: Warning, overflow: true });
  }
  if (row.orderId && canAccessPath('/orders')) {
    actions.push({ key: 'order', label: '订单', icon: Link, overflow: true });
  }
  appendDisputeStatusActions(actions, row);
  return actions;
}

function onRowAction({ key, row }: { key: string; row: DisputeTicketDto }) {
  if (key === 'detail') openDetail(row);
  if (key === 'video') playVideo(row.sessionId, row.videoPreviewUrl, row.ticketId);
  if (key === 'cabinetVideo') cabinetVideoDialog.value?.open({ sessionId: row.sessionId });
  if (key === 'exception') goExceptions(row);
  if (key === 'order') goOrders(row.deviceId, row.orderId);
  if (key === 'mapping') goVisionMapping(row);
  if (key === 'close') void closeTicket(row);
  if (key === 'reopen') void reopenTicket(row);
}

async function closeTicket(row: DisputeTicketDto) {
  try {
    await ElMessageBox.confirm(`确认关闭争议 ${row.ticketId}？关闭后仍可重开。`, '关闭争议', {
      type: 'warning'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.disputeClose(row.ticketId), 'POST', {});
    ElMessage.success('已关闭');
    await crud.load();
    await openFocusedTicket(); // 原 load() 收尾：深链工单号自动打开工作台
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '关闭失败');
  }
}

async function reopenTicket(row: DisputeTicketDto) {
  try {
    await ElMessageBox.confirm(`确认重开争议 ${row.ticketId}？`, '重开争议', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.disputeReopen(row.ticketId), 'POST', {});
    ElMessage.success('已重开');
    await crud.load();
    await openFocusedTicket(); // 原 load() 收尾：深链工单号自动打开工作台
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重开失败');
  }
}

function goVisionMapping(row?: DisputeTicketDto | null) {
  if (!canAccessPath('/vision-mappings')) {
    ElMessage.warning('无识别映射访问权限');
    return;
  }
  const query: Record<string, string> = {};
  const cls = row?.detectedClasses?.[0];
  if (cls) query.keyword = cls;
  // 识别映射页按柜机查映射：不带 deviceId 跳过去是未选柜空态，keyword 也无人消费
  if (row?.deviceId) query.deviceId = row.deviceId;
  goPath('/vision-mappings', query);
}

/** 列表行不再携带签发地址（收尾D：列表零签发）——点播时按单取详情现签。 */
async function playVideo(
  sessionId: string | undefined,
  previewUrl: string | null | undefined,
  ticketId?: string
) {
  const direct = (previewUrl || '').trim();
  if (direct) {
    globalThis.open(direct, '_blank');
    return;
  }
  if (!ticketId) {
    ElMessage.warning('该会话没有可播录像地址');
    return;
  }
  try {
    const detail = await api.request<DisputeTicketDto>(AdminEndpoints.dispute(ticketId), 'GET');
    const url = (detail.videoPreviewUrl || '').trim();
    if (!url) {
      ElMessage.warning('该会话没有可播录像地址');
      return;
    }
    globalThis.open(url, '_blank');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '录像地址获取失败');
  }
}

function goDevice(id: string) {
  if (!canAccessPath('/devices')) {
    ElMessage.warning('无访问权限');
    return;
  }
  router.push(`/devices/${encodeURIComponent(id)}`);
}
function goSessions(device?: string, sessionId?: string) {
  if (!canAccessPath('/sessions')) {
    ElMessage.warning('无会话查看权限');
    return;
  }
  const query: Record<string, string> = {};
  if (device) query.deviceId = device;
  if (sessionId) query.sessionId = sessionId;
  goPath('/sessions', query);
}
function goOrders(device?: string, orderId?: string) {
  if (!canAccessPath('/orders')) {
    ElMessage.warning('无订单查看权限');
    return;
  }
  const query: Record<string, string> = {};
  if (orderId) query.orderId = orderId;
  if (device) query.deviceId = device;
  goPath('/orders', query);
}
/**
 * 跳异常中心必须带当前记录定位键（优先 sessionId，其次 orderId/deviceId），
 * 异常中心以 keyword 筛选且不按 OPEN 状态隐藏，否则运营落到全量列表找不到这条。
 */
function goExceptions(row?: { sessionId?: string; orderId?: string; deviceId?: string }) {
  const keyword = row?.sessionId || row?.orderId || row?.deviceId || '';
  goPath('/exceptions', keyword ? { keyword, status: 'ALL' } : { status: 'OPEN' });
}

function openDetail(row: DisputeTicketDto) {
  const queueIdx = crud.items.findIndex((r) => r.ticketId === row.ticketId);
  if (queueIdx >= 0) queueCursor = queueIdx;
  detailSeq++;
  evidence.value = null;
  related.value = null;
  evidenceError.value = '';
  relatedError.value = '';
  replyText.value = '';
  resolveReason.value = '';
  approvalFeedback.value = '';
  detailTab.value = 'evidence';
  resolveFeedback.value = null;
  videoReviewed.value = false;
  noVideoAck.value = false;
  videoAttempted.value = false;
  clearEmbedVideo();
  selected.value = row;
  detailVisible.value = true;
  resetDraftFromSuggested();
  void ensureSkusLoaded();
  void loadDetailExtras(row.ticketId);
  if (row.sessionId && auth.hasPerm('ops:session:list')) {
    void loadEmbedVideo(row.sessionId, false, row.videoPreviewUrl);
  }
}

function patchResolvedListItem(ticketId: string, patched: DisputeTicketDto) {
  if (status.value === 'OPEN') {
    crud.items = crud.items.filter((t) => t.ticketId !== ticketId);
    crud.total = Math.max(0, crud.total - 1);
    return;
  }
  crud.items = crud.items.map((t) => (t.ticketId === ticketId ? patched : t));
}

function applyResolvedTicket(result: ResolveDisputeResultDto) {
  if (!selected.value) return;
  const ticketId = selected.value.ticketId;
  const patched: DisputeTicketDto = {
    ...selected.value,
    status: 'RESOLVED',
    resolvedAt: new Date().toISOString(),
    orderId: result.order?.orderId ?? selected.value.orderId,
    billedAmountCents: result.finalAmountCents ?? selected.value.billedAmountCents
  };
  selected.value = patched;
  patchResolvedListItem(ticketId, patched);
  resolveFeedback.value = { message: result.message || '争议已结案' };
}

function validateResolveVideoReview(): boolean {
  if (
    buildDisputeVideoAck({
      hasVideo: sessionHasVideo.value,
      videoReviewed: videoReviewed.value,
      noVideoAck: noVideoAck.value
    })
  ) {
    return true;
  }
  ElMessage.warning(
    sessionHasVideo.value
      ? '请先观看录像并勾选「已对照录像核对」'
      : '该会话无可用录像，请先勾选「无录像 / 无法播放，仍结案」'
  );
  return false;
}

function resolveActionLabel(resolutionType: DisputeResolutionType): string {
  if (resolutionType === 'WAIVE') {
    return displayLabel('dispute_resolution', 'WAIVE', '免单并退款') + '（退回全部已扣余额）';
  }
  if (resolutionType === 'ADJUST') {
    return displayLabel('dispute_resolution', 'ADJUST', '按调整明细落账') + '（可能补扣或退差）';
  }
  if (resolutionType === 'CONFIRM') {
    return displayLabel('dispute_resolution', 'CONFIRM', '按识别清单结案');
  }
  return displayLabel('dispute_resolution', 'KEEP', '维持原账单');
}

async function confirmResolveAction(
  resolutionType: DisputeResolutionType,
  action: string
): Promise<boolean> {
  const ticket = selected.value;
  const target = ticket
    ? `${ticket.deviceName || ticket.deviceId || `争议工单 ${ticket.ticketId}`}${
        ticket.deviceName && ticket.deviceId ? `（${ticket.deviceId}）` : ''
      }`
    : '';
  const amounts: string[] = [];
  if (ticket?.billedAmountCents != null)
    amounts.push(`当前已扣 ¥${money(ticket.billedAmountCents)}`);
  if (ticket?.refundedAmountCents != null)
    amounts.push(`已退 ¥${money(ticket.refundedAmountCents)}`);
  const consequence =
    resolutionType === 'WAIVE'
      ? '将退回全部已扣余额，操作后不可撤销。'
      : resolutionType === 'ADJUST'
        ? '将按调整明细补扣或退差，操作后不可撤销。'
        : resolutionType === 'CONFIRM'
          ? '将按识别清单结算并扣款，操作后不可撤销。'
          : '将维持原账单结案，操作后不可撤销。';
  const content = [
    `确认为「${target}」执行「${action}」？`,
    amounts.length ? `${amounts.join('，')}。` : '',
    consequence,
    '该操作会写入资金与审计记录。',
    sessionHasVideo.value ? '（已确认对照录像）' : '（已确认无录像仍结案）'
  ]
    .filter(Boolean)
    .join('\n');
  try {
    await ElMessageBox.confirm(content, '确认争议处理', {
      type: resolutionType === 'WAIVE' ? 'warning' : 'info',
      confirmButtonText: '确认处理',
      cancelButtonText: '取消'
    });
    return true;
  } catch (e: unknown) {
    if (isUserDismiss(e)) return false;
    ElMessage.error(errorMessage(e, '确认失败'));
    return false;
  }
}

async function promptRestoreInventoryOnWaive(): Promise<boolean | undefined> {
  const ticket = selected.value;
  const target = ticket
    ? `${ticket.deviceName || ticket.deviceId || `争议工单 ${ticket.ticketId}`}`
    : '该争议';
  const amountText =
    ticket?.billedAmountCents != null ? `，退回已扣 ¥${money(ticket.billedAmountCents)}` : '';
  try {
    await ElMessageBox.confirm(
      `确认对「${target}」免单退款${amountText}？退款后不可撤销。\n` +
        '「免单退款并回库」= 误识别/货仍在柜，库存回库\n' +
        '「仅退款不回库」= 顾客已拿走，库存不回库\n' +
        '不想免单请点右上角 × 或按 Esc 关闭本框，不会执行任何退款。',
      '确认免单退款 · 选择库存处理',
      {
        distinguishCancelAndClose: true,
        confirmButtonText: '免单退款并回库',
        cancelButtonText: '仅退款不回库',
        type: 'warning'
      }
    );
    return true;
  } catch (error_) {
    if (error_ === 'cancel') return false;
    return undefined;
  }
}

function validateResolveDraftItems(resolutionType: DisputeResolutionType): boolean {
  if (
    (resolutionType !== 'ADJUST' && resolutionType !== 'CONFIRM') ||
    draftConfirmItems.value.length
  ) {
    return true;
  }
  ElMessage.warning('请先填写至少一行有效商品');
  return false;
}

async function collectWaiveRestoreInventory(): Promise<boolean | undefined> {
  const choice = await promptRestoreInventoryOnWaive();
  return choice;
}

async function submitDisputeResolve(
  resolutionType: DisputeResolutionType,
  restoreInventory?: boolean
) {
  if (!selected.value) return;
  const videoAck = buildDisputeVideoAck({
    hasVideo: sessionHasVideo.value,
    videoReviewed: videoReviewed.value,
    noVideoAck: noVideoAck.value
  });
  // 动钱通道保留 409 错误体（approvalRequired/requestId），普通 api.request 会吞掉
  const result = await postJsonKeepErrorData<ResolveDisputeResultDto>(
    AdminEndpoints.disputeResolve(selected.value.ticketId),
    buildDisputeResolveBody({
      resolutionType,
      restoreInventory,
      items:
        resolutionType === 'ADJUST' || resolutionType === 'CONFIRM'
          ? draftConfirmItems.value
          : undefined,
      // C 方案录像闸：前端已在 validateResolveVideoReview 拦截按钮点击；
      // 后端 validateVideoReviewGate 做二次校验防绕过。
      videoReviewed: videoAck?.videoReviewed,
      noVideoAck: videoAck?.noVideoAck,
      // 对齐后端 ResolveDisputeRequest.rejectReason（勿用 reason，后端无此字段）
      rejectReason: resolveReason.value,
      responsibilityParty: resolveResponsibilityParty.value,
      reasonCode: resolveReasonCode.value
    })
  );
  applyResolvedTicket(result);
  ElMessage.success(result.message || '争议已处理');
}

async function claimSelected() {
  if (!selected.value?.ticketId || claiming.value) return;
  // MA-007 同轮收口（用户 2026-10-31 拍板）：认领是点击即 POST 的写操作，且本页没有
  // 「取消认领 / 转派」入口 ⇒ 误点会把工单处理人改错且界面不可回退，必须先确认。
  try {
    await ElMessageBox.confirm(
      `确认把争议 ${selected.value.ticketId} 认领到当前账号？` +
        (selected.value.assignee ? `当前处理人：${selected.value.assignee}。` : '当前未认领。') +
        '认领后本页没有取消认领入口，如需改派请由新处理人重新认领。',
      '认领工单',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  claiming.value = true;
  try {
    const updated = await api.request<DisputeTicketDto>(
      AdminEndpoints.disputeClaim(selected.value.ticketId),
      'POST'
    );
    selected.value = updated;
    const idx = crud.items.findIndex((r) => r.ticketId === updated.ticketId);
    if (idx >= 0) crud.items[idx] = { ...crud.items[idx], ...updated };
    ElMessage.success(`已认领：${updated.assignee || '当前账号'}`);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '认领失败');
  } finally {
    claiming.value = false;
  }
}

async function resolveSelected(resolutionType: DisputeResolutionType) {
  if (!selected.value || resolving.value) return;
  // 驳回/拒绝（维持原账单）理由必填：前端先拦空，不发请求
  const reasonCheck = validateRejectReason(resolutionType, resolveReason.value);
  if (!reasonCheck.ok) {
    ElMessage.warning(reasonCheck.message);
    return;
  }
  if (!validateResolveVideoReview()) return;
  const action = resolveActionLabel(resolutionType);
  if (!validateResolveDraftItems(resolutionType)) return;
  if (!(await confirmResolveAction(resolutionType, action))) return;
  let restoreInventory: boolean | undefined;
  if (resolutionType === 'WAIVE') {
    const mapped = REFUND_REASON_CODE_OPTIONS.find(
      (o) => o.value === resolveReasonCode.value
    )?.restoreInventory;
    if (mapped != null) {
      // 原因代码已有回库结论（含破损/过期强制不回库），不再弹与之冲突的回库选择
      restoreInventory = mapped;
    } else {
      const choice = await collectWaiveRestoreInventory();
      if (choice === undefined) return;
      restoreInventory = choice;
    }
  }
  resolving.value = true;
  approvalFeedback.value = '';
  try {
    await submitDisputeResolve(resolutionType, restoreInventory);
  } catch (e) {
    const approval = extractApproval(e);
    if (approval.approvalRequired) {
      // 超额度未直接动钱：已落待审批单（actionId），批准后须以相同参数重试才放行，
      // 不会自动执行——明确告知单号与下一步，避免客服误以为已处理或重复提交新单
      approvalFeedback.value = approval.actionId
        ? `本次动钱超出客服额度，已提交待审批（审批单 actionId=${approval.actionId}），尚未动钱。请等待审批人批准后，以相同参数重新提交本次处理；批准前请勿重复提交。`
        : '本次动钱超出客服额度，已提交待审批，尚未动钱。请等待批准后以相同参数重新提交；批准前请勿重复提交。';
      ElMessage.warning(approvalFeedback.value);
    } else {
      ElMessage.error(e instanceof Error ? e.message : '处理失败');
    }
  } finally {
    resolving.value = false;
  }
}

function appendDisputeRouteReviewCode(query: Record<string, string>) {
  if (
    categoryTab.value !== 'RECOGNITION' ||
    !reviewCodeTab.value ||
    reviewCodeTab.value === 'ALL'
  ) {
    return;
  }
  query.reviewCode = reviewCodeTab.value;
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (status.value) query.status = status.value;
  if (categoryTab.value && categoryTab.value !== 'ALL') query.category = categoryTab.value;
  appendDisputeRouteReviewCode(query);
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  // 看板深链工单号：tab 变更触发的 replace 不得冲掉，否则详情无法自动打开
  if (focusDisputeId.value) query.ticketId = focusDisputeId.value;
  router.replace({ query });
}

function onCategoryTab(name: string | number) {
  categoryTab.value = String(name);
  if (categoryTab.value !== 'RECOGNITION') reviewCodeTab.value = 'ALL';
  search();
}

function onReviewCodeTab() {
  search();
}

/** 兜底单条是否落在当前筛选内（状态 / 分类 / 复核码），与 buildDisputeListQuery 同口径。 */
function matchesDisputeFilters(row: DisputeTicketDto): boolean {
  if (status.value && String(row.status || '') !== status.value) return false;
  if (categoryTab.value && categoryTab.value !== 'ALL' && row.category !== categoryTab.value) {
    return false;
  }
  if (
    categoryTab.value === 'RECOGNITION' &&
    reviewCodeTab.value &&
    reviewCodeTab.value !== 'ALL' &&
    String(row.reviewCode || '') !== reviewCodeTab.value
  ) {
    return false;
  }
  return true;
}

function appendDisputeListReviewCode(q: URLSearchParams) {
  if (
    categoryTab.value !== 'RECOGNITION' ||
    !reviewCodeTab.value ||
    reviewCodeTab.value === 'ALL'
  ) {
    return;
  }
  q.set('reviewCode', reviewCodeTab.value);
}

function appendDisputeListKeyword(q: URLSearchParams) {
  // 后端 keyword 自由文本：工单 / 会话 / 设备编号·名称 / 订单 / 用户 / 原因 / 处理人。
  // 此前前端按前缀猜成 orderId/sessionId/deviceId 精确查，设备名/原因等文本必落空。
  const kw = keyword.value.trim();
  if (kw) q.set('keyword', kw);
}

function buildDisputeListQuery(page0: number, pageSize: number): URLSearchParams {
  // page 由 useCrudTable 传入，已是全站约定的 0 起
  const q = new URLSearchParams({
    page: String(page0),
    size: String(pageSize)
  });
  if (status.value) q.set('status', status.value);
  if (categoryTab.value && categoryTab.value !== 'ALL') {
    q.set('category', categoryTab.value);
  }
  appendDisputeListReviewCode(q);
  appendDisputeListKeyword(q);
  return q;
}

async function tryLoadTicketByNumericKeyword(raw: string): Promise<DisputeTicketDto | null> {
  if (!/^\d{10,}$/.test(raw)) return null;
  try {
    const byTicket = await api.request<DisputeTicketDto>(AdminEndpoints.dispute(raw), 'GET');
    return byTicket?.ticketId ? byTicket : null;
  } catch {
    return null;
  }
}

/** 检索：重置回第 1 页并同步路由；就绪后按工单号深链自动打开审单工作台（原 load() 收尾行为） */
async function search() {
  syncRouteQuery();
  await crud.search();
  await openFocusedTicket();
}

function reset() {
  // 与状态下拉「可清空 / 全部」一致：重置不清成 OPEN，避免已结案场景被打回空列表
  status.value = '';
  categoryTab.value = 'ALL';
  reviewCodeTab.value = 'ALL';
  keyword.value = '';
  return search();
}

/** 看板/深链带入筛选时，清掉本地粘住的分拣 tab，避免 MOCK 把 EMPTY 工单滤没 */
function hasInboundDeepLink() {
  return (
    typeof route.query.status === 'string' ||
    typeof route.query.sessionId === 'string' ||
    typeof route.query.ticketId === 'string' ||
    typeof route.query.disputeId === 'string' ||
    typeof route.query.keyword === 'string' ||
    typeof route.query.orderId === 'string' ||
    typeof route.query.deviceId === 'string' ||
    typeof route.query.category === 'string' ||
    typeof route.query.reviewCode === 'string'
  );
}

function syncDisputeStatusFromRoute(changed: boolean): boolean {
  const allowedStatus = new Set(['OPEN', 'RESOLVED', 'CLOSED']);
  if (typeof route.query.status !== 'string' || !route.query.status) return changed;
  const next = route.query.status.trim().toUpperCase();
  if (!allowedStatus.has(next) || next === status.value) return changed;
  status.value = next;
  return true;
}

function syncDisputeCategoryFromRoute(changed: boolean, inbound: boolean): boolean {
  if (typeof route.query.category === 'string') {
    const next = route.query.category || 'ALL';
    if (next === categoryTab.value) return changed;
    if (next === 'RECOGNITION') categoryTab.value = 'RECOGNITION';
    else if (next === 'ALL') categoryTab.value = 'ALL';
    else categoryTab.value = next;
    return true;
  }
  if (!inbound || categoryTab.value === 'ALL') return changed;
  categoryTab.value = 'ALL';
  return true;
}

function syncDisputeReviewCodeFromRoute(changed: boolean, inbound: boolean): boolean {
  if (typeof route.query.reviewCode === 'string') {
    const next = route.query.reviewCode || 'ALL';
    if (next === reviewCodeTab.value) return changed;
    reviewCodeTab.value = next;
    if (next !== 'ALL') categoryTab.value = 'RECOGNITION';
    return true;
  }
  if (!inbound || reviewCodeTab.value === 'ALL') return changed;
  reviewCodeTab.value = 'ALL';
  return true;
}

function resolveDisputeRouteKeyword(): string {
  if (typeof route.query.keyword === 'string') return route.query.keyword;
  if (typeof route.query.orderId === 'string') return route.query.orderId;
  if (typeof route.query.sessionId === 'string') return route.query.sessionId;
  if (typeof route.query.deviceId === 'string') return route.query.deviceId;
  return '';
}

function syncDisputeKeywordFromRoute(changed: boolean): boolean {
  const routeKeyword = resolveDisputeRouteKeyword();
  if (routeKeyword === keyword.value) return changed;
  keyword.value = routeKeyword;
  return true;
}

function resolveDisputeFocusId(): string {
  if (typeof route.query.ticketId === 'string') return route.query.ticketId;
  if (typeof route.query.disputeId === 'string') return route.query.disputeId;
  return '';
}

function syncDisputeFocusFromRoute(changed: boolean): boolean {
  const focusId = resolveDisputeFocusId();
  if (focusId === focusDisputeId.value) return changed;
  focusDisputeId.value = focusId;
  return true;
}

function applyRouteQuery() {
  let changed = false;
  const inbound = hasInboundDeepLink();
  changed = syncDisputeStatusFromRoute(changed);
  changed = syncDisputeCategoryFromRoute(changed, inbound);
  changed = syncDisputeReviewCodeFromRoute(changed, inbound);
  changed = syncDisputeKeywordFromRoute(changed);
  changed = syncDisputeFocusFromRoute(changed);
  return changed;
}

async function openFocusedTicket() {
  if (!focusDisputeId.value || detailVisible.value) return;
  // 审查：深链 focus 一次性消费——原实现不清 focusDisputeId，关抽屉后再次 search/activate
  // 会命中并重开详情。读取后即清空，只在深链进入时打开一次。
  const focusId = focusDisputeId.value;
  focusDisputeId.value = '';
  let row = crud.items.find((it) => String(it.ticketId ?? '') === String(focusId));
  if (!row) {
    try {
      row = await api.request<DisputeTicketDto>(AdminEndpoints.dispute(focusId), 'GET');
    } catch {
      row = undefined;
    }
  }
  if (row) openDetail(row);
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  // 路由深链（如看板跳入）只落状态不回写 URL，避免 replace 抹掉入口参数形态
  await crud.search();
  await openFocusedTicket();
}

watch(
  () =>
    [
      route.query.status,
      route.query.category,
      route.query.reviewCode,
      route.query.keyword,
      route.query.sessionId,
      route.query.deviceId,
      route.query.orderId,
      route.query.ticketId,
      route.query.disputeId
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// keep-alive 下首进会 onMounted→onActivated 连着跑；首查已由 onMounted 负责，
// 这里再无条件 search() 就是「首进双请求 + 把运营翻到的页码/勾选冲回第 1 页」。
let firstActivation = true;

onActivated(async () => {
  detailSeq++;
  detailVisible.value = false;
  selected.value = null;
  resolveFeedback.value = null;
  clearEmbedVideo();
  if (firstActivation) {
    firstActivation = false;
    applyRouteQuery();
  } else if (applyRouteQuery()) {
    // 带着新的路由筛选进来（看板/深链跳入）：按新条件重查并回第 1 页
    await crud.search();
  } else {
    // 只是从详情或其它页返回：停在当前页，静默补一次数据（不清勾选、不闪 loading）
    await crud.silentRefresh();
  }
  // keep-alive 返回也要刷新动钱待审批，否则新提交的超额度申请一直看不见
  void loadMoneyApprovals();
  await openFocusedTicket();
});
onDeactivated(() => {
  detailSeq++;
  detailVisible.value = false;
  selected.value = null;
  clearEmbedVideo();
});
// ── 客服超额度动钱待审批（后端 money-approvals 此前无前端入口） ──
type MoneyApprovalRow = {
  actionId: number;
  actionType?: string;
  bizRef?: string;
  ticketId?: string;
  orderId?: string;
  operatorId?: number;
  amountCents?: number;
  responsibilityParty?: string;
  createdAt?: string;
};
const canMoneyApprove = computed(() => auth.hasPerm('ops:dispute:money-approve'));
const canResolveDispute = computed(() => auth.hasPerm('ops:dispute:resolve'));
function responsibilityLabel(v?: string): string {
  const labels: Record<string, string> = {
    PLATFORM: '平台',
    MERCHANT: '商户',
    USER: '用户',
    CUSTOMER: '用户',
    DEVICE: '设备',
    NONE: '无责任方'
  };
  return v ? labels[v] || `未知责任方（${v}）` : '未标注';
}
function isSelfMoneyApproval(row: MoneyApprovalRow): boolean {
  return row.operatorId != null && Number(auth.userId) === Number(row.operatorId);
}
const moneyApprovals = ref<MoneyApprovalRow[]>([]);
const moneyApprovalLoading = ref(false);
const moneyApprovalError = ref('');
const moneyDecidingId = ref<number | null>(null);
const moneyCrud = useCrudTable<MoneyApprovalRow>({
  rowKey: (r) => r.actionId,
  autoLoad: false,
  fetchPage: () => Promise.resolve(moneyApprovals.value)
});

function moneyActionLabel(actionType?: string): string {
  const labels: Record<string, string> = {
    WAIVE: '免单',
    REFUND: '退款',
    ADJUST: '改单',
    COUPON_ISSUE: '发券',
    COUPON_BATCH_ISSUE: '批量发券'
  };
  return labels[String(actionType || '')] || actionType || '动钱动作';
}

async function loadMoneyApprovals() {
  if (!canMoneyApprove.value || moneyApprovalLoading.value) return;
  moneyApprovalLoading.value = true;
  try {
    moneyApprovals.value =
      (await api.request<MoneyApprovalRow[]>(AdminEndpoints.disputeMoneyApprovalsPending, 'GET')) ||
      [];
    moneyApprovalError.value = '';
    await moneyCrud.search();
  } catch (e) {
    moneyApprovalError.value = errorMessage(e, '加载动钱待审批失败');
  } finally {
    moneyApprovalLoading.value = false;
  }
}

async function decideMoneyApproval(row: MoneyApprovalRow, approve: boolean) {
  if (moneyDecidingId.value != null) return;
  moneyDecidingId.value = row.actionId;
  try {
    let remark = '';
    try {
      const self = isSelfMoneyApproval(row);
      const res = await ElMessageBox.prompt(
        `${approve ? '通过' : '驳回'}${moneyActionLabel(row.actionType)} ${yuanText(row.amountCents)}（工单 ${row.ticketId || '无'}）${self ? '。⚠️ 这是本人提交的申请，自审须填写备注留痕' : '，可填写审批备注'}：`,
        approve ? '通过动钱审批' : '驳回动钱审批',
        {
          type: approve ? 'warning' : 'error',
          confirmButtonText: approve ? '确认通过' : '确认驳回',
          cancelButtonText: '取消',
          inputPlaceholder: self ? '自审备注（必填）' : '审批备注（可选）',
          inputValidator: (v: string) => !self || !!v?.trim() || '本人申请自审必须填写备注留痕'
        }
      );
      remark = res.value?.trim() || '';
    } catch {
      return;
    }
    await api.request(
      approve
        ? AdminEndpoints.disputeMoneyApprovalApprove(row.actionId)
        : AdminEndpoints.disputeMoneyApprovalReject(row.actionId),
      'POST',
      { remark: remark || null }
    );
    ElMessage.success(approve ? '已通过，申请人重试原操作即可执行' : '已驳回，原操作不可再执行');
    await loadMoneyApprovals();
  } catch (e) {
    ElMessage.error(errorMessage(e, '动钱审批失败'));
  } finally {
    moneyDecidingId.value = null;
  }
}

onMounted(async () => {
  // crud 已配 autoLoad:false：首查需等路由查询参数落位（applyRouteQuery/syncRouteQuery 后）再显式触发
  applyRouteQuery();
  syncRouteQuery();
  void loadMoneyApprovals();
  await crud.load();
  await openFocusedTicket(); // 原 load() 收尾：深链工单号自动打开工作台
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
.review-code-tabs {
  margin: 0 0 var(--space-3);
}
.detected-classes {
  margin-top: var(--space-1);
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.reason-block {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  flex-wrap: wrap;
}
.ticket-cell:hover strong {
  text-decoration: underline;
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
.muted {
  color: var(--el-text-color-secondary);
}
.amount-diff {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
  line-height: 1.5;
}
.resolve-feedback {
  margin-bottom: var(--space-3);
}
.status-tabs {
  margin: 0 0 10px;
}
.money-approval-block {
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: 8px;
  padding: 10px var(--space-3);
  margin-bottom: var(--space-3);
}
.money-approval-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-2);
}
.items-title {
  font-weight: 600;
  margin-bottom: var(--space-2);
  font-size: var(--admin-font-size-table);
}
.ai-suggest-block {
  margin: var(--space-3) 0 var(--space-1);
}
.suggest-alert {
  margin: 0 0 10px;
}
.inline-error {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: var(--space-2) 0;
  color: var(--el-color-danger);
  font-size: 12px;
}
.no-video-guide {
  margin: var(--space-2) 0;
}
.hidden-input {
  display: none;
}
.workbench-stack {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.workbench-grid {
  display: grid;
  /* minmax(0,…)：避免抽屉被滚动条瞬间挤窄时，300/340 硬下限把侧栏压成单字列 */
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.15fr);
  gap: 14px;
  align-items: start;
}
.workbench-media,
.workbench-meta,
.workbench-suggest,
.workbench-settle {
  min-width: 0;
}
.workbench-suggest,
.adjust-block {
  padding: var(--space-3);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: color-mix(in srgb, var(--el-fill-color-blank) 70%, transparent);
}
.video-wrap {
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  overflow: hidden;
  background: #0f172a;
}
.session-video {
  display: block;
  width: 100%;
  max-height: 280px;
  background: #0f172a;
}
.video-loading {
  padding: 36px var(--space-3);
  text-align: center;
  color: var(--el-text-color-secondary);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}
.manual-lines {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-2);
}
.workbench-settle-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
:deep(.row-sla-overdue) > td.el-table__cell {
  background: var(--el-color-danger-light-9) !important;
}
.workbench-support {
  padding: var(--space-3);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}
.evidence-block,
.message-block {
  margin-top: var(--space-3);
}
.evidence-grid {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-3);
}
.evidence-figure {
  margin: 0;
  width: 140px;
  text-align: center;
}
.evidence-thumb {
  width: 140px;
  height: 105px;
  border-radius: 6px;
  cursor: zoom-in;
}
.message-row {
  display: flex;
  gap: var(--space-2);
  align-items: flex-start;
  padding: var(--space-2) 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.message-content {
  flex: 1;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.5;
}
.related-counts,
.reply-templates,
.reply-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin: var(--space-2) 0;
}
.resolve-reason {
  margin-top: var(--space-3);
}
@media (max-width: 900px) {
  .workbench-grid {
    grid-template-columns: 1fr;
  }
}
</style>
