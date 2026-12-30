<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >订单管理<HelpTip
                content="支付 / 退款状态分列；未支付订单支持账龄追缴；可按订单或按商品行导出。未勾选=服务端按当前筛选导出（表头为字段名），勾选行=前端导出（中文表头）。"
                aria-label="订单管理与导出口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:order:refund']"
            type="danger"
            plain
            data-testid="order-batch-refund-open"
            @click="openBatchRefund"
            >批量退款</el-button
          >
          <!-- 服务端导出是 export+list 双码 AND，按钮须 .all 对齐，只持 export 点了必 403 -->
          <el-dropdown
            v-hasPermi.all="['ops:order:export', 'ops:order:list']"
            trigger="click"
            @command="onExportMode"
          >
            <el-button>{{ crud.exportButtonLabel }}<span class="export-caret"> ▾</span></el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="orders">按订单导出</el-dropdown-item>
                <el-dropdown-item command="lines">按商品导出</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </template>

    <el-tabs v-model="statusTab" class="status-tabs" @tab-change="onStatusTab">
      <el-tab-pane label="全部" name="ALL" />
      <el-tab-pane :label="dictLabel('order_status', 'PENDING')" name="PENDING" />
      <el-tab-pane :label="dictLabel('order_status', 'PAID')" name="PAID" />
      <!-- 后端 status 是精确单值筛选：缺 COMPLETED/PARTIAL_REFUNDED/FAILED 三个 Tab 时，
           这三类单只能在「全部」里靠翻页找，已支付/已退款 Tab 看着像全集其实漏单 -->
      <el-tab-pane :label="dictLabel('order_status', 'COMPLETED')" name="COMPLETED" />
      <el-tab-pane :label="dictLabel('order_status', 'DISPUTED')" name="DISPUTED" />
      <el-tab-pane :label="dictLabel('order_status', 'PARTIAL_REFUNDED')" name="PARTIAL_REFUNDED" />
      <el-tab-pane :label="dictLabel('order_status', 'REFUNDED')" name="REFUNDED" />
      <el-tab-pane :label="dictLabel('order_status', 'CANCELLED')" name="CANCELLED" />
      <el-tab-pane :label="dictLabel('order_status', 'FAILED')" name="FAILED" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          data-testid="order-keyword"
          placeholder="订单号 / 设备 / 会话 / 用户ID / 流水…"
          maxlength="128"
          @keyup.enter="search"
        />
      </el-form-item>
      <el-form-item label="渠道" class="filter-item-sm">
        <el-select v-model="payChannel" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('pay_channel')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="时间" class="filter-item-range">
        <el-date-picker
          v-model="createdRange"
          type="datetimerange"
          value-format="x"
          :default-time="DEFAULT_DATETIME_RANGE_TIME"
          start-placeholder="起"
          end-placeholder="止"
          @change="search"
        />
      </el-form-item>
      <el-form-item v-if="statusTab === 'PENDING'">
        <el-checkbox v-model="overdueOnly" @change="onOverdueToggle"
          >仅超时未付（≥30 分钟）</el-checkbox
        >
      </el-form-item>
      <el-form-item>
        <el-checkbox
          v-model="hideZeroOrders"
          data-testid="order-hide-zero"
          @change="onHideZeroToggle"
        >
          隐藏零元单
          <HelpTip
            content="多为开门未取货结案（金额为 0），开启后列表与导出均不展示；已退款 Tab 仍显示有退款额的单"
            aria-label="隐藏零元单说明"
          />
        </el-checkbox>
      </el-form-item>
      <!-- 🔴 动作组必须是筛选行的**最后一项**：main.css 用 `margin-left:auto` 把「只含按钮」的项
           推到行尾，让它与表格工具行的动作按钮共处一条竖线。本页原先把两个勾选项写在按钮之后，
           于是 auto 外边距把它们一起推到右边、按钮反而离行尾 126px（实测 1080 宽下 912.8 vs 1039）。 -->
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="statusTab === 'PENDING' && overdueOnly"
      type="warning"
      :closable="false"
      show-icon
      class="chase-banner"
      :title="
        crud.hydrated
          ? `本页 ${crud.displayItems.length} 条超时未付（账龄 ≥ 30 分钟，按创建时间新→旧）`
          : `超时未付 ${UI_COPY.loading}`
      "
    />

    <div class="table-scroll" data-testid="order-table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="orderId"
          manage-table="cabinet_order"
          selectable
          :actions="rowActions"
          :action-width="180"
          actions-testid="order"
          :empty-text="orderEmptyText"
          :row-class-name="orderRowClass"
          @action="onAction"
        >
          <el-table-column
            prop="orderId"
            label="订单号"
            min-width="140"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <button type="button" class="link-cell" @click="openDetail(row)">
                <span class="cell-id">{{ displayBizNo(row.orderId) }}</span>
              </button>
            </template>
          </el-table-column>
          <el-table-column label="流水号" min-width="110" class-name="col-text">
            <template #default="{ row }">
              <span class="mono">{{
                displayBizNo(
                  row.payTradeNo || row.paymentOperationId,
                  row.payChannel === 'BALANCE' ? '余额抵扣' : '无'
                )
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="商品"
            min-width="140"
            class-name="col-goods col-text"
            label-class-name="col-goods col-text"
          >
            <template #default="{ row }">
              <div
                v-for="(disp, idx) in [goodsDisplay(row)]"
                :key="`${row.orderId}-${idx}`"
                class="goods-cell"
              >
                <!-- coverImageUrl 后端列表一直下发（第一条有图商品行），此前商品列只显文字 -->
                <img
                  v-if="row.coverImageUrl"
                  :src="row.coverImageUrl"
                  alt=""
                  class="goods-thumb"
                  loading="lazy"
                  referrerpolicy="no-referrer"
                />
                <div v-else class="goods-thumb goods-thumb--empty">无图</div>
                <template v-if="disp.lines.length">
                  <div v-for="(g, i) in disp.lines" :key="`${row.orderId}-${i}`" class="goods-line">
                    <span class="goods-name">{{ g.title }}</span>
                    <span v-if="g.qty" class="goods-qty">×{{ g.qty }}</span>
                  </div>
                  <!-- 后端摘要后缀「等N件商品」的 N 是订单行总数（不是多出的种数），
                       此前转述成「等 N 种」会把 3 行单说成预览外还有 3 种 -->
                  <div v-if="disp.extraKinds != null" class="goods-meta">
                    共 {{ disp.extraKinds }} 行 · 共 {{ disp.total }} 件商品
                  </div>
                  <div v-else-if="disp.total > 1 || disp.lines.length > 1" class="goods-meta">
                    共 {{ disp.total }} 件商品
                  </div>
                </template>
                <span v-else class="muted">暂无</span>
              </div>
            </template>
          </el-table-column>
          <!-- SKU 列：与「商品」列同序对齐的 skuId（lineSkuIds 由后端从同一 lines 生成）。
               🔴 行容器必须用 .goods-cell（grid 逐行堆叠），子项不能带 .goods-line——
               那是 inline-flex，多 SKU 会横向连排成 "100015100014"。 -->
          <el-table-column label="SKU" min-width="110" class-name="col-text">
            <template #default="{ row }">
              <div v-if="row.lineSkuIds" class="goods-cell">
                <div
                  v-for="(sid, i) in String(row.lineSkuIds).split('、')"
                  :key="`${row.orderId}-sku-${i}`"
                  class="mono"
                >
                  {{ sid }}
                </div>
              </div>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <!-- 无「货道」列：开门柜（将邑 BOUND）订单行走识别结算，商品行没有 slot。 -->
          <el-table-column
            label="金额"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <div class="amount-cell">
                <span>{{ money(row.totalAmountCents) }}</span>
                <small
                  v-if="originalDisplayCents(row) > Number(row.totalAmountCents || 0)"
                  class="muted"
                  >原 {{ money(originalDisplayCents(row)) }}</small
                >
                <small v-if="Number(row.refundedCents || 0) > 0" class="muted refund-amt"
                  >已退 {{ money(row.refundedCents) }}</small
                >
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="优惠"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <template v-if="orderDiscountCents(row) > 0">
                <span class="discount">{{ negMoney(orderDiscountCents(row)) }}</span>
                <small v-if="Number(row.memberDiscountCents || 0) > 0" class="muted">含会员</small>
              </template>
              <span v-else class="muted">暂无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="会话"
            min-width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <button
                v-if="row.sessionId"
                type="button"
                class="link-cell mono"
                @click="goSessions(row.deviceId, row.sessionId)"
              >
                {{ displayBizNo(row.sessionId, '无') }}
              </button>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="用户"
            min-width="130"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <div>{{ enrichedUserDisplay(row).primary }}</div>
              <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                {{ enrichedUserDisplay(row).secondary }}
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="设备"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <button
                v-if="row.deviceId"
                type="button"
                class="link-cell"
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
          <el-table-column
            label="商户"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <div>
                {{
                  enrichedNameDisplay(row.merchantDisplayName, row.merchantName, row.merchantId)
                    .primary
                }}
              </div>
              <div
                v-if="
                  enrichedNameDisplay(row.merchantDisplayName, row.merchantName, row.merchantId)
                    .secondary
                "
                class="muted"
              >
                {{
                  enrichedNameDisplay(row.merchantDisplayName, row.merchantName, row.merchantId)
                    .secondary
                }}
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="订单状态"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="orderStatusType(row.status)">
                {{ displayLabel('order_status', row.status, '未知状态') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="支付状态"
            width="84"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="paymentStatusType(row.status)" effect="plain">
                {{ paymentStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="退款状态"
            width="84"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="refundTagType(row.status)" effect="plain">
                {{ refundColumnLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="支付渠道"
            width="84"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">
                {{ displayLabel('pay_channel', row.payChannel, '未知渠道') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="分账"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="row.splitStatus"
                size="small"
                effect="plain"
                :type="splitStatusTagType(row.splitStatus)"
              >
                {{ displayLabel('split_status', row.splitStatus, '未知') }}
              </el-tag>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            label="扣库存"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="row.inventoryDeducted ? 'success' : 'info'"
                effect="plain"
              >
                {{ row.inventoryDeducted ? '已扣' : '未扣' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="退款策略"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ refundPolicyLabel(row.refundPolicy) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="退款时间"
            width="140"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <span v-if="row.refundedAt" class="cell-datetime">{{
                formatDateTime(row.refundedAt)
              }}</span>
              <span
                v-else-if="row.status === 'REFUNDED' || row.status === 'PARTIAL_REFUNDED'"
                class="muted"
                >暂无</span
              >
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            v-if="statusTab === 'PENDING'"
            label="账龄"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span :class="{ 'is-overdue-age': isUnpaidOverdue(row) }">{{
                formatOrderAge(row.createdAt)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="创建时间"
            width="140"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
          <template #empty-extra>
            <el-button v-if="hiddenZeroCount > 0" link type="primary" @click="showHiddenZeroOrders">
              显示这些订单
            </el-button>
          </template>
        </CrudTable>
      </div>
    </div>

    <ResizableDrawer
      v-model="detailOpen"
      title="订单详情"
      storage-key="admin.drawer.orders.detail"
      :default-width="480"
      :min-width="420"
      destroy-on-close
    >
      <div v-loading="detailLoading">
        <template v-if="detail">
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="订单号">
              <span class="cell-id">{{ displayBizNo(detail.orderId) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="用户">
              {{ enrichedUserDisplay(detail).primary }}
              <span v-if="enrichedUserDisplay(detail).secondary" class="muted">
                （{{ enrichedUserDisplay(detail).secondary }}）
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="流水号">
              <span class="mono">{{
                displayBizNo(
                  detail.payTradeNo || detail.paymentOperationId,
                  detail.payChannel === 'BALANCE' ? '余额抵扣' : '无'
                )
              }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="会话">
              <button
                v-if="detail.sessionId"
                type="button"
                class="link-cell mono"
                @click="goSessions(detail.deviceId, detail.sessionId)"
              >
                {{ displayBizNo(detail.sessionId, '无') }}
              </button>
              <span v-else class="muted">暂无</span>
            </el-descriptions-item>
            <el-descriptions-item label="设备">
              <button
                v-if="detail.deviceId"
                type="button"
                class="link-cell"
                @click="goDevice(detail.deviceId)"
              >
                {{
                  enrichedNameDisplay(detail.deviceDisplayName, detail.deviceName, detail.deviceId)
                    .primary
                }}
                <span
                  v-if="
                    enrichedNameDisplay(
                      detail.deviceDisplayName,
                      detail.deviceName,
                      detail.deviceId
                    ).secondary
                  "
                  class="muted"
                >
                  （{{
                    enrichedNameDisplay(
                      detail.deviceDisplayName,
                      detail.deviceName,
                      detail.deviceId
                    ).secondary
                  }}）
                </span>
              </button>
              <span v-else class="muted">暂无</span>
            </el-descriptions-item>
            <el-descriptions-item
              v-if="detail.merchantDisplayName || detail.merchantName || detail.merchantId"
              label="商户"
            >
              {{
                enrichedNameDisplay(
                  detail.merchantDisplayName,
                  detail.merchantName,
                  detail.merchantId
                ).primary
              }}
              <span
                v-if="
                  enrichedNameDisplay(
                    detail.merchantDisplayName,
                    detail.merchantName,
                    detail.merchantId
                  ).secondary
                "
                class="muted"
              >
                （{{
                  enrichedNameDisplay(
                    detail.merchantDisplayName,
                    detail.merchantName,
                    detail.merchantId
                  ).secondary
                }}）
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="状态">
              {{ displayLabel('order_status', detail.status, '未知状态') }}
            </el-descriptions-item>
            <el-descriptions-item label="金额">{{
              money(detail.totalAmountCents)
            }}</el-descriptions-item>
            <el-descriptions-item v-if="Number(detail.refundedCents || 0) > 0" label="已退金额">{{
              money(detail.refundedCents)
            }}</el-descriptions-item>
            <el-descriptions-item v-if="originalDisplayCents(detail) > 0" label="原价">{{
              money(originalDisplayCents(detail))
            }}</el-descriptions-item>
            <el-descriptions-item
              v-if="Number(detail.couponDiscountCents || 0) > 0"
              label="券优惠"
              >{{ negMoney(detail.couponDiscountCents) }}</el-descriptions-item
            >
            <el-descriptions-item
              v-if="Number(detail.memberDiscountCents || 0) > 0"
              label="会员优惠"
              >{{ negMoney(detail.memberDiscountCents) }}</el-descriptions-item
            >
            <!-- MA-127：列表的优惠列一直含活动，明细却只列券/会员 ⇒ 同一单列表与明细对不平 -->
            <el-descriptions-item
              v-if="Number(detail.activityDiscountCents || 0) > 0"
              label="活动优惠"
              >{{ negMoney(detail.activityDiscountCents) }}</el-descriptions-item
            >
            <el-descriptions-item v-if="selectedOrderAmountDiffNote" label="差额说明">
              <span class="amount-diff">{{ selectedOrderAmountDiffNote }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="支付渠道">
              {{ displayLabel('pay_channel', detail.payChannel, '未知渠道') }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.paidAt" label="支付时间">{{
              formatDateTime(detail.paidAt)
            }}</el-descriptions-item>
            <el-descriptions-item label="分账状态">
              <el-tag
                v-if="detail.splitStatus"
                size="small"
                effect="plain"
                :type="splitStatusTagType(detail.splitStatus)"
              >
                {{ displayLabel('split_status', detail.splitStatus, '未知') }}
              </el-tag>
              <span v-else class="muted">无</span>
            </el-descriptions-item>
            <el-descriptions-item label="退款策略">{{
              refundPolicyLabel(detail.refundPolicy)
            }}</el-descriptions-item>
            <el-descriptions-item label="扣库存">{{
              detail.inventoryDeducted ? '已扣' : '未扣'
            }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{
              formatDateTime(detail.createdAt)
            }}</el-descriptions-item>
            <el-descriptions-item
              v-if="
                detail.refundedAt ||
                detail.status === 'REFUNDED' ||
                detail.status === 'PARTIAL_REFUNDED'
              "
              label="退款时间"
              >{{
                detail.refundedAt ? formatDateTime(detail.refundedAt) : '暂无'
              }}</el-descriptions-item
            >
          </el-descriptions>

          <div class="drawer-actions">
            <!-- 「播放会话录像」已下线：它走旧边缘链路 /ops/sessions/{id}/video，后端
                 OpsSessionOrderQueryService.streamSessionVideo 只读 shopping_session.video_uri
                 且无将邑回退（为空直接 404「该会话没有关联视频」）；将邑柜机从不写这一列 ⇒
                 对现网全部柜机恒为死入口。取货视频复核统一走右侧「柜机取货视频」（CB-029，
                 按 sessionId 直查将邑台账 jiangyi_order_video 并签发短时效播放地址）。 -->
            <el-button
              v-if="detail.sessionId && auth.hasPerm('ops:device:video')"
              type="warning"
              plain
              @click="openCabinetVideo(detail)"
              >柜机取货视频</el-button
            >
            <el-button
              v-if="detail.status === 'PENDING' && auth.hasPerm('ops:order:remind')"
              type="warning"
              :loading="pendingActionId === detail.orderId"
              @click="remindOrder(detail)"
              >催付</el-button
            >
            <el-button
              v-if="
                detail.status === 'PENDING' &&
                (auth.hasPerm('ops:order:remind') ||
                  auth.hasPerm('ops:order:cancel') ||
                  auth.hasPerm('ops:order:refund'))
              "
              type="success"
              plain
              :loading="pendingActionId === detail.orderId"
              @click="collectUnpaid(detail)"
              >补扣收款</el-button
            >
            <el-button
              v-if="detail.status === 'PENDING' && auth.hasPerm('ops:order:cancel')"
              type="danger"
              plain
              :loading="pendingActionId === detail.orderId"
              @click="cancelUnpaid(detail)"
              >关单</el-button
            >
            <el-button
              v-if="canRefund(detail.status) && auth.hasPerm('ops:order:refund')"
              type="danger"
              :loading="refundingId === detail.orderId"
              @click="refundOrder(detail)"
              >全额退款</el-button
            >
            <el-button
              v-if="canRefund(detail.status) && auth.hasPerm('ops:order:refund')"
              type="warning"
              plain
              :loading="refundingId === detail.orderId"
              @click="openPartialRefund(detail)"
              >按行退款</el-button
            >
          </div>

          <h4 class="section-title">商品行</h4>
          <el-table :data="detail.lines || detail.items || []" size="small" border empty-text=" ">
            <template #empty>
              <el-empty v-if="!detailLoading" description="无商品行" :image-size="48" />
            </template>
            <el-table-column prop="skuName" label="商品" min-width="120" class-name="col-text" />
            <el-table-column
              prop="skuId"
              label="SKU"
              min-width="100"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            />
            <el-table-column
              prop="batchNo"
              label="批次"
              width="100"
              class-name="col-text"
              label-class-name="col-text"
            >
              <template #default="{ row }">{{ row.batchNo || '暂无' }}</template>
            </el-table-column>
            <el-table-column
              prop="quantity"
              label="数量"
              width="80"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }"
                >{{ row.quantity }}{{ row.unit ? ` ${row.unit}` : '' }}</template
              >
            </el-table-column>
            <el-table-column
              label="单价"
              width="100"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }"
                >{{
                  row.unitPriceCents != null
                    ? `${money(row.unitPriceCents)}${row.unit ? `/${row.unit}` : ''}`
                    : '暂无'
                }}
              </template>
            </el-table-column>
            <el-table-column
              label="小计"
              width="90"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">
                {{
                  (row.lineAmountCents ?? row.amountCents) != null
                    ? money(row.lineAmountCents ?? row.amountCents)
                    : '暂无'
                }}
              </template>
            </el-table-column>
          </el-table>

          <h4 class="section-title">时间线</h4>
          <el-timeline class="order-timeline">
            <el-timeline-item :timestamp="formatDateTime(detail.createdAt)" type="primary"
              >下单</el-timeline-item
            >
            <!-- paidAt 缺失显暂无：此前拿 updatedAt/createdAt 冒充扣款完成时刻，
                 运营对账时会把下单时刻读成到账时刻 -->
            <el-timeline-item
              v-if="
                detail.paidAt ||
                detail.status === 'PAID' ||
                detail.status === 'COMPLETED' ||
                detail.status === 'PARTIAL_REFUNDED' ||
                detail.status === 'REFUNDED'
              "
              :timestamp="detail.paidAt ? formatDateTime(detail.paidAt) : '暂无'"
              type="success"
              >扣款完成</el-timeline-item
            >
            <el-timeline-item
              v-if="detail.status === 'REFUNDED' || detail.status === 'PARTIAL_REFUNDED'"
              :timestamp="detail.refundedAt ? formatDateTime(detail.refundedAt) : '暂无'"
              type="warning"
              >{{ dictLabel('order_status', detail.status) }}</el-timeline-item
            >
            <el-timeline-item
              v-if="detail.sessionId"
              :timestamp="formatDateTime(detail.createdAt)"
              type="info"
              >关联会话 {{ displayBizNo(detail.sessionId, '无') }}</el-timeline-item
            >
          </el-timeline>
        </template>
      </div>
    </ResizableDrawer>

    <el-dialog
      v-model="refundOpen"
      title="单笔退款"
      class="dialog-wide"
      destroy-on-close
      append-to-body
    >
      <el-form label-width="96px">
        <el-form-item label="退款金额">
          <span
            >{{
              money(refundTarget ? refundableCents(refundTarget) : null)
            }}（原路退回，退款后不可撤销）</span
          >
        </el-form-item>
        <el-form-item label="责任方">
          <el-select v-model="refundForm.responsibilityParty">
            <el-option
              v-for="o in REFUND_RESPONSIBILITY_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <span class="muted">平台/识别厂商责任不冲商户钱包，进平台成本台账</span>
        </el-form-item>
        <el-form-item label="原因代码">
          <el-select v-model="refundForm.reasonCode">
            <el-option
              v-for="o in REFUND_REASON_CODE_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="库存处理">
          <el-switch
            :model-value="
              refundReasonMappedRestore(refundForm.reasonCode) ?? refundForm.restoreInventory
            "
            :disabled="refundReasonMappedRestore(refundForm.reasonCode) !== null"
            inline-prompt
            active-text="退款并回库"
            inactive-text="仅退款不回库"
            @update:model-value="refundForm.restoreInventory = Boolean($event)"
          />
          <span v-if="refundReasonMappedRestore(refundForm.reasonCode) !== null" class="muted">
            回库结论由原因代码决定（含破损/过期强制不回库），不可改
          </span>
        </el-form-item>
        <el-form-item label="退款原因">
          <el-input
            v-model="refundForm.reason"
            type="textarea"
            :rows="2"
            maxlength="256"
            show-word-limit
            placeholder="退款原因（至少4字）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="refundOpen = false">取消</el-button>
        <el-button type="danger" :loading="!!refundingId" @click="submitRefundOrder">
          确认退款
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="partialOpen"
      title="按行部分退款"
      class="dialog-wide"
      destroy-on-close
      append-to-body
    >
      <div class="partial-hint">
        <span>退款范围</span>
        <HelpTip
          content="指定要退的 SKU 数量；可按行选择是否回库（退货退款 / 仅退款不回库）。"
          aria-label="按行退款说明"
        />
      </div>
      <el-input
        v-model="partialReason"
        type="textarea"
        :rows="2"
        maxlength="256"
        show-word-limit
        placeholder="退款原因（至少4字）"
        class="partial-reason"
      />
      <el-form label-width="96px" class="partial-refund-form">
        <el-form-item label="责任方">
          <el-select v-model="partialResponsibilityParty">
            <el-option
              v-for="o in REFUND_RESPONSIBILITY_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <span class="muted">平台/识别厂商责任不冲商户钱包</span>
        </el-form-item>
        <el-form-item label="原因代码">
          <el-select v-model="partialReasonCode">
            <el-option
              v-for="o in REFUND_REASON_CODE_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <span v-if="refundReasonMappedRestore(partialReasonCode) !== null" class="muted">
            回库结论由原因代码决定（含破损/过期强制不回库），行回库开关不可改
          </span>
        </el-form-item>
      </el-form>
      <el-table :data="partialRows" size="small" border empty-text="无商品行">
        <el-table-column prop="skuName" label="商品" min-width="120" />
        <el-table-column prop="skuId" label="SKU" width="120" />
        <el-table-column
          prop="maxQty"
          label="可退"
          width="64"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          label="退款数量"
          width="110"
          align="center"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">
            <el-input-number v-model="row.qty" :min="0" :max="row.maxQty" size="small" />
          </template>
        </el-table-column>
        <el-table-column
          label="回库"
          width="88"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <el-switch
              :model-value="refundReasonMappedRestore(partialReasonCode) ?? row.restore"
              :disabled="refundReasonMappedRestore(partialReasonCode) !== null"
              inline-prompt
              active-text="回"
              inactive-text="否"
              @update:model-value="row.restore = Boolean($event)"
            />
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <!-- §12 #87：选完件数先把金额摆出来，别让运营在最后一步的确认框里才第一次看到钱 -->
        <div class="partial-estimate">
          预估退款 {{ money(partialEstimatedCents) }}（按单价×件数，实际以服务端按优惠分摊结算）
        </div>
        <el-button @click="partialOpen = false">取消</el-button>
        <el-button type="danger" :loading="!!refundingId" @click="submitPartialRefund"
          >确认按行退款</el-button
        >
      </template>
    </el-dialog>

    <!-- 批量退款（V611）：后端契约是按柜 + 时段筛选已付订单全额退剩余可退额，
         不是勾选订单逐单挑；预览清单即本批范围，改任一条件须重新预览。 -->
    <el-dialog
      v-model="batchRefundOpen"
      title="批量退款（按柜 + 时段）"
      class="dialog-wide"
      destroy-on-close
      append-to-body
    >
      <InlineNotice
        type="warning"
        :closable="false"
        show-icon
        class="batch-refund-alert"
        title="按设备 + 时间窗命中已付订单，逐单全额退剩余可退额；不能勾选挑单。先预览核对单数与总金额，再建批；若已启用审批流，建批后待审批通过才能执行。"
      />
      <el-form label-width="96px" class="batch-refund-form" :disabled="!!batchResult?.batchId">
        <el-form-item label="设备 ID" required>
          <el-input
            v-model="batchForm.deviceId"
            clearable
            placeholder="柜机 deviceId（勾选同柜订单或带 deviceId 进入时自动预填）"
            @input="invalidateBatchPreview"
          />
        </el-form-item>
        <el-form-item label="时间窗" required>
          <el-date-picker
            v-model="batchForm.range"
            type="datetimerange"
            value-format="x"
            :default-time="DEFAULT_DATETIME_RANGE_TIME"
            start-placeholder="起（含）"
            end-placeholder="止（不含）"
            @change="invalidateBatchPreview"
          />
        </el-form-item>
        <el-form-item label="退款原因" required>
          <el-input
            v-model="batchForm.reason"
            type="textarea"
            :rows="2"
            maxlength="256"
            show-word-limit
            placeholder="退款原因（至少4字）"
            @input="invalidateBatchPreview"
          />
        </el-form-item>
        <el-form-item label="库存处理">
          <el-select
            :model-value="
              refundReasonMappedRestore(batchForm.reasonCode) === null
                ? batchForm.restoreInventory
                : String(refundReasonMappedRestore(batchForm.reasonCode))
            "
            :disabled="refundReasonMappedRestore(batchForm.reasonCode) !== null"
            @change="
              (v: string) => {
                batchForm.restoreInventory = v;
                invalidateBatchPreview();
              }
            "
          >
            <el-option label="按单笔策略自动推断" value="auto" />
            <el-option label="退款并回库" value="true" />
            <el-option label="仅退款不回库" value="false" />
          </el-select>
        </el-form-item>
        <el-form-item label="责任方">
          <el-select v-model="batchForm.responsibilityParty" @change="invalidateBatchPreview">
            <el-option label="商户（默认）" value="MERCHANT" />
            <el-option label="平台" value="PLATFORM" />
            <el-option label="识别厂商" value="VENDOR" />
            <el-option label="消费者" value="CONSUMER" />
          </el-select>
        </el-form-item>
        <el-form-item label="原因代码">
          <el-select v-model="batchForm.reasonCode" @change="invalidateBatchPreview">
            <el-option
              v-for="o in REFUND_REASON_CODE_OPTIONS"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <span v-if="refundReasonMappedRestore(batchForm.reasonCode) !== null" class="muted">
            回库结论由原因代码决定（含破损/过期强制不回库），库存处理不可改
          </span>
        </el-form-item>
      </el-form>
      <div v-if="batchResult" class="batch-refund-result">
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="批次状态">
            <el-tag size="small" :type="batchStatusTagType(batchResult.status)">
              {{ batchStatusLabel(batchResult.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="命中订单">
            <!-- 预览只多取上限+1 行探超限：超单数上限时 totalOrders 是截断值不是真总数 -->
            <template
              v-if="
                !batchResult.batchId &&
                batchResult.maxOrders != null &&
                Number(batchResult.totalOrders || 0) > batchResult.maxOrders
              "
            >
              超过 {{ batchResult.maxOrders }} 单（预览已截断，总金额为截断口径）
            </template>
            <template v-else>{{ batchResult.totalOrders }} 单</template>
          </el-descriptions-item>
          <el-descriptions-item label="总金额">{{
            money(batchResult.totalAmountCents)
          }}</el-descriptions-item>
          <el-descriptions-item v-if="batchResult.batchId" label="批次号">
            {{ batchResult.batchId }}
          </el-descriptions-item>
          <el-descriptions-item v-if="batchResult.batchId" label="已退金额">
            {{ money(batchResult.refundedCents) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="batchResult.batchId" label="成功 / 失败">
            {{ batchResult.successCount }} / {{ batchResult.failureCount }}
          </el-descriptions-item>
        </el-descriptions>
        <InlineNotice
          v-if="batchResult.exceedsCap"
          type="error"
          :closable="false"
          show-icon
          class="batch-refund-alert"
          :title="`超出单批上限（最多 ${batchResult.maxOrders} 单 / ${money(batchResult.maxTotalCents)}），请缩小时间窗拆批，当前不可建批。`"
        />
        <InlineNotice
          v-else-if="batchResult.status === 'PENDING_APPROVAL'"
          type="info"
          :closable="false"
          show-icon
          class="batch-refund-alert"
          title="批次待审批：审批通过后点「执行」才会真正退款；未通过时执行会被服务端拒绝。"
        />
        <el-table
          :data="batchResult.items || []"
          size="small"
          border
          max-height="320"
          empty-text="无命中订单"
          class="batch-refund-items"
        >
          <el-table-column prop="orderId" label="订单号" min-width="150" />
          <el-table-column
            label="可退金额"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ money(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column
            label="已退"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ money(row.refundedCents) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100" align="center" class-name="col-status">
            <template #default="{ row }">{{ batchItemStatusLabel(row.status) }}</template>
          </el-table-column>
          <el-table-column prop="errorMessage" label="失败原因" min-width="160" />
        </el-table>
      </div>
      <template #footer>
        <el-button @click="batchRefundOpen = false">关闭</el-button>
        <el-button v-if="batchResult?.batchId" :disabled="!!batchBusy" @click="startNewBatchRefund">
          新建批次
        </el-button>
        <el-button
          v-if="!batchResult?.batchId"
          :loading="batchBusy === 'preview'"
          :disabled="!!batchBusy"
          @click="previewBatchRefund"
        >
          预览命中订单
        </el-button>
        <el-button
          v-if="batchResult?.batchId"
          :loading="batchBusy === 'refresh'"
          :disabled="!!batchBusy"
          @click="refreshBatchRefund"
        >
          刷新批次状态
        </el-button>
        <el-button
          v-if="!batchResult?.batchId"
          type="danger"
          :loading="batchBusy === 'create'"
          :disabled="!!batchBusy || !canCreateBatchRefund"
          @click="createBatchRefund"
        >
          确认建批
        </el-button>
        <el-button
          v-if="batchResult?.batchId && batchResult.status !== 'COMPLETED'"
          type="danger"
          :loading="batchBusy === 'execute'"
          :disabled="!!batchBusy || batchResult.status === 'EXECUTING'"
          @click="executeBatchRefund"
        >
          {{
            batchResult.status === 'PENDING_APPROVAL' ? '执行（审批通过后）' : '执行 / 重试失败单'
          }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 柜机取货视频（CB-029）：按订单调取将邑柜机上报的开柜视频（私有桶 → 后端签发短时效链接） -->
    <OrderJiangyiVideoDialog ref="jiangyiVideoDialog" />
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import {
  CopyDocument,
  Link,
  VideoCamera,
  View,
  Wallet,
  Bell,
  CircleClose,
  Coin
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import OrderJiangyiVideoDialog from '@/components/order/OrderJiangyiVideoDialog.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import type {
  OrderLineDto,
  OrderReadModel,
  OrderSummary,
  OpenApiOrderReadModelAdmin,
  PageResult
} from '@aicabinet/shared-types';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { centsToYuanCsv, yuanText } from '@/utils/display';
import { csvFileName } from '@/utils/csv';
import { DEFAULT_DATETIME_RANGE_TIME } from '@/utils/date-time-presets';
import { orderAmountDiffNote } from '@/utils/dispute-amount-note';
import {
  buildOrderRefundBody,
  canRefundOrderStatus,
  REFUND_REASON_CODE_OPTIONS,
  REFUND_RESPONSIBILITY_OPTIONS,
  refundReasonCodeLabel,
  refundReasonMappedRestore,
  refundResponsibilityLabel,
  type RefundReasonCode,
  type RefundResponsibilityParty
} from '@/utils/money-ui-contracts';
import { confirmDanger } from '@/utils/danger-confirm';
import { parseGoodsLines } from '@/utils/order-line-summary';
import { enrichedNameDisplay, enrichedUserDisplay } from '@/utils/display-enrichment';

/** 后端 OrderEnriched 展示字段（DisplayEnrichmentService）：姓名/脱敏手机/柜名/商户名 */
type OrderEnrichedFields = {
  userName?: string;
  userPhone?: string;
  deviceDisplayName?: string;
  merchantDisplayName?: string;
  /** 全部优惠前毛额（分）：后端读模型已下发，本地类型未收录时在此补齐 */
  grossAmountCents?: number;
};
type OrderRow = OrderSummary & OrderEnrichedFields;
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
const UNPAID_OVERDUE_MS = 30 * 60 * 1000;

function goodsDisplay(row: OrderSummary) {
  const summary = row.lineSummary || '';
  const lines = parseGoodsLines(summary);
  const extraMatch = /等(\d{1,4})(?:种|件)(?:商品)?\s*$/.exec(summary);
  return {
    lines,
    extraKinds: extraMatch ? Number(extraMatch[1]) : null,
    total: row.lineCount ?? 0
  };
}

const route = useRoute();
const { router, goPath } = useNavAccess();
const auth = useAuthStore();
const jiangyiVideoDialog = ref<InstanceType<typeof OrderJiangyiVideoDialog> | null>(null);
const refundingId = ref('');
/** 催付/补扣/关单的在途标记：确认框关闭到响应返回之间按钮仍可点，二次确认＝二次 POST（同 refundingId 的口径）。 */
const pendingActionId = ref('');
const keyword = ref('');
const payChannel = ref('');
const createdRange = ref<[string, string] | null>(null);
const status = ref('');
const statusTab = ref(localStorage.getItem('ops_order_status_tab') || 'ALL');
const overdueOnly = ref(false);
const HIDE_ZERO_STORAGE_KEY = 'ops_order_hide_zero';

function readHideZeroPreference(): boolean {
  try {
    const raw = localStorage.getItem(HIDE_ZERO_STORAGE_KEY);
    if (raw === '0' || raw === 'false') return false;
  } catch {
    /* ignore */
  }
  return true;
}

function persistHideZeroPreference(value: boolean) {
  try {
    localStorage.setItem(HIDE_ZERO_STORAGE_KEY, value ? '1' : '0');
  } catch {
    /* ignore */
  }
}

const hideZeroOrders = ref(readHideZeroPreference());
/** 本屏因「隐藏零元单」而被挡掉的笔数，仅用于空态解释 */
const hiddenZeroCount = ref(0);
const focusOrderId = ref('');
let openedFocusOrderId = '';
const appliedExportQuery = ref('');

const orderEmptyText = computed(() => {
  if (statusTab.value === 'PENDING' && overdueOnly.value) return '无超时未付订单';
  if (hiddenZeroCount.value > 0)
    return `已隐藏 ${hiddenZeroCount.value} 笔 0 元单（多为开门未取货）`;
  return '暂无订单';
});

const detailOpen = ref(false);
const detailLoading = ref(false);
const detail = ref<(OrderReadModel & OrderEnrichedFields) | null>(null);
const selectedOrderAmountDiffNote = computed(() => orderAmountDiffNote(detail.value));

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 全部内建（本页无表头排序）
// overdueOnly 兜底过滤与「创建时间新→旧」原在 displayItems 计算属性完成，现前移到取数处
const crud = useCrudTable<OrderRow>({
  rowKey: (r) => r.orderId,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page),
      size: String(params.size)
    });
    appendOrderFilters(q);
    if (overdueOnly.value && statusTab.value === 'PENDING') {
      q.set('status', 'PENDING');
      q.set('overdue', '1');
    } else if (status.value) {
      q.set('status', status.value);
    }
    const exportQ = new URLSearchParams(q);
    exportQ.delete('page');
    exportQ.delete('size');
    appliedExportQuery.value = exportQ.toString();
    const data = await api.request<PageResult<OpenApiOrderReadModelAdmin>>(
      AdminEndpoints.ordersList(q),
      'GET'
    );
    const rows = (data.items || []) as unknown as OrderRow[];
    await maybeOpenFocusedOrder(rows);
    // 不再客户端二次过滤/排序：后端已按 createdAt desc + orderId desc 分页且 overdue
    // 条件已下推，客户端再滤一遍只会让本页条数与服务端 total 对不上（边界时刻/时钟差）。
    hiddenZeroCount.value =
      (data.total || 0) === 0 && shouldApplyExcludeZero() ? await probeHiddenZeroOrders(q) : 0;
    return { items: rows, total: data.total || 0 };
  }
});

const { onExport: exportSelectedCsv } = useListCsv({
  filePrefix: '订单',
  scope: () => ({ total: crud.total, selected: crud.hasSelection }),
  headers: [
    '订单号',
    '会话',
    '用户',
    '用户手机',
    '用户ID',
    '设备',
    '商户',
    '流水号',
    '订单状态',
    '支付状态',
    '退款状态',
    '支付渠道',
    '分账状态',
    '扣库存',
    '商品摘要',
    '商品行',
    '金额',
    '已退金额',
    '创建时间'
  ],
  toRows: () =>
    crud.pickSelected(crud.items).map((row) => [
      row.orderId,
      row.sessionId,
      enrichedUserDisplay(row).primary,
      (row.userPhone || '').replace(/(\d{3})\d{4}(\d{4})/, '$1****$2'),
      row.userId,
      enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary,
      enrichedNameDisplay(row.merchantDisplayName, row.merchantName, row.merchantId).primary,
      displayBizNo(row.payTradeNo || row.paymentOperationId, ''),
      displayLabel('order_status', row.status, '未知状态'),
      paymentStatusLabel(row.status),
      refundColumnLabel(row.status),
      displayLabel('pay_channel', row.payChannel, '未知渠道'),
      row.splitStatus ? displayLabel('split_status', row.splitStatus, '未知') : '',
      row.inventoryDeducted ? '已扣' : '未扣',
      row.lineSummary || '',
      row.lineCount,
      centsToYuanCsv(row.totalAmountCents), // CSV 缺失空串，不假 0.00
      Number(row.refundedCents || 0) > 0 ? centsToYuanCsv(row.refundedCents) : '',
      formatDateTime(row.createdAt)
    ])
});

/** 全额退款后 total=0；「已退款」须仍可见（lessons #204） */
function shouldApplyExcludeZero(): boolean {
  if (statusTab.value === 'REFUNDED' || status.value === 'REFUNDED') return false;
  return hideZeroOrders.value;
}

function appendOrderFilters(q: URLSearchParams) {
  if (keyword.value.trim()) q.set('q', keyword.value.trim());
  if (payChannel.value) q.set('payChannel', payChannel.value);
  if (createdRange.value?.length === 2) {
    const fromMs = Number(createdRange.value[0]);
    const toMs = Number(createdRange.value[1]);
    if (Number.isFinite(fromMs)) q.set('from', new Date(fromMs).toISOString());
    if (Number.isFinite(toMs)) q.set('to', new Date(toMs).toISOString());
  }
  if (shouldApplyExcludeZero()) q.set('excludeZero', '1');
}

/** 空态解释用：同条件但不带 excludeZero 再查一次 total；失败按 0 处理，绝不影响主列表 */
async function probeHiddenZeroOrders(base: URLSearchParams): Promise<number> {
  try {
    const q = new URLSearchParams(base);
    q.set('size', '1');
    q.delete('excludeZero');
    const data = await api.request<PageResult<OpenApiOrderReadModelAdmin>>(
      AdminEndpoints.ordersList(q),
      'GET'
    );
    return Number(data.total || 0);
  } catch {
    return 0;
  }
}

async function onExportMode(mode: string) {
  // 🔴 判据必须是 hasSelection：pickSelected 空选返回整页，拿它判「有勾选」
  // 会让无勾选也只导当前页、服务端全量永远走不到（截断导出）；全选本页则导勾选。
  if (mode === 'orders' && crud.hasSelection) {
    exportSelectedCsv();
    return;
  }
  if (mode === 'lines' && crud.hasSelection) {
    ElMessage.warning('按商品行导出暂不支持只导勾选，本次导出当前筛选全量');
  }
  try {
    // 导出只认已生效筛选快照，不读未点查询的关键词/渠道/时间活值
    const q = new URLSearchParams(appliedExportQuery.value);
    q.set('mode', mode === 'lines' ? 'lines' : 'orders');
    const qs = q.toString();
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.ordersExport(qs),
        csvFileName(mode === 'lines' ? '订单商品行' : '订单')
      )
    );
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '导出失败');
    }
  }
}

/** 金额展示自带 ¥；缺失显未统计（真实 0 仍 ¥0.00），模板不再自带 ¥ 前缀防假 0。 */
function money(cents?: number | null) {
  return yuanText(cents);
}
/** 优惠负额：缺失显未统计，不显 -¥0.00。 */
function negMoney(cents?: number | null) {
  return cents == null || !Number.isFinite(Number(cents)) ? '未统计' : `-${yuanText(cents)}`;
}

/**
 * 原价展示值：优先 grossAmountCents（全部优惠前毛额，不随部分退款缩减）；
 * originalAmountCents 是剩余应付+剩余优惠，部分退后会变小，拿它当原价会越退越便宜。
 * gross 为 0 是历史单未回填，回落 original。
 */
function originalDisplayCents(row: {
  grossAmountCents?: number | null;
  originalAmountCents?: number | null;
}): number {
  const gross = Number(row.grossAmountCents || 0);
  return gross > 0 ? gross : Number(row.originalAmountCents || 0);
}

function orderDiscountCents(row: {
  couponDiscountCents?: number;
  memberDiscountCents?: number;
  activityDiscountCents?: number;
}) {
  return (
    Number(row.couponDiscountCents || 0) +
    Number(row.memberDiscountCents || 0) +
    Number(row.activityDiscountCents || 0)
  );
}

function refundPolicyLabel(policy?: string | null) {
  if (!policy) return '暂无';
  if (policy === 'AUTO_REFUND') return '自助退';
  if (policy === 'DISPUTE_ONLY') return '仅争议';
  return policy;
}

function splitStatusTagType(status?: string | null) {
  const s = String(status || '').toUpperCase();
  if (s === 'SETTLED' || s === 'SUCCESS') return 'success';
  if (s === 'WECHAT_FAILED' || s === 'FAILED') return 'danger';
  if (s === 'VOIDED' || s === 'REVERSED') return 'info';
  if (s === 'ACCRUED' || s === 'PENDING' || s === 'WECHAT_SUBMITTED' || s === 'SUBMITTED') {
    return 'warning';
  }
  return '';
}

function orderStatusType(s?: string) {
  if (s === 'PAID' || s === 'COMPLETED') return 'success';
  if (s === 'CANCELLED' || s === 'REFUNDED' || s === 'PARTIAL_REFUNDED') return 'info';
  if (s === 'FAILED') return 'danger';
  if (s === 'DISPUTED') return 'warning';
  return 'warning';
}

function refundColumnLabel(s?: string) {
  if (s === 'REFUNDED' || s === 'PARTIAL_REFUNDED') {
    return dictLabel('order_status', s);
  }
  return '无';
}

function refundTagType(s?: string) {
  if (s === 'REFUNDED' || s === 'PARTIAL_REFUNDED') return 'warning';
  return 'info';
}

function paymentStatusLabel(s?: string) {
  if (!s) return '暂无';
  // 支付状态 ≠ 订单状态：已退款/部分退款的单是付过款的，此前直接复述订单状态，
  // 三列（订单/支付/退款）同值，运营看不出钱到底扣没扣。
  if (s === 'PAID' || s === 'COMPLETED' || s === 'PARTIAL_REFUNDED' || s === 'REFUNDED') {
    return dictLabel('order_status', 'PAID');
  }
  return displayLabel('order_status', s, '未知状态');
}

function paymentStatusType(s?: string) {
  if (s === 'PAID' || s === 'COMPLETED' || s === 'REFUNDED' || s === 'PARTIAL_REFUNDED') {
    return 'success';
  }
  if (s === 'PENDING' || s === 'DISPUTED') return 'warning';
  if (s === 'FAILED') return 'danger';
  return 'info';
}

function canRefund(s?: string) {
  return canRefundOrderStatus(s);
}

function orderAgeMs(createdAt?: string) {
  if (!createdAt) return 0;
  const t = new Date(createdAt).getTime();
  if (Number.isNaN(t)) return 0;
  return Math.max(0, Date.now() - t);
}

function isUnpaidOverdue(row: OrderSummary) {
  return row.status === 'PENDING' && orderAgeMs(row.createdAt) >= UNPAID_OVERDUE_MS;
}

function formatOrderAge(createdAt?: string) {
  const ms = orderAgeMs(createdAt);
  if (!ms) return '无';
  const mins = Math.floor(ms / 60000);
  if (mins < 60) return `${mins} 分钟`;
  const hours = Math.floor(mins / 60);
  const rem = mins % 60;
  if (hours < 48) return rem ? `${hours} 小时 ${rem} 分` : `${hours} 小时`;
  const days = Math.floor(hours / 24);
  return `${days} 天`;
}

function orderRowClass({ row }: { row: OrderSummary }) {
  return isUnpaidOverdue(row) ? 'is-unpaid-overdue' : '';
}

function rowActions(row: OrderSummary): CrudRowAction[] {
  const actions: CrudRowAction[] = [
    { key: 'detail', label: '详情', icon: View, type: 'primary' },
    { key: 'copy', label: '复制单号', icon: CopyDocument, overflow: true }
  ];
  if (row.sessionId) {
    actions.push({ key: 'session', label: '会话', icon: Link, overflow: true });
  }
  if (row.status === 'PENDING') {
    const busy = pendingActionId.value === row.orderId;
    actions.push(
      {
        key: 'remind',
        label: '催付',
        icon: Bell,
        type: 'warning',
        disabled: busy,
        perm: 'ops:order:remind'
      },
      {
        key: 'collect',
        label: '补扣',
        icon: Coin,
        overflow: true,
        disabled: busy,
        perm: ['ops:order:remind', 'ops:order:cancel', 'ops:order:refund']
      },
      {
        key: 'cancel',
        label: '关单',
        icon: CircleClose,
        type: 'danger',
        overflow: true,
        disabled: busy,
        perm: 'ops:order:cancel'
      }
    );
  }
  if (row.sessionId) {
    // 行操作「录像」已下线：与抽屉按钮同因（旧边缘 shopping_session.video_uri 无将邑回退，
    // 对将邑柜机恒 404）。复核请用下面「柜机视频」（CB-029）。
    actions.push({
      key: 'cabinetVideo',
      label: '柜机视频',
      icon: VideoCamera,
      type: 'warning',
      overflow: true,
      // 交易视频独立权限点（CB-029）：与「看订单/看会话」分开授权
      perm: 'ops:device:video'
    });
  }
  if (canRefund(row.status)) {
    actions.push({
      key: 'refund',
      label: '退款',
      icon: Wallet,
      type: 'danger',
      disabled: refundingId.value === row.orderId,
      perm: 'ops:order:refund'
    });
  }
  return actions;
}

function onAction({ key, row }: { key: string; row: OrderSummary }) {
  if (key === 'detail') openDetail(row);
  if (key === 'refund') refundOrder(row);
  if (key === 'cabinetVideo') openCabinetVideo(row);
  if (key === 'copy') copyOrderId(row.orderId);
  if (key === 'session') goSessions(row.deviceId, row.sessionId);
  if (key === 'remind') remindOrder(row);
  if (key === 'cancel') cancelUnpaid(row);
  if (key === 'collect') collectUnpaid(row);
}

async function copyOrderId(orderId?: string) {
  const id = String(orderId || '').trim();
  if (!id) return;
  try {
    await navigator.clipboard.writeText(id);
    ElMessage.success('订单号已复制');
  } catch {
    ElMessage.warning(id);
  }
}

/** 柜机取货视频复核（CB-029）：按订单（=sessionId）调取将邑柜机上报的开柜视频。 */
function openCabinetVideo(order: { sessionId?: string | null }) {
  jiangyiVideoDialog.value?.open(order);
}

function goDevice(id: string) {
  goPath(`/devices/${encodeURIComponent(id)}`);
}

function goSessions(device?: string, sessionId?: string) {
  const query: Record<string, string> = {};
  if (device) query.deviceId = device;
  if (sessionId) query.sessionId = sessionId;
  goPath('/sessions', query);
}

/** 详情请求序号：连点两单时旧响应后到不得覆盖新单详情（退款按钮会对着错单出款） */
let detailRequestSeq = 0;

async function openDetail(row: OrderSummary) {
  const seq = ++detailRequestSeq;
  detailOpen.value = true;
  detailLoading.value = true;
  // 切换订单才清空，避免同单软刷新（退款后重拉）闪空白抽屉
  if (detail.value?.orderId !== row.orderId) detail.value = null;
  try {
    const loaded = (await api.request<OpenApiOrderReadModelAdmin>(
      AdminEndpoints.order(row.orderId),
      'GET'
    )) as OrderReadModel;
    if (seq !== detailRequestSeq) return;
    detail.value = loaded;
  } catch (e) {
    if (seq !== detailRequestSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '详情加载失败');
    detailOpen.value = false;
  } finally {
    if (seq === detailRequestSeq) detailLoading.value = false;
  }
}

function refundableCents(row: {
  totalAmountCents?: number | null;
  refundedCents?: number | null;
}): number | null {
  // 🔴 totalAmountCents 本身就是「剩余应付」：部分退款写侧把订单行改写为剩余行、
  // total 同步缩减（SettlementPartialRefundService），详情读模型又以支付流水
  // charged-refunded 覆盖 total（OrderPaymentLedger）。再减 refundedCents 是双减——
  // 付 ¥100 已退 ¥30 的单确认框只报 ¥40，实际全额退走 ¥70，运营按错金额确认出款。
  // total 缺失 ⇒ 可退未知（确认框显未统计），不假 ¥0.00。
  if (row.totalAmountCents == null || !Number.isFinite(Number(row.totalAmountCents))) return null;
  return Math.max(0, Number(row.totalAmountCents));
}

type RefundTargetRow = {
  orderId: string;
  status?: string;
  totalAmountCents?: number;
  refundedCents?: number;
};
const refundOpen = ref(false);
const refundTarget = ref<RefundTargetRow | null>(null);
const refundForm = ref<{
  reason: string;
  restoreInventory: boolean;
  responsibilityParty: RefundResponsibilityParty;
  reasonCode: RefundReasonCode;
}>({ reason: '', restoreInventory: false, responsibilityParty: 'MERCHANT', reasonCode: 'OTHER' });

function refundOrder(row: RefundTargetRow) {
  refundTarget.value = row;
  refundForm.value = {
    reason: '',
    restoreInventory: false,
    responsibilityParty: 'MERCHANT',
    reasonCode: 'OTHER'
  };
  refundOpen.value = true;
}

async function submitRefundOrder() {
  const row = refundTarget.value;
  if (!row) return;
  const reason = refundForm.value.reason.trim();
  if (reason.length < 4) {
    ElMessage.warning('请填写至少4字退款原因');
    return;
  }
  const amountText = money(refundableCents(row));
  const partyLabel = refundResponsibilityLabel(refundForm.value.responsibilityParty);
  const mappedRestore = refundReasonMappedRestore(refundForm.value.reasonCode);
  const confirmed = await confirmDanger({
    action: '单笔退款',
    target: `订单 ${displayBizNo(row.orderId)}`,
    amountText,
    consequence: `责任方：${partyLabel}；原因代码：${refundReasonCodeLabel(refundForm.value.reasonCode)}；${
      (mappedRestore ?? refundForm.value.restoreInventory) ? '退款并回库' : '仅退款不回库'
    }。原路退回，退款后不可撤销。`
  });
  if (!confirmed) return;
  try {
    refundingId.value = row.orderId;
    const result = await api.request<{
      message?: string;
      refundedCents?: number;
      inventoryRestored?: boolean;
    }>(
      AdminEndpoints.orderRefund(row.orderId),
      'POST',
      buildOrderRefundBody({
        reason,
        restoreInventory: refundForm.value.restoreInventory,
        responsibilityParty: refundForm.value.responsibilityParty,
        reasonCode: refundForm.value.reasonCode
      })
    );
    ElMessage.success(result.message || '退款成功');
    refundOpen.value = false;
    if (detailOpen.value && detail.value?.orderId === row.orderId) {
      await openDetail(row as OrderSummary);
    }
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '退款失败');
  } finally {
    refundingId.value = '';
  }
}

const partialOpen = ref(false);
const partialReason = ref('');
const partialResponsibilityParty = ref<RefundResponsibilityParty>('MERCHANT');
const partialReasonCode = ref<RefundReasonCode>('OTHER');
const partialOrderId = ref('');
const partialClientRefundId = ref('');
let partialRefundSequence = 0;

function partialRefundStorageKey(orderId: string) {
  return `partial_refund_request:${orderId}`;
}

function ensurePartialRefundId(orderId: string) {
  const key = partialRefundStorageKey(orderId);
  const saved = sessionStorage.getItem(key);
  if (saved) return saved;
  const created = `${orderId}-${Date.now()}-${++partialRefundSequence}`;
  sessionStorage.setItem(key, created);
  return created;
}

function clearPartialRefundId(orderId: string) {
  sessionStorage.removeItem(partialRefundStorageKey(orderId));
}
type PartialRow = {
  skuId: string;
  skuName: string;
  maxQty: number;
  qty: number;
  restore: boolean;
  /** 行单价（分）：用于确认面报「预估退款额」（§12 #87）；单价与行小计都缺失时 null=未知，不假 0 */
  unitCents: number | null;
};
const partialRows = ref<PartialRow[]>([]);
/** 按行退款预估额（分）：确认面前先让运营看到「这一单选了多少钱」；任一选中行单价未知 ⇒ null 显未统计 */
const partialEstimatedCents = computed<number | null>(() => {
  const selected = partialRows.value.filter((r) => r.qty > 0);
  if (selected.some((r) => r.unitCents == null)) return null;
  return selected.reduce((s, r) => s + (r.unitCents as number) * r.qty, 0);
});

type PartialLineSource = Partial<OrderLineDto> & {
  sku_id?: string;
  sku_name?: string;
  qty?: number;
  title?: string;
};

function openPartialRefund(row: OrderSummary) {
  const lines: PartialLineSource[] =
    row.lines || row.items || detail.value?.lines || detail.value?.items || [];
  if (!lines.length) {
    ElMessage.warning('无商品行，无法按行退款');
    return;
  }
  partialOrderId.value = row.orderId;
  partialClientRefundId.value = ensurePartialRefundId(row.orderId);
  partialReason.value = '按行部分退款';
  partialResponsibilityParty.value = 'MERCHANT';
  partialReasonCode.value = 'OTHER';
  partialRows.value = lines
    .filter((l) => l && (l.skuId || l.sku_id) && Number(l.quantity || l.qty || 0) > 0)
    .map((l) => {
      const maxQty = Number(l.quantity || l.qty || 0);
      // 单价优先取行单价（真 0 是免费行，不回落）；缺失时用行小计/数量摊回，
      // 只做金额展示的估算，不参与请求体；两者都缺失 ⇒ null 未知，预估显未统计不假 ¥0.00
      const unitCents =
        l.unitPriceCents != null && Number.isFinite(Number(l.unitPriceCents))
          ? Number(l.unitPriceCents)
          : l.lineAmountCents != null && Number.isFinite(Number(l.lineAmountCents)) && maxQty > 0
            ? Math.round(Number(l.lineAmountCents) / maxQty)
            : null;
      return {
        skuId: String(l.skuId || l.sku_id),
        skuName: String(l.skuName || l.sku_name || l.title || l.skuId || l.sku_id || ''),
        maxQty,
        qty: 0,
        restore: false,
        unitCents
      };
    });
  if (!partialRows.value.length) {
    ElMessage.warning('无有效商品行');
    return;
  }
  partialOpen.value = true;
}

async function submitPartialRefund() {
  const mappedRestore = refundReasonMappedRestore(partialReasonCode.value);
  const lines = partialRows.value
    .filter((r) => r.qty > 0)
    .map((r) => ({
      skuId: r.skuId,
      quantity: r.qty,
      restoreInventory: mappedRestore ?? r.restore,
      reasonCode: partialReasonCode.value
    }));
  if (!lines.length) {
    ElMessage.warning('请至少填写一行退款数量');
    return;
  }
  const reason = partialReason.value.trim();
  if (reason.length < 4) {
    ElMessage.warning('请填写至少4字退款原因');
    return;
  }
  const qtySum = lines.reduce((s, l) => s + l.quantity, 0);
  const restoreQty = lines.filter((l) => l.restoreInventory).reduce((s, l) => s + l.quantity, 0);
  // §12 #87：确认框原先只报「N 个 SKU、M 件」——退款金额才是不可逆的那一项。
  // 预估额 = Σ 行单价 × 本次退件数（服务端会按优惠分摊重算，故文案写明「预估」）
  const estimatedCents = partialEstimatedCents.value;
  const confirmed = await confirmDanger({
    action: '按行退款',
    target: `订单 ${displayBizNo(partialOrderId.value)}（${lines.length} 个 SKU、${qtySum} 件）`,
    amountText: `预估 ${money(estimatedCents)}（以服务端按优惠分摊后的结算额为准）`,
    consequence: `责任方：${refundResponsibilityLabel(partialResponsibilityParty.value)}；原因代码：${refundReasonCodeLabel(partialReasonCode.value)}。将原路退回；其中回库 ${restoreQty} 件、仅退款不回库 ${qtySum - restoreQty} 件。`
  });
  if (!confirmed) return;
  try {
    refundingId.value = partialOrderId.value;
    const result = await api.request<{ message?: string }>(
      AdminEndpoints.orderRefund(partialOrderId.value),
      'POST',
      {
        reason,
        lines,
        clientRefundId: partialClientRefundId.value,
        responsibilityParty: partialResponsibilityParty.value,
        reasonCode: partialReasonCode.value
      }
    );
    ElMessage.success(result.message || '按行退款成功');
    partialOpen.value = false;
    clearPartialRefundId(partialOrderId.value);
    partialClientRefundId.value = '';
    if (detailOpen.value && detail.value?.orderId === partialOrderId.value) {
      await openDetail({ orderId: partialOrderId.value } as OrderSummary);
    }
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '按行退款失败');
  } finally {
    refundingId.value = '';
  }
}

type BatchRefundItem = {
  orderId?: string;
  amountCents?: number;
  refundedCents?: number;
  status?: string;
  errorMessage?: string;
};
type BatchRefundResult = {
  batchId?: string;
  status?: string;
  deviceId?: string;
  fromInclusive?: string;
  toExclusive?: string;
  reason?: string;
  restoreInventory?: boolean | null;
  responsibilityParty?: string;
  reasonCode?: string;
  totalOrders?: number;
  totalAmountCents?: number;
  refundedCents?: number;
  successCount?: number;
  failureCount?: number;
  exceedsCap?: boolean;
  maxTotalCents?: number;
  maxOrders?: number;
  items?: BatchRefundItem[];
};
const batchRefundOpen = ref(false);
const batchBusy = ref('');
const batchResult = ref<BatchRefundResult | null>(null);
const batchForm = ref({
  deviceId: '',
  range: null as [string, string] | null,
  reason: '',
  restoreInventory: 'auto',
  responsibilityParty: 'MERCHANT',
  reasonCode: 'OTHER' as RefundReasonCode
});
/** 预览快照键 + 建批幂等键：条件一变即失效；同快照重试建批复用同一 clientBatchId 防重复建批 */
const batchPreviewKey = ref('');
const batchClientBatchId = ref('');
let batchSequence = 0;

const canCreateBatchRefund = computed(
  () =>
    !!batchResult.value &&
    !batchResult.value.batchId &&
    batchResult.value.status === 'PREVIEW' &&
    !batchResult.value.exceedsCap &&
    Number(batchResult.value.totalOrders || 0) > 0 &&
    batchPreviewKey.value === batchFormKey()
);

function batchFormKey() {
  const f = batchForm.value;
  return JSON.stringify([
    f.deviceId.trim(),
    f.range?.[0] || '',
    f.range?.[1] || '',
    f.reason.trim(),
    f.restoreInventory,
    f.responsibilityParty,
    f.reasonCode
  ]);
}

function invalidateBatchPreview() {
  // 已建批后改条件不影响既有批次展示；未建批时预览与幂等键一并作废，防按旧清单建批
  if (batchResult.value?.batchId) return;
  batchResult.value = null;
  batchPreviewKey.value = '';
  batchClientBatchId.value = '';
}

/**
 * 最近批次号落 sessionStorage：建批后关弹窗/刷新页面此前直接丢 batchId，
 * 待审批/部分失败批次再也找不到入口执行或重试（只能靠服务端查库）。
 */
const BATCH_REFUND_LAST_ID_KEY = 'order_batch_refund_last_batch_id';

function rememberBatchId(result: BatchRefundResult | null) {
  try {
    if (result?.batchId) sessionStorage.setItem(BATCH_REFUND_LAST_ID_KEY, result.batchId);
  } catch {
    /* ignore */
  }
}

function readRememberedBatchId(): string {
  try {
    return sessionStorage.getItem(BATCH_REFUND_LAST_ID_KEY) || '';
  } catch {
    return '';
  }
}

function resetBatchForm() {
  const selected = crud.pickSelected(crud.items);
  const selectedDevices = [...new Set(selected.map((r) => r.deviceId).filter(Boolean))];
  const routeDevice = typeof route.query.deviceId === 'string' ? route.query.deviceId : '';
  batchForm.value = {
    deviceId: selectedDevices.length === 1 ? String(selectedDevices[0]) : routeDevice,
    range: createdRange.value ? [createdRange.value[0], createdRange.value[1]] : null,
    reason: '',
    restoreInventory: 'auto',
    responsibilityParty: 'MERCHANT',
    reasonCode: 'OTHER'
  };
  batchResult.value = null;
  batchPreviewKey.value = '';
  batchClientBatchId.value = '';
}

function openBatchRefund() {
  if (batchBusy.value) {
    ElMessage.warning('批量退款处理中，请等当前操作完成后再打开');
    return;
  }
  resetBatchForm();
  batchRefundOpen.value = true;
  const remembered = readRememberedBatchId();
  if (remembered) {
    batchResult.value = { batchId: remembered };
    void refreshBatchRefund();
  }
}

function startNewBatchRefund() {
  try {
    sessionStorage.removeItem(BATCH_REFUND_LAST_ID_KEY);
  } catch {
    /* ignore */
  }
  resetBatchForm();
}

function buildBatchRefundBody(confirm: boolean) {
  const f = batchForm.value;
  const deviceId = f.deviceId.trim();
  const reason = f.reason.trim();
  if (!deviceId) throw new Error('请填写设备 ID');
  if (!f.range?.[0] || !f.range?.[1]) throw new Error('请选择时间窗');
  const fromMs = Number(f.range[0]);
  const toMs = Number(f.range[1]);
  if (!Number.isFinite(fromMs) || !Number.isFinite(toMs) || toMs <= fromMs) {
    throw new Error('时间窗须为正区间（止须晚于起）');
  }
  if (toMs - fromMs > 31 * 24 * 60 * 60 * 1000) throw new Error('时间窗不能超过 31 天');
  if (reason.length < 4) throw new Error('请填写至少4字退款原因');
  return {
    deviceId,
    fromInclusive: new Date(fromMs).toISOString(),
    toExclusive: new Date(toMs).toISOString(),
    reason,
    // reasonCode 透传（后端 BatchRefundRequest 尚无此字段/批次表无列，落库待后端补；
    // 在此之前回库结论先按原因代码映射归一化进 restoreInventory 落批，执行不走样）
    reasonCode: f.reasonCode,
    restoreInventory:
      refundReasonMappedRestore(f.reasonCode) ??
      (f.restoreInventory === 'auto' ? undefined : f.restoreInventory === 'true'),
    responsibilityParty: f.responsibilityParty,
    clientBatchId: batchClientBatchId.value || undefined,
    confirm
  };
}

async function previewBatchRefund() {
  try {
    const body = buildBatchRefundBody(false);
    batchBusy.value = 'preview';
    batchResult.value = await api.request<BatchRefundResult>(
      AdminEndpoints.batchRefundPreview,
      'POST',
      body
    );
    batchPreviewKey.value = batchFormKey();
    // 新预览 = 新建批意图，生成新幂等键；同预览内建批重试复用此键
    batchClientBatchId.value = `batch-${Date.now()}-${++batchSequence}-${Math.random()
      .toString(36)
      .slice(2, 10)}`;
    if (!Number(batchResult.value.totalOrders || 0)) {
      ElMessage.warning('该柜该时段无可退的已付订单');
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '批量退款预览失败');
  } finally {
    batchBusy.value = '';
  }
}

async function createBatchRefund() {
  if (!canCreateBatchRefund.value || !batchResult.value) return;
  const preview = batchResult.value;
  const confirmed = await confirmDanger({
    action: '批量退款建批',
    target: `设备 ${batchForm.value.deviceId.trim()}（${preview.totalOrders} 单）`,
    amountText: `${money(preview.totalAmountCents)}（逐单退剩余可退额）`,
    consequence: `责任方：${refundResponsibilityLabel(batchForm.value.responsibilityParty)}；原因代码：${refundReasonCodeLabel(batchForm.value.reasonCode)}；库存：${
      refundReasonMappedRestore(batchForm.value.reasonCode) === null
        ? batchForm.value.restoreInventory === 'auto'
          ? '按单笔策略自动推断'
          : batchForm.value.restoreInventory === 'true'
            ? '退款并回库'
            : '仅退款不回库'
        : refundReasonMappedRestore(batchForm.value.reasonCode)
          ? '退款并回库'
          : '仅退款不回库'
    }。建批后若启用审批流须审批通过再执行；未启用审批流则建批后点执行即逐单原路退款，不可撤销。`
  });
  if (!confirmed) return;
  try {
    batchBusy.value = 'create';
    batchResult.value = await api.request<BatchRefundResult>(
      AdminEndpoints.batchRefunds,
      'POST',
      buildBatchRefundBody(true)
    );
    rememberBatchId(batchResult.value);
    ElMessage.success(
      batchResult.value.status === 'PENDING_APPROVAL'
        ? '批次已创建，待审批通过后执行'
        : '批次已创建，可执行退款'
    );
  } catch (e) {
    // 失败保留 clientBatchId：同条件重试命中服务端幂等回放，不重复建批
    ElMessage.error(e instanceof Error ? e.message : '批量退款建批失败');
  } finally {
    batchBusy.value = '';
  }
}

async function refreshBatchRefund() {
  const batchId = batchResult.value?.batchId;
  if (!batchId) return;
  try {
    batchBusy.value = 'refresh';
    batchResult.value = await api.request<BatchRefundResult>(
      AdminEndpoints.batchRefund(batchId),
      'GET'
    );
    rememberBatchId(batchResult.value);
    // 恢复批次时表单回填批次真实条件（表单已禁用，只作核对展示，不拿预填值冒充批次范围）
    const r = batchResult.value;
    if (r.deviceId) batchForm.value.deviceId = r.deviceId;
    if (r.fromInclusive && r.toExclusive) {
      batchForm.value.range = [
        String(new Date(r.fromInclusive).getTime()),
        String(new Date(r.toExclusive).getTime())
      ];
    }
    if (r.reason) batchForm.value.reason = r.reason;
    batchForm.value.restoreInventory =
      r.restoreInventory == null ? 'auto' : r.restoreInventory ? 'true' : 'false';
    if (r.responsibilityParty) batchForm.value.responsibilityParty = r.responsibilityParty;
    if (r.reasonCode) batchForm.value.reasonCode = r.reasonCode as RefundReasonCode;
  } catch (e) {
    // 记住的批次已不存在/无权查看时清掉，避免每次打开都先报错；网络/超时等瞬时失败保留待重试
    const status = (e as { status?: number } | null)?.status;
    if ((status === 403 || status === 404) && readRememberedBatchId() === batchId) {
      startNewBatchRefund();
    }
    ElMessage.error(e instanceof Error ? e.message : '批次状态刷新失败');
  } finally {
    batchBusy.value = '';
  }
}

async function executeBatchRefund() {
  const current = batchResult.value;
  if (!current?.batchId) return;
  const confirmed = await confirmDanger({
    action: current.status === 'PENDING_APPROVAL' ? '执行批量退款（须已审批通过）' : '执行批量退款',
    target: `批次 ${current.batchId}（${current.totalOrders} 单）`,
    amountText: `${money(current.totalAmountCents)}（已退 ${money(current.refundedCents)}）`,
    consequence: '将逐单原路退款；已成功单自动跳过，失败单可同批重试，退款后不可撤销。'
  });
  if (!confirmed) return;
  try {
    batchBusy.value = 'execute';
    batchResult.value = await api.request<BatchRefundResult>(
      AdminEndpoints.batchRefundExecute(current.batchId),
      'POST'
    );
    rememberBatchId(batchResult.value);
    const r = batchResult.value;
    if (r.status === 'COMPLETED') ElMessage.success('批量退款已完成');
    else
      ElMessage.warning(
        `批量退款${batchStatusLabel(r.status)}：成功 ${r.successCount || 0} 单，失败 ${r.failureCount || 0} 单`
      );
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '批量退款执行失败');
    await refreshBatchRefund();
  } finally {
    batchBusy.value = '';
  }
}

function batchStatusLabel(status?: string) {
  const labels: Record<string, string> = {
    PREVIEW: '预览（未建批）',
    PENDING_APPROVAL: '待审批',
    APPROVED: '已批准待执行',
    EXECUTING: '执行中',
    // eslint-disable-next-line local/no-hardcoded-status-label -- 批量退款批状态无共享字典族（后端枚举 PREVIEW…FAILED）
    COMPLETED: '已完成',
    PARTIAL_FAILED: '部分失败（可重试）',
    FAILED: '失败（可重试）'
  };
  return labels[status || ''] || status || '未知状态';
}

function batchStatusTagType(status?: string) {
  if (status === 'COMPLETED') return 'success';
  if (status === 'FAILED' || status === 'PARTIAL_FAILED') return 'danger';
  if (status === 'PENDING_APPROVAL' || status === 'EXECUTING') return 'warning';
  return 'info';
}

function batchItemStatusLabel(status?: string) {
  const labels: Record<string, string> = {
    PENDING: '待执行',
    SUCCESS: '成功',
    FAILED: '失败'
  };
  return labels[status || ''] || status || '—';
}

async function remindOrder(row: { orderId: string }) {
  try {
    await ElMessageBox.confirm(`向用户发送订单 ${row.orderId} 的催付提醒？`, '催付', {
      confirmButtonText: '发送催付',
      type: 'warning'
    });
    pendingActionId.value = row.orderId;
    const result = await api.request<{ message?: string; notified?: boolean }>(
      AdminEndpoints.orderRemind(row.orderId),
      'POST'
    );
    ElMessage.success(result.message || '催付已处理');
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '催付失败');
    }
  } finally {
    pendingActionId.value = '';
  }
}

async function collectUnpaid(row: { orderId: string }) {
  try {
    const confirmed = await confirmDanger({
      action: '补扣收款',
      target: `订单 ${displayBizNo(row.orderId)}`,
      consequence: '将立即从用户余额/免密渠道扣款（需余额/免密足够），扣款后如需退回须另走退款。'
    });
    if (!confirmed) return;
    pendingActionId.value = row.orderId;
    await api.request(AdminEndpoints.orderCollect(row.orderId), 'POST');
    ElMessage.success('补扣成功');
    if (detailOpen.value && detail.value?.orderId === row.orderId) {
      await openDetail(row as OrderSummary);
    }
    await crud.load();
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '补扣失败');
    }
  } finally {
    pendingActionId.value = '';
  }
}

async function cancelUnpaid(row: { orderId: string }) {
  try {
    const { value } = await ElMessageBox.prompt(
      `关闭未支付订单 ${row.orderId} 将回滚库存，可选同时拉黑用户。` +
        '若该单已有扣款或在途扣款记录，系统将拒绝关单，请改走退款处置。',
      '关闭未支付订单',
      {
        inputPlaceholder: '关单原因（至少4字）',
        inputValidator: (v) =>
          (!!String(v || '').trim() && String(v).trim().length >= 4) || '请填写至少4字原因',
        confirmButtonText: '填好原因，继续确认',
        cancelButtonText: '取消，不关单',
        distinguishCancelAndClose: true,
        type: 'warning'
      }
    );
    let blacklist = false;
    try {
      await ElMessageBox.confirm(
        `确认关闭订单 ${displayBizNo(row.orderId)} 并回滚库存。是否同时拉黑该用户 30 天？\n` +
          '不想关单请点右上角 × 或按 Esc 关闭本框，不会执行关单。',
        '关单确认 · 是否拉黑',
        {
          confirmButtonText: '关单并拉黑',
          cancelButtonText: '仅关单，不拉黑',
          distinguishCancelAndClose: true,
          type: 'warning'
        }
      );
      blacklist = true;
    } catch (error_: unknown) {
      // 🔴 ESC / 点 X 属于「放弃整个关单动作」：原实现把 close 与 cancel（仅关单）一视同仁，
      // 于是按 ESC 也会继续 POST 关单并回滚库存
      if (error_ === 'close') return;
      if (error_ !== 'cancel') throw error_;
    }
    pendingActionId.value = row.orderId;
    const result = await api.request<{ message?: string }>(
      AdminEndpoints.orderCancel(row.orderId),
      'POST',
      { reason: String(value).trim(), blacklist }
    );
    ElMessage.success(result.message || '已关单');
    detailOpen.value = false;
    await crud.load();
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '关单失败');
    }
  } finally {
    pendingActionId.value = '';
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (payChannel.value) query.payChannel = payChannel.value;
  if (status.value) query.status = status.value;
  if (statusTab.value === 'PENDING' && overdueOnly.value) query.overdue = '1';
  if (shouldApplyExcludeZero()) query.excludeZero = '1';
  if (focusOrderId.value) query.orderId = focusOrderId.value;
  router.replace({ query });
}

function onStatusTab(name: string | number) {
  const tab = String(name);
  statusTab.value = tab;
  localStorage.setItem('ops_order_status_tab', tab);
  status.value = tab === 'ALL' ? '' : tab;
  if (tab !== 'PENDING') overdueOnly.value = false;
  syncRouteQuery();
  void crud.search();
}

function onOverdueToggle() {
  search();
}

function onHideZeroToggle() {
  persistHideZeroPreference(hideZeroOrders.value);
  search();
}

/** 空态里的「显示这些订单」：关掉隐藏零元单后重查（偏好同步落盘，与开关一致） */
function showHiddenZeroOrders() {
  hideZeroOrders.value = false;
  persistHideZeroPreference(false);
  search();
}

function search() {
  syncRouteQuery();
  void crud.search();
}
function reset() {
  keyword.value = '';
  payChannel.value = '';
  createdRange.value = null;
  status.value = '';
  statusTab.value = 'ALL';
  // 审查：onStatusTab 会持久化页签，但 reset 只改内存值——刷新后仍回到重置前记住的页签。
  localStorage.setItem('ops_order_status_tab', 'ALL');
  overdueOnly.value = false;
  hideZeroOrders.value = true;
  persistHideZeroPreference(true);
  focusOrderId.value = '';
  openedFocusOrderId = '';
  syncRouteQuery();
  void crud.search();
}

const ORDER_ROUTE_KEYWORD_KEYS = [
  'keyword',
  'q',
  'deviceId',
  'qOrderId',
  'qSessionId',
  'userId',
  'payTradeNo'
] as const;

function resolveOrderRouteKeyword(): string {
  for (const key of ORDER_ROUTE_KEYWORD_KEYS) {
    const value = route.query[key];
    if (typeof value === 'string') return value;
  }
  return '';
}

function syncOrderKeywordFromRoute(changed: boolean): boolean {
  const routeKeyword = resolveOrderRouteKeyword();
  if (routeKeyword === keyword.value) return changed;
  keyword.value = routeKeyword;
  return true;
}

function syncPayChannelFromRoute(changed: boolean): boolean {
  if (typeof route.query.payChannel === 'string' && route.query.payChannel !== payChannel.value) {
    payChannel.value = route.query.payChannel;
    return true;
  }
  if (!route.query.payChannel && payChannel.value) {
    payChannel.value = '';
    return true;
  }
  return changed;
}

function syncStatusFromRoute(changed: boolean): boolean {
  if (typeof route.query.status === 'string' && route.query.status !== status.value) {
    status.value = route.query.status;
    statusTab.value = route.query.status || 'ALL';
    return true;
  }
  if (!route.query.status && (statusTab.value !== 'ALL' || status.value)) {
    statusTab.value = 'ALL';
    status.value = '';
    if (overdueOnly.value) overdueOnly.value = false;
    return true;
  }
  return changed;
}

function syncOverdueFromRoute(changed: boolean): boolean {
  const wantOverdue = route.query.overdue === '1' || route.query.overdue === 'true';
  if (statusTab.value === 'PENDING') {
    if (wantOverdue === overdueOnly.value) return changed;
    overdueOnly.value = wantOverdue;
    return true;
  }
  if (!overdueOnly.value) return changed;
  overdueOnly.value = false;
  return true;
}

function syncHideZeroFromRoute(changed: boolean): boolean {
  if (!('excludeZero' in route.query)) return changed;
  const raw = route.query.excludeZero;
  const wantHide = raw === '1' || raw === 'true';
  if (wantHide === hideZeroOrders.value) return changed;
  hideZeroOrders.value = wantHide;
  persistHideZeroPreference(wantHide);
  return true;
}

function syncFocusOrderFromRoute(changed: boolean): boolean {
  if (typeof route.query.orderId === 'string' && route.query.orderId) {
    const oid = route.query.orderId;
    if (oid === focusOrderId.value && keyword.value === oid) return changed;
    focusOrderId.value = oid;
    // 深链必须落到当前记录：列表按订单号关键词筛选，并清掉会把该单挡住的状态/渠道/时间/零元过滤
    keyword.value = oid;
    status.value = '';
    statusTab.value = 'ALL';
    payChannel.value = '';
    createdRange.value = null;
    overdueOnly.value = false;
    hideZeroOrders.value = false;
    return true;
  }
  if (!focusOrderId.value) return changed;
  focusOrderId.value = '';
  return true;
}

function applyRouteQuery() {
  let changed = false;
  changed = syncOrderKeywordFromRoute(changed);
  changed = syncPayChannelFromRoute(changed);
  changed = syncStatusFromRoute(changed);
  changed = syncOverdueFromRoute(changed);
  changed = syncHideZeroFromRoute(changed);
  changed = syncFocusOrderFromRoute(changed);
  return changed;
}

async function maybeOpenFocusedOrder(rows: OrderSummary[]) {
  const oid = focusOrderId.value.trim();
  if (!oid || oid === openedFocusOrderId) return;
  // 同一深链只自动开一次详情（翻页/刷新不重开）；URL 与列表关键词保留，
  // 刷新后仍定位到该单，不再打开全部数据。
  openedFocusOrderId = oid;
  const hit = rows.find((r) => r.orderId === oid);
  if (hit) {
    await openDetail(hit);
    return;
  }
  const seq = ++detailRequestSeq;
  try {
    detailOpen.value = true;
    detailLoading.value = true;
    if (detail.value?.orderId !== oid) detail.value = null;
    const loaded = (await api.request<OpenApiOrderReadModelAdmin>(
      AdminEndpoints.order(oid),
      'GET'
    )) as OrderReadModel;
    if (seq !== detailRequestSeq) return;
    detail.value = loaded;
  } catch (e) {
    if (seq !== detailRequestSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '订单详情加载失败');
    detailOpen.value = false;
  } finally {
    if (seq === detailRequestSeq) detailLoading.value = false;
  }
}

// 首查前需先应用路由查询参数，故保留显式首查（crud 已配 autoLoad: false）
onMounted(() => {
  applyRouteQuery();
  void crud.load();
});

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () =>
    [
      route.query.keyword,
      route.query.q,
      route.query.deviceId,
      route.query.qOrderId,
      route.query.qSessionId,
      route.query.userId,
      route.query.payTradeNo,
      route.query.status,
      route.query.overdue,
      route.query.excludeZero,
      route.query.orderId,
      route.query.payChannel
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

onActivated(() => {
  void reloadFromRouteQuery();
});
</script>

<style scoped>
.discount {
  color: var(--el-color-danger);
  font-weight: 600;
}

.amount-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  line-height: 1.2;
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
.goods-cell {
  display: grid;
  gap: var(--space-1);
  width: 100%;
  text-align: center;
  justify-items: center;
  line-height: 1.35;
}
.goods-line {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-width: 0;
  max-width: 100%;
}
.goods-name {
  font-weight: 600;
  color: var(--layout-text, var(--el-text-color-primary));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}
.goods-qty {
  flex: 0 0 auto;
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-regular);
  font-size: var(--admin-font-size-sm);
}
.goods-meta {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.goods-thumb {
  width: 40px;
  height: 40px;
  object-fit: cover;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter);
}
.goods-thumb--empty {
  display: grid;
  place-items: center;
  font-size: var(--admin-font-size-xs);
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-lighter);
}
.muted {
  color: var(--el-text-color-secondary);
}
.amount-diff {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-table);
  line-height: 1.5;
}
.chase-banner {
  margin: 0 0 10px;
}
.hide-zero-hint {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-left: var(--space-1);
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 1px solid var(--el-border-color);
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-xs);
  line-height: 1;
  cursor: help;
  vertical-align: middle;
}
.is-overdue-age {
  color: var(--el-color-danger);
  font-weight: 600;
}
:deep(.el-table .is-unpaid-overdue > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-warning) 8%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
.status-tabs {
  margin: 0 0 10px;
}
.export-caret {
  opacity: 0.7;
  margin-left: 2px;
}
.section-title {
  margin: var(--space-4) 0 var(--space-2);
  font-size: var(--admin-font-size-menu);
}
.drawer-actions {
  margin-top: var(--space-3);
}
.order-timeline {
  margin-top: var(--space-2);
}
.partial-hint {
  margin: 0 0 10px;
  font-size: var(--admin-font-size-table);
  color: var(--el-text-color-secondary);
  line-height: 1.5;
}
.partial-reason {
  margin-bottom: var(--space-3);
}
/* 确认框脚部的预估金额：单独一行左对齐（金额是这一段里最该被看见的信息，不跟按钮抢右对齐） */
.batch-refund-alert {
  margin-bottom: var(--space-3);
}
.batch-refund-form :deep(.el-date-editor) {
  width: 100%;
}
.batch-refund-items {
  margin-top: var(--space-3);
}
.partial-estimate {
  margin-bottom: 10px;
  text-align: left;
  font-size: var(--admin-font-size-table);
  color: var(--el-color-warning);
}
</style>
