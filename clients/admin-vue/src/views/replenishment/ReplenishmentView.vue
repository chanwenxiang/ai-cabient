<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >补货调度<HelpTip
                content="路线 / 履约取证 / 临期下架；签到 GPS、用时与理货明细可核对现场履约。列表按服务端默认顺序，暂不支持按编号排序。"
                aria-label="补货调度范围"
            /></span>
          </div>
          <div class="kpi-tags">
            <button
              type="button"
              class="kpi-tag-btn"
              :aria-label="`待执行 ${kpiDisplay(plannedCount)}`"
            >
              <el-tag size="small" type="info">待执行 {{ kpiDisplay(plannedCount) }}</el-tag>
              >
            </button>
            <button
              type="button"
              class="kpi-tag-btn"
              :aria-label="`待处理设备 ${kpiDisplay(pendingTaskCount)}`"
            >
              <el-tag size="small" type="warning"
                >待处理设备 {{ kpiDisplay(pendingTaskCount) }}</el-tag
              >
              >
            </button>
            <button
              type="button"
              class="kpi-tag-btn"
              :aria-label="`已履约 ${kpiDisplay(fulfilledCount)}`"
            >
              <el-tag size="small" type="success">已履约 {{ kpiDisplay(fulfilledCount) }}</el-tag>
              >
            </button>
            <button
              type="button"
              class="kpi-tag-btn"
              data-testid="replenishment-expiry-kpi"
              :aria-label="expiryKpiFailed ? '临期加载失败，点击重试' : `临期 ${expiryKpiDisplay}`"
              :title="expiryKpiFailed ? '临期加载失败，点击重试' : '查看临期下架'"
              @click="goExpiryTab"
            >
              <el-tag size="small" type="danger">临期 {{ expiryKpiDisplay }}</el-tag>
            </button>
            <el-tag
              v-if="focusDeviceId"
              size="small"
              type="success"
              closable
              @close="clearDeviceFocus"
            >
              设备 {{ focusDeviceId }}
            </el-tag>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canEdit" type="primary" @click="openPlan">规划补货路线</el-button>
          <el-button
            v-if="canEdit && noOutboundTaskIds.length"
            type="warning"
            plain
            :loading="cancellingNoOutbound"
            data-testid="cancel-no-outbound-tasks"
            @click="cancelNoOutboundTasks"
            >清理无出库单任务({{ noOutboundTaskIds.length }})</el-button
          >
          <el-button v-hasPermi="['ops:replenishment:export']" @click="onExport">{{
            exportButtonLabel
          }}</el-button>
        </div>
      </div>
    </template>

    <div v-if="tabDescription" class="tab-desc-hint" data-testid="replenishment-tab-desc">
      <span>当前页</span>
      <HelpTip :content="tabDescription" aria-label="当前页用途说明" />
    </div>

    <el-tabs v-model="tab" v-stable-tabs @tab-change="onTabChange">
      <el-tab-pane label="补货路线" name="routes">
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchRoutes">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="routeKeyword"
              clearable
              placeholder="路线名称 / 路线编号 / 负责人编号"
              data-testid="replenishment-route-keyword-filter"
              @keyup.enter="searchRoutes"
              @clear="searchRoutes"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="searchRoutes">查询</el-button>
          </el-form-item>
        </el-form>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="crudRoutes"
              pref-key="routes"
              row-key="routeId"
              selectable
              :empty-text="routesEmptyText"
            >
              <el-table-column
                type="expand"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <div class="route-detail">
                    <div class="route-meta">
                      <span>计划日期：{{ row.plannedDate || '无' }}</span>
                      <span>负责人：{{ assigneeLabel(row.assigneeUserId) }}</span>
                      <span
                        >预计里程：{{
                          row.totalDistanceM ? `${row.totalDistanceM} 米` : '未计算'
                        }}</span
                      >
                    </div>
                    <!-- 嵌套子表自管横滚；勿挂 table-scroll/--h（未展开时 0 宽会被 fit 误测） -->
                    <div class="route-task-scroll">
                      <div class="route-task-scroll-inner">
                        <el-table
                          :data="sortedRouteTasks(row.tasks)"
                          size="small"
                          class="line-table"
                          empty-text=" "
                        >
                          <el-table-column label="任务" width="70" class-name="col-text">
                            <template #default="scope">
                              <span class="cell-id">{{ scope.row.taskId }}</span>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="设备"
                            min-width="110"
                            class-name="col-text"
                            label-class-name="col-text"
                          >
                            <template #default="scope">
                              {{ deviceName(scope.row.deviceId, scope.row.deviceName) }}
                              <el-tag
                                size="small"
                                :type="deviceOnline(scope.row.deviceId) ? 'success' : 'info'"
                                class="online-tag"
                                >{{
                                  displayLabel(
                                    'online_status',
                                    deviceOnline(scope.row.deviceId) ? 'ONLINE' : 'OFFLINE'
                                  )
                                }}</el-tag
                              >
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="设备ID"
                            min-width="100"
                            align="center"
                            class-name="col-status"
                            label-class-name="col-status"
                          >
                            <template #default="scope">
                              <span class="mono">{{ scope.row.deviceId }}</span>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="任务状态"
                            width="92"
                            align="center"
                            class-name="col-status"
                            label-class-name="col-status"
                          >
                            <template #default="scope">
                              <el-tag :type="dictTagType(scope.row.status)" size="small">
                                {{ dictLabel('replenishment_task_status', scope.row.status) }}
                              </el-tag>
                              <el-tag
                                v-if="(scope.row.unassignedRestockLines ?? 0) > 0"
                                type="danger"
                                size="small"
                                effect="plain"
                              >
                                待分配 {{ scope.row.unassignedRestockLines }}
                              </el-tag>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="人员"
                            min-width="120"
                            align="center"
                            class-name="col-status"
                            label-class-name="col-status"
                          >
                            <template #default="scope">
                              <span>{{
                                assigneeLabel(scope.row.assigneeUserId || row.assigneeUserId, '无')
                              }}</span>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="签到"
                            min-width="124"
                            align="center"
                            class-name="col-status"
                            label-class-name="col-status"
                          >
                            <template #default="scope">
                              <div class="check-in-cell">
                                <el-tag
                                  :type="scope.row.checkInAt ? 'success' : 'info'"
                                  size="small"
                                >
                                  {{ scope.row.checkInAt ? '已签到' : '未签到' }}
                                </el-tag>
                                <el-tag
                                  v-if="scope.row.checkInAt && !checkInHasGps(scope.row)"
                                  size="small"
                                  type="warning"
                                  effect="plain"
                                  >无定位</el-tag
                                >
                                <small v-else-if="formatCheckInGps(scope.row)" class="gps-text">{{
                                  formatCheckInGps(scope.row)
                                }}</small>
                                <small v-if="formatCheckInDistance(scope.row)" class="gps-text">{{
                                  formatCheckInDistance(scope.row)
                                }}</small>
                              </div>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="用时"
                            width="70"
                            align="center"
                            class-name="col-status"
                            label-class-name="col-status"
                          >
                            <template #default="scope">{{
                              formatTaskDuration(scope.row)
                            }}</template>
                          </el-table-column>
                          <el-table-column label="完成" width="122" class-name="col-text">
                            <template #default="scope">
                              <span class="cell-datetime">{{
                                scope.row.completedAt ? formatDateTime(scope.row.completedAt) : '无'
                              }}</span>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="出库单"
                            width="70"
                            class-name="col-text"
                            label-class-name="col-text"
                          >
                            <template #default="scope">
                              <el-link
                                v-if="scope.row.outboundId"
                                type="primary"
                                :underline="false"
                                title="去仓库·出库单查看"
                                @click.stop="goWarehouseOutbound(scope.row.outboundId)"
                                >{{ scope.row.outboundId }}</el-link
                              >
                              <span v-else class="muted">现场</span>
                            </template>
                          </el-table-column>
                          <el-table-column
                            label="操作"
                            :width="canEdit ? 320 : 70"
                            align="center"
                            class-name="col-action"
                            fixed="right"
                          >
                            <template #default="scope">
                              <el-button
                                v-if="auth.hasPerm('ops:device:video')"
                                link
                                type="primary"
                                @click.stop="openRestockVideos(scope.row)"
                                >补货视频</el-button
                              >
                              <el-button
                                v-if="canEdit && canOpenRestock(scope.row)"
                                link
                                type="primary"
                                :loading="openDoorLoading === scope.row.taskId"
                                @click.stop="openRestockDoor(scope.row)"
                                >{{
                                  deviceSalesLocked(scope.row.deviceId) ? '开门(停售)' : '开门'
                                }}</el-button
                              >
                              <span
                                v-else-if="canEdit && openDoorHint(scope.row) !== '无'"
                                class="muted"
                                >{{ openDoorHint(scope.row) }}</span
                              >
                              <el-button
                                v-if="canEdit && canCancelEmptyTask(scope.row)"
                                link
                                type="danger"
                                :loading="cancelTaskLoading === scope.row.taskId"
                                data-testid="cancel-empty-task"
                                @click.stop="cancelEmptyTask(scope.row)"
                                >取消</el-button
                              >
                              <el-button
                                v-if="canEdit && canReassignReplenishmentTask(scope.row.status)"
                                link
                                type="primary"
                                data-testid="reassign-task"
                                @click.stop="openReassign(scope.row, row.assigneeUserId)"
                                >转派</el-button
                              >
                            </template>
                          </el-table-column>
                          <template #empty
                            ><el-empty
                              v-if="listHydrated && !crudRoutes.loading"
                              description="该路线暂无设备任务"
                              :image-size="48"
                          /></template>
                        </el-table>
                      </div>
                    </div>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="路线" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.routeName || '无' }}</template>
              </el-table-column>
              <el-table-column prop="routeId" label="路线ID" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <span class="mono">{{ row.routeId }}</span>
                </template>
              </el-table-column>
              <el-table-column
                label="设备数"
                width="88"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ row.tasks?.length || 0 }}</template>
              </el-table-column>
              <el-table-column
                align="center"
                prop="plannedDate"
                label="计划日期"
                width="120"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column
                label="状态"
                width="110"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag :type="dictTagType(row.status)" size="small">
                    {{ dictLabel('replenishment_route_status', row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column
                v-if="showRouteCancelColumn"
                label="操作"
                width="100"
                align="center"
                class-name="col-action"
                fixed="right"
              >
                <template #default="{ row }">
                  <el-button
                    v-if="canCancelEmptyRoute(row)"
                    link
                    type="danger"
                    :loading="cancelRouteLoading === row.routeId"
                    data-testid="cancel-empty-route"
                    @click="cancelEmptyRoute(row)"
                    >{{ row.status === 'CANCELLED' ? '收口脏出库' : '取消空路线' }}</el-button
                  >
                </template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="履约记录" name="fulfillment">
        <InlineNotice
          v-if="focusRequestId"
          type="info"
          :closable="false"
          show-icon
          style="margin-bottom: 12px"
          data-testid="replenishment-request-focus"
          :title="`定位商户要货单 ${focusRequestId}：已切到履约记录并按该编号筛选（备注含要货单号的任务）`"
        />
        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="searchFulfillment"
        >
          <el-form-item label="状态" class="filter-item-sm">
            <el-select
              v-model="fulfillmentStatus"
              clearable
              placeholder="全部"
              @change="onFulfillmentStatusChange"
            >
              <!-- 工作台「待补货」下钻口径：待执行+进行中，须与计数同源（后端 status=OPEN） -->
              <el-option label="待处理（待执行+进行中）" value="OPEN" />
              <el-option
                v-for="item in dictOptions('replenishment_task_status')"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item> </el-form-item>
          <el-form-item label="关键词" class="filter-item-grow">
            <el-checkbox v-model="fulfillmentUnassignedOnly" @change="searchFulfillment">
              仅含待分配行
            </el-checkbox>
            <el-input
              v-model="fulfillmentKeyword"
              clearable
              placeholder="设备 / 任务"
              @keyup.enter="searchFulfillment"
              @clear="searchFulfillment"
            />
          </el-form-item>
        </el-form>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <el-table
              ref="fulfillmentTableRef"
              v-loading="isTabLoading('fulfillment')"
              :data="pagedFulfillment"
              stripe
              border
              class="report-table"
              empty-text=" "
              row-key="taskId"
              @selection-change="onFulfillmentSelectionChange"
            >
              <template #empty
                ><el-empty
                  v-if="listHydrated && !isTabLoading('fulfillment')"
                  :description="fulfillmentEmptyText"
              /></template>
              <el-table-column
                type="selection"
                width="48"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column prop="taskId" label="任务" width="88" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-id">{{ row.taskId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="设备" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <button type="button" class="link-cell" @click="goDevice(row.deviceId)">
                    {{ deviceName(row.deviceId, row.deviceName) }}
                  </button>
                </template>
              </el-table-column>
              <el-table-column label="设备ID" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-id">{{ row.deviceId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="路线" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.routeName || row.routeId || '无' }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="148"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <div class="status-stack">
                    <el-tag :type="dictTagType(row.status)" size="small">
                      {{ dictLabel('replenishment_task_status', row.status) }}
                    </el-tag>
                    <el-tag
                      v-if="(row.unassignedRestockLines ?? 0) > 0"
                      type="danger"
                      size="small"
                      effect="plain"
                    >
                      待分配 {{ row.unassignedRestockLines }}
                    </el-tag>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                label="人员"
                min-width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span>{{ assigneeLabel(row.assigneeUserId, '无') }}</span>
                </template>
              </el-table-column>
              <el-table-column
                label="签到 / GPS"
                min-width="160"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">
                  <div class="check-in-cell">
                    <span class="cell-datetime">{{
                      row.checkInAt ? formatDateTime(row.checkInAt) : '未签到'
                    }}</span>
                    <small
                      v-if="formatCheckInGps(row)"
                      class="gps-text"
                      :class="{ 'gps-missing': row.checkInAt && !checkInHasGps(row) }"
                      >{{ formatCheckInGps(row) }}</small
                    >
                    <small v-if="formatCheckInDistance(row)" class="gps-text">{{
                      formatCheckInDistance(row)
                    }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column
                label="用时"
                width="88"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ formatTaskDuration(row) }}</template>
              </el-table-column>
              <el-table-column
                align="center"
                label="完成时间"
                width="168"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span class="cell-datetime">{{
                    row.completedAt ? formatDateTime(row.completedAt) : '无'
                  }}</span>
                </template>
              </el-table-column>
              <el-table-column
                label="出库单"
                width="90"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">
                  <el-link
                    v-if="row.outboundId"
                    type="primary"
                    :underline="false"
                    title="去仓库·出库单查看"
                    @click="goWarehouseOutbound(row.outboundId)"
                    >{{ row.outboundId }}</el-link
                  >
                  <span v-else class="muted">暂无</span>
                </template>
              </el-table-column>
              <el-table-column label="备注" min-width="140" class-name="col-text">
                <template #default="{ row }">
                  <span
                    class="cell-ellipsis"
                    :title="
                      formatTaskNotesBrief(row.notes) === '暂无'
                        ? ''
                        : formatTaskNotesBrief(row.notes)
                    "
                    >{{ formatTaskNotesBrief(row.notes) }}</span
                  >
                </template>
              </el-table-column>
              <el-table-column
                v-if="canEdit"
                label="操作"
                width="90"
                align="center"
                class-name="col-action"
                fixed="right"
              >
                <template #default="{ row }">
                  <el-button
                    v-if="canReassignReplenishmentTask(row.status)"
                    link
                    type="primary"
                    data-testid="reassign-task-fulfillment"
                    @click="openReassign(row)"
                    >转派</el-button
                  >
                </template>
              </el-table-column>
            </el-table>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane label="临期下架" name="expiry">
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchExpiry">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="expiryKeyword"
              clearable
              placeholder="设备 / 商品编号 / 批次 / 任务号"
              data-testid="replenishment-expiry-keyword-filter"
              @keyup.enter="searchExpiry"
              @clear="searchExpiry"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="searchExpiry">查询</el-button>
          </el-form-item>
        </el-form>
        <div class="tab-toolbar">
          <el-alert
            type="warning"
            :closable="false"
            show-icon
            title="临期批次建议优先下架或换新；勾选多行可批量生成，同柜合并一条路线，生成后停留在本页签。"
            class="expiry-hint"
          />
          <!-- B7 批量：勾选走 CrudTable 现有机制，同柜合并由服务端保证 -->
          <el-button
            v-if="canEdit"
            type="danger"
            plain
            :disabled="!crudExpiry.selectedKeys.length"
            :loading="expiryBatchActing"
            @click="batchCreateFromExpiry('PULL_OFF')"
            >批量下架任务（{{ crudExpiry.selectedKeys.length }}）</el-button
          >
          <el-button
            v-if="canEdit"
            type="primary"
            plain
            :disabled="!crudExpiry.selectedKeys.length"
            :loading="expiryBatchActing"
            @click="batchCreateFromExpiry('RESTOCK')"
            >批量补货任务（{{ crudExpiry.selectedKeys.length }}）</el-button
          >
        </div>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="crudExpiry"
              pref-key="expiry"
              row-key="taskId"
              selectable
              :empty-text="expiryEmptyText"
            >
              <el-table-column label="设备" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <button type="button" class="link-cell" @click="goDevice(row.deviceId)">
                    {{ deviceName(row.deviceId, row.deviceName) }}
                  </button>
                </template>
              </el-table-column>
              <el-table-column label="设备ID" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-id">{{ row.deviceId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="商品" min-width="140" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-ellipsis" :title="expirySkuName(row)">{{
                    expirySkuName(row)
                  }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="skuId"
                label="商品 SKU"
                min-width="120"
                class-name="col-text"
              />
              <el-table-column prop="batchNo" label="批次" min-width="120" class-name="col-text" />
              <el-table-column prop="lotId" label="批次 ID" min-width="120" class-name="col-text" />
              <el-table-column
                prop="quantity"
                label="数量"
                width="80"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column label="原因" min-width="160" class-name="col-text">
                <template #default="{ row }">{{
                  displayLabel('pull_off_reason', row.reason, '—')
                }}</template>
              </el-table-column>
              <el-table-column
                label="状态"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" type="warning">{{
                    displayLabel('exception_status', row.status, '—')
                  }}</el-tag>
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
                label="操作"
                width="240"
                align="center"
                class-name="col-action"
                fixed="right"
              >
                <template #default="{ row }">
                  <el-button
                    v-if="canEdit"
                    link
                    type="danger"
                    :loading="expiryActingId === row.taskId"
                    @click="createFromExpiry(row, 'PULL_OFF')"
                    >下架任务</el-button
                  >
                  <el-tooltip
                    :disabled="expiryRestockEnabled(row)"
                    content="补货余量不足，请先下架腾出库存后再补货"
                    placement="top"
                  >
                    <span class="expiry-restock-wrap">
                      <el-button
                        v-if="canEdit"
                        link
                        type="primary"
                        :disabled="!expiryRestockEnabled(row)"
                        :loading="expiryActingId === row.taskId"
                        @click="createFromExpiry(row, 'RESTOCK')"
                        >补货任务</el-button
                      >
                    </span>
                  </el-tooltip>
                  <el-button link type="primary" @click="goWarehouse(row.deviceId)">仓库</el-button>
                </template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>
    <!-- 共享分页器仅服务未迁壳的履约记录 tab；其余 tab 由 CrudTable 内建分页 -->
    <PagePager
      v-if="tab === 'fulfillment'"
      :hydrated="listHydrated"
      v-model:current-page="page"
      v-model:page-size="size"
      :total="tabTotal"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next"
      background
      @current-change="onPagerChange"
      @size-change="onPagerSizeChange"
    />

    <ReplenishmentPlanRouteDialog
      :model-value="planDialog"
      v-model:plan-form="planForm"
      :plan-saving="planSaving"
      :assignee-loading="assigneeLoading"
      :assignee-options="assigneeOptions"
      :devices="devices"
      :assignee-option-label="assigneeOptionLabel"
      :plan-device-label="planDeviceLabel"
      @update:model-value="setPlanDialog"
      @create="createPlan"
      @go-stock-health="goStockHealthFromPlan"
    />
    <el-dialog v-model="reassignDialog" title="转派补货任务" width="440px" destroy-on-close>
      <el-form label-width="96px">
        <el-form-item label="任务">
          <span>{{ reassignTargetTaskId }}（{{ reassignDeviceLabel }}）</span>
        </el-form-item>
        <el-form-item label="当前处理人">
          <span>{{ assigneeLabel(reassignCurrentAssigneeId, '无') }}</span>
        </el-form-item>
        <el-form-item label="新处理人" required>
          <el-select
            v-model="reassignForm.assigneeUserId"
            filterable
            clearable
            :loading="assigneeLoading"
            placeholder="选择在职补货人员"
            style="width: 100%"
            data-testid="reassign-assignee-select"
          >
            <el-option
              v-for="op in reassignAssigneeOptions"
              :key="op.userId"
              :label="assigneeOptionLabel(op)"
              :value="op.userId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="转派原因">
          <el-input
            v-model="reassignForm.reason"
            type="textarea"
            :rows="2"
            maxlength="200"
            show-word-limit
            placeholder="如：原处理人离职/请假（选填，留痕审计）"
          />
        </el-form-item>
        <div v-if="reassignCheckedIn" class="reassign-hint">
          该任务已签到：转派将清签到并关闭原处理人开门会话，新处理人需重新签到
        </div>
      </el-form>
      <template #footer>
        <el-button @click="reassignDialog = false">取消</el-button>
        <el-button
          type="primary"
          :loading="reassignSaving"
          :disabled="!reassignForm.assigneeUserId"
          data-testid="reassign-submit"
          @click="submitReassign"
          >确认转派</el-button
        >
      </template>
    </el-dialog>
    <RestockVideoDialog ref="restockVideoDialog" />
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import RestockVideoDialog from '@/components/replenishment/RestockVideoDialog.vue';
import CrudTable from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import PagePager from '@/components/PagePager.vue';
// R10: ResizableDrawer unused
import { useAdminListTable } from '@/composables/useAdminListTable';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useReplenishmentTaskActions } from '@/composables/replenishment/useReplenishmentTaskActions';
import { useReplenishmentRoutePlanning } from '@/composables/replenishment/useReplenishmentRoutePlanning';
import ReplenishmentPlanRouteDialog from '@/components/replenishment/ReplenishmentPlanRouteDialog.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { csvFileName } from '@/utils/csv';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { dictLabel, dictOptions, dictTagType, displayLabel } from '@aicabinet/shared-dict';
import {
  formatDateTime,
  formatReplenRequestProduct as _formatReplenRequestProduct
} from '@aicabinet/shared-uni/format';
import { canReassignReplenishmentTask } from '../../utils/replenishment-reassign';
import { expiryKpiText } from '@/utils/stock-health-display';
import { shouldPreloadExpiryKpi } from '@/utils/expiry-kpi-preload';

