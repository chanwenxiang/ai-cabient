<template>
  <div class="page-fill">
    <el-card shadow="never" class="page-card report-page">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >异常中心<HelpTip
                  content="交易履约异常；SLA 临期提醒、超时升级与周期催办经告警渠道推送（渠道未配置时只在站内可见，请到告警规则页配置并试发）。"
                  aria-label="异常中心与 SLA 口径"
              /></span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-button v-if="canAccessPath('/device-ops')" @click="goPath('/device-ops')"
              >设备运维</el-button
            >
            <!-- 导出迁入 CrudTable 内建工具条（:csv + exportPerm）；刷新迁入壳内统一交互行 -->
          </div>
        </div>
      </template>

      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
        <el-form-item label="关键词" class="filter-item-md">
          <el-input
            v-model="keyword"
            clearable
            placeholder="异常编号 / 会话 / 设备 / 订单..."
            @keyup.enter="search"
            @clear="search"
          />
        </el-form-item>
        <el-form-item label="级别" class="filter-item-sm">
          <el-select v-model="severity" clearable placeholder="全部" @change="search">
            <el-option
              v-for="item in dictOptions('exception_severity')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="类型" class="filter-item-sm">
          <el-select
            v-model="exceptionType"
            clearable
            filterable
            allow-create
            default-first-option
            placeholder="全部"
            @change="search"
          >
            <el-option
              v-for="item in dictOptions('exception_type')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="时限">
          <el-checkbox
            v-model="overdueOnly"
            :disabled="!overdueApplicable"
            @change="onOverdueToggle"
            >仅超时</el-checkbox
          >
        </el-form-item>
        <el-form-item class="filter-item-actions">
          <el-button type="primary" @click="search">查询</el-button>
          <el-button @click="reset">重置</el-button>
          <!-- B4 批量：涉钱异常服务端逐条拒绝并回原因；勾选走 CrudTable 现有机制 -->
          <el-button
            v-if="canHandle"
            type="primary"
            plain
            :disabled="!batchEligibleRows('claim').length"
            :loading="batchActing"
            @click="batchAct('claim')"
            >批量领取（{{ batchEligibleRows('claim').length }}/{{
              crud.selectedKeys.length
            }}）</el-button
          >
          <el-button
            v-if="canHandle"
            plain
            :disabled="!batchEligibleRows('archive').length"
            :loading="batchActing"
            @click="batchAct('archive')"
            >批量归档（{{ batchEligibleRows('archive').length }}/{{
              crud.selectedKeys.length
            }}）</el-button
          >
          <el-checkbox v-model="queueMode">队列模式</el-checkbox>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="crud.hydrated && (overdueOnly ? crud.total > 0 : pageOverdueCount > 0)"
        type="error"
        :closable="false"
        show-icon
        class="sla-banner"
        :title="
          overdueOnly
            ? `共 ${crud.total} 条已超时（服务端过滤，分页准确）`
            : `本页 ${pageOverdueCount} 条已超时，可勾选「仅超时」查看全部`
        "
      />

      <el-tabs v-model="status" class="status-tabs" @tab-change="onStatusTab">
        <el-tab-pane
          v-for="item in statusTabOptions"
          :key="item.value"
          :label="statusTabLabel(item.label, item.value)"
          :name="item.value"
        />
        <el-tab-pane :label="unresolvedTabLabel" name="UNRESOLVED" />
        <el-tab-pane :label="archivedTabLabel" name="ARCHIVED" />
        <el-tab-pane label="全部" name="ALL" />
      </el-tabs>

      <div class="table-scroll">
        <div class="table-scroll-inner">
          <CrudTable
            :table="crud"
            auto-refresh
            row-key="exceptionId"
            manage-table="ops_exception"
            selectable
            :actions="rowActions"
            :action-width="220"
            :empty-text="emptyHint"
            sort-field-label="发生时间"
            :csv="csvOptions"
            :row-class-name="rowClassName"
            @action="onExceptionAction"
          >
            <el-table-column
              prop="exceptionId"
              label="异常编号"
              min-width="140"
              class-name="col-text"
            >
              <template #default="{ row }">
                <span class="cell-id cell-ellipsis" :title="String(row.exceptionId || '')">{{
                  displayBizNo(row.exceptionId)
                }}</span>
              </template>
            </el-table-column>
            <el-table-column label="异常" min-width="160" class-name="col-text">
              <template #default="{ row }">
                <button
                  type="button"
                  class="link-cell cell-ellipsis"
                  :title="
                    normalizeExceptionTitle(
                      row.title,
                      displayLabel('exception_type', row.exceptionType, '暂无')
                    )
                  "
                  @click="openDetail(row)"
                >
                  {{
                    normalizeExceptionTitle(
                      row.title,
                      displayLabel('exception_type', row.exceptionType, '暂无')
                    )
                  }}
                </button>
              </template>
            </el-table-column>
            <el-table-column
              label="级别"
              width="80"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <el-tag :type="dictTagType(row.severity)" size="small">
                  {{ dictLabel('exception_severity', row.severity) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="类型" min-width="120" class-name="col-text">
              <template #default="{ row }">
                <span
                  class="cell-ellipsis"
                  :title="dictLabel('exception_type', row.exceptionType)"
                  >{{ dictLabel('exception_type', row.exceptionType) }}</span
                >
              </template>
            </el-table-column>
            <el-table-column label="设备" min-width="110" class-name="col-text">
              <template #default="{ row }">
                <button
                  v-if="row.deviceId"
                  type="button"
                  class="link-cell cell-ellipsis"
                  :title="row.deviceId"
                  @click="goDevice(row.deviceId)"
                >
                  {{ enrichedNameDisplay(row.deviceName, null, row.deviceId).primary }}
                </button>
                <div
                  v-if="enrichedNameDisplay(row.deviceName, null, row.deviceId).secondary"
                  class="muted"
                >
                  {{ enrichedNameDisplay(row.deviceName, null, row.deviceId).secondary }}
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
                  {{ displayBizNo(row.sessionId) }}
                </button>
                <span v-else class="muted" :title="emptyRefHint(row)">{{
                  emptyRefLabel(row)
                }}</span>
              </template>
            </el-table-column>
            <el-table-column label="订单" min-width="120" class-name="col-text">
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
                <span v-else class="muted" :title="emptyRefHint(row)">{{
                  emptyRefLabel(row)
                }}</span>
              </template>
            </el-table-column>
            <el-table-column
              label="用户"
              min-width="130"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">
                <template v-if="row.userId">
                  <el-button
                    link
                    type="primary"
                    @click="goPath('/users', { keyword: String(row.userId) })"
                  >
                    {{ enrichedUserDisplay(row).primary }}
                  </el-button>
                  <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                    {{ enrichedUserDisplay(row).secondary }}
                  </div>
                </template>
                <span v-else class="muted" :title="emptyRefHint(row)">{{
                  emptyRefLabel(row)
                }}</span>
              </template>
            </el-table-column>
            <el-table-column
              label="状态"
              width="92"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <el-tag v-if="row.archived" type="info" size="small">已归档</el-tag>
                <el-tag v-else :type="dictTagType(row.status)" size="small">
                  {{ dictLabel('exception_status', row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              align="center"
              label="处理时限"
              min-width="168"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <div class="sla-cell">
                  <template v-if="row.slaOverdue">
                    <el-tag type="danger" size="small">已超时</el-tag>
                    <small class="sla-meta danger"
                      >超 {{ formatDurationSince(row.slaDueAt) }}</small
                    >
                  </template>
                  <template v-else-if="isSlaPastDue(row.slaDueAt)">
                    <el-tag type="info" size="small">时限已过</el-tag>
                    <span class="cell-datetime">{{ formatDateTime(row.slaDueAt) }}</span>
                    <small class="sla-meta danger"
                      >超 {{ formatDurationSince(row.slaDueAt) }}</small
                    >
                  </template>
                  <template v-else-if="row.slaDueAt">
                    <el-tag v-if="isSlaDueSoon(row.slaDueAt)" type="warning" size="small"
                      >即将到期</el-tag
                    >
                    <span class="cell-datetime">{{ formatDateTime(row.slaDueAt) }}</span>
                    <small class="sla-meta">剩 {{ formatDurationUntil(row.slaDueAt) }}</small>
                  </template>
                  <span v-else class="muted">无</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column
              label="负责人"
              min-width="110"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">
                <div>
                  {{ enrichedActorDisplay(row.assigneeName, row.assigneeUserId, '未领取').primary }}
                </div>
                <div
                  v-if="
                    enrichedActorDisplay(row.assigneeName, row.assigneeUserId, '未领取').secondary
                  "
                  class="muted"
                >
                  {{
                    enrichedActorDisplay(row.assigneeName, row.assigneeUserId, '未领取').secondary
                  }}
                </div>
              </template>
            </el-table-column>
            <el-table-column
              label="创建时间"
              width="160"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
              </template>
            </el-table-column>
          </CrudTable>
        </div>
      </div>
    </el-card>

    <ResizableDrawer
      v-if="drawer"
      v-model="drawer"
      title="异常审单工作台"
      storage-key="admin.drawer.exceptions.workbench"
      :default-width="1120"
      :min-width="640"
      :max-width="1400"
      append-to-body
      destroy-on-close
      class="exception-workbench drawer-workbench"
      @closed="onDrawerClosed"
    >
      <div v-loading="detailLoading" class="exception-drawer-body">
        <div
          v-if="queueMode && detail"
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
        <InlineNotice
          v-if="!detail && detailError && !detailLoading"
          type="error"
          :closable="false"
          show-icon
          :title="detailError"
          class="resolve-feedback"
        >
          <el-button size="small" type="primary" @click="retryDetail">重新加载详情</el-button>
        </InlineNotice>
        <template v-if="detail">
          <el-alert
            v-if="resolveFeedback"
            type="success"
            title="已处理"
            :description="resolveFeedback"
            show-icon
            :closable="false"
            class="resolve-feedback"
          />

          <div class="workbench-stack">
            <div class="workbench-grid">
              <section class="workbench-media">
                <div class="items-title">会话录像</div>
                <div v-if="inlineVideoUrl" class="review-video-wrap">
                  <video
                    class="review-video"
                    :src="inlineVideoUrl"
                    controls
                    playsinline
                    preload="metadata"
                  >
                    <track
                      kind="captions"
                      srclang="zh"
                      label="现场录像无对白字幕"
                      src="data:text/vtt,WEBVTT"
                    />
                    <track
                      kind="descriptions"
                      srclang="zh"
                      label="异常复核监控录像"
                      src="data:text/vtt,WEBVTT"
                    />
                  </video>
                </div>
                <el-empty
                  v-else-if="videoAttempted && !videoLoading && detail.exception.sessionId"
                  description="暂无录像或加载失败"
                  :image-size="64"
                />
                <el-empty
                  v-else-if="!detail.exception.sessionId"
                  description="无关联会话"
                  :image-size="64"
                />
                <div v-else-if="videoLoading" class="video-loading">录像{{ UI_COPY.loading }}</div>
                <div v-else class="video-loading muted">尚未加载录像</div>
                <div v-if="detail.exception.sessionId" class="workbench-media-actions">
                  <el-button
                    v-if="auth.hasPerm('ops:session:list')"
                    type="warning"
                    size="small"
                    :loading="videoLoading"
                    @click="
                      loadInlineVideo(
                        detail.exception.sessionId,
                        true,
                        detail.exception.videoPreviewUrl
                      )
                    "
                    >{{ inlineVideoUrl ? '重新加载录像' : '加载会话录像' }}</el-button
                  >
                  <el-button
                    v-if="inlineVideoUrl"
                    link
                    type="primary"
                    @click="playVideo(detail.exception.sessionId, detail.exception.videoPreviewUrl)"
                    >新窗口打开</el-button
                  >
                  <el-button
                    size="small"
                    @click="goSessions(detail.exception.deviceId, detail.exception.sessionId)"
                    >开门记录</el-button
                  >
                  <el-button
                    v-if="detail.exception.sessionId && canAccessPath('/disputes')"
                    size="small"
                    @click="goDisputes(detail.exception.sessionId)"
                    >打开争议审单</el-button
                  >
                </div>
                <el-alert
                  v-if="inlineVideoError"
                  type="warning"
                  :closable="false"
                  show-icon
                  :title="inlineVideoError"
                  class="suggest-alert"
                />
              </section>

              <section class="workbench-meta">
                <el-descriptions :column="2" border size="small" class="workbench-desc">
                  <el-descriptions-item label="异常编号" :span="2">
                    <span class="cell-id">{{ displayBizNo(detail.exception.exceptionId) }}</span>
                  </el-descriptions-item>
                  <el-descriptions-item label="异常类型">
                    <el-tag type="info" size="small">{{
                      dictLabel('exception_type', detail.exception.exceptionType)
                    }}</el-tag>
                  </el-descriptions-item>
                  <el-descriptions-item label="严重级别">
                    <el-tag :type="dictTagType(detail.exception.severity)" size="small">
                      {{ dictLabel('exception_severity', detail.exception.severity) }}
                    </el-tag>
                  </el-descriptions-item>
                  <el-descriptions-item label="处理状态">
                    <el-tag v-if="detail.exception.archived" type="info" size="small"
                      >已归档</el-tag
                    >
                    <el-tag v-else :type="dictTagType(detail.exception.status)" size="small">
                      {{ dictLabel('exception_status', detail.exception.status) }}
                    </el-tag>
                  </el-descriptions-item>
                  <el-descriptions-item
                    v-if="detail.exception.resolution"
                    label="处理结果"
                    :span="2"
                    >{{ detail.exception.resolution }}</el-descriptions-item
                  >
                  <el-descriptions-item label="异常内容" :span="2">{{
                    normalizeExceptionTitle(
                      detail.exception.title,
                      displayLabel('exception_type', detail.exception.exceptionType, '暂无')
                    )
                  }}</el-descriptions-item>
                  <el-descriptions-item label="详细信息" :span="2">{{
                    formatExceptionDetail(detail.exception.detail)
                  }}</el-descriptions-item>
                  <el-descriptions-item label="关联设备">
                    <button
                      v-if="detail.exception.deviceId"
                      type="button"
                      class="link-cell"
                      @click="goDevice(detail.exception.deviceId)"
                    >
                      {{
                        enrichedNameDisplay(
                          detail.exception.deviceName,
                          null,
                          detail.exception.deviceId
                        ).primary
                      }}
                    </button>
                    <span v-else class="muted">暂无</span>
                  </el-descriptions-item>
                  <el-descriptions-item label="关联用户">
                    <template v-if="detail.exception.userId">
                      {{ enrichedUserDisplay(detail.exception).primary }}
                      <span v-if="enrichedUserDisplay(detail.exception).secondary" class="muted">
                        （{{ enrichedUserDisplay(detail.exception).secondary }}）
                      </span>
                    </template>
                    <span v-else class="muted">暂无</span>
                  </el-descriptions-item>
                  <el-descriptions-item label="负责人">
                    {{
                      enrichedActorDisplay(
                        detail.exception.assigneeName,
                        detail.exception.assigneeUserId,
                        '未领取'
                      ).primary
                    }}
                  </el-descriptions-item>
                  <el-descriptions-item label="关联会话">
                    <el-button
                      v-if="detail.exception.sessionId"
                      link
                      type="primary"
                      @click="goSessions(detail.exception.deviceId, detail.exception.sessionId)"
                    >
                      {{ detail.exception.sessionId }}
                    </el-button>
                    <span v-else class="muted">暂无</span>
                  </el-descriptions-item>
                  <el-descriptions-item label="关联订单">
                    <el-button
                      v-if="detail.exception.orderId"
                      link
                      type="primary"
                      @click="goOrders(detail.exception.deviceId, detail.exception.orderId)"
                    >
                      {{ detail.exception.orderId }}
                    </el-button>
                    <span v-else class="muted" :title="emptyRefHint(detail.exception)">{{
                      emptyRefLabel(detail.exception)
                    }}</span>
                  </el-descriptions-item>
                  <el-descriptions-item label="时限截止">
                    <div class="sla-cell">
                      <template v-if="detail.exception.slaOverdue">
                        <el-tag type="danger" size="small">已超时</el-tag>
                        <small class="sla-meta danger"
                          >超 {{ formatDurationSince(detail.exception.slaDueAt) }}</small
                        >
                      </template>
                      <template v-else-if="isSlaPastDue(detail.exception.slaDueAt)">
                        <el-tag type="info" size="small">时限已过</el-tag>
                        <span>{{ formatDateTime(detail.exception.slaDueAt) }}</span>
                        <small class="sla-meta danger"
                          >超 {{ formatDurationSince(detail.exception.slaDueAt) }}</small
                        >
                      </template>
                      <template v-else-if="detail.exception.slaDueAt">
                        <el-tag
                          v-if="isSlaDueSoon(detail.exception.slaDueAt)"
                          type="warning"
                          size="small"
                          >即将到期</el-tag
                        >
                        <span>{{ formatDateTime(detail.exception.slaDueAt) }}</span>
                        <small class="sla-meta"
                          >剩 {{ formatDurationUntil(detail.exception.slaDueAt) }}</small
                        >
                      </template>
                      <span v-else class="muted">暂无</span>
                    </div>
                  </el-descriptions-item>
                </el-descriptions>
              </section>
            </div>

            <div
              v-if="
                canHandle &&
                isOpenException(detail.exception) &&
                canManualSettle &&
                canManualResolve(detail.exception)
              "
              class="adjust-block"
            >
              <div class="items-title">
                调整明细（落账依据）<HelpTip
                  content="对照左侧录像修改 SKU / 数量后，用「按调整明细落账」写回账单；也可免单退款。"
                  aria-label="调整明细落账说明"
                />
              </div>
              <div class="manual-lines">
                <div v-for="(line, index) in manualLines" :key="index" class="manual-line">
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
                  <el-button type="danger" link @click="removeManualLine(index)">删除</el-button>
                </div>
                <div class="manual-line-toolbar">
                  <el-button size="small" @click="manualLines.push({ skuId: '', quantity: 1 })"
                    >添加商品</el-button
                  >
                </div>
              </div>
              <el-input
                v-model="manualReason"
                type="textarea"
                :rows="2"
                maxlength="500"
                show-word-limit
                placeholder="必须填写判断依据和处理原因"
                class="manual-reason"
              />
              <!-- 与争议审单同一录像核验闸（互斥二选一，判据由后端 videoReviewRequired 下发） -->
              <div class="manual-video-ack">
                <template v-if="exceptionVideoReviewRequired !== null">
                  <el-checkbox v-model="videoAckChecked">{{ exceptionVideoAckLabel }}</el-checkbox>
                  <HelpTip
                    content="有录像时必须先观看并勾选「已对照录像核对」；无录像/无法播放时勾选「无录像 / 无法播放，仍结案」。两项互斥，不能同时成立。"
                    aria-label="录像核验说明"
                  />
                </template>
                <span v-else class="video-ack-unknown"
                  >无法确认本单的录像核验要求，请刷新详情后再试</span
                >
              </div>
              <div class="workbench-settle-actions">
                <el-button
                  type="success"
                  :loading="manualSubmitting"
                  :disabled="!manualConfirmItems.length || !manualVideoAckReady"
                  @click="submitManualResolve"
                  >按调整明细落账</el-button
                >
                <el-button
                  type="danger"
                  plain
                  :loading="manualSubmitting"
                  :disabled="!manualVideoAckReady"
                  @click="waiveOrder"
                  >免单/全额退回</el-button
                >
              </div>
            </div>

            <div
              v-if="canHandle && isOpenException(detail.exception)"
              class="workbench-settle-actions"
            >
              <el-button type="primary" @click="addNote">添加备注</el-button>
              <el-button @click="transfer">转派</el-button>
              <el-button
                v-if="canResolveWithRepair(detail.exception)"
                type="success"
                :loading="repairResolving"
                @click="resolveWithRepair"
                >建维修工单并结案</el-button
              >
              <el-button v-if="canRetry(detail.exception)" type="warning" @click="retryException"
                >重试识别/结算</el-button
              >
              <!-- 🔴 后端 cancel-session 只要求 ops:exception:handle（外层 canHandle 已保证），
                   原先额外要 ops:session:cancel ⇒ 只有异常处理权的运营看不到这个入口 -->
              <el-button
                v-if="detail.exception.sessionId && canHandle"
                type="danger"
                @click="cancelSession"
                >取消会话并释放设备</el-button
              >
            </div>

            <h3 class="section-title">处理记录</h3>
            <el-timeline>
              <el-timeline-item
                v-for="action in detail.actions"
                :key="action.actionId"
                :timestamp="formatDateTime(action.createdAt)"
              >
                <strong>{{ auditActionLabel(action.action) }}</strong>
                · 操作人 {{ actorDisplayName({ operatorId: action.operatorId }) }}
                <div class="action-detail">{{ formatOpsActionDetail(action.detail) }}</div>
              </el-timeline-item>
            </el-timeline>
          </div>
        </template>
      </div>
    </ResizableDrawer>

    <!-- 转派异常：接收人从运营账号下拉选择（原为手输数字用户 ID，易转错人） -->
    <el-dialog
      v-model="transferVisible"
      title="转派异常"
      width="440px"
      destroy-on-close
      append-to-body
    >
      <el-form label-position="top" @submit.prevent="submitTransfer">
        <el-form-item label="接收人" required>
          <el-select
            v-model="transferUserId"
            filterable
            placeholder="选择运营账号"
            style="width: 100%"
          >
            <el-option
              v-for="op in transferOperatorOptions"
              :key="op.userId"
              :label="`${op.name}（${op.userId}）`"
              :value="op.userId"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="transferVisible = false">取消</el-button>
        <el-button type="primary" :loading="transferSaving" @click="submitTransfer"
          >确认转派</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { yuanText } from '@/utils/display'; // SKU 价格缺失显未统计，不假 ¥0.00
import {
  enrichedActorDisplay,
  enrichedNameDisplay,
  enrichedUserDisplay
} from '@/utils/display-enrichment';
import { computed, onActivated, onDeactivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  CircleCheck,
  FolderOpened,
  Monitor,
  UserFilled,
  VideoCamera,
  View
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { normalizeExceptionTitle } from '@/utils/exception-title';
import { buildDisputeVideoAck } from '@/utils/money-ui-contracts';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import {
  actorDisplayName,
  auditActionLabel,
  dictLabel,
  dictOptions,
  dictTagType,
  displayLabel,
  formatExceptionDetail,
  formatOpsActionDetail
} from '@aicabinet/shared-dict';
import type { PageResult } from '@aicabinet/shared-types';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { useDictOptions } from '@/composables/useDictOptions';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

import InlineNotice from '@/components/InlineNotice.vue';
const route = useRoute();
const router = useRouter();
const { canAccessPath, goPath } = useNavAccess();
const auth = useAuthStore();
const canHandle = computed(() => auth.hasPerm('ops:exception:handle'));
/** 与后端 manual-resolve 一致：需同时具备争议解决权限 */
const canManualSettle = computed(() => canHandle.value && auth.hasPerm('ops:dispute:resolve'));

interface OpsException {
  exceptionId: string;
  exceptionType: string;
  severity: string;
  status: string;
  title: string;
  detail?: string;
  deviceId?: string;
  sessionId?: string;
  /**
   * 服务端签发的会话录像可播地址：旧边缘 MinIO 预签名，或将邑柜机台账兜底（CB-030）。
   * 服务端已算好（OpsExceptionService.toDto），前端直接用，不再回退请求独立授权端点。
   */
  videoPreviewUrl?: string;
  /**
   * C 方案录像核验闸判据（与后端 validateVideoReviewGate 同源）：
   * true=有录像须勾「已对照录像核对」；false=无录像须勾「无录像仍结案」；null=未知（fail-closed）。
   */
  videoReviewRequired?: boolean | null;
  orderId?: string;
  userId?: number;
  assigneeUserId?: number;
  /** 后端 ExceptionEnriched 展示字段（列表下发；详情接口未回填时回落 id） */
  userName?: string;
  userPhone?: string;
  assigneeName?: string;
  deviceName?: string;
  archived?: boolean;
  archivedAt?: string;
  resolution?: string;
  resolvedAt?: string;
  createdAt?: string;
  updatedAt?: string;
  slaDueAt?: string;
  slaOverdue?: boolean;
}
interface OpsAction {
  actionId: number;
  operatorId: number;
  action: string;
  detail?: string;
  createdAt: string;
}
interface OpsDetail {
  exception: OpsException;
  actions: OpsAction[];
}
interface Sku {
  skuId: string;
  skuName: string;
  priceCents: number;
}

const videoLoading = ref(false);
const videoAttempted = ref(false);
const inlineVideoUrl = ref('');
const inlineVideoError = ref('');
let inlineVideoRevoke: (() => void) | null = null;
const status = ref('OPEN');
const statusTabOptions = useDictOptions('exception_status');
const severity = ref('');
const exceptionType = ref('');
const keyword = ref('');
const overdueOnly = ref(false);
// 计数未知用 null（页签显 …），计数请求失败不得以假 0 冒充「没有异常」
const statusCounts = reactive<Record<string, number | null>>({
  OPEN: null,
  PROCESSING: null,
  RESOLVED: null,
  CLOSED: null,
  ARCHIVED: null,
  UNRESOLVED: null
});
/** 超时只对未关闭卡有意义（已解决/已关闭/已归档禁用，避免横幅与行状态矛盾） */
const overdueApplicable = computed(() =>
  ['OPEN', 'PROCESSING', 'UNRESOLVED', 'ALL'].includes(status.value)
);
const drawer = ref(false);
const detailLoading = ref(false);
const detail = ref<OpsDetail | null>(null);
const detailError = ref('');
const lastDetailRow = ref<OpsException | null>(null);
let detailSeq = 0;

/** 未关闭（可处理）状态：已解决/已关闭/未知状态不给处理入口，与后端守卫同口径。 */
function isOpenException(row: OpsException): boolean {
  return row.status === 'OPEN' || row.status === 'PROCESSING';
}
const repairResolving = ref(false);
const manualSubmitting = ref(false);
const manualReason = ref('');
const manualLines = ref<{ skuId: string; quantity: number }[]>([{ skuId: '', quantity: 1 }]);
const skus = ref<Sku[]>([]);
const resolveFeedback = ref('');

const manualConfirmItems = computed(() =>
  manualLines.value.filter((line) => line.skuId && line.quantity > 0)
);
const videoAckChecked = ref(false);
const exceptionVideoReviewRequired = computed<boolean | null>(() => {
  const required = detail.value?.exception?.videoReviewRequired;
  return typeof required === 'boolean' ? required : null;
});
const exceptionVideoAckLabel = computed(() =>
  exceptionVideoReviewRequired.value === true ? '已对照录像核对' : '无录像 / 无法播放，仍结案'
);
const manualVideoAckReady = computed(
  () => exceptionVideoReviewRequired.value !== null && videoAckChecked.value
);
// 2026-12-24：录像核验口径变化（刷新详情后要求从有录像变为无录像/反之）必须清空旧勾选，
// 防止运营没重新确认就被旧勾选状态放行。
watch(exceptionVideoReviewRequired, () => {
  videoAckChecked.value = false;
});

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// 首查依赖路由查询参数（status/severity/overdue）先落位，故 autoLoad:false，onMounted 显式首查。
const crud = useCrudTable<OpsException>({
  rowKey: (r) => r.exceptionId,
  errorMessage: '加载失败，请重试',
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    const apiStatus =
      status.value === 'ALL' || status.value === 'ARCHIVED' || status.value === 'UNRESOLVED'
        ? ''
        : status.value;
    if (status.value === 'ARCHIVED') q.set('archived', 'true');
    if (status.value === 'UNRESOLVED') q.set('unresolved', '1');
    if (apiStatus) q.set('status', apiStatus);
    if (severity.value) q.set('severity', severity.value);
    if (exceptionType.value) q.set('type', exceptionType.value);
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    // 定位查找（含争议跳入）须能找到已归档异常，否则状态=全部仍被默认未归档过滤藏掉
    if (keyword.value.trim() && status.value === 'ALL') q.set('includeArchived', '1');
    if (overdueOnly.value && overdueApplicable.value) q.set('overdue', '1');
    const data = await api.request<PageResult<OpsException>>(
      AdminEndpoints.exceptionsList(q),
      'GET'
    );
    // 原 load() 副作用保持不变：同步当前状态 tab 计数，并刷新各 tab 计数
    if (!overdueOnly.value && apiStatus && apiStatus in statusCounts) {
      statusCounts[apiStatus as keyof typeof statusCounts] = data.total || 0;
    }
    await refreshStatusCounts();
    return data;
  },
  // 排序走壳内「升/降序」工具条（全站无表头箭头）。异常编号 = BizIds 13 位毫秒 + 9 位随机，
  // 定长纯数字 ⇒ 编号序即发生时间序；默认降序对齐后端 findFiltered 的 createdAt desc，
  // 否则本页会把最新一条压到最下（2026-10-21 真机反馈「异常中心没按时间排」）。
  sort: { prop: 'exceptionId', mode: 'local', defaultDir: 'desc' }
});

const pageOverdueCount = computed(() => crud.items.filter((r) => r.slaOverdue).length);
/** B4 批量/队列 */
const batchActing = ref(false);
const queueMode = ref(false);

type BatchResult = { id: string; ok: boolean; message: string };

/** 批量状态资格：领取仅未关闭、归档仅已解决未归档；不合格行不提交，避免整批假失败。 */
function batchEligibleRows(action: 'claim' | 'archive'): OpsException[] {
  return crud.selectedRows.filter((row) =>
    action === 'claim' ? isOpenException(row) : row.status === 'RESOLVED' && !row.archived
  );
}

async function batchAct(action: 'claim' | 'archive') {
  const ids = batchEligibleRows(action).map((row) => String(row.exceptionId));
  if (!ids.length || batchActing.value) return;
  const skipped = crud.selectedKeys.length - ids.length;
  try {
    await ElMessageBox.confirm(
      (action === 'claim'
        ? `批量领取 ${ids.length} 条异常？涉钱或需单条核对的异常会被服务端逐条拒绝。`
        : `批量归档 ${ids.length} 条异常？仅已解决可归档，涉钱类型逐条拒绝。`) +
        (skipped > 0 ? `另有 ${skipped} 条状态不合格，将跳过不提交。` : ''),
      action === 'claim' ? '批量领取' : '批量归档',
      { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  batchActing.value = true;
  try {
    const results = await api.request<BatchResult[]>(
      action === 'claim'
        ? AdminEndpoints.exceptionsBatchClaim
        : AdminEndpoints.exceptionsBatchArchive,
      'POST',
      { exceptionIds: ids }
    );
    const ok = results.filter((r) => r.ok).length;
    const failed = results.filter((r) => !r.ok);
    if (!failed.length) {
      ElMessage.success(`已${action === 'claim' ? '领取' : '归档'} ${ok} 条`);
    } else {
      ElMessage.warning(
        `成功 ${ok} 条，拒绝 ${failed.length} 条：${failed
          .slice(0, 3)
          .map((r) => r.message)
          .join('；')}${failed.length > 3 ? '…' : ''}`
      );
    }
    crud.clearSelection();
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '批量处理失败'));
  } finally {
    batchActing.value = false;
  }
}

/** 队列模式：打开本页当前条之后的下一条未关闭异常（跳过已解决/已关闭）；无则提示翻页。 */
function openNextInQueue() {
  const currentId = detail.value?.exception?.exceptionId;
  const items = crud.items;
  const idx = items.findIndex((r) => r.exceptionId === currentId);
  const next = items.slice(idx + 1).find((r) => isOpenException(r));
  if (!next) {
    ElMessage.success('本页未关闭异常已处理完，可翻页继续或关闭队列模式');
    return;
  }
  void openDetail(next);
}

const csvOptions: CrudCsvOptions = {
  filePrefix: '异常',
  exportPerm: 'ops:exception:export',
  headers: [
    '异常编号',
    '级别',
    '类型',
    '异常',
    '设备',
    '会话',
    '订单',
    '用户',
    '状态',
    '时限截止',
    '超时',
    '负责人',
    '创建时间'
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.exceptionId,
      dictLabel('exception_severity', row.severity),
      dictLabel('exception_type', row.exceptionType),
      normalizeExceptionTitle(row.title, displayLabel('exception_type', row.exceptionType, '暂无')),
      enrichedNameDisplay(row.deviceName, null, row.deviceId).primary,
      row.sessionId,
      row.orderId,
      row.userId ? enrichedUserDisplay(row).primary : '',
      // eslint-disable-next-line local/no-hardcoded-status-label -- 归档为布尔列 row.archived，非 exception_status 字典值
      row.archived ? '已归档' : dictLabel('exception_status', row.status),
      formatDateTime(row.slaDueAt),
      row.slaOverdue ? '是' : isSlaPastDue(row.slaDueAt) ? '时限已过' : '否',
      enrichedActorDisplay(row.assigneeName, row.assigneeUserId, '未领取').primary,
      formatDateTime(row.createdAt)
    ])
};

const emptyHint = computed(() => {
  if (keyword.value.trim())
    return `未找到与「${keyword.value.trim()}」相关的异常，可清空关键词查看全部，或切换状态页签`;
  if (overdueOnly.value) return '当前筛选下无超时异常，可关闭「仅超时」或切换状态';
  if (status.value === 'ARCHIVED') return '暂无归档异常';
  if (status.value === 'UNRESOLVED') return '当前无未关闭异常，可切换「全部」查看历史';
  return status.value === 'OPEN' ? '当前无待领取异常，可切换「未关闭」或「全部」查看' : '暂无异常';
});

function statusTabLabel(label: string, value: string) {
  const count = statusCounts[value];
  return count == null ? `${label} (…)` : `${label} (${count})`;
}

const archivedTabLabel = computed(() =>
  statusCounts.ARCHIVED == null ? '已归档 (…)' : `已归档 (${statusCounts.ARCHIVED})`
);

const unresolvedTabLabel = computed(() =>
  statusCounts.UNRESOLVED == null ? '未关闭 (…)' : `未关闭 (${statusCounts.UNRESOLVED})`
);

const DUE_SOON_MS = 2 * 60 * 60 * 1000;

function isSlaDueSoon(dueAt?: string) {
  if (!dueAt) return false;
  const due = Date.parse(dueAt);
  if (Number.isNaN(due)) return false;
  const left = due - Date.now();
  return left > 0 && left <= DUE_SOON_MS;
}

/** 截止时间已过（含已结案：后端此时 slaOverdue=false，需前端单独识别） */
function isSlaPastDue(dueAt?: string) {
  if (!dueAt) return false;
  const due = Date.parse(dueAt);
  if (Number.isNaN(due)) return false;
  return Date.now() > due;
}

function formatDurationParts(ms: number) {
  const abs = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(abs / 3600);
  const m = Math.floor((abs % 3600) / 60);
  if (h >= 48) return `${Math.floor(h / 24)} 天`;
  if (h > 0) return `${h} 小时 ${m} 分`;
  if (m > 0) return `${m} 分钟`;
  return '不到 1 分钟';
}

function formatDurationUntil(dueAt?: string) {
  if (!dueAt) return '无';
  const due = Date.parse(dueAt);
  if (Number.isNaN(due)) return '无';
  const left = due - Date.now();
  if (left <= 0) return '已过期';
  return formatDurationParts(left);
}

function formatDurationSince(dueAt?: string) {
  if (!dueAt) return '无';
  const due = Date.parse(dueAt);
  if (Number.isNaN(due)) return '无';
  return formatDurationParts(Date.now() - due);
}

function rowClassName({ row }: { row: OpsException }) {
  if (row.slaOverdue) return 'is-overdue';
  if (isSlaDueSoon(row.slaDueAt)) return 'is-due-soon';
  return '';
}

/** 设备类异常本身无会话/订单，空值展示「无」避免误以为丢字段 */
function isDeviceScopedException(row: OpsException) {
  const t = String(row.exceptionType || '').toUpperCase();
  return t === 'DEVICE_FAULT' || t === 'DEVICE_OFFLINE' || t === 'DOOR_OPEN_TOO_LONG';
}

/** 识别存疑/结算争议：订单在审单落账后才生成，空订单属正常 */
function isOrderPendingSettle(row: OpsException) {
  const t = String(row.exceptionType || '').toUpperCase();
  return (
    !!row.sessionId &&
    !row.orderId &&
    (t === 'RECOGNITION_FAILED' ||
      t === 'SETTLEMENT_STUCK' ||
      t === 'SETTLEMENT_TIMEOUT' ||
      t.includes('RECOGNITION') ||
      t.includes('DISPUTE'))
  );
}

function emptyRefLabel(row: OpsException) {
  if (isDeviceScopedException(row)) return '无';
  if (isOrderPendingSettle(row)) return '待落账';
  return '暂无';
}

function emptyRefHint(row: OpsException) {
  if (isDeviceScopedException(row)) return '设备类异常无关联会话/订单/用户';
  if (isOrderPendingSettle(row))
    return '识别/争议会话尚未生成订单；按调整明细落账或免单后退回后才会有订单号';
  return '暂无关联数据';
}

function pushOpenExceptionActions(acts: CrudRowAction[], row: OpsException) {
  if (canHandle.value && row.status === 'OPEN') {
    acts.push({ key: 'claim', label: '领取', icon: UserFilled, type: 'primary' });
  }
}

function pushResolveExceptionAction(acts: CrudRowAction[], row: OpsException) {
  if (!canHandle.value || !isOpenException(row)) return;
  if (canResolveWithRepair(row)) {
    acts.push({
      key: 'repair',
      label: '建工单结案',
      icon: CircleCheck,
      type: 'success',
      overflow: true
    });
    return;
  }
  acts.push({ key: 'resolve', label: '解决', icon: CircleCheck, type: 'success' });
}

function pushArchiveExceptionAction(acts: CrudRowAction[], row: OpsException) {
  if (!canHandle.value || row.status !== 'RESOLVED') return;
  acts.push({
    key: row.archived ? 'unarchive' : 'archive',
    label: row.archived ? '取消归档' : '归档',
    icon: FolderOpened,
    overflow: true
  });
}

function rowActions(row: OpsException): CrudRowAction[] {
  // 对齐库存健康：主区放详情/设备/处理，次要进「更多」
  const acts: CrudRowAction[] = [{ key: 'detail', label: '详情', icon: View, type: 'primary' }];
  if (row.deviceId && canAccessPath('/devices')) {
    acts.push({ key: 'device', label: '设备', icon: Monitor });
  }
  pushOpenExceptionActions(acts, row);
  pushResolveExceptionAction(acts, row);
  pushArchiveExceptionAction(acts, row);
  if (row.sessionId && auth.hasPerm('ops:session:list')) {
    acts.push({ key: 'video', label: '录像', icon: VideoCamera, type: 'warning', overflow: true });
  }
  return acts;
}

function onExceptionAction({ key, row }: { key: string; row: OpsException }) {
  if (key === 'detail') openDetail(row);
  else if (key === 'device' && row.deviceId) goDevice(row.deviceId);
  else if (key === 'claim') claim(row);
  else if (key === 'resolve') resolve(row);
  else if (key === 'repair') resolveWithRepairRow(row);
  else if (key === 'archive') archiveRow(row);
  else if (key === 'unarchive') unarchiveRow(row);
  else if (key === 'video') playVideo(row.sessionId, row.videoPreviewUrl, row.exceptionId);
}

async function archiveRow(row: OpsException) {
  try {
    await ElMessageBox.confirm(
      '归档后将从默认列表隐藏，可在「已归档」中查看。确定归档该异常吗？',
      '归档异常',
      { type: 'warning', confirmButtonText: '归档', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.exceptionArchive(row.exceptionId), 'POST');
    ElMessage.success('归档成功');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '归档失败'));
    }
  }
}

async function unarchiveRow(row: OpsException) {
  try {
    await ElMessageBox.confirm(
      '取消归档后，该异常将重新出现在「已解决」列表中。确定取消归档吗？',
      '取消归档',
      { type: 'warning', confirmButtonText: '取消归档', cancelButtonText: '返回' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.exceptionUnarchive(row.exceptionId), 'POST');
    ElMessage.success('已取消归档');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '取消归档失败'));
    }
  }
}

/** 列表行不再携带签发地址（收尾D）——点播时取异常详情现签。 */
async function playVideo(
  sessionId: string | undefined,
  previewUrl: string | null | undefined,
  exceptionId?: string
) {
  const direct = (previewUrl || '').trim();
  if (direct) {
    globalThis.open(direct, '_blank');
    return;
  }
  if (!exceptionId) {
    ElMessage.warning('该会话没有可播录像地址');
    return;
  }
  try {
    const detail = await api.request<{ exception: { videoPreviewUrl?: string } }>(
      AdminEndpoints.exception(exceptionId),
      'GET'
    );
    const url = (detail.exception?.videoPreviewUrl || '').trim();
    if (!url) {
      ElMessage.warning('该会话没有可播录像地址');
      return;
    }
    globalThis.open(url, '_blank');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '录像地址获取失败');
  }
}

