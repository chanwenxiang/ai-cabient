<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >商品管理<HelpTip
                content="商品主数据：SKU ID 由系统分配纯数字且唯一；商品名称不可重复。识别入驻请到「识别入驻」页按步骤完成挂接、采集与上架。"
                aria-label="商品主数据说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canAccessPath('/sku-vision')" @click="goVision">识别入驻</el-button>
          <el-button v-hasPermi="['ops:sku:edit']" type="primary" @click="openEdit()"
            >新建商品</el-button
          >
        </div>
      </div>
    </template>

    <el-tabs v-model="saleTab" class="status-tabs" @tab-change="onSaleTab">
      <el-tab-pane label="在售商品" name="ACTIVE" />
      <el-tab-pane label="所有商品" name="ALL" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="SKU / 名称 / 条码 / 品牌"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="类目" class="filter-item-sm">
        <el-select v-model="categoryFilter" clearable placeholder="全部类目" @change="search">
          <el-option
            v-for="item in categoryOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="归属" class="filter-item-sm">
        <!-- CB-036：经营归属筛选；未分类单列一桶（宁可空着不可错标） -->
        <el-select v-model="scopeFilter" clearable placeholder="全部归属" @change="search">
          <el-option
            v-for="item in scopeFilterOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
        <el-button
          v-hasPermi="['ops:sku:edit']"
          type="success"
          plain
          :disabled="!crud.selectedKeys.length"
          :loading="batchRelisting"
          @click="batchRelist"
          >批量上架</el-button
        >
        <el-button
          v-hasPermi="['ops:sku:edit']"
          type="danger"
          plain
          :disabled="!crud.selectedKeys.length"
          :loading="batchDelisting"
          @click="batchDelist"
          >批量下架</el-button
        >
        <el-button
          v-hasPermi="['ops:sku:edit']"
          type="danger"
          :disabled="!crud.selectedKeys.length"
          :loading="batchRecalling"
          @click="batchRecall"
          >批量召回</el-button
        >
        <el-button
          type="primary"
          plain
          :disabled="!crud.selectedKeys.length"
          @click="printSelectedLabels"
          >打印标签</el-button
        >
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          class="sku-table"
          row-key="skuId"
          selectable
          :actions="rowActions"
          :action-width="96"
          actions-testid="sku"
          :empty-text="skuEmptyText"
          sort-field-label="添加时间"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="skuId" label="SKU" width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.skuId || '暂无' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="主图"
            width="60"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <img
                v-if="row.imageUrl"
                :src="row.imageUrl"
                alt=""
                class="sku-thumb"
                loading="lazy"
                referrerpolicy="no-referrer"
                @error="onThumbError"
              />
              <div v-else class="sku-thumb sku-thumb--empty">无图</div>
            </template>
          </el-table-column>
          <el-table-column prop="barcode" label="条码" min-width="80" class-name="col-text">
            <template #default="{ row }">{{ row.barcode || '无' }}</template>
          </el-table-column>
          <el-table-column label="名称" min-width="96" class-name="col-text">
            <template #default="{ row }">
              <button
                type="button"
                class="link-cell"
                @click="canEdit ? openEdit(row) : ElMessage.info('当前账号无商品编辑权限')"
              >
                {{ skuNameText(row.skuName) }}
              </button>
            </template>
          </el-table-column>
          <el-table-column prop="brand" label="品牌" min-width="72" class-name="col-text">
            <template #default="{ row }">{{ row.brand || '无' }}</template>
          </el-table-column>
          <el-table-column prop="spec" label="规格" min-width="72" class-name="col-text">
            <template #default="{ row }">{{ skuSpecText(row.spec) }}</template>
          </el-table-column>
          <el-table-column
            prop="unit"
            label="单位"
            width="64"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.unit || '件' }}</template>
          </el-table-column>
          <el-table-column
            prop="packQty"
            label="件装数"
            width="84"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ packQtyCell(row) }}</template>
          </el-table-column>
          <el-table-column
            prop="operationScope"
            label="归属"
            width="76"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="row.operationScope"
                size="small"
                :type="row.operationScope === 'DIRECT' ? 'success' : 'warning'"
              >
                {{ operationScopeLabel(row.operationScope) }}
              </el-tag>
              <span v-else class="scope-unclassified">未分类</span>
            </template>
          </el-table-column>
          <el-table-column label="售价" width="128" align="center" class-name="col-money">
            <template #default="{ row }">
              <!-- B10 行内调价：失焦/回车保存，金额整数分（yuanToCents），失败回滚显示 -->
              <el-input
                v-if="canEdit"
                :model-value="inlinePriceText(row)"
                size="small"
                inputmode="decimal"
                :disabled="inlinePriceSavingId === row.skuId"
                :aria-label="`${row.skuName || row.skuId} 售价（元）`"
                @focus="startInlinePrice(row)"
                @input="inlinePriceDraft[row.skuId] = String($event)"
                @blur="commitInlinePrice(row, $event)"
                @keyup.enter="($event.target as HTMLInputElement).blur()"
              >
                <template #prefix>¥</template>
              </el-input>
              <!-- 批次1：售价缺失可空显示未定价，不假 ¥0.00 -->
              <span v-else>{{ yuanText(row.priceCents, '未定价') }}</span>
            </template>
          </el-table-column>
          <!-- purchaseCostCents 是每件成本、售价是每最小单位售价，列名与折合行必须标明口径 -->
          <el-table-column
            label="采购成本(元/件)"
            width="150"
            align="center"
            class-name="col-money"
          >
            <template #default="{ row }">
              <template v-if="row.purchaseCostCents != null">
                <div>{{ yuanText(row.purchaseCostCents) }}</div>
                <div class="muted">
                  {{ perUnitCostText(row.purchaseCostCents, row.packQty, row.unit) }}
                </div>
              </template>
              <span v-else>无</span>
            </template>
          </el-table-column>
          <el-table-column prop="category" label="类目" min-width="88" class-name="col-text">
            <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="row.offShelfMode === 'RECALL'"
                size="small"
                type="danger"
                :title="row.recalledAt ? `召回于 ${row.recalledAt}` : '已召回'"
              >
                已召回
              </el-tag>
              <el-tag v-else size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                {{ skuStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="将邑挂接"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="jiangyiLinkBySku[row.skuId]"
                size="small"
                type="success"
                :title="`${jiangyiLinkBySku[row.skuId].jiangyiName || ''}（${jiangyiLinkBySku[row.skuId].jiangyiProductId}）`"
                >已挂接</el-tag
              >
              <span v-else-if="jiangyiLinkLoadFailed" class="muted">加载失败</span>
              <span v-else class="muted">未挂接</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="添加时间"
            width="96"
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

    <!--
      商品建档弹窗（CB-025 重设计）：基础信息 / 价格与效期 / 展示与备注 三组两列。
      条码必填（国内包装商品均有 69 码）+「查官方资料」自动带出编码中心登记的名称/品牌/规格/单位（2026-10-12：规格去包装英文前缀与「/罐」式尾缀单位、单位按规格尾缀命中字典带出）。
      保质期/贮存方式/到期禁售是数据模型既有字段，此前漏了录入入口，一并补上；编码中心聚合接口不返回保质期与图片，均需手工上传/填写（实测 2026-10-12）。
    -->
    <el-dialog
      v-model="editDialog"
      :title="form.existing ? '编辑商品' : '新建商品'"
      class="dialog-wide"
      :close-on-click-modal="false"
    >
      <el-alert
        v-if="!form.existing && cloneSource"
        class="clone-source-alert"
        type="info"
        :closable="false"
        show-icon
        description="条码/图片已清空；价格/成本请按目标归属口径填写。"
      >
        <template #title
          >复制自「{{ cloneSource.sourceScope }}」商品 {{ cloneSource.sourceSkuId }}，目标归属「{{
            cloneSource.targetScope
          }}」<HelpTip
            content="条码唯一，不能与源商品共用。保存后两边互不影响；识别由将邑端侧按商品特征完成，复制出的 SKU 需单独在「将邑挂接」关联将邑商品。"
            aria-label="复制商品说明"
        /></template>
      </el-alert>
      <el-form label-width="auto" class="sku-form" @submit.prevent>
        <div class="form-group-title">基础信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item required>
              <template #label
                >商品名称<HelpTip
                  v-if="!form.existing"
                  content="保存后系统自动分配纯数字 SKU 编号。"
                  aria-label="商品编号说明"
              /></template>
              <el-input v-model="form.skuName" placeholder="如 农夫山泉饮用天然水" maxlength="60" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="类目" required>
              <el-select
                v-model="form.category"
                filterable
                clearable
                placeholder="请选择类目"
                style="width: 100%"
              >
                <el-option
                  v-for="item in categoryOptions"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="14">
            <el-form-item required>
              <template #label
                >条码<HelpTip
                  content="可接扫码枪直接扫包装；查询后自动填充名称/品牌/规格/单位（单位按规格尾缀命中字典时），已填过的内容不覆盖。"
                  aria-label="条码查询说明"
              /></template>
              <div class="barcode-field">
                <el-input
                  v-model="form.barcode"
                  placeholder="扫描或输入商品条码（国内多为 69 开头）"
                  @keyup.enter="lookupBarcode"
                />
                <el-button :loading="barcodeLookingUp" @click="lookupBarcode">
                  查官方资料
                </el-button>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="10">
            <el-form-item label="单位">
              <!-- CB-026：单位走系统字典（字典管理可维护）；allow-create 兜底自定义输入 -->
              <el-select
                v-model="form.unit"
                filterable
                allow-create
                default-first-option
                placeholder="选择或输入单位"
                style="width: 100%"
              >
                <el-option
                  v-for="u in unitOptions"
                  :key="u.value"
                  :label="u.label"
                  :value="u.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="14">
            <el-form-item>
              <template #label
                >件装数<HelpTip :content="packQtyHelp" aria-label="件装数说明"
              /></template>
              <!-- CB-061：采购按件、库存/销售按单位，成本按单位折；默认 1 表示无箱规 -->
              <el-input-number
                v-model="form.packQty"
                :min="1"
                :max="9999"
                :step="1"
                style="width: 100%"
              />
              <div class="field-hint">
                1 件 = {{ form.packQty > 0 ? form.packQty : 1 }} {{ packUnitLabel }}
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="品牌">
              <!-- CB-026：品牌走系统字典（开放集，字典管理维护）；allow-create 兜底 -->
              <el-select
                v-model="form.brand"
                filterable
                allow-create
                default-first-option
                clearable
                placeholder="选择或输入品牌"
                style="width: 100%"
              >
                <el-option
                  v-for="b in brandOptions"
                  :key="b.value"
                  :label="b.label"
                  :value="b.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label
                >规格<HelpTip
                  content="单位用英文缩写（ml / L / g / kg），保存时自动转换；同一名称可以有多种规格，名称+规格不能重复。"
                  aria-label="规格填写说明"
              /></template>
              <el-input v-model="form.spec" placeholder="如 550ml" maxlength="40" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label
                >经营归属<HelpTip
                  content="月结、库存与对账报表按归属筛选；拿不准可留空为未分类。"
                  aria-label="经营归属说明"
              /></template>
              <!-- CB-036：字典 sku_operation_scope 维护取值；空=未分类 -->
              <el-select
                v-model="form.operationScope"
                clearable
                placeholder="未分类"
                style="width: 100%"
              >
                <el-option
                  v-for="s in scopeOptions"
                  :key="s.value"
                  :label="s.label"
                  :value="s.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <!-- V612 溯源信息：召回通知与食品安全溯源用，存量可空 -->
        <div class="form-group-title">溯源信息</div>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="生产厂家">
              <el-input v-model="form.manufacturer" placeholder="如 XX食品有限公司" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="生产许可证号">
              <el-input v-model="form.productionLicenseNo" placeholder="SC 编号" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="产地">
              <el-input v-model="form.originPlace" placeholder="如 广东·深圳" />
            </el-form-item>
          </el-col>
        </el-row>

        <!-- CB-049 扩展：商品×场景上架限额——柜内该场景下此商品的上架合计（各货道最大容量之和）不得超过上限 -->
        <div class="form-group-title">
          投放场景与上架限额<HelpTip
            content="设置各场景下该商品的上架合计上限（各库存位最大容量之和）。例如东鹏在「校园」限 1 件、「工厂」限 5 件；柜机绑定商品时按所属场景校验。"
            aria-label="场景上架限额说明"
          />
        </div>
        <el-row v-for="(lim, i) in form.sceneLimits" :key="`scene-${i}`" :gutter="12">
          <el-col :span="11">
            <el-form-item label="场景">
              <el-select v-model="lim.sceneType" placeholder="选择场景" style="width: 100%">
                <el-option
                  v-for="o in dictOptions('device_scene_type')"
                  :key="o.value"
                  :label="o.label"
                  :value="o.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="9">
            <el-form-item label="上限(件)">
              <el-input-number v-model="lim.maxQty" :min="1" :max="9999" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="4">
            <el-button link type="danger" @click="form.sceneLimits.splice(i, 1)">删除</el-button>
          </el-col>
        </el-row>
        <el-button size="small" @click="addSceneLimitRow">添加场景</el-button>

        <div class="form-group-title">价格与效期</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="售价(元)" required>
              <el-input-number
                v-model="form.priceYuan"
                :min="0.01"
                :step="0.1"
                :precision="2"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="采购成本(元/件)">
              <el-input-number
                v-model="form.costYuan"
                :min="0"
                :step="0.1"
                :precision="2"
                style="width: 100%"
              />
              <div class="field-hint">
                <template v-if="formPerUnitCostText">
                  {{ formPerUnitCostText }}（1 件 = {{ form.packQty > 0 ? form.packQty : 1 }}
                  {{ packUnitLabel }}）
                </template>
                <template v-else>
                  按整件填写，不是每{{ packUnitLabel }}成本（1 件 =
                  {{ form.packQty > 0 ? form.packQty : 1 }} {{ packUnitLabel }}）
                </template>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="最低限价(元)">
              <el-input-number
                v-model="form.minPriceYuan"
                :min="0"
                :step="0.1"
                :precision="2"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="最高限价(元)">
              <el-input-number
                v-model="form.maxPriceYuan"
                :min="0"
                :step="0.1"
                :precision="2"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="保质期(天)">
              <el-input-number
                v-model="form.shelfLifeDays"
                :min="1"
                :step="1"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="贮存方式">
              <el-select v-model="form.storageType" style="width: 100%">
                <el-option
                  v-for="opt in storageOptions"
                  :key="opt.value"
                  :label="opt.label"
                  :value="opt.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="临期天数">
              <el-input-number
                v-model="form.nearExpiryDays"
                :min="0"
                :max="365"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label
                >临期价(元)<HelpTip
                  content="库存进入临期窗口后先过期先售，按临期价结算；不填则维持原价。"
                  aria-label="临期价说明"
              /></template>
              <el-input-number
                :model-value="
                  form.nearExpiryPriceCents == null
                    ? undefined
                    : centsToYuanNumber(form.nearExpiryPriceCents)
                "
                :min="0.01"
                :step="0.1"
                :precision="2"
                style="width: 100%"
                @update:model-value="onNearExpiryPriceYuanChange"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="到期禁售(天)">
              <el-input-number
                v-model="form.blockSaleDaysBeforeExpiry"
                :min="0"
                :max="365"
                style="width: 100%"
              />
              <div class="field-hint">距到期不足该天数时自动停售；0 = 不禁售</div>
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">展示与备注</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="状态">
              <el-select v-model="form.status" style="width: 100%">
                <el-option label="上架" value="ACTIVE" />
                <el-option label="下架" value="INACTIVE" />
                <!-- 禁售（DISABLED）此前不在下拉里：编辑禁售商品会被折成「上架」并静默保存 -->
                <el-option label="禁售" value="DISABLED" />
              </el-select>
            </el-form-item>
          </el-col>
          <!-- 克重(g) 输入项已移除（CB-027）：本项目无称重货道、无电商运费，weightGrams 全仓只写不读；
               表单状态仍保留原值随保存回传，避免存量数据被后端 applySkuRequest 置空。 -->
          <el-col :span="24">
            <el-form-item label="主图">
              <div class="sku-image-field">
                <el-upload
                  v-hasPermi="['ops:sku:edit']"
                  :show-file-list="false"
                  accept="image/jpeg,image/png,image/webp,image/gif,.jpg,.jpeg,.png,.webp,.gif"
                  :http-request="onImageUpload"
                  :disabled="imageUploading"
                >
                  <el-button :loading="imageUploading" type="primary" plain>上传图片</el-button>
                </el-upload>
                <el-button v-if="form.imageUrl" link type="danger" @click="form.imageUrl = ''"
                  >清除</el-button
                >
                <div class="field-hint">支持 jpg/png/webp/gif，单张不超过 5MB</div>
                <img
                  v-if="form.imageUrl.trim()"
                  :src="form.imageUrl.trim()"
                  alt="主图预览"
                  class="sku-preview"
                  referrerpolicy="no-referrer"
                />
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="描述">
              <el-input v-model="form.description" type="textarea" :rows="2" maxlength="200" />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="editDialog = false">取消</el-button>
        <el-button v-hasPermi="['ops:sku:edit']" type="primary" :loading="saving" @click="saveEdit"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <!-- 将邑商品库挂接（CB-023 二期） -->
    <SkuJiangyiLinkDialog ref="jiangyiLinkDialog" @changed="loadJiangyiLinkMap" />
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { CopyDocument, EditPen, Link as LinkIcon, Printer } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox, type UploadRequestOptions } from 'element-plus';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import SkuJiangyiLinkDialog from './SkuJiangyiLinkDialog.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDictOptions } from '@/composables/useDictOptions';
import { useAuthStore } from '@/stores/auth';
import { findNavByPath } from '@/config/menu';
import { consumeDictRuntimeEpoch } from '@/stores/dict-runtime';
import {
  cleanOfficialSpec,
  moveLeadingSpecToEnd,
  officialUnitTail,
  toEnglishSpecUnit
} from '@/utils/barcode-spec-clean';
import { yuanToCents, yuanText, centsToYuanFixed, centsToYuanNumber } from '@/utils/display';
import { validateImageFile } from '@/utils/upload-validate';
import { needsPerCaseCostConfirm, perUnitCostText } from '@/utils/purchase-cost-display';
import type {
  BarcodeLookupDto,
  FileAttachmentDto,
  SkuCatalog,
  SkuSceneLimitItem,
  UpsertSkuRequest
} from '@aicabinet/shared-types';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const canEdit = computed(() => auth.hasPerm('ops:sku:edit'));
const jiangyiLinkDialog = ref<InstanceType<typeof SkuJiangyiLinkDialog> | null>(null);

const saving = ref(false);
const imageUploading = ref(false);
const batchDelisting = ref(false);
const batchRecalling = ref(false);
const batchRelisting = ref(false);
const inlinePriceSavingId = ref<string | null>(null);
const inlinePriceDraft = ref<Record<string, string>>({});

function inlinePriceText(row: SkuCatalog) {
  // 售价缺失（null）显示空待填，不假 0.00
  return (
    inlinePriceDraft.value[row.skuId] ??
    (row.priceCents == null ? '' : centsToYuanFixed(row.priceCents))
  );
}
function startInlinePrice(row: SkuCatalog) {
  if (inlinePriceDraft.value[row.skuId] == null) {
    inlinePriceDraft.value[row.skuId] =
      row.priceCents == null ? '' : centsToYuanFixed(row.priceCents);
  }
}
/** 行内调价：只改 priceCents（整数分），其余字段原样回写（toUpsertBody），状态不变。 */
async function commitInlinePrice(row: SkuCatalog, event: FocusEvent) {
  const raw = String((event.target as HTMLInputElement)?.value ?? '').trim();
  // U-F1：另一行保存中时先判 saving 再删草稿——此前先删草稿再 return，
  // 本行调价被静默丢弃且无任何提示。保留草稿并明示，保存完成后重新失焦/回车即提交。
  if (inlinePriceSavingId.value && inlinePriceSavingId.value !== row.skuId) {
    if (raw) inlinePriceDraft.value[row.skuId] = raw;
    ElMessage.warning('上一行售价保存中，本行调价已保留草稿，请稍后再次失焦或回车保存');
    return;
  }
  delete inlinePriceDraft.value[row.skuId];
  if (inlinePriceSavingId.value) return;
  if (!raw) {
    ElMessage.warning('售价不能为空，已恢复原价');
    return;
  }
  const priceCents = yuanToCents(raw);
  if (priceCents == null || priceCents <= 0) {
    ElMessage.warning('售价须为大于 0 的金额，已恢复原价');
    return;
  }
  if (priceCents === row.priceCents) return;
  inlinePriceSavingId.value = row.skuId;
  try {
    const body = { ...toUpsertBody(row, row.status || 'ACTIVE'), priceCents };
    await api.request(AdminEndpoints.sku(row.skuId), 'PUT', body);
    const idx = crud.items.findIndex((x) => x.skuId === row.skuId);
    if (idx >= 0) crud.items[idx] = { ...crud.items[idx], priceCents };
    ElMessage.success(`已调价：${row.skuName || row.skuId} ¥${centsToYuanFixed(priceCents)}`);
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '调价失败，已恢复原价');
  } finally {
    inlinePriceSavingId.value = null;
  }
}
const keyword = ref('');
const categoryFilter = ref('');
const scopeFilter = ref('');
// CB-036：字典两值 + 未分类桶（UNCLASSIFIED 由后端翻译成 IS NULL）
const scopeFilterOptions = computed(() => [
  ...scopeOptions.value,
  { value: 'UNCLASSIFIED', label: '未分类' }
]);
const categoryOptions = useDictOptions('category_code');
const saleTab = ref('ACTIVE');
const editDialog = ref(false);
/** 复制创建来源（CB-036 分家）：非空=本次新建来自某 SKU 的复制 */
const cloneSource = ref<{ sourceSkuId: string; sourceScope: string; targetScope: string } | null>(
  null
);
const barcodeLookingUp = ref(false);