import InlineNotice from '@/components/InlineNotice.vue';
// eslint-disable-next-line @typescript-eslint/no-explicit-any -- 多 tab 动态行，字段随业务表变化
type Row = Record<string, any>;

const route = useRoute();
const router = useRouter();
const { goPath } = useNavAccess();
const auth = useAuthStore();
const canEdit = computed(() => auth.hasPerm('ops:replenishment:edit'));

// 服务端分页列表不做本地排序（只排当前页是假顺序）；路线展开行内任务为全量子集，可本地按任务号排

function sortedRouteTasks(tasks: Row[] | undefined | null): Row[] {
  return sortByPrimaryKey(tasks || [], 'taskId', 'asc');
}

const loadingTabs = ref(new Set<string>());
const listHydrated = ref(false);
const loadSeq = createLoadSeq();
/** 每个 tab 的在途加载数（loadTab finally：loading 清理不受过时守卫影响） */
const tabLoadInflight = new Map<string, number>();

function isTabLoading(name: string) {
  return loadingTabs.value.has(name);
}

function markTabsLoading(names: string[], on: boolean) {
  const next = new Set(loadingTabs.value);
  for (const name of names) {
    if (on) next.add(name);
    else next.delete(name);
  }
  loadingTabs.value = next;
}

const expiryActingId = ref<number | null>(null);
const expiryBatchActing = ref(false);
/** B7 商品名列：临期 DTO 只有 skuId，按目录 join 名称（拉不到时回退 skuId，不阻塞列表） */
const expirySkuNames = ref<Record<string, string>>({});
let expirySkuNamesLoaded = false;
async function loadExpirySkuNames() {
  if (expirySkuNamesLoaded) return;
  expirySkuNamesLoaded = true;
  try {
    const data = await api.request<{ items?: Row[] } | Row[]>(
      AdminEndpoints.skusCatalogPage,
      'GET'
    );
    const items = Array.isArray(data) ? data : data?.items || [];
    const map: Record<string, string> = {};
    for (const item of items) {
      if (item?.skuId) map[String(item.skuId)] = String(item.skuName || item.skuId);
    }
    expirySkuNames.value = map;
  } catch {
    expirySkuNames.value = {};
  }
}
function expirySkuName(row: Row) {
  return row?.skuName || expirySkuNames.value[String(row?.skuId || '')] || row?.skuId || '—';
}