function clearInlineVideo() {
  if (inlineVideoRevoke) {
    inlineVideoRevoke();
    inlineVideoRevoke = null;
  }
  inlineVideoUrl.value = '';
  inlineVideoError.value = '';
}

function onDrawerClosed() {
  detailError.value = '';
  videoAttempted.value = false;
  clearInlineVideo();
  resolveFeedback.value = '';
  manualReason.value = '';
  manualLines.value = [{ skuId: '', quantity: 1 }];
  videoAckChecked.value = false;
}

async function removeManualLine(index: number) {
  try {
    await ElMessageBox.confirm('确定删除该商品行吗？', '删除商品', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  manualLines.value.splice(index, 1);
  if (!manualLines.value.length) {
    manualLines.value = [{ skuId: '', quantity: 1 }];
  }
}

async function loadInlineVideo(sessionId?: string, force = false, previewUrl?: string | null) {
  if (!sessionId) return;
  if (inlineVideoUrl.value && !force) return;
  clearInlineVideo();
  videoLoading.value = true;
  try {
    // 优先用服务端下发的可播地址（videoPreviewUrl：旧边缘 MinIO 预签名，或将邑柜机台账
    // 兜底）。将邑柜机从不写 shopping_session.video_uri（CB-030）⇒ 对将邑单 blob 拉流必失败，
    // 该字段是运营侧能看到将邑录像的唯一来源。地址已是短时效直链，直接喂 <video>。
    const direct = (previewUrl || '').trim();
    if (direct) {
      inlineVideoUrl.value = direct;
      return;
    }
    throw new Error('该会话没有可播录像地址');
  } catch (e) {
    inlineVideoError.value = e instanceof Error ? e.message : '播放失败';
    ElMessage.error(inlineVideoError.value);
  } finally {
    videoAttempted.value = true;
    videoLoading.value = false;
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
  const query: Record<string, string> = {};
  if (device) query.deviceId = device;
  if (sessionId) query.sessionId = sessionId;
  goPath('/sessions', query);
}
function goOrders(device?: string, orderId?: string) {
  const query: Record<string, string> = {};
  if (device) query.deviceId = device;
  // 🔴 同会话页：带上 orderId 才能直接定位到那一单
  if (orderId) query.orderId = orderId;
  goPath('/orders', query);
}
function goDisputes(sessionId?: string) {
  if (!canAccessPath('/disputes')) {
    ElMessage.warning('无争议审核访问权限');
    return;
  }
  const query: Record<string, string> = { category: 'RECOGNITION' };
  if (sessionId) query.sessionId = sessionId;
  goPath('/disputes', query);
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  // 「全部」必须显式写入 status=ALL：省略 status 时 applyRouteQuery 会回落 OPEN，
  // 导致点「全部」后 Tab/列表仍停在待处理（见 lessons #207）。
  if (status.value === 'ARCHIVED') query.archived = '1';
  else if (status.value) query.status = status.value;
  if (severity.value) query.severity = severity.value;
  if (exceptionType.value) query.type = exceptionType.value;
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (overdueOnly.value && overdueApplicable.value) query.overdue = '1';
  router.replace({ query });
}

let statusCountsSeq = 0;
async function refreshStatusCounts() {
  // 页签计数与列表同筛选口径（级别+类型，含已归档）；序号防快速切换筛选时旧计数回写
  const seq = ++statusCountsSeq;
  const sev = severity.value;
  const typ = exceptionType.value;
  const kw = keyword.value.trim();
  const applyFilters = (q: URLSearchParams) => {
    if (sev) q.set('severity', sev);
    if (typ) q.set('type', typ);
    if (kw) q.set('keyword', kw);
    return q;
  };
  const keys = ['OPEN', 'PROCESSING', 'RESOLVED', 'CLOSED'] as const;
  await Promise.all(
    keys.map(async (key) => {
      try {
        const q = applyFilters(new URLSearchParams({ page: '0', size: '1', status: key }));
        const data = await api.request<PageResult<OpsException>>(
          AdminEndpoints.exceptionsList(q),
          'GET'
        );
        if (seq === statusCountsSeq) statusCounts[key] = data.total || 0;
      } catch {
        if (seq === statusCountsSeq) statusCounts[key] = null;
      }
    })
  );
  if (seq === statusCountsSeq) {
    statusCounts.UNRESOLVED =
      statusCounts.OPEN != null && statusCounts.PROCESSING != null
        ? statusCounts.OPEN + statusCounts.PROCESSING
        : null;
  }
  try {
    const q = applyFilters(new URLSearchParams({ page: '0', size: '1', archived: 'true' }));
    const data = await api.request<PageResult<OpsException>>(
      AdminEndpoints.exceptionsList(q),
      'GET'
    );
    if (seq === statusCountsSeq) statusCounts.ARCHIVED = data.total || 0;
  } catch {
    if (seq === statusCountsSeq) statusCounts.ARCHIVED = null;
  }
}

function onStatusTab(name: string | number) {
  status.value = String(name);
  if (!overdueApplicable.value) overdueOnly.value = false;
  syncRouteQuery();
  crud.search();
}

function search() {
  syncRouteQuery();
  crud.search();
}

function onOverdueToggle() {
  search();
}
function reset() {
  status.value = 'OPEN';
  severity.value = '';
  exceptionType.value = '';
  keyword.value = '';
  overdueOnly.value = false;
  syncRouteQuery();
  crud.search();
}

async function claim(row: OpsException) {
  try {
    await api.request(AdminEndpoints.exceptionClaim(row.exceptionId), 'POST');
    ElMessage.success('已领取');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '领取失败'));
    }
  }
}
async function resolve(row: OpsException) {
  try {
    const { value } = await ElMessageBox.prompt('请填写处理结果，记录将进入审计日志', '解决异常', {
      inputValidator: (v) => !!String(v || '').trim() || '必须填写处理结果',
      confirmButtonText: '确认解决',
      cancelButtonText: '取消'
    });
    await api.request(AdminEndpoints.exceptionResolve(row.exceptionId), 'POST', {
      resolution: value
    });
    ElMessage.success('异常已解决');
    await crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '解决失败'));
    }
  }
}
async function openDetail(row: OpsException) {
  const seq = ++detailSeq;
  lastDetailRow.value = row;
  detailError.value = '';
  clearInlineVideo();
  videoAttempted.value = false;
  resolveFeedback.value = '';
  manualReason.value = '';
  manualLines.value = [{ skuId: '', quantity: 1 }];
  videoAckChecked.value = false;
  // 切换异常才清空，同单 refreshDetail 保留内容 + loading 遮罩
  if (detail.value?.exception?.exceptionId !== row.exceptionId) detail.value = null;
  drawer.value = true;
  detailLoading.value = true;
  try {
    const loaded = await api.request<OpsDetail>(AdminEndpoints.exception(row.exceptionId), 'GET');
    // 快速切换/队列连点时旧响应不得覆盖新详情
    if (seq !== detailSeq) return;
    detail.value = loaded;
    if (
      canManualSettle.value &&
      detail.value?.exception &&
      canManualResolve(detail.value.exception) &&
      !skus.value.length
    ) {
      // 2026-12-15 审查 P1-2：改走争议/异常专用端点（要 ops:dispute|ops:exception:handle）。
      // 原先取商品管理端点 skusCatalogPage（要 ops:sku:list）⇒ 只授异常处理权限的角色
      // 一打开异常就 403，且**同 try 内的录像加载被连带跳过**。该端点返回裸数组。
      // 选品失败也不得连累详情与录像：单独 try，失败只留空下拉。
      try {
        const data = await api.request<Sku[] | { items?: Sku[] }>(
          AdminEndpoints.opsSkusOptions,
          'GET'
        );
        skus.value = Array.isArray(data) ? data : data?.items || [];
      } catch {
        skus.value = [];
      }
    }
    const sid = detail.value?.exception?.sessionId;
    if (sid && auth.hasPerm('ops:session:list')) {
      void loadInlineVideo(sid, false, detail.value?.exception?.videoPreviewUrl);
    }
  } catch (e) {
    if (seq !== detailSeq) return;
    detailError.value = e instanceof Error ? e.message : '详情加载失败';
    ElMessage.error(detailError.value);
  } finally {
    if (seq === detailSeq) detailLoading.value = false;
  }
}
function retryDetail() {
  if (lastDetailRow.value) void openDetail(lastDetailRow.value);
}
async function refreshDetail() {
  if (detail.value) await openDetail(detail.value.exception);
}
async function addNote() {
  if (!detail.value) return;
  try {
    const { value } = await ElMessageBox.prompt('请输入处理备注（不超过 500 字）', '添加备注', {
      // 后端 OpsExceptionNoteRequest @Size(max=500)：前端先拦，免填完才 400
      inputValidator: (v) => {
        const text = String(v || '').trim();
        if (!text) return '备注不能为空';
        return text.length <= 500 || '备注不能超过 500 字';
      }
    });
    await api.request(AdminEndpoints.exceptionNotes(detail.value.exception.exceptionId), 'POST', {
      note: value.trim()
    });
    ElMessage.success('备注已记录');
    await refreshDetail();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '添加备注失败'));
    }
  }
}
/** 转派异常（2026-12-21）：接收人从活跃异常处理人下拉选择（与转派动作同权限 ops:exception:handle）；
 *  不再走 rbacOperatorsPage，避免运营角色被 RBAC 权限 403 拦死。 */