/** 单位/品牌走系统字典（CB-026，字典管理可维护；allow-create 兜底自定义输入） */
const unitOptions = useDictOptions('sku_unit');
const brandOptions = useDictOptions('sku_brand');
const scopeOptions = useDictOptions('sku_operation_scope');
const storageOptions = [
  { value: 'AMBIENT', label: '常温' },
  { value: 'CHILLED', label: '冷藏' },
  { value: 'FROZEN', label: '冷冻' }
];

/** 条码形态：EAN-8 / UPC-A / EAN-13 / ITF-14 纯数字（与后端 isValidBarcode 对齐） */
const BARCODE_RE = /^(?:\d{8}|\d{12}|\d{13}|\d{14})$/;

/** GS1 校验位（从右起 1、3 交替加权，模 10 为 0）——拦截绝大多数输错/乱扫 */
function barcodeChecksumValid(code: string): boolean {
  let sum = 0;
  for (let i = 0; i < code.length; i++) {
    const digit = Number(code[code.length - 1 - i]);
    sum += i % 2 === 0 ? digit : digit * 3;
  }
  return sum % 10 === 0;
}

// 路由深链筛选（keyword/category/sale）须在首查前生效：setup 期同步应用，配合 useCrudTable 自动首载
applyRouteQuery();

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<SkuCatalog>({
  rowKey: (r) => r.skuId,
  fetchPage: (params) =>
    api.request<{ items: SkuCatalog[]; total: number }>(
      AdminEndpoints.skusList(skuQueryParams(params.page, params.size, params.sortDir))
    ),
  // 2026-10-21 用户要求：按添加时间排序（默认最新在前）；方向切换由壳内升/降序按钮驱动重查
  sort: { prop: 'createdAt', mode: 'server', defaultDir: 'desc' }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '商品',
  exportPerm: 'ops:sku:export',
  // 后端建/改商品只认 ops:sku:edit，ops:sku:import 没有任何导入端点把关（见
  // AdminDashboardController MA-149 注释）：按钮按 edit 显示，避免只持 import 码的
  // 账号看到按钮、逐行导入全部 403。import 码的去留需产品拍板（见残留清单）。
  importPerm: 'ops:sku:edit',
  headers: [
    'SKU',
    '条码',
    '名称',
    '品牌',
    '规格',
    '单位',
    '件装数',
    '归属',
    '场景限额',
    '售价(元/最小单位)',
    '采购成本(元/件)',
    '类目',
    '商品状态',
    '添加时间',
    '操作人'
  ],
  templateSample: [
    '',
    '6901234567890',
    '示例可乐',
    '可口可乐',
    '330ml',
    '瓶',
    '24',
    '直营',
    '办公室:10',
    '3.50',
    '28.80',
    '饮料',
    '在售',
    '',
    ''
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.skuId || '',
      row.barcode || '',
      moveLeadingSpecToEnd(row.skuName || ''),
      row.brand || '',
      toEnglishSpecUnit(row.spec || ''),
      row.unit || '',
      row.packQty ?? 1,
      row.operationScope ? operationScopeLabel(row.operationScope) : '未分类',
      sceneLimitsToCsv(row.sceneLimits),
      centsToYuanFixed(row.priceCents),
      row.purchaseCostCents == null ? '' : centsToYuanFixed(row.purchaseCostCents),
      // 类目字典查不到时导出原始码，不能导成「未分类」再导入把类目改掉
      row.category
        ? categoryLabel(row.category) === '未分类'
          ? row.category
          : categoryLabel(row.category)
        : '',
      skuStatusLabel(row.status),
      formatDateTime(row.createdAt),
      row.updatedByName || ''
    ]),
  onImportRows: async (rows) => {
    let ok = 0;
    const errors: string[] = [];
    for (let i = 0; i < rows.length; i += 1) {
      const row = rows[i];
      try {
        await importSkuCsvRow(row);
        ok += 1;
      } catch (e) {
        errors.push(`第 ${i + 2} 行：${e instanceof Error ? e.message : '导入失败'}`);
      }
    }
    if (ok > 0) {
      crud.clearSelection();
      await crud.load();
    }
    return { ok, failed: errors.length, errors };
  }
};