type BatchExpiryResult = { taskId: number; ok: boolean; message: string; routeId?: number };

/** B7 批量生成：同柜合并一条路线（服务端），逐条结果，停留在临期页签。 */
async function batchCreateFromExpiry(lineType: 'PULL_OFF' | 'RESTOCK') {
  const taskIds = crudExpiry.selectedKeys.map(Number).filter((n) => Number.isFinite(n) && n > 0);
  if (!taskIds.length || expiryBatchActing.value) return;
  expiryBatchActing.value = true;
  try {
    const results = await api.request<BatchExpiryResult[]>(
      AdminEndpoints.expiryAlertsBatchCreate,
      'POST',
      { taskIds, lineType }
    );
    const ok = results.filter((r) => r.ok);
    const failed = results.filter((r) => !r.ok);
    const routes = new Set(ok.map((r) => r.routeId).filter(Boolean)).size;
    if (!failed.length) {
      ElMessage.success(`已生成 ${ok.length} 行（合并为 ${routes} 条路线），仍停留在临期页签`);
    } else {
      ElMessage.warning(
        `成功 ${ok.length} 行（${routes} 条路线），失败 ${failed.length} 行：${failed
          .slice(0, 3)
          .map((r) => r.message)
          .join('；')}${failed.length > 3 ? '…' : ''}`
      );
    }
    crudExpiry.clearSelection();
    await crudExpiry.load();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '批量生成失败');
  } finally {
    expiryBatchActing.value = false;
  }
}
const tab = ref('routes');