const transferVisible = ref(false);
const transferSaving = ref(false);
const transferUserId = ref<number | null>(null);
const transferOperatorOptions = ref<Array<{ userId: number; name: string }>>([]);
async function transfer() {
  if (!detail.value) return;
  transferUserId.value = null;
  transferVisible.value = true;
  if (transferOperatorOptions.value.length) return;
  try {
    const list = await api.request<Array<{ userId: number; name: string }>>(
      AdminEndpoints.exceptionAssignees,
      'GET'
    );
    transferOperatorOptions.value = (list || []).map((op) => ({
      userId: op.userId,
      name: op.name
    }));
  } catch (e) {
    transferOperatorOptions.value = [];
    ElMessage.error(errorMessage(e, '处理人加载失败'));
  }
}
async function submitTransfer() {
  if (!detail.value) return;
  if (!transferUserId.value) {
    ElMessage.warning('请选择接收人');
    return;
  }
  transferSaving.value = true;
  try {
    await api.request(
      AdminEndpoints.exceptionTransfer(detail.value.exception.exceptionId),
      'POST',
      {
        assigneeUserId: transferUserId.value,
        reason: '运营工作台转派'
      }
    );
    ElMessage.success('已转派');
    transferVisible.value = false;
    await Promise.all([crud.load(), refreshDetail()]);
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '转派失败'));
    }
  } finally {
    transferSaving.value = false;
  }
}
async function cancelSession() {
  if (!detail.value) return;
  const item = detail.value.exception;
  try {
    const { value } = await ElMessageBox.prompt(
      `将终止会话 ${item.sessionId} 并释放设备 ${item.deviceId || '无'}，请填写原因`,
      '危险操作确认',
      {
        type: 'warning',
        confirmButtonText: '确认终止',
        cancelButtonText: '取消',
        inputValidator: (v) => !!String(v || '').trim() || '必须填写原因'
      }
    );
    await api.request(AdminEndpoints.exceptionCancelSession(item.exceptionId), 'POST', {
      reason: value,
      idempotencyKey: `ops-cancel-${item.exceptionId}`
    });
    ElMessage.success('会话已终止，设备占用已释放');
    await Promise.all([crud.load(), refreshDetail()]);
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '终止会话失败'));
    }
  }
}
function canRetry(item: OpsException) {
  return (
    !!item.sessionId &&
    ['RECOGNITION_UNAVAILABLE', 'RECOGNITION_FAILED', 'SETTLEMENT_FAILED'].includes(
      item.exceptionType
    )
  );
}
function canResolveWithRepair(item: OpsException) {
  return (
    item.exceptionType === 'DEVICE_FAULT' && !!item.deviceId && auth.hasPerm('ops:repair:edit')
  );
}
async function resolveWithRepairRow(row: OpsException): Promise<boolean> {
  try {
    const { value } = await ElMessageBox.prompt(
      `将为设备 ${row.deviceId} 创建维修工单并结案本异常。请填写处理说明。`,
      '建维修工单并结案',
      {
        inputValidator: (v) => !!String(v || '').trim() || '必须填写说明',
        confirmButtonText: '确认',
        type: 'warning'
      }
    );
    await api.request(AdminEndpoints.exceptionResolveWithRepair(row.exceptionId), 'POST', {
      resolution: String(value).trim()
    });
    ElMessage.success('已建维修工单并结案');
    await crud.load();
    return true;
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '结案失败'));
    }
    return false;
  }
}
async function resolveWithRepair() {
  if (!detail.value) return;
  repairResolving.value = true;
  try {
    const ok = await resolveWithRepairRow(detail.value.exception);
    if (ok) {
      resolveFeedback.value = '已创建维修工单并结案';
      await refreshDetail();
    }
  } finally {
    repairResolving.value = false;
  }
}
async function retryException() {
  if (!detail.value) return;
  const item = detail.value.exception;
  try {
    await ElMessageBox.confirm(
      '将重新处理该会话，系统仍会执行订单、库存和余额幂等校验。',
      '确认重试',
      {
        type: 'warning',
        confirmButtonText: '开始重试'
      }
    );
    await api.request(AdminEndpoints.exceptionRetry(item.exceptionId), 'POST', {
      reason: '运营人工触发重试',
      // Intentional new key per explicit retry click (not auto double-submit).
      idempotencyKey: `ops-retry-${item.exceptionId}-${crypto.randomUUID?.() ?? Date.now()}`
    });
    ElMessage.success('重试请求已执行');
    await Promise.all([crud.load(), refreshDetail()]);
  } catch (e: unknown) {
    if (!isUserDismiss(e)) {
      ElMessage.error(errorMessage(e, '重试失败'));
    }
  }
}
function canManualResolve(item: OpsException) {
  return (
    !!item.sessionId &&
    [
      'BALANCE_INSUFFICIENT',
      'RECOGNITION_UNAVAILABLE',
      'RECOGNITION_FAILED',
      'SETTLEMENT_FAILED'
    ].includes(item.exceptionType)
  );
}
function resolveExceptionVideoAck(): { videoReviewed?: boolean; noVideoAck?: boolean } | null {
  const required = exceptionVideoReviewRequired.value;
  if (required === null || !videoAckChecked.value) return null;
  return buildDisputeVideoAck({
    hasVideo: required === true,
    videoReviewed: videoAckChecked.value,
    noVideoAck: videoAckChecked.value
  });
}