/** CSV 单行导入：校验失败抛错由调用方收集成行级明细，不再静默跳过/中途整批中断。 */
async function importSkuCsvRow(row: Record<string, string>) {
  const skuName = moveLeadingSpecToEnd((row['名称'] || row.skuName || '').trim());
  if (!skuName) throw new Error('名称为空');
  const skuIdRaw = (row['SKU'] || row.skuId || '').trim();
  if (skuIdRaw && !/^\d+$/.test(skuIdRaw)) throw new Error(`SKU 须为纯数字：${skuIdRaw}`);
  const barcode = (row['条码'] || row.barcode || '').trim() || undefined;
  const spec = toEnglishSpecUnit((row['规格'] || row.spec || '').trim());
  const priceRaw = row['售价(元/最小单位)'] ?? row['售价'] ?? row.priceYuan;
  const priceCents = yuanToCents(priceRaw);
  if (priceCents == null || priceCents <= 0) throw new Error('售价须为大于 0 的金额');
  const statusRaw = (row['商品状态'] || row.status || '').trim();
  const statusFromCsv = skuStatusCodeFromCsv(statusRaw);
  if (statusRaw && !statusFromCsv) throw new Error(`未知商品状态：${statusRaw}`);
  const costColumnPresent = '采购成本(元/件)' in row || '成本' in row || 'purchaseCostYuan' in row;
  const costRaw = row['采购成本(元/件)'] ?? row['成本'] ?? row.purchaseCostYuan;
  let purchaseCostCents: number | undefined;
  if (costRaw != null && String(costRaw).trim() !== '') {
    const parsed = yuanToCents(costRaw);
    if (parsed == null || parsed < 0) throw new Error('采购成本(元/件)须为不小于 0 的金额');
    purchaseCostCents = parsed;
  }
  const packRaw = row['件装数'] ?? row.packQty;
  let packQty: number | undefined;
  if (packRaw != null && String(packRaw).trim() !== '') {
    const parsed = Number(String(packRaw).trim());
    if (!Number.isInteger(parsed) || parsed < 1 || parsed > 9999) {
      throw new Error('件装数须为 1..9999 的整数');
    }
    packQty = parsed;
  }
  const categoryRaw = (row['类目'] || row.category || '').trim();
  const category = categoryRaw ? normalizeCategoryToCode(categoryRaw) : '';
  if (
    categoryRaw &&
    categoryOptions.value.length &&
    !categoryOptions.value.some((o) => o.value === category)
  ) {
    throw new Error(`未知类目：${categoryRaw}`);
  }
  const scopeRaw = (row['归属'] || row.operationScope || '').trim();
  const operationScope = normalizeScopeToCode(scopeRaw);
  if (scopeRaw && scopeRaw !== '未分类' && !operationScope) {
    throw new Error(`未知归属：${scopeRaw}`);
  }
  const existing = await findExistingSkuForImport(skuIdRaw, barcode, skuName, spec);
  const sceneRaw = row['场景限额'];
  const sceneLimits =
    sceneRaw != null && String(sceneRaw).trim() !== ''
      ? parseSceneLimitsFromCsv(sceneRaw)
      : existing
        ? undefined
        : parseSceneLimitsFromCsv(sceneRaw);
  const status = statusFromCsv ?? existing?.status ?? 'ACTIVE';
  // 更新走 toUpsertBody 回传存量字段（图片/效期/限价/件装数等 CSV 没有的列不被清掉），
  // 再用 CSV 列覆盖；列存在但为空 = 显式清空，列不存在 = 保留存量。
  const body: UpsertSkuRequest = existing
    ? { ...toUpsertBody(existing, status), sceneLimits }
    : {
        skuId: skuIdRaw || undefined,
        skuName,
        priceCents,
        barcode,
        brand: (row['品牌'] || row.brand || '').trim(),
        spec: spec || undefined,
        unit: (row['单位'] || row.unit || '').trim() || '件',
        packQty: packQty ?? 1,
        category: category || undefined,
        operationScope,
        purchaseCostCents,
        status,
        visionEnabled: true,
        sceneLimits
      };
  if (existing) {
    body.skuName = skuName;
    body.priceCents = priceCents;
    if (barcode) body.barcode = barcode;
    if ('品牌' in row || 'brand' in row) body.brand = (row['品牌'] || row.brand || '').trim();
    if ('规格' in row || 'spec' in row) body.spec = spec;
    if ((row['单位'] || row.unit || '').trim()) {
      body.unit = (row['单位'] || row.unit || '').trim();
    }
    if (packQty != null) body.packQty = packQty;
    if ('类目' in row || 'category' in row) body.category = category;
    if ('归属' in row || 'operationScope' in row) {
      body.operationScope = operationScope ?? '';
    }
    if (costColumnPresent) {
      // 成本列为空 = 清除为未知（0 是后端清除哨兵）；列不存在才保留存量成本
      body.purchaseCostCents = purchaseCostCents ?? 0;
    }
    await api.request(AdminEndpoints.sku(existing.skuId), 'PUT', body);
  } else {
    await api.request(AdminEndpoints.skus, 'POST', body);
  }
}