/** 每个 tab 的一句用途说明（补货域新手导航；改 tab 语义时同步改这里） */
const TAB_DESC: Record<string, string> = {
  routes: '补货路线与任务：把缺货设备串成路线并生成补货任务，派给现场人员执行',
  fulfillment: '履约记录：签到 GPS、用时与现场照片，核对补货是否真实完成',
  expiry: '临期下架：仓库里临近有效期的批次，建议优先下架或换新'
};
const tabDescription = computed(() => TAB_DESC[tab.value] || '');
const SERVER_PAGINATED_TABS = new Set(['routes', 'fulfillment', 'expiry']);
const tabTotals = ref<Record<string, number>>({});
const summary = ref({
  pendingTaskCount: 0,
  fulfilledTaskCount: 0,
  plannedRouteCount: 0
});
/** KPI 汇总加载态：未加载显…、失败显—，不得把失败/未加载假报成 0 */
const summaryLoaded = ref(false);
const summaryFailed = ref(false);
function kpiDisplay(value: number): string {
  if (summaryFailed.value) return '—';
  return summaryLoaded.value ? String(value) : '…';
}
const page = ref(1);
const size = ref(20);
const focusDeviceId = ref('');
const focusRequestId = ref('');
const fulfillmentStatus = ref('');
/** 路线/临期关键词（后端 keyword，与设备焦点取交集；履约关键词仍走 fulfillmentKeyword）。 */
const routeKeyword = ref('');
const expiryKeyword = ref('');
const routes = ref<Row[]>([]);
const fulfillmentTasksList = ref<Row[]>([]);
const devices = ref<Row[]>([]);
const expiryAlerts = ref<Row[]>([]);

const plannedCount = computed(() => summary.value.plannedRouteCount);
const pendingTaskCount = computed(() => summary.value.pendingTaskCount);

const {
  tableRef: fulfillmentTableRef,
  keyword: fulfillmentKeyword,
  onSelectionChange: onFulfillmentSelectionChange,
  pickSelected: pickFulfillment,
  hasSelection: fulfillmentHasSelection,
  exportButtonLabel: fulfillmentExportLabel,
  clearSelection: clearFulfillmentSelection
} = useAdminListTable<Row>((r) => r.taskId);

const fulfilledCount = computed(() => summary.value.fulfilledTaskCount);
/**
 * 临期 KPI 用服务端总数（当前页条数会随分页变化）。
 * 此前总数只在进入临期页签时才拉，默认路线页签下 KPI 永久显「…」；
 * 现在非临期页签加载时预拉 size=1 取 total（见 loadExpiryKpi），
 * 失败显「—」且可点 KPI 重试，不再永久占位。
 */
const expiryKpiFailed = ref(false);
// 预拉节流戳（判据见 shouldPreloadExpiryKpi）：成功/尝试时间 + 对应焦点口径 + 在途焦点。
// 临期列表拉成功同样打成功戳；临期动作后列表重拉刷新戳，不被 TTL 挡住。
let expiryKpiLoadedAt: number | null = null;
let expiryKpiLoadedFocus: string | null = null;
let expiryKpiAttemptAt: number | null = null;
let expiryKpiAttemptFocus: string | null = null;
let expiryKpiInflightFocus: string | null = null;
const expiryKpiDisplay = computed(() =>
  expiryKpiText(tabTotals.value.expiry, expiryKpiFailed.value)
);
const fulfillmentEmptyText = computed(() => {
  if (focusDeviceId.value.trim()) return `设备 ${focusDeviceId.value} 暂无履约记录`;
  if (fulfillmentStatus.value) return '当前筛选下暂无履约记录';
  return '暂无履约记录';
});
const routesEmptyText = computed(() =>
  routeKeyword.value.trim()
    ? `没有匹配「${routeKeyword.value.trim()}」的补货路线`
    : focusDeviceId.value.trim()
      ? `设备 ${focusDeviceId.value} 暂无关联补货路线`
      : '暂无补货路线'
);
const expiryEmptyText = computed(() =>
  expiryKeyword.value.trim()
    ? `没有匹配「${expiryKeyword.value.trim()}」的临期下架任务`
    : '当前无临期下架任务'
);

const tabTotal = computed(() => {
  if (SERVER_PAGINATED_TABS.has(tab.value)) {
    return tabTotals.value[tab.value] || 0;
  }
  return 0;
});

const pagedFulfillment = computed(() => fulfillmentTasksList.value);

watch([focusDeviceId, fulfillmentStatus], () => {
  page.value = 1;
  if (SERVER_PAGINATED_TABS.has(tab.value)) {
    void loadTab(tab.value, true);
  }
});

// ── 主列表状态机统一交给 CrudTable（分页 / 多选 / 升降序 / 竞态 / 空态 内建）────────────
// 首查依赖 onMounted 应用路由查询参数（tab / deviceId / plan），故全部 autoLoad:false，由 loadTab 显式首查。
// 履约记录 tab 仍是原 el-table（关键词 / 「仅待分配」由后端过滤后下发，total 即过滤后的行数）。
function replenishmentPageQuery(
  params: { page: number; size: number },
  extra?: Record<string, string>
) {
  const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
  if (extra) {
    for (const [key, value] of Object.entries(extra)) {
      if (value) q.set(key, value);
    }
  }
  return q;
}

const appliedRouteFilter = ref({ keyword: '', deviceId: '' });
const crudRoutes = useCrudTable<Row>({
  rowKey: (r) => r.routeId,
  errorMessage: '补货数据加载失败',
  autoLoad: false,
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
  fetchPage: async (params) => {
    await loadSummary();
    const extra: Record<string, string> = {};
    appliedRouteFilter.value = {
      keyword: routeKeyword.value.trim(),
      deviceId: focusDeviceId.value.trim()
    };
    if (appliedRouteFilter.value.deviceId) extra.deviceId = appliedRouteFilter.value.deviceId;
    if (appliedRouteFilter.value.keyword) extra.keyword = appliedRouteFilter.value.keyword;
    const data = await api.request<{ items: Row[]; total: number }>(
      AdminEndpoints.replenishmentRoutes(replenishmentPageQuery(params, extra)),
      'GET'
    );
    routes.value = data.items || [];
    tabTotals.value = { ...tabTotals.value, routes: Number(data.total) || 0 };
    return data;
  }
});

const crudExpiry = useCrudTable<Row>({
  rowKey: (r) => r.taskId || `${r.deviceId}-${r.lotId}-${r.skuId}`,
  errorMessage: '临期告警加载失败',
  autoLoad: false,
  fetchPage: async (params) => {
    await loadSummary();
    void loadExpirySkuNames();
    const extra: Record<string, string> = {};
    // 与其它页签一致走服务端 deviceId 过滤：原先拉回一页再前端 filter，
    // total 仍是全量 ⇒ 从设备详情下钻时「显示 N 条 / 共 M 条」不符且翻页大面积空。
    const focusAtFetch = focusDeviceId.value.trim();
    if (focusAtFetch) extra.deviceId = focusAtFetch;
    if (expiryKeyword.value.trim()) extra.keyword = expiryKeyword.value.trim();
    let data: { items: Row[]; total: number };
    try {
      data = await api.request<{ items: Row[]; total: number }>(
        AdminEndpoints.expiryAlerts(replenishmentPageQuery(params, extra)),
        'GET'
      );
    } catch (e) {
      // 临期列表失败须同步 KPI 失败态，否则顶栏仍显旧数/永久「…」
      expiryKpiFailed.value = true;
      throw e;
    }
    const rows = data.items || [];
    expiryAlerts.value = rows;
    tabTotals.value = { ...tabTotals.value, expiry: Number(data.total) || 0 };
    expiryKpiFailed.value = false;
    expiryKpiLoadedAt = Date.now();
    expiryKpiLoadedFocus = focusAtFetch;
    return { items: rows, total: Number(data.total) || 0 };
  }
});

