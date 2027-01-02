<template>
  <div v-loading="loading" class="device-ops">
    <el-page-header @back="goPath('/devices')">
      <template #content>
        <div class="page-head-meta">
          <div class="page-title-row">
            <span class="page-title">{{ device?.deviceName || deviceId }}</span>
            <!-- 🔴 必须留在 .page-title-row 内（横向 flex）：.page-head-meta 是 column flex，
                 写成它的平级子项会被排到「设备编号」下一行（与 43aab69d 同类问题）。 -->
            <HelpTip
              content="空字段有口径：将邑柜不显示柜内温度（厂商协议暂无法获取）；固件版本与 IMEI 厂商未提供时显示「厂商未提供」；序列号取绑定表 SN。缺货=库存为 0，低库存=有货但不超过低库存阈值（可逐商品调整）；「最近开门」= 最新一条开门记录的时间。"
              aria-label="字段口径"
            />
            <el-tag
              v-if="device"
              :type="device.onlineStatus === 'ONLINE' ? 'success' : 'info'"
              size="small"
            >
              {{ dictLabel('online_status', device.onlineStatus) }}
            </el-tag>
            <el-tag v-if="asset.lifecycleStatus" size="small" effect="plain">{{
              lifecycleLabel(asset.lifecycleStatus)
            }}</el-tag>
            <el-tag v-if="metrics?.salesLocked" type="danger" size="small">已锁机</el-tag>
          </div>
          <span class="page-hint">设备编号 {{ deviceId }}</span>
        </div>
      </template>
      <template #extra>
        <el-button :icon="Refresh" :loading="loading" @click="reload">刷新</el-button>
      </template>
    </el-page-header>

    <!--
      2026-10-16 改版（用户需求 + 图1 对照 2026-10-16 截图）：货柜基本信息 + 二维码
      常驻首屏（不进页签），其余区块收进下方页签，默认选中「在售商品」；
      重页签（将邑/温控/定价/流水/关联）lazy，切入才挂载。
    -->
    <div class="device-hero">
      <el-card class="page-card hero-info" shadow="never">
        <template #header>
          <div class="page-card-head">
            <div class="page-card-head__meta">
              <div class="page-card-head__title">
                <span class="title"
                  >设备概览<HelpTip
                    content="运营指标 / 基础信息 / 投放位置 / 运行状态"
                    aria-label="设备概览说明"
                /></span>
              </div>
            </div>
          </div>
        </template>

        <!--
          首屏信息顺序＝运营阅读顺序（CB-024）：指标条 → 温度操作 → 分组信息。
          原先 15 个信息格平铺在上、KPI 沉底，运营最关心的填充率/缺货要滚过整卡才看到。
        -->
        <div class="kpi-grid">
          <div
            class="stat-tile"
            role="group"
            :aria-label="
              metrics?.fillRatePct != null
                ? `填充率 ${metrics.fillRatePct}%`
                : `填充率 ${metricsHydrated ? '暂无' : UI_COPY.loading}`
            "
          >
            <div class="stat-label">填充率</div>
            <div class="stat-value">
              {{ metrics?.fillRatePct != null ? `${metrics.fillRatePct}%` : '暂无' }}
            </div>
            <div v-if="!metricsHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </div>
          <div
            class="stat-tile"
            role="group"
            :class="{ warn: metricsHydrated && (metrics?.oosSkuCount || 0) > 0 }"
            :aria-label="
              metricsHydrated
                ? `缺货${stockUnitLabel} ${metrics?.oosSkuCount ?? 0}`
                : `缺货${stockUnitLabel} ${UI_COPY.loading}`
            "
          >
            <div class="stat-label">缺货{{ stockUnitLabel }}</div>
            <div class="stat-value">
              {{ metrics?.oosSkuCount ?? '暂无' }}
            </div>
            <div v-if="!metricsHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </div>
          <div
            class="stat-tile"
            role="group"
            :class="{ warn: metricsHydrated && (metrics?.lowStockSkuCount || 0) > 0 }"
            :aria-label="
              metricsHydrated
                ? `低库存${stockUnitLabel} ${metrics?.lowStockSkuCount ?? 0}`
                : `低库存${stockUnitLabel} ${UI_COPY.loading}`
            "
          >
            <div class="stat-label">低库存{{ stockUnitLabel }}</div>
            <div class="stat-value">
              {{ metrics?.lowStockSkuCount ?? '暂无' }}
            </div>
            <div v-if="!metricsHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </div>
          <div
            class="stat-tile"
            role="group"
            :class="{ warn: metricsHydrated && (metrics?.nearExpiryLotCount || 0) > 0 }"
            :aria-label="
              metricsHydrated
                ? `临期批次 ${metrics?.nearExpiryLotCount ?? 0}`
                : `临期批次 ${UI_COPY.loading}`
            "
          >
            <div class="stat-label">临期批次</div>
            <div class="stat-value">
              {{ metrics?.nearExpiryLotCount ?? '暂无' }}
            </div>
            <div v-if="!metricsHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </div>
          <!-- 将邑柜温度文档明确「暂无法获取」，指标恒为无；按绑定隐藏，自研柜保留 -->
          <div
            v-if="!jiangyiRegistered"
            class="stat-tile"
            role="group"
            :aria-label="
              metricsHydrated
                ? `柜内温度 ${metrics?.currentTempC != null ? metrics.currentTempC + '°C' : '无'}`
                : `柜内温度 ${UI_COPY.loading}`
            "
          >
            <div class="stat-label">柜内温度</div>
            <div class="stat-value">
              {{
                metricsHydrated
                  ? metrics?.currentTempC != null
                    ? `${metrics.currentTempC}°C`
                    : '无'
                  : '暂无'
              }}
            </div>
            <div v-if="!metricsHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </div>
        </div>

        <!-- 温度下发从信息格里拿出来：它是操作不是属性，混在只读格子里既难找又误触 -->
        <!-- 将邑柜温度走厂商协议，当前固件没有可用下发通道（MQTT 假成功）；与远程开门同款按绑定关系隐藏 -->
        <div v-if="!jiangyiRegistered" class="temp-action-bar">
          <span class="temp-bar-label">温度设置</span>
          <el-input-number
            v-model="tempDraft"
            :min="-30"
            :max="30"
            :step="1"
            size="small"
            controls-position="right"
          />
          <span class="muted">°C</span>
          <el-button
            v-hasPermi="['ops:device:edit']"
            type="primary"
            size="small"
            plain
            :loading="cmdLoading === 'SET_TEMP'"
            @click="setTargetTemp"
            >下发温度</el-button
          >
          <span class="muted"
            >柜内当前
            {{
              metricsHydrated
                ? metrics?.currentTempC != null
                  ? `${metrics.currentTempC}°C`
                  : '无'
                : UI_COPY.loading
            }}</span
          >
        </div>

        <div class="info-groups">
          <section class="info-group">
            <div class="info-group-title">基础信息</div>
            <div class="info-grid">
              <div class="info-item">
                <span class="info-label">设备编号</span>
                <!-- 2026-10-16 编号规则：编号本体即 EG+12 位（EG 由系统生成，非展示层拼接） -->
                <span class="info-value cell-id">{{ device?.deviceId || deviceId }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">投放场景</span>
                <span class="info-value">{{
                  device?.sceneType ? dictLabel('device_scene_type', device.sceneType) : '未分类'
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">所属仓库</span>
                <span class="info-value">{{ homeWarehouseLabel }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">柜机软件版本</span>
                <span class="info-value">{{
                  metricsHydrated ? metrics?.appVersion || '无' : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">固件版本</span>
                <span class="info-value">{{
                  metricsHydrated
                    ? metrics?.firmwareVersion || (jiangyiRegistered ? '厂商未提供' : '无')
                    : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">IMEI</span>
                <span class="info-value cell-id">{{
                  metricsHydrated
                    ? device?.imei || (jiangyiRegistered ? '厂商未提供' : '无')
                    : UI_COPY.loading
                }}</span>
              </div>
            </div>
          </section>

          <section class="info-group">
            <div class="info-group-title">投放位置</div>
            <div class="info-grid">
              <div class="info-item">
                <span class="info-label">商户</span>
                <span class="info-value">
                  <template v-if="metricsHydrated">
                    <strong v-if="device?.merchantName || device?.merchantId">{{
                      device.merchantName || device.merchantId
                    }}</strong>
                    <span v-else class="muted">无</span>
                    <small
                      v-if="device?.merchantName && device?.merchantId"
                      class="cell-id info-sub"
                      >{{ device.merchantId }}</small
                    >
                  </template>
                  <span v-else class="muted">{{ UI_COPY.loading }}</span>
                </span>
              </div>
              <div class="info-item">
                <span class="info-label">位置坐标</span>
                <span class="info-value cell-id">{{
                  asset.latitude != null && asset.longitude != null
                    ? `${asset.latitude}, ${asset.longitude}`
                    : '未采集'
                }}</span>
              </div>
              <div class="info-item info-item--full">
                <span class="info-label">投放地址</span>
                <!-- 整行 + 允许换行：长地址（省市区+街道门牌+门店名）不再被格子截断 -->
                <span class="info-value info-value--wrap">{{
                  metricsHydrated ? metrics?.address || '无' : UI_COPY.loading
                }}</span>
              </div>
            </div>
          </section>

          <section class="info-group">
            <div class="info-group-title">运行状态</div>
            <div class="info-grid">
              <div class="info-item">
                <span class="info-label">最近开门</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated && relatedHydrated
                    ? formatDateTime(lastOpenAt) || '无'
                    : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">开门状态</span>
                <span class="info-value">
                  <template v-if="metricsHydrated">
                    <el-tag v-if="device?.activeSessionState" size="small" effect="plain">{{
                      dictLabel('session_state', device.activeSessionState)
                    }}</el-tag>
                    <span v-else class="muted">暂无</span>
                  </template>
                  <span v-else class="muted">{{ UI_COPY.loading }}</span>
                </span>
              </div>
              <div class="info-item">
                <span class="info-label">最近补货</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated ? formatDateTime(metrics?.lastRestockAt) || '无' : UI_COPY.loading
                }}</span>
              </div>
              <!-- CB-049 扩展（2026-10-16 用户需求）：最近上线/离线时间、分配（绑定商户）时间 -->
              <div class="info-item">
                <span class="info-label">最近上线</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated ? formatDateTime(device?.lastOnlineAt) || '无' : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">最近离线</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated ? formatDateTime(device?.lastOfflineAt) || '无' : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">分配时间</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated ? formatDateTime(asset.deployedAt) || '未分配' : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">温度上报</span>
                <span class="info-value cell-datetime">{{
                  metricsHydrated
                    ? formatDateTime(metrics?.tempReportedAt) || '无'
                    : UI_COPY.loading
                }}</span>
              </div>
            </div>
          </section>

          <section class="info-group">
            <div class="info-group-title">售后与联系</div>
            <div class="info-grid">
              <div class="info-item">
                <span class="info-label">退款规则</span>
                <span class="info-value">
                  <el-tag
                    size="small"
                    :type="effectiveRefundPolicy === 'DISPUTE_ONLY' ? 'warning' : 'success'"
                  >
                    {{ policyLabel(effectiveRefundPolicy) }}
                  </el-tag>
                  <span class="inherit-hint">{{
                    device?.refundPolicy ? '本柜覆盖' : '跟随全局'
                  }}</span>
                </span>
              </div>
              <div class="info-item">
                <span class="info-label">告警联系人</span>
                <span class="info-value">{{
                  metricsHydrated
                    ? metrics?.alertContactName || metrics?.merchantContactName || '无'
                    : UI_COPY.loading
                }}</span>
              </div>
              <div class="info-item">
                <span class="info-label">联系电话</span>
                <span class="info-value">{{
                  metricsHydrated
                    ? metrics?.alertContactPhone || metrics?.merchantContactPhone || '无'
                    : UI_COPY.loading
                }}</span>
              </div>
            </div>
          </section>
        </div>
      </el-card>

      <el-card class="page-card hero-qr qr-card" shadow="never">
        <template #header>
          <div class="page-card-head">
            <div class="page-card-head__meta">
              <div class="page-card-head__title">
                <span class="title">柜门贴码</span>
              </div>
            </div>
          </div>
        </template>
        <div class="qr-body">
          <div v-if="qrPreviewUrl" class="qr-preview">
            <img :src="qrPreviewUrl" alt="柜门二维码" />
          </div>
          <div v-else class="qr-empty" :class="{ 'is-loading': !qrHydrated || qrLoading }">
            <template v-if="!qrHydrated || qrLoading">
              <div class="qr-skeleton" aria-hidden="true" />
              <span class="qr-empty-text">二维码{{ UI_COPY.loading }}</span>
            </template>
            <template v-else>
              <div class="qr-empty-icon" aria-hidden="true">▦</div>
              <span class="qr-empty-text">暂无二维码</span>
              <span class="qr-empty-hint">生成或刷新后可在此预览并下载</span>
            </template>
          </div>
          <div class="qr-actions">
            <el-button
              type="primary"
              class="qr-actions__primary"
              :disabled="!qrPreviewUrl"
              :loading="qrPosterDownloading"
              @click="downloadStyledQr"
              >下载带样式贴码</el-button
            >
            <div class="qr-actions__row">
              <el-button size="small" :loading="qrLoading" @click="loadQr">刷新</el-button>
              <el-button size="small" :disabled="!qrUrl" @click="copyQrLink">复制链接</el-button>
              <el-button
                size="small"
                :disabled="!qrPreviewUrl"
                :loading="qrDownloading"
                @click="downloadQr"
                >下载纯二维码</el-button
              >
            </div>
          </div>
          <div class="qr-side">
            <div class="qr-link-row">
              <span class="qr-link-label">落地页</span>
              <code class="qr-link" :title="qrUrl">{{ qrUrl || '—' }}</code>
            </div>
            <ul class="qr-tips">
              <li><strong>扫码</strong>微信直达小程序；支付宝进引导页，提示改用微信。</li>
              <li><strong>张贴</strong>打印贴于柜门显眼处，一码两用，勿另贴小程序码。</li>
              <li><strong>贴码</strong>带样式版含流程说明与支付标识，客服电话取配置，未配不印。</li>
            </ul>
          </div>
        </div>
      </el-card>
    </div>

    <DeviceJiangyiControlCard :device-id="deviceId" :can-edit="canEditDevice" />

    <DeviceFaultOrderCard :device-id="deviceId" />

    <!-- 不用 v-stable-tabs：本页各 tab 高度差极大（在售/资产/将邑对接），锁历史最大高度会让
         短的「远程运维」tab 下方露出大段空白（2026-12-16 用户截图）。让高度跟随当前 tab。 -->
    <el-tabs v-model="tab" class="detail-tabs">
      <el-tab-pane label="在售商品" name="slots">
        <el-card class="page-card slots-pane-card" shadow="never">
          <div class="slot-toolbar">
            <el-button
              v-hasPermi="['ops:device:edit']"
              size="small"
              type="primary"
              @click="openInvCreate"
              >上架商品</el-button
            >
            <el-button size="small" :icon="Refresh" @click="loadDetail">刷新</el-button>
            <el-button
              v-if="canEditPricing"
              size="small"
              :loading="resettingPrice"
              :disabled="!skuCards.length"
              @click="onResetPricing"
              >重置价格</el-button
            >
          </div>
          <div class="slot-meta-bar">
            <span>
              <!-- 🔴 后端已无「每柜商品数上限」（货道退场后常量已删），原「/50」是假上限 -->
              已上架商品数：<strong>{{ listedSkuCount }}</strong>
            </span>
            <span class="stockout-tip">
              缺货＝库存为 0；低库存＝有货但 ≤ 低库存阈值（可逐商品调整），两者均进入商户补货建议。
            </span>
          </div>
          <!--
            CB-051（2026-10-16 用户拍板）：开门柜无「货道」概念——在售商品=商品卡片，
            数据源 device_sku_inventory（柜×商品库存），卡片上改价（ops:pricing:edit）、
            编辑库存/下架（ops:device:edit，SKU 级端点）；补货/盘点的 slot 记账仅保留在后端语义。
          -->
          <div v-if="slotsHydrated && skuCards.length" class="sku-cards">
            <div
              v-for="card in skuCards"
              :key="card.skuId"
              class="sku-card"
              :class="{ warn: card.oos, low: card.low }"
            >
              <div class="sku-card-head">
                <span class="sku-card-brand">{{ card.brand || '未分类品牌' }}</span>
                <span v-if="card.oos" class="sku-card-badge">缺货</span>
                <span v-else-if="card.low" class="sku-card-badge sku-card-badge-low">低库存</span>
              </div>
              <div class="sku-card-top">
                <img
                  v-if="card.imageUrl"
                  :src="card.imageUrl"
                  class="sku-card-img"
                  loading="lazy"
                />
                <div v-else class="sku-card-img sku-card-img-empty">无图</div>
                <div class="sku-card-main">
                  <div class="sku-card-name">{{ card.skuName }}</div>
                  <div class="sku-card-price-row">
                    <template v-if="pricingRowFor(card.skuId)">
                      <template v-if="canEditPricing">
                        <!-- 🔴 覆盖价字符串草稿：数值型 model 的浮点元值曾把 1 分回填成
                             0.009999999776482582 露在框里；回填走 centsToYuanInput 整数拆分
                             （1 分恒为 0.01），写回走 yuanToCents，限价提交时按分校验。 -->
                        <el-input
                          :model-value="
                            cardPriceDraft[card.skuId] ??
                            centsToYuanInput(pricingRowFor(card.skuId)?.overridePriceCents)
                          "
                          inputmode="decimal"
                          size="small"
                          class="sku-price-input"
                          placeholder="覆盖价（元）"
                          :disabled="pricingSaving[card.skuId] === 'price'"
                          @update:model-value="(v: string) => (cardPriceDraft[card.skuId] = v)"
                          @change="(v: string) => onCardPriceChange(card.skuId, v)"
                        />
                        <span class="sku-price-unit">元</span>
                        <span class="sku-price-base">
                          基准 {{ yuan(pricingRowFor(card.skuId)?.basePriceCents) }}
                        </span>
                        <el-button
                          v-if="pricingRowFor(card.skuId)?.overridePriceCents != null"
                          link
                          size="small"
                          :loading="pricingSaving[card.skuId] === 'reset'"
                          @click="onCardPriceReset(card.skuId)"
                          >恢复基准</el-button
                        >
                      </template>
                      <span v-else class="sku-card-price">
                        {{ yuan(pricingRowFor(card.skuId)?.effectivePriceCents) }}
                      </span>
                    </template>
                    <span v-else class="muted">价格加载中</span>
                  </div>
                </div>
              </div>
              <div class="sku-card-fields">
                <div>
                  <label>当前库存:</label
                  ><strong>{{ card.quantity }}{{ card.unit ? ` ${card.unit}` : '' }}</strong>
                </div>
                <div>
                  <label>上次配送后库存:</label
                  >{{
                    card.lastRestockQty != null
                      ? `${card.lastRestockQty}${card.unit ? ` ${card.unit}` : ''}`
                      : '--'
                  }}
                </div>
                <div>
                  <label>商品容量:</label>{{ card.capacity }}{{ card.unit ? ` ${card.unit}` : '' }}
                </div>
                <div><label>规格:</label>{{ card.spec || '--' }}</div>
                <div><label>品牌:</label>{{ card.brand || '--' }}</div>
                <div><label>商品ID:</label>{{ card.skuId }}</div>
                <div><label>条形码:</label>{{ card.barcode || '--' }}</div>
                <div>
                  <label>商品建档时间:</label
                  >{{ card.shelvedAt ? formatDateTime(card.shelvedAt) : '--' }}
                </div>
              </div>
              <div class="sku-card-actions">
                <el-button v-hasPermi="['ops:device:edit']" size="small" @click="openInvEdit(card)"
                  >运营纠错调账</el-button
                >
                <el-button
                  v-hasPermi="['ops:device:edit']"
                  size="small"
                  type="danger"
                  plain
                  @click="onRemoveInventory(card)"
                  >下架</el-button
                >
              </div>
            </div>
          </div>

          <!-- CB-080：已下架 SKU 的残留台账（死账），可见可清 -->
          <div v-if="slotsHydrated && delistedCards.length" class="delisted-residual">
            <div class="delisted-residual-title">
              已下架残留台账（{{
                delistedCards.length
              }}）——下架不清账面，商品重新激活后原账面自动恢复；确认柜内无实物可逐条清除
            </div>
            <div v-for="row in delistedCards" :key="row.skuId" class="delisted-residual-row">
              <span class="delisted-residual-name">{{ row.skuName }}</span>
              <span class="muted"
                >商品ID {{ row.skuId }} · 账面 {{ row.quantity
                }}{{ row.unit ? ` ${row.unit}` : '' }} · 容量 {{ row.capacity
                }}{{ row.unit ? ` ${row.unit}` : '' }}</span
              >
              <el-button
                v-hasPermi="['ops:device:edit']"
                size="small"
                type="danger"
                plain
                @click="onClearDelistedRow(row)"
                >清除</el-button
              >
            </div>
          </div>

          <el-empty
            v-if="slotsHydrated && !skuCards.length"
            description="暂无在售商品，点上方「上架商品」选品上架"
            :image-size="64"
          />

          <!-- CB-051：上架/编辑库存弹窗（SKU 级） -->
          <el-dialog
            v-model="invDialogVisible"
            :title="invMode === 'create' ? '上架商品' : '运营纠错调账'"
            width="480px"
          >
            <div v-if="invMode === 'edit'" class="scene-limit-hint" style="margin-bottom: 12px">
              <strong>运营纠错调账不能替代现场盘点</strong
              >：本入口仅用于运营更正台账错账/录入差错并留痕；
              柜内实物数量核对请走柜机盘点流程（到柜盘点开门+逐商品实盘）。数量变化必须填写原因，调减须选择责任方。
            </div>
            <el-form label-width="90px">
              <el-form-item v-if="invMode === 'create'" label="商品">
                <el-select
                  v-model="invForm.skuId"
                  filterable
                  placeholder="选择要上架的商品"
                  style="width: 100%"
                >
                  <el-option
                    v-for="sku in availableSkus"
                    :key="sku.skuId"
                    :label="`${sku.skuName} (${sku.skuId})`"
                    :value="sku.skuId"
                  />
                </el-select>
              </el-form-item>
              <el-form-item :label="invMode === 'create' ? '当前库存' : '目标库存'">
                <el-input-number v-model="invForm.quantity" :min="0" style="width: 100%" />
                <div class="scene-limit-hint">
                  增加库存提交盘盈调整单（小额免审/待审批/待核保质期由后端判定）；减少库存须填责任方，超阈值转盘亏审批、阈值内即时报损入台账。
                </div>
              </el-form-item>
              <el-form-item
                v-if="invMode === 'edit' && invQuantityChanged"
                label="调账原因"
                required
              >
                <el-input
                  v-model="invForm.reason"
                  type="textarea"
                  :rows="2"
                  maxlength="200"
                  show-word-limit
                  placeholder="必填：说明为何修正库存（如：录入错误、串码纠错等）"
                />
              </el-form-item>
              <el-form-item
                v-if="invMode === 'edit' && invQuantityChanged && invForm.quantity < invOriginalQty"
                label="责任方"
                required
              >
                <el-select
                  v-model="invForm.responsibleParty"
                  placeholder="选择盘亏责任方"
                  style="width: 100%"
                >
                  <el-option
                    v-for="p in RESPONSIBLE_PARTIES"
                    :key="p.value"
                    :label="p.label"
                    :value="p.value"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="商品容量" :error="invCapacityError">
                <el-input-number v-model="invForm.capacity" :min="0" style="width: 100%" />
                <div v-if="invLimitHint && !invCapacityError" class="scene-limit-hint">
                  {{ invLimitHint }}
                </div>
              </el-form-item>
              <el-form-item label="低库存阈值">
                <el-input-number v-model="invForm.lowThreshold" :min="0" style="width: 100%" />
              </el-form-item>
            </el-form>
            <template #footer>
              <el-button @click="invDialogVisible = false">取消</el-button>
              <el-button type="primary" :loading="invSaving" @click="submitInventory"
                >保存</el-button
              >
            </template>
          </el-dialog>

          <div v-if="!slotsHydrated" class="slots-placeholder muted">
            在售商品{{ UI_COPY.loading }}
          </div>
        </el-card>
      </el-tab-pane>

      <el-tab-pane label="资产与投放" name="asset">
        <DeviceAssetDeploymentCard
          v-model:asset="asset"
          :can-edit-device="canEditDevice"
          :can-regenerate-device-id="canRegenerateDeviceId"
          :asset-saving="assetSaving"
          :asset-load-failed="assetLoadFailed"
          :geo-configured="geoConfigured"
          :hardware-reset-loading="hardwareResetLoading"
          :regenerate-id-loading="regenerateIdLoading"
          :life-loading="lifeLoading"
          :bind-dialog-visible="bindDialogVisible"
          :bind-merchant-id="bindMerchantId"
          :bind-merchants-loading="bindMerchantsLoading"
          :bind-merchant-options="bindMerchantOptions"
          :warehouse-options="warehouseOptions"
          :device-sn-fallback="jiangyiSn"
          :lifecycle-label="lifecycleLabel"
          :can-lifecycle="canLifecycle"
          :lifecycle-disabled-reason="lifecycleDisabledReason"
          @save="saveAsset"
          @reset-hardware="resetHardwareBinding"
          @regenerate-id="regenerateDeviceId"
          @open-bind="openBindDialog"
          @run-lifecycle="runLifecycle"
          @confirm-bind="confirmBindMerchant"
          @update:bind-dialog-visible="bindDialogVisible = $event"
          @update:bind-merchant-id="bindMerchantId = $event"
        />
      </el-tab-pane>

      <el-tab-pane label="远程运维" name="ops">
        <!-- 锁机停售/解锁营业按钮与营业锁机开关同一字段 sales_locked：策略已加载时
             两者同读 policy.salesLocked 同步跳变；策略未加载/加载失败才回退 metrics -->
        <DeviceRemoteOpsCard
          :device-id="deviceId"
          :can-edit-device="canEditDevice"
          :can-access-replenishment="canAccessPath('/replenishment')"
          :can-access-repair-tickets="canAccessPath('/repair-tickets')"
          :cmd-loading="cmdLoading"
          :sales-locked="policy ? policy.salesLocked : !!metrics?.salesLocked"
          :oos-sku-count="metrics?.oosSkuCount || 0"
          :refund-policy-draft="refundPolicyDraft"
          :refund-policy-saving="refundPolicySaving"
          :global-refund-policy="globalRefundPolicy"
          :effective-refund-policy="effectiveRefundPolicy"
          :refund-draft-hint="refundDraftHint"
          :refund-priority-hint="refundPriorityHint"
          :device-refund-policy="device?.refundPolicy"
          v-model:policy="policy"
          :policy-load-failed="policyLoadFailed"
          :policy-loading="policyLoading"
          :policy-saving="policySaving"
          :repair-tickets="repairTickets"
          :repair-hydrated="repairHydrated"
          :policy-label="policyLabel"
          :repair-status-label="repairStatusLabel"
          :priority-label="priorityLabel"
          @send-command="sendCommand"
          @go-replenish="goReplenish"
          @go-plan-replenish="goPlanReplenish"
          @go-restock-tasks="goRestockTasks"
          @go-repair-list="goPath('/repair-tickets', { deviceId })"
          @create-repair="createRepair"
          @save-refund-policy="saveRefundPolicy"
          @save-policy="savePolicy"
          @reload-policy="reloadPolicy"
          @update:refund-policy-draft="refundPolicyDraft = $event"
        />
      </el-tab-pane>

      <!-- 将邑接入（CB-022 收尾）：未接入的普通柜机整页展示「未接入」说明，可忽略 -->
      <el-tab-pane label="将邑对接" name="jiangyi" lazy>
        <DeviceJiangyiCard :device-id="deviceId" :can-edit="canEditDevice" />
      </el-tab-pane>

      <!--
        温控与环境只对自研柜开放：将邑协议没有温控下发通道，但后端 applyNow 会照写我方
        target_temp_c 并调 device-service（MQTT），厂商柜一条指令都收不到，前端却提示「已下发」。
        与温度指标/温度下发条同款按绑定隐藏（2026-10-20 拍板：将邑没有的就不做）。
      -->
      <el-tab-pane v-if="!jiangyiRegistered" label="温控与环境" name="temp-env" lazy>
        <DeviceTempEnvTab
          :can-edit-temp-plan="canEditTempPlan"
          :temp-plan-enabled="tempPlanEnabled"
          :temp-plan-entries="tempPlanEntries"
          :temp-plan-saving="tempPlanSaving"
          :env-rows="envRows"
          :env-type-label="envTypeLabel"
          :env-unit="envUnit"
          @update:temp-plan-enabled="tempPlanEnabled = $event"
          @add-entry="addTempPlanEntry"
          @remove-entry="(i) => tempPlanEntries.splice(i, 1)"
          @save="saveTempPlan"
          @apply="applyTempPlanNow"
          @refresh-env="loadEnvReadings"
        />
      </el-tab-pane>

      <el-tab-pane label="单柜定价" name="pricing" lazy>
        <DevicePricingCard
          ref="pricingCardRef"
          :device-id="deviceId"
          :can-edit="canEditPricing"
          :active="tab === 'pricing'"
        />
      </el-tab-pane>

      <el-tab-pane label="投放流水" name="lifecycle" lazy>
        <div v-loading="!lifecycleHydrated" class="lifecycle-pane">
          <el-timeline v-if="lifecycleEvents.length">
            <el-timeline-item
              v-for="ev in lifecycleEvents"
              :key="ev.eventId"
              :timestamp="formatDateTime(ev.createdAt)"
              placement="top"
            >
              <div class="life-event">
                <strong>{{ lifecycleActionLabel(ev.action) }}</strong>
                <span class="muted">
                  <template v-if="ev.fromStatus"
                    >{{ lifecycleLabel(ev.fromStatus) }} →
                    {{ lifecycleLabel(ev.toStatus) }}</template
                  >
                  <template v-else>初始状态：{{ lifecycleLabel(ev.toStatus) }}</template>
                </span>
                <div v-if="ev.remark" class="life-remark">{{ ev.remark }}</div>
              </div>
            </el-timeline-item>
          </el-timeline>
          <el-empty v-else-if="lifecycleHydrated" description="暂无生命周期流水" />
        </div>
      </el-tab-pane>

      <el-tab-pane label="关联单据" name="related" lazy>
        <DeviceRelatedRecordsTab
          :device-id="deviceId"
          :hydrated="relatedHydrated"
          :sessions="sessions"
          :orders="orders"
          :session-total="sessionTotal"
          :order-total="orderTotal"
          :can-access-sessions="canAccessPath('/sessions')"
          :can-access-orders="canAccessPath('/orders')"
          @open-sessions="
            (p) =>
              goPath(
                '/sessions',
                p.sessionId
                  ? { deviceId: p.deviceId, sessionId: p.sessionId }
                  : { deviceId: p.deviceId }
              )
          "
          @open-orders="
            (p) =>
              goPath(
                '/orders',
                p.orderId ? { deviceId: p.deviceId, orderId: p.orderId } : { deviceId: p.deviceId }
              )
          "
        />
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup lang="ts">
import { yuanText as yuan, yuanToCents, centsToYuanInput } from '@/utils/display';
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useRoute } from 'vue-router';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { errorMessage } from '@/utils/error-message';
import { softFallback } from '@/utils/soft-fallback';
import {
  canvasToPngBlob,
  loadImageFromBlob,
  loadImageFromUrl,
  renderCabinetQrPoster
} from '@/utils/cabinet-qr-poster';
// 官方支付标识素材（原样绘制，来源见 cabinet-qr-poster.ts 头注释）
import alipayLogoUrl from '@/assets/alipay-logo-standard.png';
import wechatPayLogoUrl from '@/assets/wxpay-logo-horizontal.png';
import { dictLabel, displayLabel } from '@aicabinet/shared-dict';
import { api, authFetch, downloadAuthFile } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import DeviceAssetDeploymentCard from '@/components/device/DeviceAssetDeploymentCard.vue';
import HelpTip from '@/components/HelpTip.vue';
import DeviceJiangyiCard from '@/components/device/DeviceJiangyiCard.vue';
import DeviceJiangyiControlCard from '@/components/device/DeviceJiangyiControlCard.vue';
import DeviceFaultOrderCard from '@/components/device/DeviceFaultOrderCard.vue';
// V350（CB-037）：单柜定价——行内编辑覆盖价/启停/恢复基准，不走弹窗
import DevicePricingCard from '@/components/device/DevicePricingCard.vue';
import DeviceRelatedRecordsTab from '@/components/device/DeviceRelatedRecordsTab.vue';
import DeviceRemoteOpsCard from '@/components/device/DeviceRemoteOpsCard.vue';
import DeviceTempEnvTab from '@/components/device/DeviceTempEnvTab.vue';
import { useDeviceAsset } from '@/composables/device/useDeviceAsset';
import { useDeviceLifecycleActions } from '@/composables/device/useDeviceLifecycleActions';
import { useDevicePricing } from '@/composables/device/useDevicePricing';
import { useDeviceRelatedRecords } from '@/composables/device/useDeviceRelatedRecords';
import { useDeviceRemoteOps } from '@/composables/device/useDeviceRemoteOps';
import { useDeviceTempEnv } from '@/composables/device/useDeviceTempEnv';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { capacitySceneLimitError, sceneLimitHint } from '@/utils/device-scene-limit';
import type { SkuCatalog } from '@aicabinet/shared-types';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

interface DeviceRow {
  deviceId: string;
  deviceName?: string;
  deviceType?: string;
  /** 投放场景（CB-049）：OFFICE/CAMPUS/...；空=未分类 */
  sceneType?: string;
  onlineStatus?: string;
  /** 最近上线时间（在线起点；CB-049 扩展展示字段） */
  lastOnlineAt?: string;
  /** 最近离线时间（CB-049 扩展展示字段） */
  lastOfflineAt?: string;
  merchantId?: string;
  merchantName?: string;
  activeSessionId?: string;
  activeSessionState?: string;
  /** 设备覆盖：AUTO_REFUND | DISPUTE_ONLY | null=继承全局 */
  refundPolicy?: string | null;
  /** 已解析的生效策略 */
  effectiveRefundPolicy?: string;
  /** 自研柜心跳绑定的 IMEI；将邑柜厂商不上报 */
  imei?: string;
  homeWarehouseId?: string | null;
}

interface LifecycleEventRow {
  eventId: number;
  deviceId?: string;
  fromStatus?: string;
  toStatus?: string;
  action?: string;
  operatorId?: number;
  remark?: string;
  createdAt?: string;
}

interface Metrics {
  fillRatePct?: number;
  oosSkuCount?: number;
  lowStockSkuCount?: number;
  nearExpiryLotCount?: number;
  currentTempC?: number | null;
  targetTempC?: number | null;
  tempReportedAt?: string;
  address?: string;
  salesLocked?: boolean;
  appVersion?: string;
  firmwareVersion?: string;
  alertContactName?: string;
  alertContactPhone?: string;
  merchantContactName?: string;
  merchantContactPhone?: string;
  lastRestockAt?: string;
}

/** CB-051：柜×商品库存行（device_sku_inventory，开门柜库存口径） */
interface DeviceInventoryRow {
  skuId: string;
  quantity: number;
  capacity: number;
  lowThreshold: number;
  updatedAt?: string;
  /** 上次配送后库存快照（补货完成后写入；null/缺省=无补货记录） */
  lastRestockQty?: number | null;
  /** 商品单位（sku_catalog.unit，如 罐/瓶/件） */
  unit?: string;
}

interface DeviceDetail {
  device: DeviceRow;
  metrics: Metrics;
  skuInventory?: DeviceInventoryRow[];
  /** CB-080：SKU 已下架但台账行仍残留的死账（不随下架自动清；admin 端可见可清） */
  delistedInventory?: DeviceInventoryRow[];
}

const route = useRoute();
const auth = useAuthStore();
const { canAccessPath, goPath, router } = useNavAccess();
const deviceId = route.params.id as string;

/**
 * 将邑柜：温度指令无可用通道、运维开门走补货链路；两者都按绑定关系隐藏。
 * 厂商不上报 IMEI/固件（协议 §4.2.15 无该字段），SN 只能在绑定表取到，故一并缓存。
 */
const jiangyiRegistered = ref(false);
/** 缺货/低库存的计数单位：开门柜按商品计，货道柜按货道计（与后端 isDoorCabinet 同一判据） */
// 货道概念已退场：设备详情只按商品计
const stockUnitLabel = '商品';
const jiangyiSn = ref('');
watch(
  () => deviceId,
  async (id) => {
    if (!id) return;
    try {
      const view = await api.request<{ binding: { deviceSn?: string } | null }>(
        AdminEndpoints.deviceJiangyi(id),
        'GET'
      );
      jiangyiRegistered.value = view.binding != null;
      jiangyiSn.value = view.binding?.deviceSn || '';
    } catch {
      jiangyiRegistered.value = false;
      jiangyiSn.value = '';
    }
  },
  { immediate: true }
);

// 单柜定价（V350，CB-037）：改价走独立权限点 ops:pricing:edit（资金敏感，与商户端对称）；
// 查看沿用面板口径 ops:device:list（能进详情页即可看，铁律 66）
const canEditPricing = computed(() => auth.hasPerm('ops:pricing:edit'));
const canEditDevice = computed(() => auth.hasPerm('ops:device:edit'));
const canEditTempPlan = computed(() => auth.hasPerm('ops:device:edit'));

const {
  sessions,
  orders,
  sessionTotal,
  orderTotal,
  relatedHydrated,
  loadRelated,
  markRelatedHydrated
} = useDeviceRelatedRecords({ deviceId });
/**
 * 「最近开门」= 最新一条开门记录的时间。关联会话列表后端按 updatedAt DESC 排，
 * 首条即最新；显示取 openTime（真实开门时刻），无则回落 createdAt。
 * 原实现直接铺 activeSessionId（会话 id 串，无语义且进行中会话不随新单移动），已弃用。
 */
const lastOpenAt = computed(() => {
  // 🔴 列表按 updated_at 倒序（后端 findByFiltersOrderByUpdatedAtDesc）：结算/运维动作会把旧会话顶到最前
  // ⇒ 取 [0] 拿到的是「最近更新的会话」而不是「最近开门的会话」。改为按开门时刻取最大。
  let best: string | undefined;
  let bestMs = -1;
  for (const s of sessions.value) {
    const raw = s.openTime || s.createdAt;
    if (!raw) continue;
    const ms = new Date(raw).getTime();
    if (Number.isFinite(ms) && ms > bestMs) {
      bestMs = ms;
      best = raw;
    }
  }
  return best;
});
const loading = ref(true);
const metricsHydrated = ref(false);
const lifecycleHydrated = ref(false);
const slotsHydrated = ref(false);
const cmdLoading = ref('');
const {
  tempPlanEnabled,
  tempPlanEntries,
  tempPlanSaving,
  envRows,
  tempDraft,
  addTempPlanEntry,
  saveTempPlan,
  applyTempPlanNow,
  loadEnvReadings,
  envTypeLabel,
  envUnit,
  syncTempDraftFromMetrics,
  setTargetTemp,
  ensureTempEnvLoaded
} = useDeviceTempEnv({
  deviceId,
  cmdLoading,
  loadDetail: () => loadDetail(),
  canEditTempPlan
});
// 默认停在「在售商品」：概览信息在第一个页签，这里先给运营最常改的陈列与库存
const tab = ref('slots');
// 🔴 页签懒加载 watch 不能放这里：immediate 回调引用的 pricingCardRef /
//    ensurePricingLoaded 都在其后声明（TDZ），immediate 立即执行必炸渲染。
//    整块移到 useDevicePricing 解构之后（见 ensurePricingLoaded 定义处）。
const pricingCardRef = ref<InstanceType<typeof DevicePricingCard> | null>(null);
const device = ref<DeviceRow | null>(null);
const metrics = ref<Metrics | null>(null);
const {
  policy,
  policyLoadFailed,
  policyLoading,
  policySaving,
  reloadPolicy,
  refundPolicyDraft,
  refundPolicySaving,
  globalRefundPolicy,
  effectiveRefundPolicy,
  refundDraftHint,
  refundPriorityHint,
  policyLabel,
  repairTickets,
  repairHydrated,
  syncRefundDraftFromDevice,
  loadGlobalRefundPolicy,
  loadPolicy,
  loadRepairTickets,
  markRepairHydrated,
  repairStatusLabel,
  priorityLabel,
  createRepair,
  saveRefundPolicy,
  savePolicy,
  sendCommand
} = useDeviceRemoteOps({
  deviceId,
  device,
  canEditDevice,
  cmdLoading,
  loadDetail: () => loadDetail()
});
const {
  asset,
  assetSaving,
  assetLoadFailed,
  geoConfigured,
  fillAsset,
  loadAsset,
  saveAsset,
  loadGeoStatus,
  warehouseOptions
} = useDeviceAsset({
  deviceId,
  canEditDevice,
  onDeviceSynced: (row) => {
    if (!device.value) return;
    device.value = {
      ...device.value,
      merchantId: row.merchantId || device.value.merchantId,
      merchantName: row.merchantName || device.value.merchantName,
      deviceName: row.deviceName || device.value.deviceName,
      onlineStatus: row.onlineStatus || device.value.onlineStatus,
      homeWarehouseId: row.homeWarehouseId ?? device.value.homeWarehouseId
    };
  }
});
const homeWarehouseLabel = computed(() => {
  const id = asset.homeWarehouseId || device.value?.homeWarehouseId;
  if (!id) return '未归线';
  const w = warehouseOptions.value.find((item) => item.warehouseId === id);
  return w ? `${w.warehouseName || w.warehouseId}` : id;
});
const canRegenerateDeviceId = computed(
  () =>
    canEditDevice.value &&
    asset.lifecycleStatus === 'INBOUND' &&
    relatedHydrated.value &&
    sessionTotal.value === 0 &&
    orderTotal.value === 0
);
const lifecycleEvents = ref<LifecycleEventRow[]>([]);
const skuInventory = ref<DeviceInventoryRow[]>([]);
const delistedInventory = ref<DeviceInventoryRow[]>([]);

const skus = ref<SkuCatalog[]>([]);
const qrUrl = ref('');
const qrPreviewUrl = ref('');
const qrLoading = ref(true);
const qrHydrated = ref(false);
const qrDownloading = ref(false);
const qrPosterDownloading = ref(false);
let qrObjectUrl: string | null = null;

// ===== 图1 对照（叮当小柜，2026-10-15）：卡片墙 / 单柜上限 / 缺货阈值 / 排序 / 重置价格 =====
// 2026-10-16 改版：陈列网格下线（用户需求），卡片即编辑入口——卡上改覆盖价 + 货道行内编辑。
const listedSkuCount = computed(() => skuInventory.value.length);
const _canEditMerchantConfig = computed(() => auth.hasPerm('ops:merchant:edit'));

/**
 * 卡片价格：复用单柜定价 composable（CB-037 覆盖价体系 + min/max 限价 + 乐观锁），
 * 与「单柜定价」页签同一数据源、同一保存路径，避免两套改价逻辑漂移。
 */
const {
  rows: pricingRows,
  saving: pricingSaving,
  load: loadPricingRows,
  ensureLoaded: ensurePricingLoaded,
  savePrice: savePricingRow,
  resetToBase: resetPricingRow
} = useDevicePricing({ deviceId, canEdit: canEditPricing });

// 页签懒加载（须在 pricingCardRef / ensurePricingLoaded 声明之后：
// immediate 回调 setup 期即执行，放前面会踩 TDZ —— 2026-10-16 设备详情白屏实锤）
watch(
  tab,
  (v) => {
    if (v === 'temp-env') {
      ensureTempEnvLoaded();
    }
    if (v === 'pricing') {
      pricingCardRef.value?.onActive(true);
    }
    // 卡片价格复用单柜定价数据（覆盖价/基准价/乐观锁同一口径）
    if (v === 'slots') {
      ensurePricingLoaded();
    }
  },
  { immediate: true }
);

function pricingRowFor(skuId: string) {
  return pricingRows.value.find((r) => r.skuId === skuId);
}

/** 覆盖价字符串草稿（skuId → 元文本）；无草稿时回填整数分拆分的元文本。 */
const cardPriceDraft = ref<Record<string, string>>({});

async function onCardPriceChange(skuId: string, raw: string) {
  const row = pricingRowFor(skuId);
  const text = raw.trim();
  // 清空输入不等于恢复基准——恢复走显式「恢复基准」按钮（语义见 CB-037）
  const cents = text === '' ? null : yuanToCents(text);
  if (!row || cents == null || cents < row.minPriceCents || cents > row.maxPriceCents) {
    if (row && text !== '') {
      ElMessage.warning(`覆盖价须在 ${yuan(row.minPriceCents)} ~ ${yuan(row.maxPriceCents)} 之间`);
    }
    delete cardPriceDraft.value[skuId];
    return;
  }
  await savePricingRow(row, cents);
  delete cardPriceDraft.value[skuId];
}

async function onCardPriceReset(skuId: string) {
  const row = pricingRowFor(skuId);
  if (!row) return;
  await resetPricingRow(row);
}

interface SkuCard {
  skuId: string;
  skuName: string;
  imageUrl: string;
  brand: string;
  spec: string;
  barcode: string;
  /** 商品单位（sku_catalog.unit，如 罐/瓶/件） */
  unit: string;
  quantity: number;
  capacity: number;
  lowThreshold: number;
  /** CB-051 收尾：上次配送后库存快照（补货完成后写入；null=无补货记录） */
  lastRestockQty: number | null;
  /** 上架时间：暂用商品建档时间（柜×SKU 绑定时戳后续随补货快照一并补） */
  shelvedAt?: string;
  /** 两档判定：缺货=库存为 0；低库存=有货但已到/低于低库存阈值 */
  oos: boolean;
  low: boolean;
  priceCents: number | null;
}

/** CB-051：卡片=柜×商品库存行（device_sku_inventory），不再经货道聚合 */
const skuCards = computed<SkuCard[]>(() =>
  skuInventory.value
    .map((inv) => {
      const sku = skus.value.find((k) => k.skuId === inv.skuId);
      return {
        skuId: inv.skuId,
        skuName: sku?.skuName || inv.skuId,
        imageUrl: sku?.imageUrl || '',
        brand: sku?.brand || '',
        spec: sku?.spec || '',
        barcode: sku?.barcode || '',
        unit: sku?.unit || inv.unit || '',
        quantity: inv.quantity,
        capacity: inv.capacity,
        lowThreshold: inv.lowThreshold,
        lastRestockQty: inv.lastRestockQty ?? null,
        shelvedAt: sku?.createdAt,
        oos: inv.quantity <= 0,
        low: inv.quantity > 0 && inv.quantity <= inv.lowThreshold,
        priceCents: pricingRowFor(inv.skuId)?.effectivePriceCents ?? null
      };
    })
    .sort((a, b) => (a.shelvedAt || '').localeCompare(b.shelvedAt || ''))
);

// ── 上架 / 编辑库存 / 下架（SKU 级，ops:device:edit） ──────────────────
const invDialogVisible = ref(false);
const invMode = ref<'create' | 'edit'>('create');
const invSaving = ref(false);
const invForm = reactive({
  skuId: '',
  quantity: 0,
  capacity: 0,
  lowThreshold: 2,
  responsibleParty: '',
  reason: ''
});
const RESPONSIBLE_PARTIES = [
  { value: 'MERCHANT', label: '商户' },
  { value: 'SUPPLIER', label: '供应商' },
  { value: 'LOGISTICS', label: '物流' },
  { value: 'NONE', label: '无责任方（自然损耗）' },
  { value: 'UNDETERMINED', label: '待认定' }
];

/** E-03：编辑时打开弹窗那一刻的库存——目标值更小（含清零）保存前必须二次确认（即时 FEFO 报损、不可撤回） */
const invOriginalQty = ref(0);
const invQuantityChanged = computed(
  () => invMode.value === 'edit' && Number(invForm.quantity) !== invOriginalQty.value
);

/** 当前选中商品的场景限额提示与实时校验（口径同后端 assertCapacityWithinSceneLimit） */
const invSelectedSku = computed(() => skus.value.find((k) => k.skuId === invForm.skuId) || null);
const invSceneLabel = computed(() => {
  const scene = String(device.value?.sceneType || '').trim();
  return scene ? dictLabel('device_scene_type', scene) || scene : '';
});
const invLimitHint = computed(() =>
  sceneLimitHint(invSelectedSku.value, device.value?.sceneType, invSceneLabel.value)
);
const invCapacityError = computed(() =>
  capacitySceneLimitError({
    capacity: invForm.capacity,
    sceneType: device.value?.sceneType,
    sceneLabel: invSceneLabel.value,
    sku: invSelectedSku.value
  })
);

// 上架候选=未在架的在售商品；已下架（status≠ACTIVE）的 SKU 不允许上架到柜机，
// 与后端设备详情过滤口径一致（2026-10-22：商品管理下架后不应再出现在上架弹窗）
const availableSkus = computed(() =>
  skus.value.filter(
    (k) =>
      (k.status == null || k.status === 'ACTIVE') &&
      !skuInventory.value.some((i) => i.skuId === k.skuId)
  )
);

function openInvCreate() {
  invMode.value = 'create';
  invForm.skuId = '';
  invForm.quantity = 0;
  invForm.capacity = 0;
  invForm.lowThreshold = 2;
  invForm.responsibleParty = '';
  invForm.reason = '';
  invOriginalQty.value = 0;
  invDialogVisible.value = true;
}

function openInvEdit(card: SkuCard) {
  invMode.value = 'edit';
  invForm.skuId = card.skuId;
  invForm.quantity = card.quantity;
  invForm.capacity = card.capacity;
  invForm.lowThreshold = card.lowThreshold;
  invForm.responsibleParty = '';
  invForm.reason = '';
  invOriginalQty.value = card.quantity;
  invDialogVisible.value = true;
}

const invSelectedSkuName = computed(
  () => skus.value.find((k) => k.skuId === invForm.skuId)?.skuName || invForm.skuId || '该商品'
);

async function submitInventory() {
  if (invMode.value === 'create' && !invForm.skuId) {
    ElMessage.warning('请选择要上架的商品');
    return;
  }
  if (invCapacityError.value) {
    ElMessage.warning(invCapacityError.value);
    return;
  }
  // E-03：减库存/清零会立即按 FEFO 报损且不可撤回（不走审批），误填 0 代价极高 ⇒ 保存前二次确认
  const targetQty = Number(invForm.quantity) || 0;
  if (invMode.value === 'edit' && targetQty !== invOriginalQty.value && !invForm.reason.trim()) {
    ElMessage.warning('数量变化必须填写调账原因');
    return;
  }
  if (invMode.value === 'edit' && targetQty < invOriginalQty.value && !invForm.responsibleParty) {
    ElMessage.warning('减少库存必须选择责任方（可填待认定）');
    return;
  }
  if (invMode.value === 'edit' && targetQty < invOriginalQty.value) {
    const goingZero = targetQty === 0;
    try {
      await ElMessageBox.confirm(
        goingZero
          ? `将把「${invSelectedSkuName.value}」的当前库存从 ${invOriginalQty.value} 清零为 0：保存后按盘亏处理：超阈值转审批（库存暂不变），阈值内即时报损。是否继续？`
          : `将把「${invSelectedSkuName.value}」的当前库存从 ${invOriginalQty.value} 调减为 ${targetQty}：减少的 ${invOriginalQty.value - targetQty} 件按盘亏处理：超阈值转审批（库存暂不变），阈值内即时报损。是否继续？`,
        goingZero ? '确认清零库存' : '确认减少库存',
        {
          type: 'warning',
          confirmButtonText: goingZero ? '确认清零' : '确认减库存',
          cancelButtonText: '取消'
        }
      );
    } catch {
      return;
    }
  }
  invSaving.value = true;
  try {
    const saved = await api.request<{ pendingApproval?: boolean; pendingApprovalDocNo?: string }>(
      AdminEndpoints.deviceSkuInventoryPut(deviceId),
      'PUT',
      {
        skuId: invForm.skuId,
        quantity: invForm.quantity,
        capacity: invForm.capacity,
        lowThreshold: invForm.lowThreshold,
        reason:
          invMode.value === 'edit' && targetQty !== invOriginalQty.value
            ? invForm.reason.trim()
            : undefined,
        responsibleParty:
          invMode.value === 'edit' && targetQty < invOriginalQty.value
            ? invForm.responsibleParty
            : undefined
      }
    );
    if (saved?.pendingApproval) {
      ElMessage.success(
        `已转审批，待审批通过后生效${saved.pendingApprovalDocNo ? `（单号 ${saved.pendingApprovalDocNo}）` : ''}`
      );
    } else {
      ElMessage.success('已保存');
    }
    invDialogVisible.value = false;
    await loadDetail();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    invSaving.value = false;
  }
}

/** CB-080：已下架 SKU 的残留台账行——展示与清除（不动 sku_catalog 档案状态） */
const delistedCards = computed(() =>
  delistedInventory.value.map((inv) => {
    const sku = skus.value.find((k) => k.skuId === inv.skuId);
    return {
      skuId: inv.skuId,
      skuName: sku?.skuName || inv.skuId,
      unit: sku?.unit || inv.unit || '',
      quantity: inv.quantity,
      capacity: inv.capacity,
      updatedAt: inv.updatedAt
    };
  })
);

async function onClearDelistedRow(row: { skuId: string; skuName: string; quantity?: number }) {
  if ((row.quantity ?? 0) > 0) {
    ElMessage.warning(
      `「${row.skuName}」残留台账仍有库存 ${row.quantity} 件，不能直接清除；请先清零/回收处置后再清除`
    );
    return;
  }
  try {
    await ElMessageBox.confirm(
      `「${row.skuName}」已下架，本柜仍残留台账行。清除后此柜不再保留该商品的账面与容量配置，是否继续？`,
      '清除残留台账',
      { type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.deviceSkuInventoryDelete(deviceId, row.skuId), 'DELETE');
    ElMessage.success('已清除');
    await loadDetail();
  } catch (e) {
    ElMessage.error(errorMessage(e, '清除失败'));
  }
}

async function onRemoveInventory(card: SkuCard) {
  if (card.quantity > 0) {
    ElMessage.warning(
      `「${card.skuName}」本柜仍有库存 ${card.quantity} 件，不能直接下架删台账；请先编辑库存清零（选责任方，超阈值走审批）或完成回收后再下架`
    );
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认下架「${card.skuName}」？当前库存 0 件，下架后本柜不再售卖该商品。`,
      '下架确认',
      {
        type: 'warning',
        confirmButtonText: '确认下架',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.deviceSkuInventoryDelete(deviceId, card.skuId), 'DELETE');
    ElMessage.success('已下架');
    await loadDetail();
  } catch (e) {
    ElMessage.error(errorMessage(e, '下架失败'));
  }
}

const resettingPrice = ref(false);
async function onResetPricing() {
  const n = listedSkuCount.value;
  try {
    await ElMessageBox.confirm(
      `将清除该柜全部 ${n} 个商品的覆盖价，恢复为商品库默认价。是否继续？`,
      '重置价格',
      { type: 'warning', confirmButtonText: '重置', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  resettingPrice.value = true;
  try {
    const count = await api.request<number>(AdminEndpoints.devicePricingReset(deviceId), 'POST');
    ElMessage.success(count > 0 ? `已重置 ${count} 个覆盖价` : '该柜没有覆盖价，无需重置');
    await loadPricingRows();
    // 🔴 必须走 reload：卡片自带一份 useDevicePricing 实例，onActive→ensureLoaded 被 hydrated 门闩挡住，
    // 重置后定价页会继续显示已清除的覆盖价且 version 过期（再改价必 409）
    pricingCardRef.value?.reload();
  } catch (e) {
    ElMessage.error(errorMessage(e, '重置覆盖价失败'));
  } finally {
    resettingPrice.value = false;
  }
}

function lifecycleLabel(status?: string | null) {
  return displayLabel('device_lifecycle', status || 'DEPLOYED', '未知状态');
}

function lifecycleActionLabel(action?: string | null) {
  return displayLabel('device_lifecycle_action', action, '未知');
}

function revokeQrPreview() {
  if (qrObjectUrl) {
    URL.revokeObjectURL(qrObjectUrl);
    qrObjectUrl = null;
  }
  qrPreviewUrl.value = '';
}

async function loadQr() {
  qrLoading.value = true;
  try {
    // 预览图必须是普通链接二维码，不能用小程序码当主码：
    // 小程序码只有微信扫得出，支付宝用户扫到的是「无法识别二维码」——
    // 柜门是公用入口，换成微信专属码等于把支付宝渠道关掉（2026-08-05
    // 柜门码设计决策已明确列为非目标）。普通码 + 服务端按 UA 分流才是一码两用。
    const link = await api.request<{ deviceId: string; url: string }>(
      AdminEndpoints.deviceQrLink(deviceId),
      'GET'
    );
    qrUrl.value = link.url || '';
    revokeQrPreview();
    const res = await authFetch(
      `${(import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin}${AdminEndpoints.deviceQrPng(deviceId)}`
    );
    if (!res.ok) throw new Error(`二维码生成失败（HTTP ${res.status}）`);
    const blob = await res.blob();
    qrObjectUrl = URL.createObjectURL(blob);
    qrPreviewUrl.value = qrObjectUrl;
  } catch (e) {
    qrUrl.value = '';
    revokeQrPreview();
    ElMessage.error(errorMessage(e, '加载二维码失败'));
  } finally {
    qrHydrated.value = true;
    qrLoading.value = false;
  }
}

async function copyQrLink() {
  if (!qrUrl.value) return;
  try {
    await navigator.clipboard.writeText(qrUrl.value);
    ElMessage.success('已复制链接');
  } catch {
    ElMessage.error('复制失败，请手动选中链接');
  }
}

async function downloadQr() {
  qrDownloading.value = true;
  try {
    await downloadAuthFile(AdminEndpoints.deviceQrPng(deviceId), `${deviceId}-qr.png`);
  } catch (e) {
    ElMessage.error(errorMessage(e, '下载失败'));
  } finally {
    qrDownloading.value = false;
  }
}

/**
 * 带样式贴码：同一张普通链接二维码（deviceQrPng，与预览/纯码下载同源）+ Canvas 合成的
 * 流程说明、设备编号与**官方支付标识素材**，导出可直接打印的 PNG。
 *
 * 客服电话**不写死**：读公开配置 `consumer.service_phone`；未配置或读取失败都不印这一行，
 * 并明确提示操作员（避免印出过期号码，也避免静默吞掉配置读取失败）。
 * 官方标识素材加载失败则整体报错——宁可失败也不印自绘图形（违反两家品牌规范）。
 */
async function downloadStyledQr() {
  qrPosterDownloading.value = true;
  try {
    const res = await authFetch(
      `${(import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin}${AdminEndpoints.deviceQrPng(deviceId)}`
    );
    if (!res.ok) throw new Error(`二维码生成失败（HTTP ${res.status}）`);
    const qrImage = await loadImageFromBlob(await res.blob());
    const [wechatMark, alipayMark] = await Promise.all([
      loadImageFromUrl(wechatPayLogoUrl, '微信支付标识'),
      loadImageFromUrl(alipayLogoUrl, '支付宝标识')
    ]);

    let servicePhone = '';
    try {
      const cfg = await api.request<Record<string, string>>(
        AdminEndpoints.publicConsumerConfig,
        'GET'
      );
      servicePhone = String(cfg?.servicePhone ?? cfg?.['consumer.service_phone'] ?? '').trim();
      if (!servicePhone) {
        ElMessage.warning('未配置客服电话（consumer.service_phone），本次贴码不印客服电话');
      }
    } catch {
      ElMessage.warning('客服电话配置读取失败，本次贴码不印客服电话');
    }

    const canvas = renderCabinetQrPoster({
      deviceId,
      qrImage,
      payMarks: { wechat: wechatMark, alipay: alipayMark },
      servicePhone
    });
    const url = URL.createObjectURL(await canvasToPngBlob(canvas));
    const a = document.createElement('a');
    a.href = url;
    a.download = `${deviceId}-qr-poster.png`;
    a.click();
    URL.revokeObjectURL(url);
  } catch (e) {
    ElMessage.error(errorMessage(e, '生成带样式贴码失败'));
  } finally {
    qrPosterDownloading.value = false;
  }
}

/**
 * 2026-11-19 用户定夺：柜门贴码只保留普通二维码一个出口，「微信小程序码」按钮下线。
 * 理由：柜门是公用入口，小程序码支付宝扫不出来；微信直跳要靠公众平台
 * 「扫普通链接二维码打开小程序」规则实现（配好后同一张普通码两个平台都能扫）。
 * 后端 GET /devices/{id}/wxacode.jpg 保留（运营在微信群/朋友圈分享时可单独取用），
 * 只是后台不再作为柜门码出口。
 */
async function loadLifecycleEvents() {
  try {
    lifecycleEvents.value = await softFallback(
      api.request<LifecycleEventRow[]>(AdminEndpoints.deviceLifecycleEvents(deviceId), 'GET'),
      [],
      '生命周期流水'
    );
  } finally {
    lifecycleHydrated.value = true;
  }
}

// 🔴 过期响应守卫：生命周期/温度环境等操作完成后的 loadDetail 与在途 loadDetail 并发时，
// 携带变更前数据的旧响应不得覆盖新详情（createLoadSeq 同款）。
const loadSeq = createLoadSeq();

async function loadDetail() {
  const seq = loadSeq.begin();
  const detail = await api.request<DeviceDetail>(AdminEndpoints.deviceDetail(deviceId), 'GET');
  // 过时响应丢弃：避免旧详情盖掉刚完成操作后的新状态
  if (!loadSeq.isCurrent(seq)) return;
  device.value = detail.device;
  syncRefundDraftFromDevice(detail.device?.refundPolicy);
  metrics.value = detail.metrics;
  skuInventory.value = detail.skuInventory || [];
  delistedInventory.value = detail.delistedInventory || [];
  slotsHydrated.value = true;
  syncTempDraftFromMetrics(detail.metrics?.targetTempC);
  const results = await Promise.allSettled([
    loadAsset(),
    loadLifecycleEvents(),
    loadRepairTickets(),
    loadGlobalRefundPolicy()
  ]);
  if (results[0].status === 'rejected') {
    ElMessage.error('资产信息加载失败：保存已禁用，请刷新后重试');
  }
  // R2-A8：loadPolicy 原先在 Promise.all 内 —— 资产/生命周期任一失败就整体 reject，
  // 策略区既不加载也不置失败标记（整块空白无重试）。策略独立加载。
  // 过期 loadDetail（allSettled 期间已有更新一轮）不再触发策略拉取，避免旧轮次
  // 的 GET 与新一轮保存/指令竞态（loadPolicy 自身另有 seq 守卫兜底）。
  if (!loadSeq.isCurrent(seq)) return;
  await loadPolicy(!!detail.metrics?.salesLocked);
}

const {
  lifeLoading,
  bindDialogVisible,
  bindMerchantId,
  bindMerchantsLoading,
  bindMerchantOptions,
  hardwareResetLoading,
  regenerateIdLoading,
  canLifecycle,
  lifecycleDisabledReason,
  openBindDialog,
  confirmBindMerchant,
  runLifecycle,
  resetHardwareBinding,
  regenerateDeviceId
} = useDeviceLifecycleActions({
  deviceId,
  asset,
  device,
  canEditDevice,
  canRegenerateDeviceId,
  lifecycleActionLabel,
  fillAsset,
  loadDetail,
  loadLifecycleEvents,
  router
});

async function loadSkus() {
  skus.value =
    (
      await softFallback(
        api.request<{ items: SkuCatalog[] }>(AdminEndpoints.skusCatalogPage, 'GET'),
        { items: [] as SkuCatalog[] },
        '商品目录'
      )
    ).items || [];
}

async function reload() {
  loading.value = true;
  // 软刷新：保留已渲染 KPI/货道/关联表，避免 keep-alive 回页或点刷新时闪「—」/空表
  try {
    await Promise.all([loadDetail(), loadQr()]);
    metricsHydrated.value = true;
    await Promise.all([loadRelated(), loadSkus()]);
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载失败，请重试'));
    metricsHydrated.value = true;
    slotsHydrated.value = true;
    markRepairHydrated();
    markRelatedHydrated();
    lifecycleHydrated.value = true;
    qrHydrated.value = true;
  } finally {
    loading.value = false;
  }
}

function goReplenish() {
  goPath('/stock-health', { deviceId });
}

function goPlanReplenish() {
  goPath('/replenishment', { plan: '1', deviceId, deviceIds: deviceId });
}

function goRestockTasks() {
  goPath('/replenishment', { tab: 'routes', deviceId });
}

onMounted(async () => {
  loading.value = true;
  try {
    await Promise.all([loadDetail(), loadGeoStatus(), loadQr()]);
    metricsHydrated.value = true;
    await Promise.all([loadRelated(), loadSkus()]);
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载失败，请重试'));
    metricsHydrated.value = true;
    slotsHydrated.value = true;
    markRepairHydrated();
    markRelatedHydrated();
    lifecycleHydrated.value = true;
  } finally {
    loading.value = false;
  }
});

/**
 * §04 P2#23：keep-alive 下 onMounted 与首次 onActivated 相邻触发，
 * 两者都发同一批请求（detail/qr/related/skus）⇒ 首屏请求翻倍。
 * 按仓内既有 activatedOnce 范式（MerchantSplitsView / CouponsView）跳过首次 activated：
 * onMounted 已经拉过完整首屏，此处只在「从别的页面切回来」时软刷新。
 */
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reload();
});
</script>

<style scoped>
.muted {
  color: var(--el-text-color-placeholder);
  font-size: var(--admin-font-size-table);
}
.device-ops {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}
.device-ops > .el-page-header {
  margin-bottom: var(--space-2);
  padding-bottom: var(--space-1);
  border-bottom: 1px solid var(--el-border-color-lighter);
}
/*
 * 选项页样式跟全站默认（14px / 权重 500 / 2px 直角下划线，同 LineManagerView 等页面）。
 * 原先这里自带 15px/600/3px 圆角条的覆盖，导致设备详情 tabs 与其它页面观感不一致，已删。
 */
.detail-tabs {
  margin-top: var(--space-1);
}
.page-head-meta {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.page-title-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.page-title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.page-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
/* ── 首屏：左「设备概览」（信息 + 指标），右「柜机二维码」 ────────────────
   窄屏回落单列。两卡等高：二维码卡拉伸填满右列，内部内容垂直居中，
   避免概览较高时右列下方露出一片空白。 */
.device-hero {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: var(--space-4);
  align-items: stretch;
}
@media (max-width: 1280px) {
  .device-hero {
    grid-template-columns: minmax(0, 1fr);
  }
}
/* 关键信息按业务分组（CB-024）：组标题 + 标签在上、值在下的堆叠式格子 */
.info-groups {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.info-group-title {
  margin-bottom: var(--space-2);
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
  color: var(--el-text-color-secondary);
}
.info-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--space-3) var(--space-5);
}
.info-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  /*
   * 预留两行（标签 15.4 + 2px + 值 2 行 39 ≈ 56px）：加载完「商户」格可能多一行商户号、
   * 「开门状态」由纯文本换成 el-tag（高 24）、长地址换行——这些都是 hydration 后才长高，
   * 整格/整行随之顶开。钉住两行高度后行高不再随内容变化。
   */
  min-height: 56px;
}
.info-item--full {
  grid-column: 1 / -1;
}
.info-label {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.info-value {
  min-width: 0;
  font-size: var(--admin-font-size-table);
  line-height: 1.5;
  /* 地址 / 会话号等长文本在格内断行：既不溢出到邻格，也不被省略号吃掉 */
  overflow-wrap: anywhere;
}
.info-value--wrap {
  white-space: normal;
}
.info-sub {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(104px, 1fr));
  gap: var(--space-2);
}
.kpi-grid .stat-tile {
  margin-bottom: 0;
}
/* 2026-11-19：不再拉伸到与左侧概览等高——内容只有一码一链接，撑满整列后
   下方留一大块空白反而像「加载失败」。改为按内容高度贴顶。 */
.hero-qr {
  display: flex;
  flex-direction: column;
  align-self: start;
}
.hero-qr :deep(.el-card__body) {
  flex: 1;
  display: flex;
  flex-direction: column;
}
.hero-qr .page-card-head {
  flex-wrap: wrap;
  row-gap: var(--space-2);
}
.hero-qr .qr-tips {
  max-width: 100%;
}
/* 温度操作条：紧贴指标条下方，操作与「柜内温度」指标相邻 */
.temp-action-bar {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  margin-top: 14px;
  margin-bottom: 14px;
}
.temp-bar-label {
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
  color: var(--el-text-color-secondary);
}
/* 目标温度输入框给稳定宽度，避免值为空时被压成一个「小方块」 */
.temp-action-bar :deep(.el-input-number) {
  width: 120px;
}
/* 2026-12-25 重排：按钮从卡头挪到二维码下方——窄列卡头里 4 钮必然 3+1 折行。
   主操作整行，次操作三等分一行，全部等高对齐。 */
.qr-card .qr-actions {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}
.qr-actions__primary {
  width: 100%;
  margin: 0;
}
.qr-actions__row {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: var(--space-2);
}
.qr-actions__row .el-button {
  width: 100%;
  margin: 0;
  padding-left: var(--space-1);
  padding-right: var(--space-1);
}
/* 2026-11-20 用户定夺：本卡在 >1280 时固定落在 340px 右列，横向「左码右信息」永远放不下
   （168 码 + 24 间距 + 260 信息 > 内容宽），排版会退化成「码贴左上、文字另起一行」，
   视觉上像没对齐。改为竖向居中堆叠：码居中作为主体，链接与提示占满整行左对齐
   （长句居中对齐反而难读）。≤1280 时首屏回落单列、卡片变宽，再恢复横排。 */
.qr-body {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-1) 0 0;
}
.qr-side {
  width: 100%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}
@media (max-width: 1280px) {
  .qr-body {
    flex-direction: row;
    align-items: flex-start;
    gap: var(--space-6);
  }
  .qr-side {
    width: auto;
    flex: 1 1 260px;
  }
  .qr-card .qr-actions {
    width: 220px;
    flex: none;
  }
}
.qr-link-row {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  min-width: 0;
}
.qr-link-label {
  flex: none;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.qr-link {
  flex: 1 1 auto;
  min-width: 0;
  padding: var(--space-1) var(--space-2);
  border-radius: 6px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: var(--admin-font-size-sm);
  line-height: 1.5;
  /* 单行省略防断行：完整链接靠 title 悬停 + 复制链接按钮，不从柜号中间折断 */
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.qr-preview {
  flex: none;
  width: 168px;
  height: 168px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  overflow: hidden;
  background: #fff;
}
.qr-preview img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  display: block;
}
.qr-empty {
  flex: none;
  width: 168px;
  height: 168px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  color: var(--el-text-color-secondary);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
  box-sizing: border-box;
  padding: var(--space-4);
}
.qr-empty.is-loading {
  border-style: solid;
  border-color: var(--el-border-color-lighter);
}
.qr-skeleton {
  width: 120px;
  height: 120px;
  border-radius: 8px;
  background: linear-gradient(
    90deg,
    var(--el-fill-color) 25%,
    var(--el-fill-color-dark) 37%,
    var(--el-fill-color) 63%
  );
  background-size: 400% 100%;
  animation: qr-shimmer 1.2s ease infinite;
}
@keyframes qr-shimmer {
  0% {
    background-position: 100% 0;
  }
  100% {
    background-position: 0 0;
  }
}
.qr-empty-icon {
  font-size: var(--admin-font-size-hero-lg);
  line-height: 1;
  opacity: 0.45;
}
.qr-empty-text {
  font-size: var(--admin-font-size-table);
  color: var(--el-text-color-regular);
}
.qr-empty-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  text-align: center;
  line-height: 1.4;
}
.qr-tips {
  margin: 0;
  padding: 0;
  list-style: none;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.55;
}
.qr-tips li {
  margin-bottom: var(--space-1);
}
.qr-tips strong {
  color: var(--el-text-color-regular);
  font-weight: 600;
  margin-right: 6px;
}
.qr-tips li:last-child {
  margin-bottom: 0;
}
.stat-tile {
  display: block;
  width: 100%;
  text-align: center;
  font: inherit;
  color: inherit;
  border: 1px solid var(--layout-border, #ebeef5);
  cursor: default;
  background: var(--el-fill-color-light);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  margin-bottom: var(--space-2);
}
.stat-tile.warn {
  background: color-mix(in srgb, var(--el-color-warning) 12%, var(--layout-card, #fff));
}
.stat-label {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.stat-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  margin-top: var(--space-1);
  font-variant-numeric: tabular-nums;
}
.stat-hint {
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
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
  line-height: 1.4;
}
.inherit-hint {
  margin-left: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.life-event {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.life-remark {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-regular);
}
.lifecycle-pane {
  min-height: 120px;
}
.slot-toolbar {
  display: flex;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
}
/* 弹窗分组标题（陈列配置/现场盘点），与商品建档弹窗同款（CB-028） */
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
/* ===== 图1 对照（叮当小柜，2026-10-15）：上限/阈值提示条 + 商品卡片墙 + 排序列表 ===== */
.slot-meta-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-4);
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border-radius: 6px;
  background: var(--el-fill-color-light);
  font-size: var(--admin-font-size-sm);
}
.slot-meta-bar .stockout-tip {
  color: var(--el-text-color-regular);
}
.sku-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(230px, 1fr));
  gap: var(--space-3);
}
/* CB-080：已下架残留台账块——弱化呈现，不做卡片底色 */
.delisted-residual {
  margin-top: var(--space-4);
}
.delisted-residual-title {
  margin-bottom: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.delisted-residual-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-1) var(--space-3);
  padding: var(--space-1) 0;
  font-size: var(--admin-font-size-sm);
}
.delisted-residual-row .muted {
  flex: 1;
  min-width: 200px;
}
.delisted-residual-name {
  min-width: 160px;
  font-weight: 600;
}
/*
 * 在售商品加载占位钉一块高度：原来只有一行文字，hydration 后换成卡片墙/空态块，
 * 页尾猛地拉长（滚动条跳动）。96px ≈ 空态盒高度；有商品时仍只向下生长，不回收。
 */
.slots-placeholder {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 96px;
  margin-top: var(--space-4);
  font-size: var(--admin-font-size-sm);
}
.sku-card {
  position: relative;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  padding: 10px;
  background: var(--el-fill-color-blank);
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.sku-card.warn {
  border-color: var(--el-color-danger);
}
.sku-card.low {
  border-color: var(--el-color-warning);
}
.sku-card-head {
  width: 100%;
  display: flex;
  justify-content: space-between;
  align-items: center;
}
/* 卡片顶部：图 + 名称/价格 横排（2026-10-16 改版，卡片即编辑入口） */
.sku-card-top {
  width: 100%;
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.sku-card-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.sku-card-brand {
  font-size: var(--admin-font-size-sm);
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  border-radius: 4px;
  padding: 1px 6px;
}
.sku-card-badge {
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
  color: var(--el-color-danger);
}
.sku-card-badge-low {
  color: var(--el-color-warning);
}
.sku-card-img {
  width: 72px;
  height: 72px;
  object-fit: contain;
  border-radius: 6px;
  background: var(--el-fill-color-light);
}
.sku-card-img-empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--el-text-color-placeholder);
  font-size: var(--admin-font-size-sm);
}
.sku-card-name {
  font-weight: 600;
  overflow-wrap: anywhere;
}
.sku-card-price {
  color: var(--el-color-danger);
  font-weight: 600;
}
.sku-card-price-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  font-size: var(--admin-font-size-sm);
}
.sku-price-input {
  width: 96px;
}
.sku-price-unit {
  color: var(--el-text-color-secondary);
}
.sku-price-base {
  color: var(--el-text-color-secondary);
}
.sku-card-fields {
  width: 100%;
  font-size: var(--admin-font-size-sm);
  display: grid;
  grid-template-columns: 1fr;
  gap: 2px;
  text-align: center;
}
.sku-card-fields label {
  color: var(--el-text-color-secondary);
  margin-right: 6px;
}
.sku-card-actions {
  display: flex;
  justify-content: center;
  gap: 10px;
  margin-top: var(--space-2);
}
/* el-button 相邻默认 margin-left:12px 会与 flex gap 叠加，归零用 gap 控距 */
.sku-card-actions .el-button + .el-button {
  margin-left: 0;
}
/* 上架/编辑库存弹窗：商品容量场景限额提示 */
.scene-limit-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
  color: var(--el-text-color-secondary);
}
</style>