/**
 * 导入匹配存量商品：按 SKU/条码/名称去服务端查（此前只在当前页 crud.items 里找，
 * 不在当前页的商品会被当新建，撞条码/名称唯一性整批中断）。
 */
async function findExistingSkuForImport(
  skuId: string,
  barcode: string | undefined,
  skuName: string,
  spec: string
): Promise<SkuCatalog | undefined> {
  const q = new URLSearchParams({ page: '0', size: '500', status: 'ALL' });
  q.set('q', skuId || barcode || skuName);
  const data = await api.request<{ items: SkuCatalog[]; total: number }>(
    AdminEndpoints.skusList(q)
  );
  const items = data.items || [];
  const found =
    (skuId ? items.find((i) => i.skuId === skuId) : undefined) ??
    (barcode ? items.find((i) => i.barcode && i.barcode === barcode) : undefined) ??
    items.find(
      (i) =>
        moveLeadingSpecToEnd(i.skuName || '')
          .trim()
          .toLowerCase() === skuName.toLowerCase() &&
        toEnglishSpecUnit(i.spec || '')
          .trim()
          .toLowerCase() === spec.toLowerCase()
    );
  if (!found && (Number(data.total) || 0) > items.length) {
    throw new Error('同名/同条码候选过多，无法确认是否已存在，请填 SKU 或条码后重试');
  }
  return found;
}

function categoryLabel(code?: string | null) {
  if (!code) return '暂无';
  consumeDictRuntimeEpoch();
  return displayLabel('category_code', code, '未分类');
}

/** 写入/编辑时尽量落到字典键值，避免再次出现「标签 vs 键值」不一致 */
function normalizeCategoryToCode(raw?: string | null): string {
  const text = String(raw || '').trim();
  if (!text) return '';
  consumeDictRuntimeEpoch();
  for (const o of dictOptions('category_code')) {
    if (o.value === text || o.label === text) return o.value;
  }
  return text;
}

/** CSV 导出：sceneLimits →「标签:上限;标签2:上限2」；无限额给空串 */
function sceneLimitsToCsv(limits?: SkuSceneLimitItem[] | null): string {
  if (!limits?.length) return '';
  return limits
    .map((l) => {
      consumeDictRuntimeEpoch();
      const opt = dictOptions('device_scene_type').find((o) => o.value === l.sceneType);
      return `${opt?.label || l.sceneType}:${l.maxQty}`;
    })
    .join(';');
}

/**
 * CSV 导入：「办公室:10;高铁站:5」→ sceneLimits。
 * 标签或键值均可；场景名不识别时原样保留交后端白名单校验（400 文案可引导）；
 * 格式错误/上限非法/同场景重复直接抛错成行级明细；整列为空 → undefined。
 */
function parseSceneLimitsFromCsv(raw?: string | null): SkuSceneLimitItem[] | undefined {
  const text = String(raw || '').trim();
  if (!text) return undefined;
  const out: SkuSceneLimitItem[] = [];
  for (const part of text.split(/[;；]/)) {
    const seg = part.trim();
    if (!seg) continue;
    const m = seg.match(/^(.+?)[:：](\d+)$/);
    // 格式错误必须报错：此前静默丢弃坏条目，导入成功但场景限额悄悄少了一条
    if (!m) throw new Error(`场景限额格式应为「场景:上限」，无法识别：${seg}`);
    const qty = Number(m[2]);
    if (!Number.isInteger(qty) || qty <= 0 || qty > 9999) {
      throw new Error(`场景限额上限须为 1..9999 的整数：${seg}`);
    }
    consumeDictRuntimeEpoch();
    const name = m[1].trim();
    const opt = dictOptions('device_scene_type').find((o) => o.value === name || o.label === name);
    const sceneType = opt?.value || name;
    if (out.some((o) => o.sceneType === sceneType)) {
      throw new Error(`场景限额重复：${name}`);
    }
    out.push({ sceneType, maxQty: qty });
  }
  return out.length ? out : undefined;
}

/** CSV 导入：归属标签→键值（直营→DIRECT；未分类/空→undefined 不覆盖） */
function normalizeScopeToCode(raw?: string | null): string | undefined {
  const text = String(raw || '').trim();
  if (!text || text === '未分类') return undefined;
  consumeDictRuntimeEpoch();
  for (const o of dictOptions('sku_operation_scope')) {
    if (o.value === text || o.label === text) return o.value;
  }
  return undefined;
}

const form = reactive({
  existing: false,
  skuId: '',
  skuCode: undefined as number | undefined,
  skuName: '',
  barcode: '',
  // R11（CB-025 一致性）：编辑态记录「打开时的存量条码」。GS1 校验位只在**改了/新建**时拦；
  // 存量码若校验位不成立（如早期种子码），重开编辑不应被锁死（原来会拒绝保存任何改动）。
  barcodeAtLoad: '',
  brand: '',
  spec: '',
  unit: '件',
  // CB-061：件装数（每件的支数），用于采购按件、库存/销售按支的换算；默认 1 表示无箱规。
  packQty: 1,
  // 新建不留默认价（2026-10-12 用户反馈：默认 3.5 看着像上次没清掉的数据）；保存校验会拦空值
  priceYuan: undefined as number | undefined,
  costYuan: undefined as number | undefined,
  // V350（CB-037）：限价（元）；最低留空=不限（支持打折/清仓），最高留空=默认售价 2 倍
  minPriceYuan: undefined as number | undefined,
  maxPriceYuan: undefined as number | undefined,
  category: '',
  // CB-027：表单不再暴露「克重」，但保留状态随编辑加载/保存回传 —— 后端 applySkuRequest
  // 会无条件写入 weightGrams，不回传会把存量值置空；本项目无称重/运费链路，该字段无消费方。
  weightGrams: undefined as number | undefined,
  status: 'ACTIVE',
  statusAtLoad: undefined as string | undefined,
  // 已召回标记（打开编辑时）：改价/重新上架前二次确认，是否应直接禁止待业务确认
  offShelfModeAtLoad: undefined as string | undefined,
  priceCentsAtLoad: undefined as number | undefined,
  imageUrl: '',
  description: '',
  // preserve vision fields on update
  visionEnabled: true,
  minChargeConfidence: undefined as number | undefined,
  detectionMinConfidence: undefined as number | undefined,
  shelfLifeDays: undefined as number | undefined,
  nearExpiryDays: undefined as number | undefined,
  blockSaleDaysBeforeExpiry: undefined as number | undefined,
  storageType: undefined as string | undefined,
  nearExpiryPriceCents: undefined as number | undefined,
  // CB-036：新建默认直营（丰e足食锚点：直营为主的主数据以直营为默认口径）；编辑随行加载
  operationScope: '',
  // V612 溯源字段（存量可空）
  manufacturer: '',
  productionLicenseNo: '',
  originPlace: '',
  // CB-049 扩展：商品×场景上架限额（商品必须至少配一个场景）
  sceneLimits: [] as Array<{ sceneType: string; maxQty: number | undefined }>
});