/**
 * 临期 KPI 预拉：与临期页签同一端点/同一 deviceId 焦点口径，只取服务端 total。
 * 口径是 OPEN 临期下架任务数，与工作台缺货 SHORTAGE（断货+低库存、不含临期）
 * 及库存健康 NEAR_EXPIRY 批次行均不同，不合并计数。
 */
async function loadExpiryKpi() {
  const focus = focusDeviceId.value.trim();
  // 节流：切页签/翻页连触发 loadTab 时，TTL 内同口径成功结果复用，不连发预拉
  if (
    !shouldPreloadExpiryKpi(
      {
        focus,
        lastLoadedAt: expiryKpiLoadedAt,
        lastLoadedFocus: expiryKpiLoadedFocus,
        lastAttemptAt: expiryKpiAttemptAt,
        lastAttemptFocus: expiryKpiAttemptFocus,
        failed: expiryKpiFailed.value,
        inflightFocus: expiryKpiInflightFocus
      },
      Date.now()
    )
  ) {
    return;
  }
  const seq = loadSeq.begin('loadExpiryKpi');
  expiryKpiAttemptAt = Date.now();
  expiryKpiAttemptFocus = focus;
  expiryKpiInflightFocus = focus;
  const extra: Record<string, string> = {};
  if (focus) extra.deviceId = focus;
  try {
    const data = await api.request<{ items: Row[]; total: number }>(
      AdminEndpoints.expiryAlerts(replenishmentPageQuery({ page: 0, size: 1 }, extra)),
      'GET'
    );
    if (!loadSeq.isCurrent(seq, 'loadExpiryKpi')) return;
    if (focus !== focusDeviceId.value.trim()) return;
    tabTotals.value = { ...tabTotals.value, expiry: Number(data.total) || 0 };
    expiryKpiFailed.value = false;
    expiryKpiLoadedAt = Date.now();
    expiryKpiLoadedFocus = focus;
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadExpiryKpi')) return;
    if (focus !== focusDeviceId.value.trim()) return;
    // 已切到临期页签时以列表请求成败为准，旧预拉失败不盖掉新状态
    if (tab.value === 'expiry') return;
    expiryKpiFailed.value = true;
  } finally {
    if (expiryKpiInflightFocus === focus) expiryKpiInflightFocus = null;
  }
}

/**
 * 点临期 KPI 进临期页签。已在该页签且列表已成功加载时不重拉
 * （KPI 是导航不是刷新，刷新走工具行；此前已在页签也整表重拉一遍）；
 * 刚失败/尚未加载则重拉列表即重试，保留失败重试语义；加载中不重复发。
 */
function goExpiryTab() {
  if (tab.value !== 'expiry') {
    tab.value = 'expiry';
    onTabChange();
  } else if ((expiryKpiFailed.value || !crudExpiry.hydrated) && !crudExpiry.loading) {
    void loadTab('expiry', true);
  }
}

const exportButtonLabel = computed(() => {
  if (tab.value === 'expiry') return crudExpiry.exportButtonLabel;
  if (tab.value === 'fulfillment') return fulfillmentExportLabel.value;
  return crudRoutes.exportButtonLabel;
});

const { onExport: exportRoutes } = useListCsv({
  filePrefix: '补货路线',
  scope: () => ({ total: crudRoutes.total, selected: crudRoutes.hasSelection }),
  headers: ['路线编号', '路线名称', '设备数', '计划日期', '状态'],
  toRows: () =>
    crudRoutes
      .pickSelected(crudRoutes.items)
      .map((row) => [
        row.routeId,
        row.routeName || '',
        row.tasks?.length || 0,
        row.plannedDate || '',
        dictLabel('replenishment_route_status', row.status)
      ])
});

const { onExport: exportFulfillment } = useListCsv({
  filePrefix: '履约记录',
  scope: () => ({
    total: tabTotals.value.fulfillment || fulfillmentTasksList.value.length,
    selected: fulfillmentHasSelection.value
  }),
  headers: [
    '任务',
    '设备编号',
    '设备名称',
    '路线',
    '状态',
    '人员',
    '签到时间',
    'GPS',
    '距柜机',
    '用时',
    '完成时间'
  ],
  toRows: () =>
    pickFulfillment(fulfillmentTasksList.value).map((row) => [
      row.taskId,
      row.deviceId || '',
      deviceName(row.deviceId, row.deviceName),
      row.routeName || row.routeId || '',
      dictLabel('replenishment_task_status', row.status),
      row.assigneeUserId || '',
      row.checkInAt ? formatDateTime(row.checkInAt) : '',
      formatCheckInGps(row),
      formatCheckInDistance(row),
      formatTaskDuration(row),
      row.completedAt ? formatDateTime(row.completedAt) : ''
    ])
});

const { onExport: exportExpiry } = useListCsv({
  filePrefix: '临期下架',
  scope: () => ({ total: crudExpiry.total, selected: crudExpiry.hasSelection }),
  headers: ['任务', '设备', 'SKU', '批次', '批次ID', '数量', '原因', '状态', '创建时间'],
  // 导出与表格同一函数同一兜底：原先状态列落裸码、原因列空值谎报「临期」，两处口径对不上。
  toRows: () =>
    crudExpiry
      .pickSelected(crudExpiry.items)
      .map((row) => [
        row.taskId,
        row.deviceId,
        row.skuId,
        row.batchNo || '',
        row.lotId || '',
        row.quantity,
        displayLabel('pull_off_reason', row.reason, '—'),
        displayLabel('exception_status', row.status, '—'),
        formatDateTime(row.createdAt)
      ])
});