function requireExceptionVideoAck(): { videoReviewed?: boolean; noVideoAck?: boolean } | null {
  const ack = resolveExceptionVideoAck();
  if (ack) return ack;
  ElMessage.warning(
    exceptionVideoReviewRequired.value === null
      ? '无法确认本单的录像核验要求，请刷新详情后再试'
      : exceptionVideoReviewRequired.value === true
        ? '请先观看录像并勾选「已对照录像核对」'
        : '该会话无可用录像，请先勾选「无录像 / 无法播放，仍结案」'
  );
  return null;
}

async function submitManualResolve() {
  if (!detail.value) return;
  const lines = manualConfirmItems.value;
  if (!lines.length) {
    ElMessage.warning('请至少选择一个商品');
    return;
  }
  if (!manualReason.value.trim()) {
    ElMessage.warning('必须填写处理原因');
    return;
  }
  const videoAck = requireExceptionVideoAck();
  if (!videoAck) return;
  try {
    await ElMessageBox.confirm(
      '确认按当前商品清单结算？系统将自动计算补扣或退差金额。',
      '资金操作二次确认',
      {
        type: 'warning',
        confirmButtonText: '确认结算'
      }
    );
  } catch (e: unknown) {
    if (isUserDismiss(e)) return;
    ElMessage.error(errorMessage(e, '确认失败'));
    return;
  }
  manualSubmitting.value = true;
  try {
    await api.request(
      AdminEndpoints.exceptionManualResolve(detail.value.exception.exceptionId),
      'POST',
      {
        resolutionType: 'CONFIRM',
        items: lines,
        reason: manualReason.value.trim(),
        idempotencyKey: `ops-manual-${detail.value.exception.exceptionId}-${Date.now()}`,
        ...videoAck
      }
    );
    resolveFeedback.value = '人工商品清单已结算并结案';
    ElMessage.success(resolveFeedback.value);
    await Promise.all([crud.load(), refreshDetail()]);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '人工结算失败');
  } finally {
    manualSubmitting.value = false;
  }
}
async function waiveOrder() {
  if (!detail.value) return;
  const item = detail.value.exception;
  const videoAck = requireExceptionVideoAck();
  if (!videoAck) return;
  let reason = '';
  try {
    const { value } = await ElMessageBox.prompt(
      '该操作会取消本次消费并退回已经扣除的余额，请填写免单原因。',
      '免单与全额退款',
      {
        type: 'warning',
        confirmButtonText: '确认免单',
        inputValidator: (v) => !!String(v || '').trim() || '必须填写免单原因'
      }
    );
    reason = value;
  } catch (e: unknown) {
    if (isUserDismiss(e)) return;
    ElMessage.error(errorMessage(e, '确认失败'));
    return;
  }
  manualSubmitting.value = true;
  try {
    await api.request(AdminEndpoints.exceptionManualResolve(item.exceptionId), 'POST', {
      resolutionType: 'WAIVE',
      items: [],
      reason,
      idempotencyKey: `ops-waive-${item.exceptionId}`,
      ...videoAck
    });
    resolveFeedback.value = '免单处理完成';
    ElMessage.success(resolveFeedback.value);
    await Promise.all([crud.load(), refreshDetail()]);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '免单失败');
  } finally {
    manualSubmitting.value = false;
  }
}