/** 件装数帮助文案跟当前单位走（改前写死「支/瓶」，饮料设「罐」时会误导） */
const packUnitLabel = computed(() => String(form.unit || '').trim() || '件');
const packQtyHelp = computed(
  () =>
    `填写每件的${packUnitLabel.value}数（如 1 箱 = 24 ${packUnitLabel.value}则填 24）。采购下单/收货以「件」为单位，库存/销售以「${packUnitLabel.value}」为单位，成本自动折算为每${packUnitLabel.value}；默认 1 表示无箱规。`
);
/** 表单采购成本（元/件）实时折合每最小单位；未填成本时为空串，模板改显示口径提示。 */
const formPerUnitCostText = computed(() => {
  if (form.costYuan == null || Number.isNaN(form.costYuan)) return '';
  const cents = yuanToCents(form.costYuan);
  return cents == null ? '' : perUnitCostText(cents, form.packQty, packUnitLabel.value);
});
function packQtyCell(row: { packQty?: number; unit?: string }) {
  const p = Number(row.packQty) || 1;
  return p > 1 ? `${p} ${row.unit || '件'}/件` : '—';
}

function addSceneLimitRow() {
  form.sceneLimits.push({ sceneType: '', maxQty: undefined });
}

const skuEmptyText = computed(() => {
  const filtered =
    (keyword.value ?? '').trim() ||
    (categoryFilter.value ?? '').trim() ||
    (scopeFilter.value ?? '').trim();
  if (saleTab.value === 'ACTIVE') {
    if (filtered) return '在售列表无匹配商品，可清空筛选或切换到「所有商品」';
    return '暂无在售商品，可切换到「所有商品」查看已下架项';
  }
  if (filtered) return '无匹配商品';
  return '暂无商品';
});

function canAccessPath(path: string) {
  const nav = findNavByPath(path);
  if (!nav) return false;
  if (!nav.perm) return true;
  return auth.hasPerm(nav.perm);
}

function goVision() {
  router.push('/sku-vision');
}

function onThumbError(e: Event) {
  const img = e.target as HTMLImageElement | null;
  if (!img) return;
  const placeholder = document.createElement('div');
  placeholder.className = 'sku-thumb sku-thumb--empty';
  placeholder.textContent = '无图';
  img.replaceWith(placeholder);
}

async function onImageUpload(options: UploadRequestOptions) {
  const file = options.file as File;
  if (!file) return;
  const check = validateImageFile(file);
  if (!check.ok) {
    ElMessage.warning(check.message);
    options.onError?.(new Error(check.message) as never);
    return;
  }
  imageUploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const formData = new FormData();
    formData.append('file', file);
    const res = await authFetch(`${base}${AdminEndpoints.skusImage}`, {
      method: 'POST',
      body: formData
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const uploaded = json.data as FileAttachmentDto;
    if (!uploaded?.url) {
      throw new Error('上传成功但未返回图片地址');
    }
    form.imageUrl = uploaded.url;
    ElMessage.success('主图已上传');
    options.onSuccess?.(uploaded as never);
  } catch (e) {
    const msg = e instanceof Error ? e.message : '上传失败';
    ElMessage.error(msg);
    options.onError?.(e as never);
  } finally {
    imageUploading.value = false;
  }
}

function onSaleTab() {
  syncRouteQuery();
  void crud.search();
}

function skuStatusLabel(status?: string) {
  return displayLabel('sku_status', status, '未知状态');
}

/** 名称展示：官方名称首部的规格挪到末尾（330ml雪碧… → 雪碧… 330ml） */
function skuNameText(name?: string | null) {
  return moveLeadingSpecToEnd(name || '') || '无';
}

/** 规格展示：计量单位统一英文（毫升→ml 等） */
function skuSpecText(spec?: string | null) {
  return toEnglishSpecUnit(spec || '') || '无';
}

/** 经营归属 label（CB-036 字典 sku_operation_scope）；空值由调用方自行处理 */
function operationScopeLabel(scope?: string | null) {
  if (!scope) return '未分类';
  consumeDictRuntimeEpoch();
  return displayLabel('sku_operation_scope', scope, scope);
}

function toUpsertBody(row: SkuCatalog, status: string): UpsertSkuRequest {
  const priceRaw = Number(row.priceCents);
  // 保留真实 0（免费/未填价由调用方校验）；勿用 || 1 静默改价
  const priceCents = Number.isFinite(priceRaw) && priceRaw >= 0 ? priceRaw : 0;
  return {
    skuId: row.skuId,
    skuName: row.skuName || row.skuId,
    priceCents,
    weightGrams: row.weightGrams,
    visionEnabled: row.visionEnabled ?? true,
    imageUrl: row.imageUrl,
    description: row.description,
    category: row.category,
    barcode: row.barcode,
    brand: row.brand,
    spec: row.spec,
    unit: row.unit || '件',
    status,
    // 状态 CAS：带读到行时的原状态，期间被召回/下架则服务端 409，不整行复活
    expectedStatus: row.status || undefined,
    shelfLifeDays: row.shelfLifeDays,
    nearExpiryDays: row.nearExpiryDays,
    blockSaleDaysBeforeExpiry: row.blockSaleDaysBeforeExpiry,
    storageType: row.storageType,
    purchaseCostCents: row.purchaseCostCents,
    nearExpiryPriceCents: row.nearExpiryPriceCents,
    minChargeConfidence: row.minChargeConfidence,
    detectionMinConfidence: row.detectionMinConfidence,
    operationScope: row.operationScope || undefined,
    // packQty/min/max 此前漏回传：行内调价/批量上下架会把件装数归 1（每件成本折合失真）、
    // 把限价清掉。sceneLimits 刻意不带（null=保留原限额，避免场景字典停用后上下架被限额校验拦）。
    packQty: row.packQty ?? 1,
    minPriceCents: row.minPriceCents,
    maxPriceCents: row.maxPriceCents,
    manufacturer: row.manufacturer,
    productionLicenseNo: row.productionLicenseNo,
    originPlace: row.originPlace
  };
}

async function batchDelist() {
  const selected = crud.items.filter((d) => crud.selectedKeys.map(String).includes(d.skuId));
  const targets = selected.filter((d) => d.status === 'ACTIVE');
  const skipped = selected.length - targets.length;
  if (!targets.length) {
    ElMessage.warning('请勾选在售商品');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认将 ${targets.length} 个商品下架？下架后不再出现在在售列表。${skipped ? `另有 ${skipped} 个非在售状态将跳过。` : ''}`,
      '批量下架',
      { type: 'warning', confirmButtonText: '确认下架' }
    );
  } catch {
    return;
  }
  batchDelisting.value = true;
  let ok = 0;
  let fail = 0;
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.sku(row.skuId), 'PUT', toUpsertBody(row, 'INACTIVE'));
        const idx = crud.items.findIndex((x) => x.skuId === row.skuId);
        if (idx >= 0) crud.items[idx] = { ...crud.items[idx], status: 'INACTIVE' };
        ok += 1;
      } catch {
        fail += 1;
      }
    }
    if (fail === 0) {
      ElMessage.success(`已下架 ${ok} 个商品`);
      crud.clearSelection();
    } else ElMessage.warning(`下架完成：成功 ${ok}，失败 ${fail}。勾选已保留，可重试`);
  } finally {
    batchDelisting.value = false;
  }
}

/** B10 批量上架：只恢复 INACTIVE（下架）商品；DISABLED（禁售）不进批量，须单条编辑确认。 */
async function batchRelist() {
  const selected = crud.items.filter((d) => crud.selectedKeys.map(String).includes(d.skuId));
  const targets = selected.filter((d) => d.status === 'INACTIVE');
  const skipped = selected.length - targets.length;
  if (!targets.length) {
    ElMessage.warning('请勾选已下架商品（禁售商品不进批量上架）');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认将 ${targets.length} 个商品恢复上架？${skipped ? `另有 ${skipped} 个非下架状态将跳过。` : ''}`,
      '批量上架',
      { type: 'warning', confirmButtonText: '确认上架' }
    );
  } catch {
    return;
  }
  batchRelisting.value = true;
  let ok = 0;
  let fail = 0;
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.sku(row.skuId), 'PUT', toUpsertBody(row, 'ACTIVE'));
        const idx = crud.items.findIndex((x) => x.skuId === row.skuId);
        if (idx >= 0) crud.items[idx] = { ...crud.items[idx], status: 'ACTIVE' };
        ok += 1;
      } catch {
        fail += 1;
      }
    }
    if (fail === 0) {
      ElMessage.success(`已上架 ${ok} 个商品`);
      crud.clearSelection();
    } else ElMessage.warning(`上架完成：成功 ${ok}，失败 ${fail}。勾选已保留，可重试`);
  } finally {
    batchRelisting.value = false;
  }
}

