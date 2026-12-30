<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >识别映射<HelpTip
                content="本页仅用于旧设备 / 兜底排查：现行商品特征识别流程不需要识别编号映射与模型同步，识别由将邑端侧按商品特征完成（商品管理挂接/建档 → 手机采集审核 → 设备详情同步上架 → 识别参数自动下发）。只有旧设备仍依赖「端侧识别编号 → 商品」对照表时，激活的映射才参与结算推荐；「识别名称」是厂商模型类目名，核对商品请看「平台商品」中文名。"
                aria-label="识别映射口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="deviceId" @click="goDeviceDetail">设备详情</el-button>
        </div>
      </div>
    </template>

    <VisionFlowSteps :active="2" :device-id="deviceId" />

    <InlineNotice
      v-if="focusKeyword"
      type="info"
      :closable="false"
      show-icon
      style="margin-bottom: 12px"
      data-testid="vision-mapping-focus"
    >
      <template #title>
        关键词「{{
          focusKeyword
        }}」：回车或点「查询」后映射表按此过滤（为空表示该柜尚无此映射，需新增）。
        <el-button link type="primary" @click="clearFocusKeyword">查看全部映射</el-button>
      </template>
    </InlineNotice>

    <div class="jy-legacy-note">
      <strong>现行商品特征识别流程不需要本页，仅用于旧设备 / 兜底排查。</strong>
      现行识别由将邑端侧按商品特征完成：商品管理挂接/建档 → 手机采集审核 → 设备详情同步上架 →
      识别参数自动下发；仅当旧设备仍依赖识别编号映射，或识别未命中需要隔离排查时，才使用下方映射复核与模型同步。
    </div>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="load()">
      <el-form-item label="柜机" class="filter-item-grow">
        <el-select
          v-model="deviceId"
          filterable
          clearable
          placeholder="选择将邑柜机"
          @change="onDeviceChange"
        >
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || '未命名设备'}（编号 ${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="focusKeyword"
          clearable
          placeholder="识别编号 / 识别名称 / 平台商品 / 商品编号 / 模型…"
          @keyup.enter="searchMappings"
          @clear="searchMappings"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="searchMappings">查询</el-button>
        <el-button @click="clearFocusKeyword">重置</el-button>
      </el-form-item>
      <el-form-item v-if="binding && (binding.status === 'BOUND' || binding.status === 'UNBOUND')">
        <el-button v-hasPermi="['ops:device:edit']" type="primary" @click="openCreate">
          新增映射
        </el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="deviceOptionsError"
      type="error"
      :closable="false"
      show-icon
      title="柜机列表加载失败"
      :description="deviceOptionsError"
    />
    <InlineNotice
      v-if="deviceId && loadError"
      type="error"
      :closable="false"
      show-icon
      title="该柜机映射加载失败（不是未接入）"
      :description="loadError"
    />
    <InlineNotice
      v-else-if="deviceId && loaded && !binding"
      type="warning"
      :closable="false"
      show-icon
      title="该柜机未接入将邑"
      description="请先到设备详情的「将邑接入」卡片完成登记与绑定。"
    />

    <template v-if="binding">
      <div class="jy-device-bar">
        <div class="jy-device-item">
          <span class="jy-device-label">设备状态</span>
          <el-tag size="small" :type="bindingStatusTagType(binding.status)">
            {{ bindingStatusLabel(binding.status) }}
          </el-tag>
        </div>
        <div class="jy-device-item">
          <span class="jy-device-label">当前生效模型</span>
          <span class="jy-mono" :title="binding.modelName || ''">{{
            binding.modelName || '未下发'
          }}</span>
        </div>
        <div class="jy-device-item">
          <span class="jy-device-label">模型版本</span>
          <span class="jy-mono">{{ binding.classesVersion || '—' }}</span>
        </div>
        <div class="jy-device-item">
          <span class="jy-device-label">工控机机型</span>
          <span class="jy-mono">{{ binding.industrialControlModel || '未登记' }}</span>
        </div>
        <div class="jy-device-item">
          <span class="jy-device-label">最近通信时间</span>
          <span>{{ formatInstant(binding.lastWsOnlineAt) }}</span>
        </div>
      </div>

      <el-tabs v-model="mappingTab" v-stable-tabs class="mapping-tabs">
        <el-tab-pane label="复核（结算闸口）" name="review">
          <!-- 映射复核（V400）：重训后 classId 整体平移，未复核不结算 -->
          <el-card class="jy-model-card" shadow="never">
            <template #header>
              <div class="page-card-head">
                <div class="page-card-head__meta">
                  <div class="page-card-head__title">
                    <span class="title"
                      >映射复核（结算闸口）<HelpTip
                        content="重训后识别编号可能整体平移；未复核的柜机识别结算暂停。先拉取差异逐行核对，再确认应用。"
                        aria-label="映射复核说明"
                    /></span>
                  </div>
                </div>
                <div class="page-card-head__actions">
                  <el-button
                    size="small"
                    :loading="reviewStatusLoading"
                    @click="loadReviewStatus()"
                  >
                    刷新复核状态
                  </el-button>
                </div>
              </div>
            </template>

            <InlineNotice
              v-if="reviewStatusError"
              class="review-status-alert"
              type="error"
              :closable="false"
              show-icon
              :title="`复核状态加载失败：${reviewStatusError}（不能据此判断是否可结算）`"
            />
            <el-alert
              v-if="reviewStatus"
              class="review-status-alert"
              :type="reviewStatus?.verified ? 'success' : 'warning'"
              :closable="false"
              show-icon
              :title="
                reviewStatus?.verified
                  ? '已复核：当前模型版本可正常结算'
                  : '未复核：识别结算与在售面已暂停'
              "
              :description="reviewDescription"
            />
            <el-button
              v-if="reviewStatus?.verified && !reviewFormForceOpen"
              size="small"
              class="review-toggle"
              @click="reviewFormForceOpen = true"
            >
              有新模型要复核？展开表单
            </el-button>

            <el-form
              v-show="!reviewStatus?.verified || reviewFormForceOpen"
              label-width="130px"
              class="review-form"
              @submit.prevent
            >
              <el-row :gutter="16">
                <el-col :span="11">
                  <el-form-item>
                    <template #label
                      >从将邑模型带出<HelpTip
                        content="优先从下拉带出学成模型；旧模型可按地址手填，类目数须与文件行数一致。确认后会重算全部映射并认领该版本。"
                        aria-label="模型带出说明"
                    /></template>
                    <el-select
                      v-model="reviewModelPicked"
                      clearable
                      filterable
                      placeholder="选模型自动填右边的模型名"
                      style="width: 100%"
                      @change="onReviewModelPicked"
                    >
                      <el-option
                        v-for="m in modelPreviews"
                        :key="m.modelName"
                        :label="`${m.modelName}（${m.quantity} 类 · 机型 ${m.industrialControlModel || '—'}）`"
                        :value="m.modelName"
                        :disabled="Boolean(m.rejectReason)"
                      />
                      <template #empty>
                        <div class="select-empty">
                          将邑还没有学成模型；训练完成后会出现在这里，届时选中即可自动带出
                        </div>
                      </template>
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="13">
                  <el-form-item label="模型名">
                    <el-input v-model="reviewForm.modelName" placeholder="柜机正在跑的模型名" />
                  </el-form-item>
                </el-col>
              </el-row>
              <el-row :gutter="16">
                <el-col :span="10">
                  <el-form-item label="classes 地址">
                    <el-input v-model="reviewForm.textUrl" placeholder="https://…/classes.txt" />
                  </el-form-item>
                </el-col>
                <el-col :span="5">
                  <el-form-item label="类目数">
                    <el-input-number
                      v-model="reviewForm.quantity"
                      :min="1"
                      :precision="0"
                      controls-position="right"
                      style="width: 100%"
                    />
                  </el-form-item>
                </el-col>
                <el-col :span="5">
                  <el-form-item label="编号起始">
                    <el-select v-model="reviewForm.classIdBase" style="width: 100%">
                      <el-option label="第 1 行 = 编号 0" :value="0" />
                      <el-option label="第 1 行 = 编号 1" :value="1" />
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="4">
                  <el-form-item label-width="0">
                    <el-button type="primary" :loading="reviewPlanning" @click="loadReviewPlan()">
                      拉取差异（只读）
                    </el-button>
                  </el-form-item>
                </el-col>
              </el-row>
            </el-form>
          </el-card>
        </el-tab-pane>

        <el-tab-pane label="预生成与激活" name="pregen">
          <el-alert class="jy-fallback-alert" type="info" :closable="false" show-icon>
            <template #title
              >classId 预生成/激活为兜底<HelpTip
                content="结算主路径已改为 thirdPid 挂接（SKU↔将邑商品，识别上报的商品 ID 直接命中、不受重训平移）。本流程仅在识别未命中 thirdPid 时才需要；正常上新/上架请按「识别入驻」页步骤走。"
                aria-label="classId 兜底说明"
            /></template>
          </el-alert>
          <!-- 预生成与激活：把流程写在最上面，按钮按步骤排 -->
          <el-card class="jy-model-card" shadow="never">
            <template #header>
              <div class="page-card-head">
                <div class="page-card-head__meta">
                  <div class="page-card-head__title">
                    <span class="title"
                      >预生成与激活<HelpTip
                        content="① 选模型 → ② 预生成（自动生成停用态对照表）→ ③ 到「识别对照表」逐行核对 → ④ 回这里点激活 → ⑤ 点下发推到柜机（柜机需在线）。"
                        aria-label="预生成与激活步骤"
                    /></span>
                  </div>
                </div>
              </div>
            </template>

            <el-form label-width="110px" class="review-form" @submit.prevent>
              <el-row :gutter="16">
                <el-col :span="11">
                  <el-form-item label="将邑模型">
                    <el-select
                      v-model="selectedModel"
                      placeholder="拉取模型列表"
                      style="width: 100%"
                      :loading="modelsLoading"
                      @change="onModelPicked"
                    >
                      <el-option
                        v-for="m in modelPreviews"
                        :key="m.modelName"
                        :label="`${m.modelName}（${m.quantity} 类，可学习名单命中 ${m.learnableMatchPercent}%）`"
                        :value="m.modelName"
                        :disabled="Boolean(m.rejectReason)"
                      >
                        <template v-if="m.rejectReason">
                          <span>{{ m.modelName }}（不可用：{{ m.rejectReason }}）</span>
                        </template>
                      </el-option>
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="7">
                  <el-form-item>
                    <template #label
                      >识别编号起点<HelpTip
                        content="厂商不同固件对 classes 行号的起点定义不同，预生成按此项换算每行识别编号；对照表和柜机对不上时，更换起点后重新预生成。"
                        aria-label="识别编号起点说明"
                    /></template>
                    <el-select v-model="classIdBase" style="width: 100%" @change="loadModels()">
                      <el-option label="第 1 行 = 编号 0" :value="0" />
                      <el-option label="第 1 行 = 编号 1" :value="1" />
                    </el-select>
                  </el-form-item>
                </el-col>
                <el-col :span="4">
                  <el-form-item label-width="0">
                    <el-button :loading="modelsLoading" @click="loadModels()">
                      刷新模型列表
                    </el-button>
                  </el-form-item>
                </el-col>
              </el-row>
            </el-form>

            <el-alert
              v-if="modelsError"
              class="jy-model-alert"
              type="error"
              :closable="false"
              show-icon
              :title="modelsError"
            />
            <el-alert
              v-else-if="modelsLoaded && modelPreviews.length === 0"
              class="jy-model-alert"
              type="info"
              :closable="false"
              show-icon
              title="将邑未返回可用模型"
              description="模型列表按商户范围返回；为空时可先用「新增映射」逐条挂接，或稍后刷新重试。"
            />

            <template v-if="currentPreview">
              <div class="jy-preview-rows">
                <div v-for="row in currentPreview.rows" :key="row.classId" class="jy-preview-row">
                  <span class="jy-mono">编号 {{ row.classId }}</span>
                  <span>{{ row.textName }}</span>
                </div>
              </div>
              <div class="jy-model-actions">
                <el-button
                  v-hasPermi="['ops:device:edit']"
                  :loading="acting === 'sync'"
                  @click="doModelSync()"
                >
                  预生成映射（停用态）
                </el-button>
                <el-button
                  v-hasPermi="['ops:device:edit']"
                  type="warning"
                  :loading="acting === 'activate'"
                  @click="doActivate()"
                >
                  激活该模型预生成行
                </el-button>
                <el-button
                  v-hasPermi="['ops:device:edit']"
                  type="primary"
                  :loading="acting === 'push'"
                  @click="doPush()"
                >
                  下发模型到柜机
                </el-button>
              </div>
            </template>
          </el-card>
        </el-tab-pane>

        <el-tab-pane label="识别对照表" name="table">
          <el-alert class="jy-fallback-alert" type="info" :closable="false" show-icon>
            <template #title
              >classId 对照表为兜底<HelpTip
                content="结算主路径=thirdPid 挂接；本表只在识别未命中 thirdPid 时参与。核对商品请看「平台商品」中文名；「识别名称」为厂商模型原始类目名，「厂商品名」为解码后的中文。"
                aria-label="classId 对照表说明"
            /></template>
          </el-alert>
          <!-- 识别编号映射表 -->
          <div class="table-scroll">
            <div class="table-scroll-inner">
              <CrudTable
                :table="crud"
                selectable
                :actions="rowActions"
                :action-width="150"
                :empty-text="
                  focusKeyword.trim()
                    ? `未找到与「${focusKeyword.trim()}」相关的映射，可清空关键词查看全部映射`
                    : '暂无映射；可「新增映射」逐条创建，或先在「模型同步」预生成'
                "
                sort-field-label="识别编号"
                :csv="csvOptions"
                @action="onAction"
              >
                <el-table-column prop="classId" label="识别编号" width="100" class-name="col-text">
                  <template #default="{ row }">
                    <span class="jy-mono">{{ row.classId }}</span>
                  </template>
                </el-table-column>
                <el-table-column prop="textName" label="识别名称" min-width="150">
                  <template #default="{ row }">{{ row.textName || '—' }}</template>
                </el-table-column>
                <el-table-column label="厂商品名" min-width="160">
                  <template #default="{ row }">
                    <span v-if="row.textName && vendorNameByText[row.textName]">{{
                      vendorNameByText[row.textName]
                    }}</span>
                    <span v-else class="muted">—</span>
                  </template>
                </el-table-column>
                <el-table-column label="平台商品" min-width="160">
                  <template #default="{ row }">
                    <span v-if="!row.skuId" class="muted">未挂接</span>
                    <span v-else-if="skuNameFor(row.skuId)">{{ skuNameFor(row.skuId) }}</span>
                    <span v-else class="jy-mono">{{ row.skuId }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  prop="skuId"
                  label="商品编号"
                  min-width="120"
                  class-name="col-text"
                >
                  <template #default="{ row }">{{ row.skuId || '未挂接' }}</template>
                </el-table-column>
                <el-table-column prop="modelName" label="模型" min-width="130">
                  <template #default="{ row }">{{ row.modelName || '—' }}</template>
                </el-table-column>
                <el-table-column
                  prop="status"
                  label="状态"
                  width="100"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="{ row }">
                    <el-tag size="small" :type="mappingStatusTagType(row.status)">
                      {{ mappingStatusLabel(row.status) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column
                  prop="source"
                  label="来源"
                  width="120"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="{ row }">
                    <el-tag size="small" type="warning" effect="plain">
                      {{
                        row.source === 'MODEL_AUTO_MATCH'
                          ? '模型自动匹配'
                          : row.source === 'MODEL_SYNC'
                            ? '模型预生成'
                            : row.source === 'MANUAL'
                              ? '手工'
                              : `未知来源（${row.source || '空'}）`
                      }}
                    </el-tag>
                  </template>
                </el-table-column>
              </CrudTable>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="下发记录" name="deploys">
          <!-- 下发审计 -->
          <el-card class="jy-deploy-card" shadow="never">
            <template #header>
              <div class="page-card-head">
                <div class="page-card-head__meta">
                  <div class="page-card-head__title">
                    <span class="title"
                      >下发记录<HelpTip
                        content="SENT=已下发等待回执（600s 超时置 FAILED）；CONFIRMED=柜机已应用。"
                        aria-label="下发状态说明"
                    /></span>
                  </div>
                </div>
                <div class="page-card-head__actions">
                  <el-button size="small" @click="loadDeployments()">刷新</el-button>
                </div>
              </div>
            </template>
            <InlineNotice
              v-if="deploymentsError"
              type="error"
              :closable="false"
              show-icon
              :title="`下发记录加载失败：${deploymentsError}`"
              style="margin-bottom: var(--space-2)"
            />
            <el-table :data="deployments" stripe border size="small">
              <el-table-column prop="modelName" label="模型" min-width="140" />
              <el-table-column prop="industrialControlModel" label="机型" width="90">
                <template #default="{ row }">
                  <span class="jy-mono">{{ row.industrialControlModel || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="status"
                label="状态"
                width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag
                    size="small"
                    :type="
                      row.status === 'CONFIRMED'
                        ? 'success'
                        : row.status === 'FAILED'
                          ? 'danger'
                          : 'warning'
                    "
                  >
                    {{ visionCommandStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="下发时间" width="170">
                <template #default="{ row }">{{ formatInstant(row.sentAt) }}</template>
              </el-table-column>
              <el-table-column label="确认时间" width="170">
                <template #default="{ row }">{{ formatInstant(row.confirmedAt) || '—' }}</template>
              </el-table-column>
              <el-table-column prop="failReason" label="失败原因" min-width="160">
                <template #default="{ row }">{{ row.failReason || '—' }}</template>
              </el-table-column>
              <template #empty
                ><el-empty
                  :description="deploymentsError ? '加载失败，暂无数据' : '尚未下发过模型'"
              /></template>
            </el-table>
          </el-card>
        </el-tab-pane>
      </el-tabs>
    </template>

    <el-empty v-if="!deviceId" description="选择一台将邑柜机查看其识别映射与模型同步状态" />

    <el-dialog v-model="reviewVisible" title="映射复核差异" width="960px" destroy-on-close>
      <template v-if="reviewPlan">
        <div class="jy-device-bar">
          <div class="jy-device-item">
            <span class="jy-device-label">本次审阅版本</span>
            <span class="jy-mono">{{ reviewPlan.classesVersion }}</span>
          </div>
          <div class="jy-device-item">
            <span class="jy-device-label">柜机当前版本</span>
            <span class="jy-mono">
              {{ reviewPlan.deviceClassesVersion || '未认领（本次确认后认领）' }}
            </span>
          </div>
          <div class="jy-device-item">
            <span class="jy-device-label">保留 / 平移 / 新增 / 失效 / 冲突</span>
            <span class="jy-mono">{{ reviewCountsText }}</span>
          </div>
        </div>

        <el-alert
          v-if="reviewPlan.versionMismatch"
          class="jy-model-alert"
          type="error"
          :closable="false"
          show-icon
          title="柜机当前模型与本次审阅版本不一致"
          :description="`柜机 ${reviewPlan.deviceClassesVersion || '—'} ≠ 审阅 ${reviewPlan.classesVersion}：请审柜机正在跑的那一版，或先下发/确认正确模型`"
        />
        <el-alert
          v-else-if="reviewPlan.counts.conflicts > 0"
          class="jy-model-alert"
          type="error"
          :closable="false"
          show-icon
          title="存在识别名冲突，不能应用"
          description="同一识别名对应多行映射（或 classes 内重名），请先在映射表人工合并/删除多余行"
        />
        <el-alert
          v-else
          class="jy-model-alert"
          type="info"
          :closable="false"
          show-icon
          title="逐行核对后再确认"
          description="平移＝SKU 跟着识别名换编号；新增行停用等挂 SKU；失效行停用腾编号。确认后本柜结算恢复。"
        />

        <div class="table-scroll">
          <div class="table-scroll-inner">
            <el-table :data="reviewPlan.rows" stripe border size="small" max-height="420">
              <el-table-column label="处置" width="90" align="center" class-name="col-status">
                <template #default="{ row }">
                  <el-tag size="small" :type="actionTagType(row.action)">
                    {{ actionLabel(row.action) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="识别编号" width="130">
                <template #default="{ row }">
                  <span class="jy-mono">
                    {{ row.classId ?? '—' }}
                    <template v-if="row.oldClassId !== null && row.oldClassId !== row.classId">
                      （原 {{ row.oldClassId }}）
                    </template>
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="识别名称" min-width="200">
                <template #default="{ row }">{{ row.textName || '—' }}</template>
              </el-table-column>
              <el-table-column label="平台商品" min-width="180">
                <template #default="{ row }">
                  <span v-if="!row.skuId" class="muted">未挂接</span>
                  <span v-else-if="skuNameFor(row.skuId)">
                    {{ skuNameFor(row.skuId) }}（{{ row.skuId }}）
                  </span>
                  <span v-else class="jy-mono">{{ row.skuId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="90" align="center" class-name="col-status">
                <template #default="{ row }">
                  <el-tag size="small" :type="mappingStatusTagType(row.status)">
                    {{ mappingStatusLabel(row.status) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="reason" label="说明" min-width="220">
                <template #default="{ row }">{{ row.reason || '—' }}</template>
              </el-table-column>
            </el-table>
          </div>
        </div>
      </template>
      <template #footer>
        <el-button @click="reviewVisible = false">关闭</el-button>
        <el-button
          v-hasPermi="['ops:device:edit']"
          type="primary"
          :disabled="!canApplyReview"
          :loading="reviewApplying"
          @click="applyReview()"
        >
          确认复核并应用
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" :title="isCreate ? '新增映射' : '编辑映射'" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item required>
          <template #label
            >识别编号<HelpTip
              :content="
                isCreate
                  ? '填写模型文件里的编号；同一柜机不可重复。'
                  : '模型文件里的编号，已创建后不可修改。'
              "
              aria-label="识别编号说明"
          /></template>
          <el-input v-if="!isCreate" :model-value="editForm.classId" disabled />
          <el-input-number
            v-else
            v-model="editForm.classId"
            :min="0"
            :precision="0"
            :step="1"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item>
          <template #label
            >识别名称<HelpTip
              content="取设备详情「将邑接入 → 查厂商商品对照（只读）」的「识别名（classes 原文）」列。只作留档；结算判据是「识别编号 + 对应商品」。"
              aria-label="识别名称说明"
          /></template>
          <el-input
            v-model="editForm.textName"
            placeholder="classes 原文行名，如 kkkl_xb_qsnmw_pttz_330ml"
          />
        </el-form-item>
        <el-form-item required>
          <template #label
            >对应商品<HelpTip
              content="下拉只列出在售商品（状态未知不算在售）；已停用/未知状态的历史挂接仍保留原值并标注。"
              aria-label="对应商品范围"
          /></template>
          <el-alert
            v-if="skuOptionsError"
            type="error"
            :closable="false"
            show-icon
            :title="skuOptionsError"
          />
          <el-select v-model="editForm.skuId" filterable style="width: 100%">
            <el-option
              v-for="s in skuSelectOptions"
              :key="s.skuId"
              :label="`${s.skuName || '未命名商品'}（编号 ${s.skuId}${s.status === 'ACTIVE' ? '' : `，状态${s.status || '未知'}`}）`"
              :value="s.skuId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="状态">
          <el-switch v-model="editForm.active" active-text="启用" inactive-text="停用" />
          <div class="field-hint">启用后立即参与识别结算推荐；停用只保留对照关系</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose, EditPen } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { errorMessage } from '@/utils/error-message';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import VisionFlowSteps from '@/components/vision/VisionFlowSteps.vue';

/**
 * 识别映射（CB-023 改造）：云端识别（YOLO/阿里云）方案已废弃，本页收编将邑
 * classId 映射管理与模型同步链路（预览→预生成→激活→下发→审计）。
 * 设备维度快捷操作仍在设备详情「将邑接入」卡片，两处共用同一组端点。
 */

/** 下发指令状态中文映射（列表不直接暴露后端英文枚举） */
function visionCommandStatusLabel(status?: string | null): string {
  const key = String(status || '').toUpperCase();
  const labels: Record<string, string> = {
    PENDING: '待确认',
    SENT: '已下发',
    CONFIRMED: '已确认',
    FAILED: '下发失败'
  };
  return labels[key] || '未知状态';
}

/** 映射状态：仅 ACTIVE/DISABLED 为已知，未知显未知且禁用启停（防一键启用参与结算）。 */
function mappingStatusLabel(status?: string | null): string {
  if (status === 'ACTIVE') return '已启用';
  if (status === 'DISABLED') return '已停用';
  return `未知状态（${status || '空'}）`;
}
function mappingStatusTagType(status?: string | null): 'success' | 'info' | 'danger' {
  if (status === 'ACTIVE') return 'success';
  if (status === 'DISABLED') return 'info';
  return 'danger';
}
/** 绑定状态：BOUND/UNBOUND/RETIRED 分态，未知不伪装未接入。 */
function bindingStatusLabel(status?: string | null): string {
  if (status === 'BOUND') return '已接入';
  if (status === 'UNBOUND') return '已登记未绑定';
  if (status === 'RETIRED') return '已退役';
  return `未知状态（${status || '空'}）`;
}
function bindingStatusTagType(status?: string | null): 'success' | 'warning' | 'info' | 'danger' {
  if (status === 'BOUND') return 'success';
  if (status === 'UNBOUND') return 'warning';
  if (status === 'RETIRED') return 'info';
  return 'danger';
}
function mappingSourceLabel(source?: string | null): string {
  if (source === 'MODEL_AUTO_MATCH') return '模型自动匹配';
  if (source === 'MODEL_SYNC') return '模型预生成';
  if (source === 'MANUAL') return '手工';
  return `未知来源（${source || '空'}）`;
}

interface JiangyiClassMappingRow {
  id: number;
  deviceId: string;
  classId: number;
  modelName: string | null;
  textName: string | null;
  skuId: string | null;
  status: string;
  source: string;
  createdAt: string | null;
  updatedAt: string | null;
}

interface JiangyiBindingInfo {
  deviceId: string;
  deviceSn: string | null;
  identifier: string | null;
  modelName: string | null;
  industrialControlModel: string | null;
  classesVersion: string | null;
  /** 设备开机回执自报的当前模型 classes.txt 绝对地址（V498）；未上报过则为空。 */
  currentTxtUrl: string | null;
  status: string;
  lastWsOnlineAt: string | null;
}

interface ParsedClassRow {
  classId: number;
  textName: string;
  lineNumber: number;
}

interface ModelPreview {
  modelName: string;
  industrialControlModel: string | null;
  quantity: number;
  modelTextUrl: string | null;
  classesVersion: string | null;
  fallbackVersion: string | null;
  rows: ParsedClassRow[];
  rejectReason: string | null;
  /** classes 行命中厂商「可学习名单」textName 的比例；🔴 不是学会率（名单只证采集成档）。 */
  learnableMatchPercent: number;
}

interface DeploymentRow {
  id: number;
  deviceId: string;
  modelName: string;
  classesTextUrl: string | null;
  industrialControlModel: string | null;
  classesVersion: string | null;
  status: string;
  sentAt: string | null;
  confirmedAt: string | null;
  failReason: string | null;
}

interface MappingReviewStatus {
  verified: boolean;
  classesVersion: string | null;
  verifiedVersion: string | null;
  verifiedAt: string | null;
}

interface RebuildCounts {
  kept: number;
  moved: number;
  created: number;
  orphaned: number;
  conflicts: number;
}

interface RebuildRow {
  id: number | null;
  classId: number | null;
  textName: string | null;
  action: string;
  oldClassId: number | null;
  skuId: string | null;
  status: string | null;
  source: string | null;
  reason: string | null;
}

interface RebuildPlan {
  deviceId: string;
  modelName: string;
  classesVersion: string;
  deviceClassesVersion: string | null;
  adoptVersion: boolean;
  versionMismatch: boolean;
  verified: boolean;
  rowCount: number;
  counts: RebuildCounts;
  rows: RebuildRow[];
}

interface DeviceOption {
  deviceId: string;
  deviceName?: string;
}

interface SkuOption {
  skuId: string;
  skuName?: string;
  status?: string;
}

const route = useRoute();
const router = useRouter();
const deviceId = ref('');
// 争议「去映射」深链 ?deviceId=&keyword=<识别类目>：keyword 过滤映射表定位该类目行
const focusKeyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '');
function searchMappings() {
  // 关键词只过滤本柜全量映射（fetchPage 内），回第一页重切
  void crud.load({ resetPage: true });
}
function clearFocusKeyword() {
  focusKeyword.value = '';
  const query = { ...route.query };
  delete query.keyword;
  void router.replace({ query });
  void crud.load({ resetPage: true });
}
const deviceOptions = ref<DeviceOption[]>([]);
const binding = ref<JiangyiBindingInfo | null>(null);
const loaded = ref(false);
/** 主加载失败与「未绑定」分态：失败不显未接入。 */
const loadError = ref('');
const deviceOptionsError = ref('');
const skuOptionsError = ref('');
const mappingTab = ref('review');
/** 已复核时收起表单（没新模型就不用填）；点了「展开表单」才显示。 */
const reviewFormForceOpen = ref(false);

function goDeviceDetail() {
  if (deviceId.value) {
    void router.push({ path: `/devices/${encodeURIComponent(deviceId.value)}` });
  }
}

const modelPreviews = ref<ModelPreview[]>([]);
const modelsLoading = ref(false);
const modelsLoaded = ref(false);
const modelsError = ref('');
const selectedModel = ref('');
const classIdBase = ref(0);
const acting = ref<'sync' | 'activate' | 'push' | ''>('');
const deployments = ref<DeploymentRow[]>([]);
const reviewStatus = ref<MappingReviewStatus | null>(null);
const reviewStatusLoading = ref(false);
const reviewStatusError = ref('');
const deploymentsError = ref('');
const togglingClassId = ref<number | null>(null);
const reviewForm = ref({ modelName: '', textUrl: '', quantity: 1, classIdBase: 0 });
const reviewModelPicked = ref('');

/** 复核字典：选将邑模型自动带出名称/地址/类目数；旧模型不在列表时仍可手填。 */
function onReviewModelPicked(name: string) {
  const m = modelPreviews.value.find((x) => x.modelName === name);
  if (!m) return;
  reviewForm.value = {
    modelName: m.modelName,
    textUrl: m.modelTextUrl ?? '',
    quantity: m.quantity || reviewForm.value.quantity,
    classIdBase: reviewForm.value.classIdBase
  };
}

// 进复核页时把模型列表拉好（字典源），失败静默——手填通道兜底；
// 同时自动取复核状态：已复核就把表单收起来（没新模型不用填任何东西）
watch(mappingTab, (tab) => {
  if (tab === 'review') {
    if (!modelsLoaded.value && !modelsLoading.value) void loadModels();
    void loadReviewStatus();
  }
});
const reviewPlanning = ref(false);
const reviewPlan = ref<RebuildPlan | null>(null);
/** 复核计划归属柜 + 代次：切柜后旧计划不得应用到新柜。 */
const reviewPlanDeviceId = ref('');
const reviewPlanForm = ref<{ textUrl: string; quantity: number; classIdBase: number } | null>(null);
let reviewPlanSeq = 0;
const reviewVisible = ref(false);
const reviewApplying = ref(false);
const skuOptions = ref<SkuOption[]>([]);
/** 只允许挂接在售商品；编辑既有停用挂接时保留当前项，避免下拉里看不到原值 */
const skuSelectOptions = computed(() => {
  // 状态缺失=未知，不视为在售；仅 ACTIVE 可新挂接
  const available = skuOptions.value.filter((s) => s.status === 'ACTIVE');
  const current = skuOptions.value.find(
    (s) => s.skuId === editForm.value.skuId && s.status !== 'ACTIVE'
  );
  return current ? [...available, current] : available;
});
const skuNameMap = computed(() => {
  const map = new Map<string, string>();
  for (const sku of skuOptions.value) {
    if (sku.skuId && sku.skuName) map.set(sku.skuId, sku.skuName);
  }
  return map;
});
function skuNameFor(skuId?: string | null) {
  return skuId ? skuNameMap.value.get(skuId) || '' : '';
}
const saving = ref(false);
const editVisible = ref(false);
const isCreate = ref(false);
const editForm = ref({ classId: 0, textName: '', skuId: '', active: true });

const currentPreview = computed(
  () => modelPreviews.value.find((m) => m.modelName === selectedModel.value) || null
);

const reviewCountsText = computed(() => {
  const c = reviewPlan.value?.counts;
  return c ? `${c.kept} / ${c.moved} / ${c.created} / ${c.orphaned} / ${c.conflicts}` : '—';
});
const canApplyReview = computed(() => {
  const p = reviewPlan.value;
  return (
    !!p &&
    p.deviceId === deviceId.value &&
    reviewPlanDeviceId.value === deviceId.value &&
    !p.versionMismatch &&
    p.counts.conflicts === 0
  );
});
const reviewDescription = computed(() => {
  const s = reviewStatus.value;
  if (!s) return '尚未取到复核状态；若柜机刚接入，请按当前模型填写 classes 地址后拉取差异';
  if (s.verified) {
    return `柜机 ${s.classesVersion} 已人工复核（${formatInstant(s.verifiedAt) || '—'}）`;
  }
  return `柜机版本 ${s.classesVersion || '未认领'}；已复核版本 ${s.verifiedVersion || '无'} —— 两者一致才允许识别结算`;
});

function actionLabel(action: string) {
  return (
    (
      { KEEP: '保留', MOVE: '平移', NEW: '新增', ORPHAN: '失效', CONFLICT: '冲突' } as Record<
        string,
        string
      >
    )[action] || action
  );
}

function actionTagType(action: string) {
  if (action === 'CONFLICT') return 'danger';
  if (action === 'MOVE') return 'warning';
  if (action === 'NEW') return 'primary';
  if (action === 'ORPHAN') return 'info';
  return 'success';
}

// 全量映射另存一份：对照表分页只切窗口，编号建议/冲突校验仍要看到全部行
const allMappings = ref<JiangyiClassMappingRow[]>([]);
const crud = useCrudTable<JiangyiClassMappingRow>({
  rowKey: (r) => r.id,
  errorMessage: '加载映射失败',
  autoLoad: false,
  // 全量接口：server 模式让方向切换重查，fetchPage 对全量先排序再切片（local 只排本页是假顺序）
  sort: { prop: 'classId', mode: 'server' },
  pageSize: 20,
  fetchPage: async ({ page, size, sortDir }) => {
    if (!deviceId.value) return { items: [], total: 0 };
    // R2-A13：binding/allMappings 的赋值发生在 useCrudTable 丢弃过期页（isCurrent）之前 ——
    // 切柜时慢返回的旧柜响应会把 BOUND 态与全量映射盖到新柜上（分页 items 被丢弃，
    // 但这两个「附带数据」不会）。自己按「请求时的 deviceId」判一次。
    const requestedDeviceId = deviceId.value;
    const data = await api.request<{
      binding: JiangyiBindingInfo | null;
      mappings: JiangyiClassMappingRow[];
    }>(AdminEndpoints.deviceJiangyi(requestedDeviceId), 'GET');
    if (deviceId.value !== requestedDeviceId) return { items: [], total: 0 };
    binding.value = data.binding;
    allMappings.value = data.mappings || [];
    const kw = focusKeyword.value.trim().toLowerCase();
    const visible = kw
      ? allMappings.value.filter((r) =>
          [
            r.textName,
            r.classId,
            r.skuId,
            skuNameFor(r.skuId),
            r.textName ? vendorNameByText.value[r.textName] : '',
            r.modelName,
            r.status,
            r.source
          ]
            .join(' ')
            .toLowerCase()
            .includes(kw)
        )
      : allMappings.value;
    // 先对全量排序再切片：此前先切片后 local 排序，跨页顺序断裂
    const sorted = sortByPrimaryKey(visible, 'classId', sortDir ?? 'asc');
    const start = page * size;
    return {
      items: sorted.slice(start, start + size),
      total: sorted.length
    };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '将邑识别映射（当前页或勾选行）',
  exportPerm: 'ops:device:export',
  headers: [
    '柜机编号',
    '识别编号',
    '识别名称',
    '商品编号',
    '商品名称',
    '模型',
    '状态',
    '来源',
    '导出范围'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.deviceId || deviceId.value,
      r.classId,
      r.textName ?? '',
      r.skuId ?? '未挂接',
      r.skuId ? skuNameFor(r.skuId) || '名称未知' : '未挂接',
      r.modelName ?? '',
      mappingStatusLabel(r.status),
      mappingSourceLabel(r.source),
      '当前页或勾选行（非全量）'
    ])
};

function rowActions(row: JiangyiClassMappingRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  // 未知状态禁用全部动作：不得一键启用参与结算，也不得借挂接编辑改状态
  if (row.status !== 'ACTIVE' && row.status !== 'DISABLED') return acts;
  if (row.status === 'ACTIVE') {
    acts.push({
      key: 'disable',
      label: '停用',
      icon: CircleClose,
      type: 'warning',
      perm: 'ops:device:edit'
    });
  } else {
    acts.push({
      key: 'enable',
      label: '启用',
      icon: CircleCheck,
      type: 'primary',
      perm: 'ops:device:edit'
    });
  }
  acts.push({
    key: 'edit',
    label: '挂接 SKU',
    icon: EditPen,
    type: 'primary',
    perm: 'ops:device:edit'
  });
  return acts;
}

function onAction({ key, row }: { key: string; row: JiangyiClassMappingRow }) {
  if (key === 'enable' || key === 'disable') void toggleStatus(row);
  else if (key === 'edit') openEdit(row);
}

async function loadDevices() {
  try {
    const list = await api.request<{ items?: DeviceOption[] }>(
      AdminEndpoints.devicesOptions,
      'GET'
    );
    deviceOptions.value = list.items || [];
    deviceOptionsError.value = '';
  } catch (e) {
    deviceOptions.value = [];
    deviceOptionsError.value = errorMessage(e, '柜机列表加载失败，请刷新重试');
  }
}

/**
 * @param resetForm 是否清空复核表单。仅**换柜**时为 true（模型名/classes 地址逐柜不同，
 *   残留会让复核戳到错的模型）。筛选栏回车走默认 false，不清运营已选的模型/地址
 *   （2026-11-21 用户复核 P3-3：原实现 load() 无差别清空，筛选栏回车也把表单清掉）。
 */
async function load(resetForm = false) {
  const requestedDeviceId = deviceId.value;
  loaded.value = false;
  loadError.value = '';
  binding.value = null;
  allMappings.value = [];
  modelsLoaded.value = false;
  modelsError.value = '';
  modelPreviews.value = [];
  selectedModel.value = '';
  deployments.value = [];
  deploymentsForDeviceId = '';
  vendorNameByText.value = {};
  // 切柜/重拉全清复核态并递增代次：在途旧柜计划/状态/下发响应一律作废
  reviewStatus.value = null;
  reviewPlan.value = null;
  reviewPlanDeviceId.value = '';
  reviewVisible.value = false;
  reviewFormForceOpen.value = false;
  reviewModelPicked.value = '';
  editVisible.value = false;
  reviewPlanSeq += 1;
  reviewLoadSeq += 1;
  deploymentLoadSeq += 1;
  vendorLoadSeq += 1;
  if (resetForm) {
    reviewForm.value = { modelName: '', textUrl: '', quantity: 1, classIdBase: 0 };
  }
  if (!deviceId.value) return;
  await crud.load({ resetPage: true });
  if (requestedDeviceId !== deviceId.value) return;
  if (crud.loadFailed) {
    // 加载失败 ≠ 未接入：binding 保持 null 但走 loadError 分态，不拉后续附带数据
    binding.value = null;
    allMappings.value = [];
    loadError.value = '映射数据加载失败，请检查网络或权限后重新选择柜机重试';
    loaded.value = false;
    return;
  }
  loaded.value = true;
  // 复核表单默认带出柜机正在跑的模型名（2026-11-20）：
  // 厂商模型库（getModelFileByApi）为空时下拉无候选，而这串名字带训练时间戳
  // （如 hysxr20260930120329732_..._3_50_3576.rknn），要求运营手抄既反人类又必然抄错。
  // 唯一可靠来源就是设备上报的 model_name —— 页面顶部「当前生效模型」显示的就是它。
  // 只做兜底：运营从下拉/手填过的值不覆盖。（binding 刚在上面显式置 null，
  // TS 控制流会把它收窄成 never，故这里显式断言回联合类型。）
  const bound = binding.value as JiangyiBindingInfo | null;
  if (bound?.modelName && !reviewForm.value.modelName.trim()) {
    reviewForm.value.modelName = bound.modelName;
  }
  // classes 地址同理（V498）：厂商模型库对出厂预置模型返回空数组，下拉无候选；
  // 设备开机回执自报的 current_txt_url 是唯一可靠来源。为空则保留手填通道。
  if (bound?.currentTxtUrl && !reviewForm.value.textUrl.trim()) {
    reviewForm.value.textUrl = bound.currentTxtUrl;
  }
  void loadDeployments();
  void loadReviewStatus();
  // 已接入设备进页即拉模型，避免运营以为「没有可预生成的模型」；失败只落页内提示，不弹 toast
  if (isBoundDevice()) void loadModels({ silent: true });
}

function isBoundDevice() {
  return binding.value?.status === 'BOUND';
}

async function loadModels(opts?: { silent?: boolean }) {
  modelsLoading.value = true;
  modelsError.value = '';
  try {
    const q = new URLSearchParams({ classIdBase: String(classIdBase.value) });
    modelPreviews.value = await api.request<ModelPreview[]>(
      `${AdminEndpoints.jiangyiModels}?${q.toString()}`,
      'GET'
    );
    modelsLoaded.value = true;
    if (selectedModel.value && !currentPreview.value) selectedModel.value = '';
    void loadVendorNames();
  } catch (e) {
    modelsError.value = errorMessage(e, '拉取将邑模型列表失败');
    modelPreviews.value = [];
    selectedModel.value = '';
    modelsLoaded.value = false;
    if (!opts?.silent) ElMessage.error(modelsError.value);
  } finally {
    modelsLoading.value = false;
  }
}

/** §5.5.3 只读解码：classes 原始类目名 → 厂商中文品名，供「厂商品名」列展示（不写映射）。 */
const vendorNameByText = ref<Record<string, string>>({});
// R3-A-R3-2（A13 同族）：解码响应必须带设备与请求时点守卫；且「CONFIRMED 下发解码」优先级
// 高于「退化 preview[0]」—— 慢的低优先响应不得盖掉已落的高优先解码。
let vendorLoadSeq = 0;
let vendorAppliedPriority = 0;
async function loadVendorNames() {
  const seq = ++vendorLoadSeq;
  vendorAppliedPriority = 0;
  vendorNameByText.value = {};
  if (!deviceId.value) return;
  const requestedDeviceId = deviceId.value;
  // 优先用「最新 CONFIRMED 下发」的 classes 地址（设备当前生效模型），§4.4.4 模型列表为空时也能解码；
  // 退化为当前预览模型的 textUrl。
  // R11-A-N1：dep 只能取「归属当前柜」的 deployments——切柜后 deployments.value 可能
  // 仍是旧柜数据，用旧柜 classesTextUrl 配当前柜 deviceId 会串柜解码（守卫判不出）。
  const depSource = deploymentsForDeviceId === deviceId.value ? deployments.value : [];
  const dep =
    depSource.find((d) => d.status === 'CONFIRMED' && d.classesTextUrl) ??
    depSource.find((d) => d.classesTextUrl);
  const preview =
    modelPreviews.value.find((m) => m.modelName === binding.value?.modelName) ??
    modelPreviews.value[0];
  const textUrl = dep?.classesTextUrl || preview?.modelTextUrl;
  if (!textUrl) return;
  const priority = dep?.classesTextUrl ? 2 : 1;
  try {
    const q = new URLSearchParams({
      textUrl,
      quantity: '0',
      classIdBase: String(classIdBase.value)
    });
    const view = await api.request<{
      rows?: { textName?: string | null; stdSkuName?: string | null }[];
    }>(`${AdminEndpoints.deviceJiangyiClassDecode(deviceId.value)}?${q.toString()}`, 'GET');
    const map: Record<string, string> = {};
    for (const r of view?.rows ?? []) {
      if (r.textName && r.stdSkuName) map[r.textName] = r.stdSkuName;
    }
    if (requestedDeviceId !== deviceId.value || seq !== vendorLoadSeq) return;
    if (priority < vendorAppliedPriority) return;
    vendorAppliedPriority = priority;
    vendorNameByText.value = map;
  } catch {
    /* 解码失败只留空列，不阻断对照表 */
  }
}

async function doModelSync() {
  if (acting.value || !ensureSelected()) return;
  const targetDevice = deviceId.value;
  const modelName = selectedModel.value;
  acting.value = 'sync';
  try {
    const n = await api.request<number>(
      AdminEndpoints.deviceJiangyiModelSync(targetDevice),
      'POST',
      {
        modelName,
        classIdBase: classIdBase.value
      }
    );
    if (deviceId.value !== targetDevice) return;
    ElMessage.success(`已预生成 ${n} 行映射（停用态），请核对后激活`);
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '预生成失败'));
  } finally {
    acting.value = '';
  }
}

async function doActivate() {
  if (acting.value || !ensureSelected()) return;
  const targetDevice = deviceId.value;
  const modelName = selectedModel.value;
  try {
    await ElMessageBox.confirm(
      '只激活已挂 SKU 的预生成行；未挂 SKU 的行会保持停用（激活也无法参与结算）。已确认 classId ↔ SKU 对照无误？',
      '激活确认',
      { type: 'warning', confirmButtonText: '激活', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  if (deviceId.value !== targetDevice || selectedModel.value !== modelName) {
    ElMessage.warning('确认期间柜机/模型已切换，已取消激活');
    return;
  }
  acting.value = 'activate';
  try {
    const n = await api.request<number>(
      AdminEndpoints.deviceJiangyiMappingActivate(targetDevice),
      'POST',
      { modelName }
    );
    if (deviceId.value !== targetDevice) return;
    ElMessage.success(`已激活 ${n} 行（仅已挂 SKU 的预生成行）`);
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '激活失败'));
  } finally {
    acting.value = '';
  }
}

async function doPush() {
  if (acting.value || !ensureSelected()) return;
  const targetDevice = deviceId.value;
  const modelName = selectedModel.value;
  try {
    await ElMessageBox.confirm(
      '下发前确认：① 映射已激活；② 设备登记机型与模型机型一致。柜机在线才会收到 WS 指令。确认下发？',
      '下发确认',
      { type: 'warning', confirmButtonText: '下发', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  if (deviceId.value !== targetDevice || selectedModel.value !== modelName) {
    ElMessage.warning('确认期间柜机/模型已切换，已取消下发');
    return;
  }
  acting.value = 'push';
  try {
    const id = await api.request<number>(
      AdminEndpoints.deviceJiangyiModelPush(targetDevice),
      'POST',
      {
        modelName
      }
    );
    if (deviceId.value !== targetDevice) return;
    ElMessage.success(`已下发（部署 #${id}），等待柜机回执`);
    loadDeployments();
  } catch (e) {
    ElMessage.error(errorMessage(e, '下发失败'));
  } finally {
    acting.value = '';
  }
}

// R11-A-N1：deployments/reviewStatus 加载器与 loadVendorNames 同科——弱网切柜时旧柜
// 响应晚到会覆盖新柜数据，且 loadVendorNames 读到 A 柜 deployments 会拿 A 的
// classesTextUrl 配 B 的 deviceId 发解码请求（A-R3-2 守卫判不出）。三处同批加守卫。
let deploymentLoadSeq = 0;
// deployments.value 的归属柜记录：loadVendorNames 取 dep 前先验归属，非当前柜按空表退化。
let deploymentsForDeviceId = '';
let reviewLoadSeq = 0;
async function loadDeployments() {
  if (!deviceId.value) return;
  const seq = ++deploymentLoadSeq;
  const requestedDeviceId = deviceId.value;
  try {
    const rows = await api.request<DeploymentRow[]>(
      AdminEndpoints.deviceJiangyiModelDeployments(deviceId.value),
      'GET'
    );
    if (requestedDeviceId !== deviceId.value || seq !== deploymentLoadSeq) return;
    deployments.value = rows;
    deploymentsForDeviceId = requestedDeviceId;
    deploymentsError.value = '';
  } catch (e) {
    if (requestedDeviceId !== deviceId.value || seq !== deploymentLoadSeq) return;
    deployments.value = [];
    deploymentsForDeviceId = requestedDeviceId;
    deploymentsError.value = errorMessage(e, '下发记录加载失败');
  }
  // 下发记录到位后重算 classes 类目名解码（依赖 CONFIRMED 下发的 classesTextUrl）
  void loadVendorNames();
}

async function loadReviewStatus() {
  if (!deviceId.value) return;
  const seq = ++reviewLoadSeq;
  const requestedDeviceId = deviceId.value;
  reviewStatusLoading.value = true;
  try {
    const status = await api.request<MappingReviewStatus>(
      AdminEndpoints.deviceJiangyiMappingReviewStatus(deviceId.value),
      'GET'
    );
    if (requestedDeviceId !== deviceId.value || seq !== reviewLoadSeq) return;
    reviewStatus.value = status;
    reviewStatusError.value = '';
  } catch (e) {
    if (requestedDeviceId !== deviceId.value || seq !== reviewLoadSeq) return;
    reviewStatus.value = null;
    reviewStatusError.value = errorMessage(e, '复核状态加载失败');
  } finally {
    if (seq === reviewLoadSeq) reviewStatusLoading.value = false;
  }
}

/** 从模型列表带入复核表单：模型可用的前提是 classes 地址能取到，省一次手抄。 */
function onModelPicked() {
  const p = currentPreview.value;
  if (!p) return;
  reviewForm.value.modelName = p.modelName;
  reviewForm.value.quantity = p.quantity;
  if (p.modelTextUrl) reviewForm.value.textUrl = p.modelTextUrl;
}

/** 只读拉差异；quantity 由调用方给，行数校验仍由后端判定（行数 ≠ quantity 即拒）。 */
async function requestReviewPlan(
  quantity: number,
  requestedDeviceId: string
): Promise<RebuildPlan> {
  const f = reviewForm.value;
  const q = new URLSearchParams({
    modelName: f.modelName.trim(),
    textUrl: f.textUrl.trim(),
    quantity: String(quantity),
    classIdBase: String(f.classIdBase)
  });
  return api.request<RebuildPlan>(
    `${AdminEndpoints.deviceJiangyiMappingRebuild(requestedDeviceId)}?${q.toString()}`,
    'GET'
  );
}

/** 计划落地守卫：代次/柜机/计划自带 deviceId 三者一致才展示，旧柜计划不串柜。 */
function acceptReviewPlan(plan: RebuildPlan, seq: number, requestedDeviceId: string): boolean {
  if (seq !== reviewPlanSeq || requestedDeviceId !== deviceId.value) return false;
  if (plan.deviceId !== requestedDeviceId) {
    ElMessage.error('复核计划与当前柜机不一致，已拒绝展示');
    return false;
  }
  reviewPlan.value = plan;
  reviewPlanDeviceId.value = requestedDeviceId;
  // 快照拉计划时的表单：应用时不得用事后改过的表单值（modelName 以 plan 自带为准）
  reviewPlanForm.value = {
    textUrl: reviewForm.value.textUrl.trim(),
    quantity: reviewForm.value.quantity,
    classIdBase: reviewForm.value.classIdBase
  };
  reviewVisible.value = true;
  return true;
}

async function loadReviewPlan() {
  if (!deviceId.value) return;
  const f = reviewForm.value;
  if (!f.modelName.trim() || !f.textUrl.trim()) {
    // 复核必须对照一份 classes 文件；学成模型从下拉带出，旧模型手填
    ElMessage.warning(
      '复核要对照一份 classes 文件：从「从将邑模型带出」选一个，或手填模型名与地址（可向厂商要）'
    );
    return;
  }
  const seq = ++reviewPlanSeq;
  const requestedDeviceId = deviceId.value;
  reviewPlanning.value = true;
  try {
    const plan = await requestReviewPlan(f.quantity, requestedDeviceId);
    acceptReviewPlan(plan, seq, requestedDeviceId);
  } catch (e) {
    if (seq !== reviewPlanSeq || requestedDeviceId !== deviceId.value) return;
    // 厂商模型档案的类目数常是脏数据（实测某柜声明 1 类、其 classes 文件却有 69 行），
    // 而进页兜底与「从模型带出」都按档案填 ⇒ 运营看到表单「都填好了」直接点，必然撞行数
    // 校验，且只有去数文件行数才知道该填几。后端已把真实行数算在报错里，据此校正后自动
    // 重跑一次（只读 GET，无副作用）；判据仍是后端「行数 == quantity」，这里只把真值送进
    // 输入框，不放宽校验。
    const declared = f.quantity;
    const msg = errorMessage(e, '拉取差异失败');
    const matched = /classes\s*行数\s*(\d+)/.exec(msg);
    const actual = matched ? Number(matched[1]) : 0;
    if (actual > 0 && actual !== declared) {
      f.quantity = actual;
      try {
        const plan = await requestReviewPlan(actual, requestedDeviceId);
        if (acceptReviewPlan(plan, seq, requestedDeviceId)) {
          ElMessage.warning(
            `classes 文件实有 ${actual} 行，类目数已按文件校正（原填 ${declared}），请核对差异后再确认`
          );
        }
        return;
      } catch (retryError) {
        if (seq === reviewPlanSeq && requestedDeviceId === deviceId.value) {
          ElMessage.error(errorMessage(retryError, '拉取差异失败'));
        }
        return;
      }
    }
    ElMessage.error(msg);
  } finally {
    if (seq === reviewPlanSeq) reviewPlanning.value = false;
  }
}

async function applyReview() {
  const plan = reviewPlan.value;
  const requestedDeviceId = deviceId.value;
  if (!plan || !canApplyReview.value || plan.deviceId !== requestedDeviceId) return;
  const c = plan.counts;
  try {
    await ElMessageBox.confirm(
      `将按识别名重算该柜全部映射到版本 ${plan.classesVersion}：平移 ${c.moved} 行、新增 ${c.created} 行（停用）、失效 ${c.orphaned} 行。确认即代表你已逐行核对，本柜识别结算随即恢复。`,
      '确认复核',
      { type: 'warning', confirmButtonText: '确认复核', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  // 确认期间切柜：计划已作废，绝不把 A 柜计划 POST 到 B 柜
  if (deviceId.value !== requestedDeviceId || reviewPlan.value !== plan) return;
  reviewApplying.value = true;
  try {
    const f = reviewPlanForm.value;
    if (!f) return;
    const result = await api.request<{ classesVersion: string; adoptedVersion: boolean }>(
      AdminEndpoints.deviceJiangyiMappingRebuild(requestedDeviceId),
      'POST',
      {
        modelName: plan.modelName,
        textUrl: f.textUrl,
        quantity: f.quantity,
        classIdBase: f.classIdBase,
        expectedClassesVersion: plan.classesVersion
      }
    );
    if (deviceId.value !== requestedDeviceId) return;
    ElMessage.success(`复核已生效（${result.classesVersion}）`);
    reviewVisible.value = false;
    reviewPlan.value = null;
    reviewPlanDeviceId.value = '';
    await loadReviewStatus();
    await crud.load();
  } catch (e) {
    if (deviceId.value === requestedDeviceId) {
      ElMessage.error(errorMessage(e, '应用复核失败'));
    }
  } finally {
    reviewApplying.value = false;
  }
}

async function toggleStatus(row: JiangyiClassMappingRow) {
  if (togglingClassId.value != null) return;
  if (row.status !== 'ACTIVE' && row.status !== 'DISABLED') {
    ElMessage.warning(`未知映射状态（${row.status || '空'}），已禁用启停，请先核对数据`);
    return;
  }
  if (row.classId == null || row.classId < 0) {
    ElMessage.warning('负编号是复核腾位哨兵行（已失效），不可启停');
    return;
  }
  const next = row.status === 'DISABLED';
  if (next && !row.skuId) {
    ElMessage.warning('该映射尚未挂 SKU，不能启用：请先编辑挂接 SKU 再启用');
    return;
  }
  const targetDevice = deviceId.value;
  try {
    await ElMessageBox.confirm(
      next
        ? `启用编号 ${row.classId}（${row.textName || '未命名'} → ${row.skuId}）后，下次识别即按此映射结算。确认？`
        : `停用编号 ${row.classId}（${row.textName || '未命名'}）后，该类目识别将 fail-closed 转争议。确认？`,
      next ? '启用映射确认' : '停用映射确认',
      { type: 'warning', confirmButtonText: next ? '启用' : '停用', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  if (deviceId.value !== targetDevice) {
    ElMessage.warning('确认期间已切柜，已取消操作');
    return;
  }
  togglingClassId.value = row.classId;
  try {
    const rows = await api.request<number>(
      AdminEndpoints.deviceJiangyiMappingStatus(targetDevice, row.classId),
      'POST',
      { active: next }
    );
    if (deviceId.value !== targetDevice) return;
    if (!rows) {
      ElMessage.warning('映射状态未变更（可能已被并发修改），请刷新后重试');
      return;
    }
    ElMessage.success(next ? '已启用，下次识别即生效' : '已停用');
    await crud.load();
  } catch (e) {
    if (deviceId.value === targetDevice) {
      ElMessage.error(errorMessage(e, '变更映射状态失败'));
    }
  } finally {
    togglingClassId.value = null;
  }
}

async function loadSkus() {
  try {
    const data = await api.request<SkuOption[] | { items?: SkuOption[] }>(
      AdminEndpoints.jiangyiSkuOptions,
      'GET'
    );
    skuOptions.value = Array.isArray(data) ? data : data.items || [];
    skuOptionsError.value = '';
  } catch (e) {
    skuOptions.value = [];
    skuOptionsError.value = errorMessage(e, '商品选项加载失败，暂不能挂接');
  }
}

/** 新增时给一个未占用的编号建议（当前最大编号 + 1）；最终仍以人工输入为准。 */
function suggestClassId() {
  const used = allMappings.value.map((r) => Number(r.classId)).filter((n) => Number.isFinite(n));
  return used.length ? Math.max(...used) + 1 : classIdBase.value;
}

function openCreate() {
  isCreate.value = true;
  editForm.value = {
    classId: suggestClassId(),
    textName: '',
    skuId: '',
    active: true
  };
  editVisible.value = true;
}

function openEdit(row: JiangyiClassMappingRow) {
  isCreate.value = false;
  editForm.value = {
    classId: row.classId,
    textName: row.textName || '',
    skuId: row.skuId || '',
    active: row.status === 'ACTIVE'
  };
  editVisible.value = true;
}

async function saveEdit() {
  const classId = editForm.value.classId;
  if (typeof classId !== 'number' || !Number.isInteger(classId) || classId < 0) {
    ElMessage.warning('识别编号必须是非负整数');
    return;
  }
  if (isCreate.value && allMappings.value.some((r) => Number(r.classId) === classId)) {
    ElMessage.warning(`识别编号 ${classId} 已存在，请直接编辑该行`);
    return;
  }
  if (!editForm.value.skuId) {
    ElMessage.warning('请选择 SKU');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.deviceJiangyiMapping(deviceId.value, classId), 'PUT', {
      skuId: editForm.value.skuId,
      textName: editForm.value.textName ?? undefined,
      // 显式回传状态：后端按 active 落 status，漏传会把已启用行静默停用
      active: editForm.value.active
    });
    ElMessage.success(isCreate.value ? '已新增映射' : '已保存');
    editVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    saving.value = false;
  }
}

function ensureSelected() {
  if (selectedModel.value) return true;
  ElMessage.warning('请先选择将邑模型');
  return false;
}

function formatInstant(t: string | null) {
  return formatDateTime(t);
}

/** 设备详情「去识别映射」深链：?deviceId=xxx 预选；改选后回写 query，keep-alive 恢复时不回跳旧柜。 */
function applyDeviceFromRoute() {
  const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword.trim() : '';
  const keywordChanged = nextKeyword !== focusKeyword.value;
  if (keywordChanged) focusKeyword.value = nextKeyword;
  const fromQuery = typeof route.query.deviceId === 'string' ? route.query.deviceId.trim() : '';
  if (fromQuery && fromQuery !== deviceId.value) {
    deviceId.value = fromQuery;
    void load(true);
    return;
  }
  if (keywordChanged && deviceId.value) void crud.load({ resetPage: true });
}
watch(
  () => [route.query.deviceId, route.query.keyword] as const,
  () => applyDeviceFromRoute()
);

function onDeviceChange() {
  const query = { ...route.query };
  if (deviceId.value) query.deviceId = deviceId.value;
  else delete query.deviceId;
  void router.replace({ query });
  void load(true);
}

onMounted(() => {
  void loadDevices();
  void loadSkus();
  applyDeviceFromRoute();
});
// 首次 activated 紧随 onMounted（设备/SKU 选项已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  // keep-alive 缓存页恢复时重拉设备/SKU 选项：设备页/商品页新增后切回本页，选择项不缺
  void loadDevices();
  void loadSkus();
  applyDeviceFromRoute();
});
</script>

<style scoped>
.mapping-tabs {
  margin-top: var(--space-2);
}
.jy-legacy-note {
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  font-size: 13px;
  line-height: 20px;
  color: var(--el-text-color-regular);
  background: var(--el-color-warning-light-9);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: 4px;
}
.mapping-tabs :deep(.el-tabs__item) {
  font-size: 14px;
}
.review-form {
  max-width: 1200px;
  margin-left: auto;
  margin-right: auto;
  margin-top: 18px;
}
.review-status-alert {
  margin-bottom: var(--space-5);
}
.review-toggle {
  margin-top: 10px;
  margin-bottom: var(--space-3);
}
.review-form .el-form-item {
  margin-bottom: 18px;
}
.review-actions {
  display: flex;
  align-items: center;
  gap: 14px;
}
.review-toggle {
  margin-top: 10px;
}
.select-empty {
  padding: 10px 0;
  text-align: center;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.6;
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
.jy-device-bar {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(170px, 1fr));
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--color-border);
  border-radius: 8px;
  margin-bottom: var(--space-4);
  justify-items: center;
  text-align: center;
}
.jy-device-item {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
  /* grid 子项默认 min-width:auto 会被长模型名撑破、溢出撞邻列；置 0 才能收缩截断 */
  min-width: 0;
  max-width: 100%;
}
.jy-device-item .jy-mono {
  display: block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.jy-device-label {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.field-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.4;
}
.jy-mono {
  font-family: var(--font-mono);
  font-size: 12px;
}
.jy-model-card {
  margin-bottom: var(--space-4);
}
.jy-model-alert {
  margin-top: var(--space-3);
  margin-bottom: var(--space-3);
}
.jy-fallback-alert {
  margin-bottom: var(--space-3);
}
.jy-preview-rows {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 6px var(--space-4);
  margin-bottom: var(--space-3);
}
.jy-preview-row {
  display: flex;
  gap: 10px;
  align-items: baseline;
  font-size: 13px;
}
.jy-model-actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.jy-deploy-card {
  margin-top: var(--space-4);
}
</style>