async function exportRoutesFull() {
  try {
    const q = new URLSearchParams();
    if (appliedRouteFilter.value.keyword) q.set('keyword', appliedRouteFilter.value.keyword);
    if (appliedRouteFilter.value.deviceId) q.set('deviceId', appliedRouteFilter.value.deviceId);
    const url = AdminEndpoints.replenishmentRoutesExport + (q.toString() ? `?${q.toString()}` : '');
    notifyExportResult(await downloadAuthFile(url, csvFileName('补货路线')));
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}

async function exportRoutesTab() {
  // pickSelected 空选返回整页，不能拿它判「有勾选」：无勾选必须走服务端全量，
  // 全选本页也只导勾选（与按钮「导出选中 (N)」一致）
  if (crudRoutes.hasSelection) {
    exportRoutes();
    return;
  }
  await exportRoutesFull();
}

async function onExport() {
  if (tab.value === 'expiry') {
    exportExpiry();
    return;
  }
  if (tab.value === 'fulfillment') {
    exportFulfillment();
    return;
  }
  await exportRoutesTab();
}

function currentAssigneeId(): number | null {
  const id = Number(auth.userId || localStorage.getItem('admin_userId') || 0);
  // P2：拿不到登录用户时返回 null 由调用方校验，绝不能静默兜底成 userId=1 误写负责人
  return Number.isFinite(id) && id > 0 ? id : null;
}

/** Prefer API snapshot name; fall back to the device reference list. */
function isGarbledDeviceName(name?: string | null): boolean {
  const s = name != null ? String(name).trim() : '';
  if (!s) return true;
  // UTF-8 误读/损坏常见：全问号、替换符、大量不可打印字符
  if (/[\uFFFD]/.test(s) || /^\?+$/.test(s) || /\?{3,}/.test(s)) return true;
  if (/^[\x00-\x08\x0B\x0C\x0E-\x1F]+$/.test(s)) return true;
  return false;
}

function deviceName(deviceId?: string, snapshot?: string | null) {
  const snap = snapshot != null ? String(snapshot).trim() : '';
  if (snap && !isGarbledDeviceName(snap)) return snap;
  const id = deviceId != null ? String(deviceId) : '';
  if (!id) return '无';
  const fromDevices = devices.value.find((item) => item.deviceId === id)?.deviceName;
  if (fromDevices && !isGarbledDeviceName(fromDevices)) return fromDevices;
  return id;
}

function goDevice(deviceId?: string) {
  if (!deviceId) return;
  goPath(`/devices/${encodeURIComponent(deviceId)}`);
}

function syncRouteQuery() {
  const query: Record<string, string> = { tab: tab.value };
  if (focusDeviceId.value.trim()) query.deviceId = focusDeviceId.value.trim();
  if (focusRequestId.value.trim()) query.requestId = focusRequestId.value.trim();
  // 履约筛选进 URL：工作台深链 status=OPEN / keyword=taskId 刷新、切 tab 回来不丢失
  if (tab.value === 'fulfillment' && fulfillmentStatus.value) {
    query.status = fulfillmentStatus.value;
  }
  if (tab.value === 'fulfillment' && fulfillmentKeyword.value.trim() && !focusRequestId.value) {
    query.keyword = fulfillmentKeyword.value.trim();
  }
  router.replace({ query });
}

function onTabChange() {
  page.value = 1;
  syncRouteQuery();
  void loadTab(tab.value, true);
}

function replenishmentListParams(extra?: Record<string, string>) {
  const q = new URLSearchParams({
    page: String(page.value - 1),
    size: String(size.value)
  });
  if (extra) {
    for (const [key, value] of Object.entries(extra)) {
      if (value) q.set(key, value);
    }
  }
  return q;
}

function onPagerChange() {
  if (SERVER_PAGINATED_TABS.has(tab.value)) {
    void loadTab(tab.value, true);
  }
}

function onPagerSizeChange() {
  page.value = 1;
  if (SERVER_PAGINATED_TABS.has(tab.value)) {
    void loadTab(tab.value, true);
  }
}

async function loadSummary() {
  const seq = loadSeq.begin('loadSummary');
  try {
    const data = await api.request<{
      pendingTaskCount: number;
      fulfilledTaskCount: number;
      plannedRouteCount: number;
    }>(AdminEndpoints.replenishmentSummary, 'GET');
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadSummary')) return;
    summary.value = {
      pendingTaskCount: Number(data.pendingTaskCount) || 0,
      fulfilledTaskCount: Number(data.fulfilledTaskCount) || 0,
      plannedRouteCount: Number(data.plannedRouteCount) || 0
    };
    summaryLoaded.value = true;
    summaryFailed.value = false;
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadSummary')) return;
    /* KPI 汇总失败不阻断列表，但 KPI 显—不假报 0 */
    summaryFailed.value = true;
  }
}

async function loadFulfillment() {
  // R2-A16：原实现只 begin() 不捕获 seq —— 快速切筛选时旧响应会盖掉新筛选的结果；
  // 且裸 await 无 try，失败直接被错误边界接走（整页替换）。
  const seq = loadSeq.begin('loadFulfillment');
  const extra: Record<string, string> = {};
  if (focusDeviceId.value.trim()) extra.deviceId = focusDeviceId.value.trim();
  if (fulfillmentStatus.value) extra.status = fulfillmentStatus.value;
  if (fulfillmentKeyword.value.trim()) extra.keyword = fulfillmentKeyword.value.trim();
  if (fulfillmentUnassignedOnly.value) extra.unassignedOnly = 'true';
  try {
    const data = await api.request<{ items: Row[]; total: number }>(
      AdminEndpoints.replenishmentFulfillmentTasks(replenishmentListParams(extra)),
      'GET'
    );
    if (!loadSeq.isCurrent(seq, 'loadFulfillment')) return;
    fulfillmentTasksList.value = data.items || [];
    tabTotals.value = { ...tabTotals.value, fulfillment: Number(data.total) || 0 };
    clearFulfillmentSelection();
  } catch (e) {
    if (!loadSeq.isCurrent(seq, 'loadFulfillment')) return;
    ElMessage.error(errorMessage(e, '履约任务加载失败'));
  }
}

async function loadDeviceRefs() {
  const seq = loadSeq.begin('loadDeviceRefs');
  if (devices.value.length) return;
  try {
    const rows = await api.request<Row[]>(AdminEndpoints.devicesRef, 'GET');
    // R11-A-N2 同族：成功路径也须判代际
    if (!loadSeq.isCurrent(seq, 'loadDeviceRefs')) return;
    devices.value = rows;
  } catch {
    if (!loadSeq.isCurrent(seq, 'loadDeviceRefs')) return;
    devices.value = [];
  }
}

async function loadTab(name: string, force = false) {
  const seq = loadSeq.begin('loadTab');
  if (!force && !SERVER_PAGINATED_TABS.has(name)) return;
  // 在途计数：过时的请求也要关掉自己那份 loading（守卫只保护数据），否则遮罩永久卡死
  tabLoadInflight.set(name, (tabLoadInflight.get(name) || 0) + 1);
  if (name === 'fulfillment') markTabsLoading(['fulfillment'], true);
  // 顶栏临期 KPI 不依赖当前页签：非临期页签加载时并行预拉总数，否则默认路线页签永久「…」
  if (name !== 'expiry') void loadExpiryKpi();
  try {
    if (name === 'routes') await crudRoutes.search();
    else if (name === 'fulfillment') {
      await loadSummary();
      await loadFulfillment();
    } else if (name === 'expiry') await crudExpiry.search();
  } catch (error) {
    if (!loadSeq.isCurrent(seq, 'loadTab')) return;
    ElMessage.error(error instanceof Error ? error.message : '补货数据加载失败');
  } finally {
    const left = Math.max(0, (tabLoadInflight.get(name) || 1) - 1);
    if (left === 0) tabLoadInflight.delete(name);
    else tabLoadInflight.set(name, left);
    if (left === 0 && name === 'fulfillment') markTabsLoading(['fulfillment'], false);
    if (loadSeq.isCurrent(seq, 'loadTab')) listHydrated.value = true;
  }
}

const reloadCurrentTab = () => loadTab(tab.value, true);

/** 缝合补货动线：从任务跳到仓库·出库单 tab 并带单号，落到当前这张出库单（不落全量列表） */
function goWarehouseOutbound(outboundId: string | number) {
  // 出库单属「领货与调拨」子页；旧入口 /warehouse 只剩 router redirect（侧栏已下线）
  void router.push({
    path: '/warehouse/fulfillment',
    query: { tab: 'outbounds', outboundId: String(outboundId) }
  });
}

const {
  openDoorLoading,
  cancelRouteLoading,
  cancelTaskLoading,
  deviceOnline,
  deviceSalesLocked,
  canOpenRestock,
  openDoorHint,
  canCancelEmptyRoute,
  canCancelEmptyTask,
  showRouteCancelColumn,
  cancelEmptyRoute,
  cancelEmptyTask,
  cancellingNoOutbound,
  noOutboundTaskIds,
  cancelNoOutboundTasks,
  openRestockDoor
} = useReplenishmentTaskActions({
  devices,
  routes,
  canEdit,
  deviceName,
  reloadCurrentTab
});

const restockVideoDialog = ref<InstanceType<typeof RestockVideoDialog> | null>(null);

/** 补货视频查看（将邑收尾E）：按任务拉其全部开门会话的补货视频台账。 */
function openRestockVideos(row: { taskId?: number | string }) {
  restockVideoDialog.value?.open({ taskId: Number(row.taskId) });
}

const {
  planDialog,
  planSaving,
  planForm,
  assigneeOptions,
  assigneeLoading,
  assigneeLabel,
  assigneeOptionLabel,
  planDeviceLabel,
  loadAssignees,
  openPlan,
  closePlan,
  maybeAutoPlanFromQuery,
  createPlan
} = useReplenishmentRoutePlanning({
  loadSeq,
  canEdit,
  focusDeviceId,
  devices,
  currentUserId: currentAssigneeId,
  currentUserName: () => auth.displayName || '',
  loadDeviceRefs,
  deviceName,
  onRouteCreated: async () => {
    tab.value = 'routes';
    syncRouteQuery();
    await loadTab(tab.value, true);
  },
  readPlanQuery: () => ({
    plan: String(route.query.plan || ''),
    deviceIds: typeof route.query.deviceIds === 'string' ? route.query.deviceIds : ''
  }),
  clearPlanQuery: () => syncRouteQuery()
});

/** 显式 .value，避免模板 v-model 对解构 ref 赋值空操作导致「取消」关不掉 */
function setPlanDialog(open: boolean) {
  planDialog.value = open;
}

/** 第9轮残留：补货任务转派（运营补救入口，后端做目标全量校验）。 */
const reassignDialog = ref(false);
const reassignSaving = ref(false);
const reassignTargetTaskId = ref<number | null>(null);
const reassignCurrentAssigneeId = ref<number | null>(null);
const reassignDeviceLabel = ref('');
const reassignCheckedIn = ref(false);
const reassignForm = ref<{ assigneeUserId: number | undefined; reason: string }>({
  assigneeUserId: undefined,
  reason: ''
});
const reassignAssigneeOptions = computed(() =>
  assigneeOptions.value.filter((op) => op.userId !== reassignCurrentAssigneeId.value)
);

function openReassign(task: Row, routeAssigneeUserId?: number | string | null) {
  if (!task || !task.taskId) return;
  reassignTargetTaskId.value = Number(task.taskId);
  const current = Number(task.assigneeUserId || routeAssigneeUserId || 0);
  reassignCurrentAssigneeId.value = current > 0 ? current : null;
  reassignDeviceLabel.value = deviceName(task.deviceId, task.deviceName);
  reassignCheckedIn.value = Boolean(task.checkInAt);
  reassignForm.value = { assigneeUserId: undefined, reason: '' };
  void loadAssignees();
  reassignDialog.value = true;
}

async function submitReassign() {
  const taskId = reassignTargetTaskId.value;
  const assigneeUserId = reassignForm.value.assigneeUserId;
  if (!taskId || !assigneeUserId || reassignSaving.value) return;
  reassignSaving.value = true;
  try {
    await api.request(AdminEndpoints.replenishmentTaskReassign(taskId), 'POST', {
      assigneeUserId,
      reason: reassignForm.value.reason.trim() || undefined
    });
    ElMessage.success('任务 ' + taskId + ' 已转派给 ' + assigneeLabel(assigneeUserId));
    reassignDialog.value = false;
    await loadTab(tab.value, true);
  } catch (error) {
    ElMessage.error(errorMessage(error, '转派失败'));
  } finally {
    reassignSaving.value = false;
  }
}

function goStockHealthFromPlan() {
  // 已选单柜时带 deviceId 落到该柜库存；多柜目标页只支持单柜筛选，不冒充已定位
  const selected = planForm.deviceIds.filter(Boolean);
  closePlan();
  if (selected.length === 1) {
    router.push({ path: '/stock-health', query: { deviceId: selected[0] } });
    return;
  }
  router.push('/stock-health');
}

const fulfillmentUnassignedOnly = ref(false);

/**
 * 履约记录 tab 的关键词 /「仅含待分配行」走**服务端筛选**（keyword / unassignedOnly 下发），
 * total 即过滤后的行数，翻页不会落到空表。
 */
function searchRoutes() {
  void crudRoutes.search();
}

function searchExpiry() {
  void crudExpiry.search();
}

function searchFulfillment() {
  page.value = 1;
  syncRouteQuery();
  if (tab.value === 'fulfillment') {
    void loadTab('fulfillment', true);
  }
}

function onFulfillmentStatusChange() {
  page.value = 1;
  syncRouteQuery();
  // 列表重拉由 watch(fulfillmentStatus) 统一触发
}

function clearDeviceFocus() {
  focusDeviceId.value = '';
  syncRouteQuery();
}

function applyRouteQuery() {
  let changed = false;
  const allowed = ['routes', 'fulfillment', 'expiry'] as const;
  // 审批待办深链 tab=requests（商户要货）：本页无 requests tab，映射到履约记录，
  // requestId 落关键词筛选；此前 tab 不在白名单且非空，keep-alive 下还会停在旧 tab。
  const rawTab = typeof route.query.tab === 'string' ? route.query.tab : '';
  const qTab = rawTab === 'requests' ? 'fulfillment' : rawTab;
  const nextRequestId =
    typeof route.query.requestId === 'string' ? route.query.requestId.trim() : '';
  if (nextRequestId !== focusRequestId.value) {
    focusRequestId.value = nextRequestId;
    if (nextRequestId) fulfillmentKeyword.value = nextRequestId;
    changed = true;
  }
  if (allowed.includes(qTab as (typeof allowed)[number])) {
    if (tab.value !== qTab) {
      tab.value = qTab;
      changed = true;
    }
  } else if (!qTab && tab.value !== 'routes') {
    tab.value = 'routes';
    changed = true;
  }
  const nextFocus = typeof route.query.deviceId === 'string' ? route.query.deviceId : '';
  if (focusDeviceId.value !== nextFocus) {
    focusDeviceId.value = nextFocus;
    changed = true;
  }
  // 工作台深链：tab=fulfillment&status=OPEN（待处理）/ 告警行 tab=fulfillment&keyword=taskId。
  // 带 tab 进入时 status/keyword 缺席即清残留，避免上次筛选把定位行滤掉；无 tab 菜单直达保留。
  if (qTab === 'fulfillment') {
    const qStatus =
      typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : '';
    const nextStatus = /^[A-Z_]+$/.test(qStatus) ? qStatus : '';
    if (nextStatus !== fulfillmentStatus.value) {
      fulfillmentStatus.value = nextStatus;
      changed = true;
    }
    if (!nextRequestId) {
      const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '';
      if (qKeyword !== fulfillmentKeyword.value.trim()) {
        fulfillmentKeyword.value = qKeyword;
        changed = true;
      }
    }
  } else if ('status' in route.query || 'keyword' in route.query) {
    const qStatus =
      typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : '';
    if (/^[A-Z_]+$/.test(qStatus) && qStatus !== fulfillmentStatus.value) {
      fulfillmentStatus.value = qStatus;
      changed = true;
    }
    const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '';
    if (qKeyword && qKeyword !== fulfillmentKeyword.value.trim()) {
      fulfillmentKeyword.value = qKeyword;
      changed = true;
    }
  }
  return changed;
}

function goWarehouse(deviceId?: string) {
  const query: Record<string, string> = { tab: 'transit' };
  if (deviceId) query.deviceId = deviceId;
  // goPath() 前置 canAccessPath() 精确匹配菜单表：旧入口 /warehouse 未登记 ⇒ 弹「无访问权限」不跳转
  goPath('/warehouse/fulfillment', query);
}

function formatCheckInGps(row: Row) {
  if (!row?.checkInAt) return '';
  const lat = row.checkInLat;
  const lng = row.checkInLng;
  if (lat == null || lng == null || Number.isNaN(Number(lat)) || Number.isNaN(Number(lng))) {
    return '无定位';
  }
  return `${Number(lat).toFixed(4)},${Number(lng).toFixed(4)}`;
}

function formatCheckInDistance(row: Row) {
  if (!row?.checkInAt || !checkInHasGps(row)) return '';
  const dist = row.checkInDistanceM;
  if (dist == null || Number.isNaN(Number(dist))) return '';
  const meters = Math.round(Number(dist));
  if (meters < 1000) return `距柜机 ${meters}m`;
  return `距柜机 ${(meters / 1000).toFixed(1)}km`;
}

function checkInHasGps(row: Row) {
  if (!row?.checkInAt) return false;
  const lat = row.checkInLat;
  const lng = row.checkInLng;
  return lat != null && lng != null && !Number.isNaN(Number(lat)) && !Number.isNaN(Number(lng));
}

function parseInstantMs(value: unknown) {
  if (value == null || value === '') return null;
  const ms = Date.parse(String(value));
  return Number.isFinite(ms) ? ms : null;
}

function formatTaskDuration(row: Row) {
  const start = parseInstantMs(row?.checkInAt);
  if (start == null) return '无';
  const end =
    parseInstantMs(row?.completedAt) ??
    (['COMPLETED', 'CANCELLED'].includes(String(row?.status || '')) ? start : Date.now());
  const mins = Math.max(0, Math.round((end - start) / 60000));
  if (mins < 60) return `${mins} 分`;
  const h = Math.floor(mins / 60);
  const m = mins % 60;
  return m ? `${h} 时 ${m} 分` : `${h} 时`;
}

function routePlanMeta(notes?: string) {
  const raw = String(notes || '').trim();
  if (!raw) return {} as { sequence?: number; distanceM?: number };
  const seqMatch = raw.match(/\bseq\s*=\s*(\d+)\b/i);
  const distMatch = raw.match(/\bdist\s*=\s*(\d+)\s*m?\b/i);
  return {
    sequence: seqMatch ? Number(seqMatch[1]) : undefined,
    distanceM: distMatch ? Number(distMatch[1]) : undefined
  };
}

function formatRouteLegDistance(meters: number) {
  const m = Math.max(0, Math.round(meters));
  if (m < 1000) return `距上一站 ${m} 米`;
  return `距上一站 ${(m / 1000).toFixed(1)} 公里`;
}

/** 任务备注：过滤路线规划内部字段，保留业务说明 */
function formatTaskNotes(notes?: string) {
  const raw = String(notes || '').trim();
  if (!raw) return '';
  if (/from-expiry/i.test(raw)) {
    if (/\bEXPIRED\b/i.test(raw)) return '已过期下架';
    return '临期商品下架';
  }
  if (/NEAR_EXPIRY/i.test(raw) && !/[\u4e00-\u9fff]/.test(raw)) return '临期商品下架';
  if (/PULL_OFF/i.test(raw) && !/[\u4e00-\u9fff]/.test(raw)) return '下架任务';
  if (/^merchant request\s+\d+$/i.test(raw)) {
    return `商户要货单 ${raw.replace(/^\D+/, '')}`;
  }
  const cleaned = raw
    .replaceAll(/from-expiry:\d+/gi, '')
    .replaceAll(/\bNEAR_EXPIRY\b/gi, '')
    .replaceAll(/\bEXPIRED\b/gi, '')
    .replaceAll(/\bPULL_OFF\b/gi, '')
    .replaceAll(/\bseq\s*=\s*\d+\b/gi, '')
    .replaceAll(/\bdist\s*=\s*\d+\s*m?\b/gi, '')
    .replaceAll(/[|;,]+/g, ' ')
    .trim();
  if (!cleaned) return '';
  if (!/[\u4e00-\u9fff]/.test(cleaned) && /^[\w:=\-.\s]+$/.test(cleaned)) return '';
  return cleaned;
}

/** 列表备注：路线顺序/距离用中文，否则业务说明 */
function formatTaskNotesBrief(notes?: string) {
  const meta = routePlanMeta(notes);
  const human = formatTaskNotes(notes);
  const parts: string[] = [];
  if (meta.sequence != null) parts.push(`第 ${meta.sequence} 站`);
  if (meta.distanceM != null) parts.push(formatRouteLegDistance(meta.distanceM));
  if (human) parts.push(human);
  return parts.length ? parts.join(' · ') : '暂无';
}

function _lineTypeLabel(type?: string) {
  const code = String(type || 'RESTOCK').toUpperCase();
  return displayLabel('restock_line_type', code, '未知');
}

function expiryRestockEnabled(row: Row) {
  // 开门柜按商品备货、无货道概念：柜型标志由服务端单源下发（PullOffTaskDto.doorCabinet，
  // 判据=将邑绑定）。它的 restockHeadroom 恒 0，按余量门控会假锁「补货任务」并弹「补货余量不足」，
  // 而后端 preparePullOffTaskPlan 对开门柜明确不设货道余量闸。
  if (row?.doorCabinet) return true;
  const headroom = Number(row?.restockHeadroom);
  return Number.isFinite(headroom) ? headroom > 0 : true;
}

async function createFromExpiry(row: Row, lineType: 'PULL_OFF' | 'RESTOCK') {
  if (!row?.taskId || expiryActingId.value != null) return;
  if (lineType === 'RESTOCK' && !expiryRestockEnabled(row)) {
    ElMessage.warning('补货余量不足，请先下架腾出库存后再补货');
    return;
  }
  expiryActingId.value = Number(row.taskId);
  try {
    const route = await api.request<{ routeId?: number; tasks?: { taskId?: number }[] }>(
      AdminEndpoints.expiryAlertCreateReplenishment(row.taskId),
      'POST',
      { lineType }
    );
    ElMessage.success(
      lineType === 'PULL_OFF'
        ? `已生成下架任务 ${route?.tasks?.[0]?.taskId || route?.routeId || ''}`
        : `已生成补货任务 ${route?.tasks?.[0]?.taskId || route?.routeId || ''}`
    );
    // B7：生成后停留在临期页签继续处理下一批，不再跳走（路线在「补货路线」页签可查）
    await crudExpiry.load();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '生成任务失败');
  } finally {
    expiryActingId.value = null;
  }
}