/** 批量召回：立即停售 + 对有库存柜生成回收任务（与下架停补卖完为止不同）。 */
async function batchRecall() {
  const selected = crud.items.filter((d) => crud.selectedKeys.map(String).includes(d.skuId));
  const targets = selected.filter((d) => d.status === 'ACTIVE');
  const skipped = selected.length - targets.length;
  if (!targets.length) {
    ElMessage.warning('请勾选在售商品');
    return;
  }
  let reason = '';
  try {
    const { value } = await ElMessageBox.prompt(
      `确认召回 ${targets.length} 个商品？将立即停售，并对仍有库存的柜机生成回收任务。${skipped ? `另有 ${skipped} 个非在售状态将跳过。` : ''}`,
      '批量召回',
      { type: 'warning', confirmButtonText: '确认召回', inputPlaceholder: '召回原因（可选）' }
    );
    reason = value || '';
  } catch {
    return;
  }
  batchRecalling.value = true;
  let ok = 0;
  let fail = 0;
  let tasks = 0;
  try {
    for (const row of targets) {
      try {
        const res = await api.request<{ recallTasks?: number }>(
          AdminEndpoints.skuRecall(row.skuId),
          'POST',
          { reason }
        );
        tasks += res?.recallTasks ?? 0;
        const idx = crud.items.findIndex((x) => x.skuId === row.skuId);
        if (idx >= 0)
          crud.items[idx] = {
            ...crud.items[idx],
            status: 'INACTIVE',
            offShelfMode: 'RECALL',
            recalledAt: new Date().toISOString()
          };
        ok += 1;
      } catch {
        fail += 1;
      }
    }
    if (fail === 0) {
      ElMessage.success(`已召回 ${ok} 个商品，生成回收任务 ${tasks} 个`);
      crud.clearSelection();
    } else
      ElMessage.warning(
        `召回完成：成功 ${ok}，失败 ${fail}，回收任务 ${tasks} 个。勾选已保留，可重试`
      );
  } finally {
    batchRecalling.value = false;
  }
}

/**
 * 商品状态「CSV 标签/码 → 码」。
 *
 * 🔴 必须从字典反推：导出写的是字典标签（在售/停用/禁售），旧硬编码表把「停用」映到 DISABLED
 * 且完全不认识「禁售」⇒ 导出再导入会把禁售商品改回在售、停用商品改成禁售（数据被静默改写）。
 * 无法识别时返回 undefined，由调用方决定「更新保留原状态 / 新建落 ACTIVE」。
 */
function skuStatusCodeFromCsv(raw?: string): string | undefined {
  const v = (raw || '').trim();
  if (!v) return undefined;
  consumeDictRuntimeEpoch();
  for (const o of dictOptions('sku_status')) {
    if (o.label === v || o.value.toUpperCase() === v.toUpperCase()) return o.value;
  }
  return undefined;
}

/** 商品管理「将邑挂接」状态列 + 行内解挂：一次拉全量生效挂接 join 到行（后端 /jiangyi/links）。 */
interface ActiveJiangyiLink {
  id: number;
  jiangyiProductId: string;
  jiangyiName: string | null;
}
const jiangyiLinkBySku = ref<Record<string, ActiveJiangyiLink>>({});
// R3-A-R3-3：加载失败不得静默假报「未挂接」（A11 同族）；翻页重拉要有请求时点守卫。
const jiangyiLinkLoadFailed = ref(false);
let linkMapSeq = 0;
async function loadJiangyiLinkMap() {
  const seq = ++linkMapSeq;
  try {
    const links = await api.request<
      { id: number; skuId: string; jiangyiProductId: string; jiangyiName: string | null }[]
    >(AdminEndpoints.jiangyiLinks, 'GET');
    const map: Record<string, ActiveJiangyiLink> = {};
    for (const l of links ?? []) {
      if (!map[l.skuId]) {
        map[l.skuId] = {
          id: l.id,
          jiangyiProductId: l.jiangyiProductId,
          jiangyiName: l.jiangyiName
        };
      }
    }
    if (seq !== linkMapSeq) return;
    jiangyiLinkBySku.value = map;
    jiangyiLinkLoadFailed.value = false;
  } catch {
    if (seq !== linkMapSeq) return;
    jiangyiLinkBySku.value = {};
    jiangyiLinkLoadFailed.value = true;
  }
}
watch(
  () => crud.items.map((r) => r.skuId).join(','),
  () => void loadJiangyiLinkMap(),
  { immediate: true }
);

async function unbindJiangyi(row: SkuCatalog) {
  const link = jiangyiLinkBySku.value[row.skuId];
  if (!link) return;
  try {
    await ElMessageBox.confirm(
      `解挂 ${row.skuName || row.skuId} 与将邑商品的关联？解挂后识别不再推荐此关联（留痕可复活）。`,
      '解挂确认',
      { type: 'warning', confirmButtonText: '解挂', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await api.request(`${AdminEndpoints.skuJiangyiLink(row.skuId)}/${link.id}`, 'DELETE');
    ElMessage.success('已解挂');
    await loadJiangyiLinkMap();
  } catch (e) {
    ElMessage.error(errorMessage(e, '解挂失败'));
  }
}

function rowActions(row: SkuCatalog): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  if (canEdit.value) {
    acts.push({ key: 'edit', label: '编辑', icon: EditPen, type: 'primary' });
    acts.push({ key: 'clone', label: '复制创建', icon: CopyDocument, type: 'primary' });
    acts.push({ key: 'jiangyi-link', label: '将邑挂接', icon: LinkIcon, type: 'primary' });
    if (jiangyiLinkBySku.value[row.skuId]) {
      acts.push({ key: 'jiangyi-unbind', label: '解挂', icon: LinkIcon, type: 'primary' });
    }
  }
  if (auth.hasPerm('ops:sku-review:list')) {
    acts.push({ key: 'sku-review', label: '选品诊断', icon: LinkIcon, type: 'primary' });
  }
  acts.push({ key: 'print-label', label: '打印标签', icon: Printer, type: 'primary' });
  return acts;
}

function onAction({ key, row }: { key: string; row: SkuCatalog }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'clone') openClone(row);
  else if (key === 'print-label') openPrintLabels([row.skuId]);
  else if (key === 'jiangyi-link') jiangyiLinkDialog.value?.open(row);
  else if (key === 'jiangyi-unbind') void unbindJiangyi(row);
  else if (key === 'sku-review')
    void router.push({ path: '/sku-review', query: { keyword: row.skuId } });
}

/**
 * 复制创建（CB-036 分家方案）：直营/非直营卖同一款商品时，从现有 SKU 复制出另一条
 * 独立 SKU——物理属性（条码/规格/图片/识别参数）预填沿用，经营属性（价格/成本/归属）
 * 由操作人重填，两边从此互不影响。识别不受影响：两个 SKU 可挂将邑同一个商品，
 * 识别模型只有一份，各柜映射到各自的 SKU 行。
 */
function openClone(row: SkuCatalog) {
  const sourceScope = row.operationScope || '';
  const targetScope = sourceScope === 'DIRECT' ? 'NON_DIRECT' : 'DIRECT';
  const scopeLabel = (v: string) =>
    v === 'DIRECT' ? '直营' : v === 'NON_DIRECT' ? '非直营' : '未分类';
  const sourceScopeText = scopeLabel(sourceScope);
  const targetScopeText = scopeLabel(targetScope);
  const go = () => {
    openEdit();
    form.skuName = moveLeadingSpecToEnd(row.skuName || '');
    form.barcode = '';
    form.brand = row.brand || '';
    form.spec = toEnglishSpecUnit(row.spec || '');
    form.unit = row.unit || '件';
    form.packQty = row.packQty ?? 1;
    form.category = normalizeCategoryToCode(row.category);
    form.weightGrams = row.weightGrams;
    form.status = 'ACTIVE';
    form.imageUrl = '';
    form.description = row.description || '';
    form.visionEnabled = row.visionEnabled ?? true;
    form.minChargeConfidence = row.minChargeConfidence;
    form.detectionMinConfidence = row.detectionMinConfidence;
    form.shelfLifeDays = row.shelfLifeDays;
    form.nearExpiryDays = row.nearExpiryDays;
    form.blockSaleDaysBeforeExpiry = row.blockSaleDaysBeforeExpiry;
    form.storageType = row.storageType || 'AMBIENT';
    form.operationScope = targetScope;
    form.manufacturer = row.manufacturer || '';
    form.productionLicenseNo = row.productionLicenseNo || '';
    form.originPlace = row.originPlace || '';
    form.sceneLimits = [{ sceneType: '', maxQty: undefined }];
    cloneSource.value = {
      sourceSkuId: row.skuId,
      sourceScope: sourceScopeText,
      targetScope: targetScopeText
    };
  };
  if (sourceScopeText === targetScopeText) {
    // 源本身未分类：目标默认直营（操作人可改），不打断
    go();
    return;
  }
  ElMessageBox.confirm(
    `将从「${sourceScopeText}」商品 ${row.skuName || row.skuId}（${row.skuId}）复制一条「${targetScopeText}」新商品：` +
      `条码/图片需重新填写或上传，价格/成本/归属请按${targetScopeText}口径填写；` +
      `两边此后互不影响（识别仍走同一个将邑模型）。继续？`,
    '复制创建',
    { type: 'info', confirmButtonText: '继续', cancelButtonText: '取消' }
  )
    .then(go)
    .catch(() => {});
}

function openPrintLabels(ids: Array<string | number>) {
  const list = ids.map(String).filter(Boolean);
  if (!list.length) {
    ElMessage.warning('请先选择要打印标签的商品');
    return;
  }
  const url = router.resolve({
    name: 'print',
    query: { type: 'labels', ids: list.join(',') }
  }).href;
  globalThis.open(url, '_blank', 'noopener,noreferrer');
}
function printSelectedLabels() {
  openPrintLabels(crud.selectedKeys);
}