function applyRouteQuery() {
  let changed = false;
  const qStatus = typeof route.query.status === 'string' ? route.query.status : '';
  const rawSeverity = typeof route.query.severity === 'string' ? route.query.severity : '';
  const qSeverity = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'].includes(rawSeverity.toUpperCase())
    ? rawSeverity.toUpperCase()
    : '';
  const qType = typeof route.query.type === 'string' ? route.query.type : '';
  const qOverdue = route.query.overdue === '1' || route.query.overdue === 'true';
  const qArchived = route.query.archived === '1' || route.query.archived === 'true';
  // 定位键：争议/订单/会话等跳入时带 keyword 或 sessionId/deviceId/orderId/exceptionId，
  // 统一落到关键词筛选；未显式给 status 时看全部状态，避免目标异常已处理被 OPEN 页签藏掉。
  const qKeyword =
    [
      route.query.keyword,
      route.query.sessionId,
      route.query.deviceId,
      route.query.orderId,
      route.query.exceptionId
    ]
      .find((v): v is string => typeof v === 'string' && v.trim() !== '')
      ?.trim() ?? '';
  // 缺省 OPEN（侧栏首进）；显式 status=ALL 表示全部（勿把缺省当成 ALL）。
  // 非法 status 回落 OPEN，避免无页签选中 + 服务端空列表的死页面。
  const rawStatus = qArchived
    ? 'ARCHIVED'
    : String(qStatus || (qKeyword ? 'ALL' : 'OPEN')).toUpperCase();
  const nextStatus = [
    'OPEN',
    'PROCESSING',
    'RESOLVED',
    'CLOSED',
    'ARCHIVED',
    'UNRESOLVED',
    'ALL'
  ].includes(rawStatus)
    ? rawStatus
    : 'OPEN';
  if (nextStatus !== status.value) {
    status.value = nextStatus;
    changed = true;
  }
  if (qSeverity !== severity.value) {
    severity.value = qSeverity;
    changed = true;
  }
  if (qType !== exceptionType.value) {
    exceptionType.value = qType;
    changed = true;
  }
  const nextOverdue = qOverdue && overdueApplicable.value;
  if (nextOverdue !== overdueOnly.value) {
    overdueOnly.value = nextOverdue;
    changed = true;
  }
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () =>
    [
      route.query.status,
      route.query.severity,
      route.query.type,
      route.query.overdue,
      route.query.archived,
      route.query.keyword,
      route.query.sessionId,
      route.query.deviceId,
      route.query.orderId,
      route.query.exceptionId
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

onActivated(async () => {
  drawer.value = false;
  detail.value = null;
  resolveFeedback.value = '';
  await reloadFromRouteQuery();
});
onDeactivated(() => {
  drawer.value = false;
  detail.value = null;
  resolveFeedback.value = '';
  clearInlineVideo();
});
onMounted(async () => {
  // 首查前先把路由查询参数落到筛选状态（crud 已配 autoLoad:false），这里显式首查
  applyRouteQuery();
  syncRouteQuery();
  await crud.load();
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
.muted {
  color: var(--el-text-color-secondary);
}
.status-tabs {
  margin: 0 0 10px;
}
.sla-banner {
  margin-bottom: 10px;
}
.sla-cell {
  display: grid;
  gap: 2px;
  line-height: 1.35;
  justify-items: center;
  text-align: center;
}
.sla-meta {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-xs);
  text-align: center;
}
.sla-meta.danger {
  color: var(--el-color-danger);
}
.resolve-feedback {
  margin-bottom: var(--space-3);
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
.workbench-meta {
  min-width: 0;
}
.items-title {
  font-size: var(--admin-font-size-table);
  font-weight: 600;
  margin: 0 0 var(--space-2);
  color: var(--layout-text);
}
.video-loading {
  padding: 28px 0;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}
.suggest-alert {
  margin: var(--space-2) 0 10px;
}
.adjust-block {
  padding: var(--space-3);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: color-mix(in srgb, var(--el-fill-color-blank) 70%, transparent);
}
.manual-reason {
  margin-top: var(--space-2);
}
.manual-video-ack {
  display: flex;
  align-items: center;
  gap: var(--space-1);
  margin-top: var(--space-2);
}
.video-ack-unknown {
  color: var(--el-color-warning);
  font-size: var(--admin-font-size-xs);
}
.review-video-wrap {
  margin-top: var(--space-1);
  border-radius: 6px;
  overflow: hidden;
  background: #0f172a;
}
.review-video {
  display: block;
  width: 100%;
  max-height: 280px;
  background: #0f172a;
}
.section-title {
  margin: var(--space-1) 0 var(--space-2);
  font-size: var(--admin-font-size-menu);
  color: var(--layout-text);
}
.action-detail {
  color: var(--layout-muted);
  margin-top: 5px;
  white-space: pre-wrap;
}
.manual-lines {
  display: grid;
  gap: var(--space-2);
  margin: var(--space-2) 0;
}
.workbench-settle-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: 10px;
}
@media (max-width: 900px) {
  .workbench-grid {
    grid-template-columns: 1fr;
  }
}
:deep(.el-table .is-overdue > td.el-table__cell) {
  /* 必须用不透明底，否则 fixed 操作列会透视出左侧滚动内容 */
  background: color-mix(
    in srgb,
    var(--el-color-danger) 6%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
:deep(.el-table .is-due-soon > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-warning) 7%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
</style>