async function reloadFromRouteQuery() {
  applyRouteQuery();
  page.value = 1;
  await loadTab(tab.value, true);
  await maybeAutoPlanFromQuery();
}

watch(
  () =>
    [
      route.query.tab,
      route.query.deviceId,
      route.query.plan,
      route.query.deviceIds,
      route.query.requestId,
      route.query.status,
      route.query.keyword
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// 各列表控制器均 autoLoad:false：首查须在路由查询参数（tab/deviceId/plan）应用后由 loadTab 显式触发。
// ⚠️ 不可在 maybeAutoPlanFromQuery 之前 syncRouteQuery：后者只保留 tab/deviceId，会清掉 plan/deviceIds，
// 导致库存健康「一键补货规划」与设备详情「一键规划补货」深链打不开规划弹层（2026-09-26 UAT 复现）。
onMounted(async () => {
  applyRouteQuery();
  void loadAssignees();
  // 🔴 设备参照此前只在「规划弹窗」里拉，常规进页 devices 为空 ⇒ deviceOnline 恒 false，
  // 「补货开门」恒不可用且所有设备显示离线。进页先拉一次（内部已有「已加载则跳过」守卫）
  void loadDeviceRefs();
  await loadTab(tab.value, true);
  await maybeAutoPlanFromQuery();
  syncRouteQuery();
});
// 首次 activated 紧随 onMounted（指派人已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reloadFromRouteQuery();
  // keep-alive 缓存页恢复时重拉指派人选项：运营账号页新建账号后切回本页，指派下拉不缺人
  void loadAssignees();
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
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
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
.kpi-tags {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
  align-items: center;
}
.kpi-tag-btn {
  display: inline-flex;
  padding: 0;
  margin: 0;
  border: none;
  background: transparent;
  font: inherit;
  color: inherit;
  cursor: default;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  flex-wrap: wrap;
}
.route-detail {
  /* width:0 + min-width:100%：展开行不把外层表撑宽，横滚落在子表外壳 */
  width: 0;
  min-width: 100%;
  box-sizing: border-box;
  padding: var(--space-2) 44px var(--space-3);
  overflow: hidden;
}
.route-meta {
  display: flex;
  gap: var(--space-6);
  flex-wrap: wrap;
  margin-bottom: var(--space-3);
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
.route-task-scroll {
  /* 嵌套子任务表：底部可右拉的横滚条 */
  width: 100%;
  max-width: 100%;
  margin: 0;
  border-radius: 6px;
  overflow-x: auto !important;
  overflow-y: hidden !important;
}
.route-task-scroll-inner {
  min-width: 0;
  width: 100%;
}
.line-table {
  width: 100%;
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
}
.link-cell:hover {
  text-decoration: underline;
}
.muted {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
.check-in-cell {
  display: grid;
  gap: var(--space-1);
  justify-items: center;
  line-height: 1.3;
}
.gps-text {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-xs);
  font-family: var(--app-font-mono);
}
.gps-inline {
  color: var(--layout-muted);
  font-family: var(--app-font-mono);
  font-size: var(--admin-font-size-sm);
}
.gps-missing {
  color: var(--el-color-warning);
  font-weight: 600;
  font-family: inherit;
}
.mono {
  font-family: inherit;
  font-size: inherit;
}
.cell-datetime {
  font-variant-numeric: tabular-nums;
}
.lines-drawer {
  display: grid;
  gap: var(--space-3);
  min-width: 0;
}
.lines-drawer .table-scroll {
  overflow-x: auto;
  min-width: 0;
  /* 预留滚动条槽，避免拖宽时滚动条出现/消失导致合计行上下跳 */
  scrollbar-gutter: stable;
}
.lines-summary {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  min-height: 24px;
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
.slot-select {
  width: 100%;
  max-width: 168px;
}
.lines-drawer :deep(.el-table .cell) {
  overflow: visible;
  text-overflow: clip;
}
.lines-drawer :deep(.el-select) {
  width: 100%;
}
.lines-drawer :deep(.el-select__wrapper),
.lines-drawer :deep(.el-select .el-input__wrapper) {
  width: 100%;
}
.lines-drawer :deep(.el-select__selected-item),
.lines-drawer :deep(.el-select .el-select__selected-item span) {
  overflow: visible;
  text-overflow: clip;
}
.lines-meta {
  margin-bottom: 0;
}
.lines-photo-hint {
  margin: 0;
}
.evidence-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(140px, 1fr));
  gap: 10px;
  margin: 0 0 var(--space-3);
}
.evidence-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: var(--space-2);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  font-size: var(--admin-font-size-table);
  background: var(--el-fill-color-blank);
}
.evidence-thumb {
  display: block;
  padding: 0;
  border: 0;
  border-radius: 6px;
  overflow: hidden;
  background: var(--el-fill-color-light);
  cursor: zoom-in;
}
.evidence-thumb img {
  display: block;
  width: 100%;
  height: 96px;
  object-fit: cover;
}
.evidence-meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.evidence-item .meta {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.reject-reason {
  color: var(--el-color-danger);
  font-size: var(--admin-font-size-table);
}
.unassigned-badge {
  margin-left: 2px;
}
.lines-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-3);
  margin-top: 14px;
}
.lines-action-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-color-warning);
}
.lines-dot {
  margin-left: var(--space-1);
  vertical-align: super;
}
.status-stack {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-1);
}
.online-tag {
  margin-left: 6px;
  vertical-align: middle;
}
.tab-toolbar {
  display: flex;
  gap: var(--space-3);
  align-items: center;
  margin-bottom: var(--space-3);
  flex-wrap: wrap;
}
.expiry-hint {
  flex: 1;
  min-width: 240px;
  margin: 0;
}
.expiry-restock-wrap {
  display: inline-flex;
  vertical-align: middle;
}
@media (max-width: 760px) {
  .route-detail {
    padding: var(--space-2) var(--space-3);
  }
}
</style>

<style scoped>
.tab-desc-hint {
  margin: 0 0 var(--space-3);
}
/* 转派提示（替代常驻 el-alert；2026-12-26 横幅棘轮只降不升） */
.reassign-hint {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
</style>