function openEdit(row?: SkuCatalog) {
  if (row) {
    form.existing = true;
    form.skuId = row.skuId;
    form.skuCode = row.skuCode;
    form.skuName = moveLeadingSpecToEnd(row.skuName || '');
    form.barcode = row.barcode || '';
    form.barcodeAtLoad = row.barcode || '';
    form.brand = row.brand || '';
    form.spec = toEnglishSpecUnit(row.spec || '');
    form.unit = row.unit || '件';
    form.packQty = row.packQty ?? 1;
    form.priceYuan = centsToYuanNumber(row.priceCents);
    form.costYuan =
      row.purchaseCostCents == null ? undefined : centsToYuanNumber(row.purchaseCostCents);
    form.minPriceYuan =
      row.minPriceCents == null ? undefined : centsToYuanNumber(row.minPriceCents);
    form.maxPriceYuan =
      row.maxPriceCents == null ? undefined : centsToYuanNumber(row.maxPriceCents);
    form.category = normalizeCategoryToCode(row.category);
    form.weightGrams = row.weightGrams;
    // 原值回填：DISABLED（禁售）此前会被折成 ACTIVE，编辑保存即把禁售商品重新上架
    form.status = row.status ?? 'ACTIVE';
    form.statusAtLoad = row.status ?? undefined;
    form.offShelfModeAtLoad = row.offShelfMode ?? undefined;
    form.priceCentsAtLoad = row.priceCents;
    form.imageUrl = row.imageUrl || '';
    form.description = row.description || '';
    form.visionEnabled = row.visionEnabled ?? true;
    form.minChargeConfidence = row.minChargeConfidence;
    form.detectionMinConfidence = row.detectionMinConfidence;
    form.shelfLifeDays = row.shelfLifeDays;
    form.nearExpiryDays = row.nearExpiryDays;
    form.blockSaleDaysBeforeExpiry = row.blockSaleDaysBeforeExpiry;
    form.storageType = row.storageType || 'AMBIENT';
    form.nearExpiryPriceCents = row.nearExpiryPriceCents;
    form.operationScope = row.operationScope || '';
    form.manufacturer = row.manufacturer || '';
    form.productionLicenseNo = row.productionLicenseNo || '';
    form.originPlace = row.originPlace || '';
    form.sceneLimits = (row.sceneLimits || []).map((l) => ({
      sceneType: l.sceneType,
      maxQty: l.maxQty
    }));
  } else {
    form.existing = false;
    form.skuId = '';
    form.skuCode = undefined;
    form.skuName = '';
    form.barcode = '';
    form.barcodeAtLoad = '';
    form.brand = '';
    form.spec = '';
    form.unit = '件';
    form.packQty = 1;
    // 🔴 必须显式清：form 是页面级常驻 reactive，编辑分支(:1161)会把上一商品的进货价写进来，
    // 漏这一行就等于「新建 SKU 默认继承别人的成本」，直接污染 :1352 提交的 purchaseCostCents。
    form.priceYuan = undefined;
    form.costYuan = undefined;
    form.minPriceYuan = undefined;
    form.maxPriceYuan = undefined;
    form.category = '';
    form.weightGrams = undefined;
    form.status = 'ACTIVE';
    form.statusAtLoad = undefined;
    form.offShelfModeAtLoad = undefined;
    form.priceCentsAtLoad = undefined;
    form.imageUrl = '';
    form.description = '';
    form.visionEnabled = true;
    form.minChargeConfidence = undefined;
    form.detectionMinConfidence = undefined;
    form.shelfLifeDays = undefined;
    form.nearExpiryDays = undefined;
    form.blockSaleDaysBeforeExpiry = undefined;
    form.storageType = 'AMBIENT';
    form.nearExpiryPriceCents = undefined;
    form.operationScope = 'DIRECT';
    form.manufacturer = '';
    form.productionLicenseNo = '';
    form.originPlace = '';
    form.sceneLimits = [{ sceneType: '', maxQty: undefined }];
    // 普通新建：清掉复制来源提示（复制路径由 openClone 在 openEdit 之后自行设置）
    cloneSource.value = null;
  }
  editDialog.value = true;
}

/** 查官方资料（CB-025）：条码 → 编码中心注册库，只填空字段不覆盖已填内容 */
async function lookupBarcode() {
  const code = form.barcode.trim();
  if (!code) {
    ElMessage.warning('请先扫描或输入商品条码');
    return;
  }
  if (!BARCODE_RE.test(code)) {
    ElMessage.warning('条码须为 8 / 12 / 13 / 14 位纯数字');
    return;
  }
  barcodeLookingUp.value = true;
  try {
    const res = await api.request<BarcodeLookupDto>(AdminEndpoints.skuBarcodeLookup(code));
    if (!res.found) {
      ElMessage.info(res.message || '编码中心未登记该条码，请手工填写资料');
      return;
    }
    const filled: string[] = [];
    if (!form.skuName.trim() && res.name) {
      // 官方名称常把规格写在最前（330ml雪碧柠檬味汽水）→ 统一挪到名称末尾
      form.skuName = moveLeadingSpecToEnd(res.name);
      filled.push('名称');
    }
    if (!(form.brand ?? '').trim() && res.brand) {
      form.brand = res.brand;
      filled.push('品牌');
    }
    if (!form.spec.trim() && res.spec) {
      // 单位暗示取自官方原文（cleanOfficialSpec 会把「/罐」式尾缀也洗掉，须先提取）
      const unitTail = officialUnitTail(res.spec);
      // 轻度清洗：去包装英文前缀 + 尾缀单位（单位是独立字段）；只清洗自动填充值，手工输入不动
      // 再把中文计量单位换成英文缩写（毫升→ml）
      form.spec = toEnglishSpecUnit(cleanOfficialSpec(res.spec));
      filled.push('规格');
      // 单位顺带带出：尾缀命中单位字典、且单位仍是默认「件」（视为未手工选过）才生效
      if (
        unitTail &&
        form.unit === '件' &&
        unitOptions.value.some((u) => u.value === unitTail || u.label === unitTail)
      ) {
        form.unit = unitTail;
        filled.push('单位');
      }
    }
    ElMessage.success(
      filled.length
        ? `已自动填充：${filled.join('、')}`
        : '已查到官方资料；名称/品牌/规格已填过，未覆盖'
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '查询失败');
  } finally {
    barcodeLookingUp.value = false;
  }
}

function onNearExpiryPriceYuanChange(value: number | undefined) {
  form.nearExpiryPriceCents =
    value == null || Number.isNaN(Number(value)) ? undefined : (yuanToCents(value) ?? undefined);
}

async function saveEdit() {
  if (!form.skuName.trim()) {
    ElMessage.warning('请填写商品名称');
    return;
  }
  // 条码必填（CB-025 采纳银豹范式；国内包装商品均有 69 码。CSV 导入走后端不受此限）
  const barcode = form.barcode.trim();
  if (!barcode) {
    ElMessage.warning('请填写商品条码；可扫包装上的 69 码后点「查官方资料」自动带出');
    return;
  }
  if (!BARCODE_RE.test(barcode)) {
    ElMessage.warning('条码须为 8 / 12 / 13 / 14 位纯数字');
    return;
  }
  // GS1 校验位：拦**新建/改条码**的输入错误（与后端 isValidBarcode 同处放宽：后端落库不查校验位，
  // 见 R11 证据包 docs/uat/rounds/R11-barcode-gs1-consistency.md）。
  // 编辑态**沿用未改动的存量条码**豁免——早期种子码存在校验位不成立的，不能因此锁死编辑保存。
  const barcodeChanged = barcode !== form.barcodeAtLoad;
  if (barcodeChanged && !barcodeChecksumValid(barcode)) {
    ElMessage.warning('新条码校验位不正确，请核对是否录入有误（可重新扫描确认）');
    return;
  }
  if (!form.category || !normalizeCategoryToCode(form.category)) {
    ElMessage.warning('请选择商品类目');
    return;
  }
  // 与落库口径同归一（名称规格挪尾、规格单位英文）再比；只查当前页是快速提示，
  // 全量唯一性以后端 existsByNameAndSpec 为准（不在当前页的重复由后端 409 拦）。
  const nameKey = moveLeadingSpecToEnd(form.skuName.trim()).toLowerCase();
  const specKey = toEnglishSpecUnit(form.spec || '')
    .trim()
    .toLowerCase();
  const dupName = crud.items.find(
    (i) =>
      moveLeadingSpecToEnd(i.skuName || '')
        .trim()
        .toLowerCase() === nameKey &&
      toEnglishSpecUnit(i.spec || '')
        .trim()
        .toLowerCase() === specKey &&
      (!form.existing || i.skuId !== form.skuId)
  );
  if (dupName) {
    ElMessage.warning('同一名称+规格已存在，请勿重复录入');
    return;
  }
  if (!form.priceYuan || form.priceYuan <= 0) {
    ElMessage.warning('请填写有效售价');
    return;
  }
  // CB-049 扩展：商品必须至少配一个投放场景与上架上限；同场景不得重复
  if (form.sceneLimits.some((r) => !r.sceneType || !r.maxQty)) {
    ElMessage.warning('场景限额有未填完整的行：请选择场景并填写上限');
    return;
  }
  if (!form.sceneLimits.length) {
    ElMessage.warning('请至少配置一个投放场景与上架上限');
    return;
  }
  if (new Set(form.sceneLimits.map((r) => r.sceneType)).size !== form.sceneLimits.length) {
    ElMessage.warning('场景限额重复：同一场景只保留一条');
    return;
  }
  const priceCents = yuanToCents(form.priceYuan);
  if (priceCents == null || priceCents <= 0) {
    ElMessage.warning('请填写有效售价');
    return;
  }
  const minPriceCents =
    form.minPriceYuan != null && !Number.isNaN(form.minPriceYuan)
      ? (yuanToCents(form.minPriceYuan) ?? undefined)
      : undefined;
  const maxPriceCents =
    form.maxPriceYuan != null && !Number.isNaN(form.maxPriceYuan)
      ? (yuanToCents(form.maxPriceYuan) ?? undefined)
      : undefined;
  if (minPriceCents != null && minPriceCents > 0 && priceCents < minPriceCents) {
    ElMessage.warning('售价不能低于最低限价');
    return;
  }
  if (maxPriceCents != null && maxPriceCents > 0 && priceCents > maxPriceCents) {
    ElMessage.warning('售价不能高于最高限价');
    return;
  }
  if (
    minPriceCents != null &&
    maxPriceCents != null &&
    minPriceCents > 0 &&
    maxPriceCents > 0 &&
    minPriceCents > maxPriceCents
  ) {
    ElMessage.warning('最低限价不能高于最高限价');
    return;
  }
  // 已召回商品改价/重新上架二次确认（是否应直接禁止改价待业务确认，先不静默放行）
  if (form.existing && form.offShelfModeAtLoad === 'RECALL') {
    const priceChanged = form.priceCentsAtLoad != null && priceCents !== form.priceCentsAtLoad;
    const relisting = form.status === 'ACTIVE' && form.statusAtLoad !== 'ACTIVE';
    if (priceChanged || relisting) {
      try {
        await ElMessageBox.confirm(
          `该商品已被召回停售。${relisting ? '本次保存将重新上架；' : ''}${
            priceChanged
              ? `售价将由 ${yuanText(form.priceCentsAtLoad as number)} 改为 ${yuanText(priceCents)}；`
              : ''
          }请确认召回已解除/确有必要后再继续。`,
          '已召回商品确认',
          { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '返回修改' }
        );
      } catch {
        return;
      }
    }
  }
  const purchaseCostCents =
    form.costYuan != null && !Number.isNaN(form.costYuan)
      ? (yuanToCents(form.costYuan) ?? undefined)
      : undefined;
  // 强提醒：件装数>1 时每件成本不高于单支售价，通常是把每罐成本误填成每件成本，
  // 会把成本低估 packQty 倍；必须经确认才保存，取消则停留在表单改数。
  if (
    purchaseCostCents &&
    needsPerCaseCostConfirm({ packQty: form.packQty, purchaseCostCents, priceCents })
  ) {
    const pack = form.packQty > 0 ? form.packQty : 1;
    try {
      await ElMessageBox.confirm(
        `件装数是 ${pack} ${packUnitLabel.value}/件，但采购成本 ${yuanText(purchaseCostCents)}/件 ` +
          `不高于单${packUnitLabel.value}售价 ${yuanText(priceCents)}，` +
          `${perUnitCostText(purchaseCostCents, pack, packUnitLabel.value)}。` +
          `这通常是把「每${packUnitLabel.value}成本」误填成了「每件成本」。` +
          `请确认填写的确实是整件采购成本，再继续保存。`,
        '采购成本口径确认',
        {
          type: 'warning',
          confirmButtonText: '确认按元/件保存',
          cancelButtonText: '返回修改'
        }
      );
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    const body: UpsertSkuRequest = {
      skuId: form.existing ? form.skuId : undefined,
      skuName: moveLeadingSpecToEnd(form.skuName.trim()),
      priceCents,
      barcode: barcode,
      // R4-E5：可清空字段必须显式携带空串 —— `|| undefined` 会被 JSON.stringify 丢键，
      // 后端「请求里出现过的字段才清列」判据永不可达，「清除主图」照样物理删文件。
      brand: (form.brand ?? '').trim(),
      // 规格清空发空串（undefined 会被丢键、后端按不改保留旧规格）
      spec: toEnglishSpecUnit(form.spec.trim()),
      unit: form.unit.trim() || '件',
      packQty: form.packQty > 0 ? form.packQty : 1,
      category: normalizeCategoryToCode(form.category) ?? '',
      weightGrams: form.weightGrams,
      status: form.status,
      expectedStatus: form.existing ? form.statusAtLoad : undefined,
      imageUrl: form.imageUrl.trim(),
      description: form.description.trim(),
      // 清空语义：表单清空成本/限价时发 0（后端清除哨兵），发 undefined 会被
      // JSON 丢键、后端按「不改」保留旧值，保存后重开旧成本/限价还在。
      purchaseCostCents: purchaseCostCents ?? 0,
      maxPriceCents: maxPriceCents ?? 0,
      minPriceCents: minPriceCents ?? 0,
      visionEnabled: form.visionEnabled,
      minChargeConfidence: form.minChargeConfidence,
      detectionMinConfidence: form.detectionMinConfidence,
      shelfLifeDays: form.shelfLifeDays ?? 0,
      nearExpiryDays: form.nearExpiryDays,
      blockSaleDaysBeforeExpiry: form.blockSaleDaysBeforeExpiry,
      storageType: form.storageType,
      nearExpiryPriceCents: form.nearExpiryPriceCents ?? 0,
      operationScope: form.operationScope ?? undefined,
      manufacturer: form.manufacturer.trim(),
      productionLicenseNo: form.productionLicenseNo.trim(),
      originPlace: form.originPlace.trim(),
      sceneLimits: form.sceneLimits.map((r) => ({ sceneType: r.sceneType, maxQty: r.maxQty! }))
    };
    let updated: SkuCatalog;
    if (form.existing) {
      updated = await api.request<SkuCatalog>(AdminEndpoints.sku(form.skuId), 'PUT', body);
    } else {
      updated = await api.request<SkuCatalog>(AdminEndpoints.skus, 'POST', body);
    }
    const idx = crud.items.findIndex((i) => i.skuId === updated.skuId);
    if (idx >= 0) {
      crud.items[idx] = updated;
    } else {
      // 新建商品按「添加时间倒序」应排在首页第一条，回第一页重查（后端排序为准）
      await crud.search();
    }
    editDialog.value = false;
    cloneSource.value = null;
    ElMessage.success(form.existing ? '已保存商品' : `已新建，SKU ${updated.skuId}`);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if ((categoryFilter.value ?? '').trim()) query.category = (categoryFilter.value ?? '').trim();
  if ((scopeFilter.value ?? '').trim()) query.scope = (scopeFilter.value ?? '').trim();
  if (saleTab.value && saleTab.value !== 'ACTIVE') query.sale = saleTab.value;
  router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  categoryFilter.value = '';
  scopeFilter.value = '';
  saleTab.value = 'ACTIVE';
  syncRouteQuery();
  void crud.search();
}

function skuQueryParams(page: number, size: number, sortDir?: string) {
  const q = new URLSearchParams({
    page: String(page),
    size: String(size)
  });
  if (sortDir) q.set('sortDir', sortDir);
  const kw = (keyword.value ?? '').trim();
  if (kw) q.set('q', kw);
  const cat = (categoryFilter.value ?? '').trim();
  if (cat) {
    q.set('category', cat);
    // 历史行存类目标签、新行存字典键值：同时带上另一个值，后端按 IN 命中两边
    const byValue = categoryOptions.value.find((o) => o.value === cat);
    const byLabel = categoryOptions.value.find((o) => o.label === cat);
    const alt = byValue ? byValue.label : byLabel ? byLabel.value : '';
    if (alt && alt !== cat) q.set('categoryLabel', alt);
  }
  if ((scopeFilter.value ?? '').trim()) q.set('operationScope', (scopeFilter.value ?? '').trim());
  if (saleTab.value === 'ACTIVE') q.set('status', 'ACTIVE');
  else q.set('status', 'ALL');
  return q;
}

function applyRouteQuery() {
  let changed = false;
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    changed = true;
  }
  const qCat = typeof route.query.category === 'string' ? route.query.category : '';
  if (qCat !== categoryFilter.value) {
    categoryFilter.value = qCat;
    changed = true;
  }
  const qScope = typeof route.query.scope === 'string' ? route.query.scope : '';
  if (qScope !== scopeFilter.value) {
    scopeFilter.value = qScope;
    changed = true;
  }
  // sale 只认 ACTIVE/ALL：深链带 INACTIVE 等非法值时此前页签无选中且实际查全部，定位误导
  const qSale = route.query.sale === 'ALL' ? 'ALL' : 'ACTIVE';
  if (qSale !== saleTab.value) {
    saleTab.value = qSale;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () => [route.query.keyword, route.query.category, route.query.sale, route.query.scope] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

onActivated(() => {
  void reloadFromRouteQuery();
});
</script>

<style scoped>
.status-tabs {
  margin: 0 0 10px;
}
.clone-source-alert {
  margin-bottom: 14px;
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
  flex-wrap: wrap;
}
.sku-thumb {
  width: 40px;
  height: 40px;
  border-radius: 6px;
  object-fit: cover;
  display: block;
  margin: 0 auto;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
}
.sku-thumb--empty {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--el-text-color-placeholder);
  font-size: var(--admin-font-size-xs);
  border-style: dashed;
  object-fit: unset;
}
.sku-image-field {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
  width: 100%;
}
.sku-image-field .el-upload {
  display: inline-flex;
}
.field-hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
/* 归属列「未分类」占位（CB-036：未分类单列一桶，视觉弱化但不藏） */
.scope-unclassified {
  color: var(--el-text-color-placeholder);
  font-size: var(--admin-font-size-sm);
}
/* 弹窗分组标题（基础信息/价格与效期/展示与备注），组间距放在标题上 */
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
/* 条码输入 + 查官方资料按钮同行；扫码枪回车即触发查询 */
.barcode-field {
  display: flex;
  gap: var(--space-2);
  width: 100%;
}
.barcode-field .el-input {
  flex: 1;
}
.sku-preview {
  margin-top: var(--space-1);
  width: 96px;
  height: 96px;
  border-radius: 8px;
  object-fit: contain;
  display: block;
  background: var(--el-fill-color-light);
  border: 1px solid var(--el-border-color-lighter);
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
.sku-table {
  font-size: var(--admin-font-size-menu);
}
</style>
