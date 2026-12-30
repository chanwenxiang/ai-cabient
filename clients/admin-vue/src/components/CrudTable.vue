<template>
  <div ref="rootRef" class="crud-table" :class="{ 'crud-table--fill': fillMode }">
    <div v-if="$slots.toolbar" class="crud-table__toolbar">
      <slot name="toolbar" />
    </div>

    <!-- 吸附工具行：排序切换 / 已选提示 / 导入导出 / 刷新，随表格滚动钉在可视区顶部 -->
    <div v-if="showMetaBar" class="crud-table__meta">
      <div class="crud-table__meta-left">
        <template v-if="table.sortProp">
          <!-- 中文标签不加空格（「按会话编号」）；写成 `按 {{ … }}` 会在「按」后留一个半角空格 -->
          <span class="crud-table__meta-label">按{{ sortFieldLabel }}</span>
          <el-button-group size="small">
            <!-- 选中态不能只靠 primary 颜色：aria-pressed 让读屏能报当前排序方向 -->
            <el-button
              :type="table.sortDir === 'asc' ? 'primary' : 'default'"
              :icon="CaretTop"
              :aria-pressed="table.sortDir === 'asc'"
              @click="setSortDir('asc')"
              >升序</el-button
            >
            <el-button
              :type="table.sortDir === 'desc' ? 'primary' : 'default'"
              :icon="CaretBottom"
              :aria-pressed="table.sortDir === 'desc'"
              @click="setSortDir('desc')"
              >降序</el-button
            >
          </el-button-group>
        </template>
        <span v-if="selectable && table.hasSelection" class="crud-table__selection-hint">
          已选 {{ table.selectedKeys.length }} 项<template v-if="table.reserveSelection">
            （跨页保留）</template
          >
          <el-button link type="primary" size="small" @click="onClearSelection">清空</el-button>
        </span>
        <el-button
          v-if="selectable && table.reserveSelection && table.total > table.displayItems.length"
          link
          type="primary"
          size="small"
          :loading="table.selectingAll"
          @click="onSelectAllFiltered"
          >全选筛选结果（共 {{ table.total }} 条）</el-button
        >
      </div>
      <div class="crud-table__meta-right">
        <el-button
          v-if="manageTable && canDataManage && canDataDelete && table.hasSelection"
          size="small"
          type="danger"
          plain
          :loading="deletingData"
          :disabled="deletingData"
          @click="dataBatchDelete()"
          >批量删除</el-button
        >
        <template v-if="csvCtl">
          <el-button
            v-if="canExport"
            size="small"
            :disabled="table.loading"
            @click="csvCtl.onExport()"
            >{{ table.exportButtonLabel }}</el-button
          >
          <template v-if="canImport">
            <el-button size="small" @click="csvCtl.onDownloadTemplate(csv?.templateSample)"
              >下载模板</el-button
            >
            <el-button
              v-hasPermi="csv?.importPerm ? toPermArray(csv.importPerm) : undefined"
              size="small"
              type="primary"
              plain
              :loading="csvCtl.importing.value"
              @click="csvCtl.triggerImport()"
              >导入</el-button
            >
          </template>
          <input
            :ref="bindCsvInput"
            type="file"
            accept=".csv,text/csv"
            class="crud-table__csv-input"
            aria-hidden="true"
            tabindex="-1"
            @change="csvCtl?.onImportFile($event)"
          />
        </template>
        <el-button
          v-if="showRefresh"
          size="small"
          :icon="Refresh"
          :loading="table.loading"
          @click="table.refresh()"
          >刷新</el-button
        >
        <!--
          自动刷新（默认关，按路由持久化）：只给**数据会自己变**的待办型列表开
          （争议 / 异常 / 上传队列 / OTA 下发…）。tick 走 table.silentRefresh() ——
          不闪 loading、不清勾选；否则每次到点都会把运营正在勾的行与滚动位置冲掉。
        -->
        <AutoRefreshToggle
          v-if="autoRefresh"
          :storage-key="autoRefreshStorageKey"
          :refresh="onAutoRefreshTick"
        />
        <!--
          列设置（显示/隐藏 + 顺序）—— 对标主流 SaaS 后台的列表页标配。
          起因：本仓宽表极宽（开门记录 16 列 / 订单 19 列，1440 下需横滚 950–1035px），
          运营每次都要横滚找列；勾掉不关心的列、把常看的列拖到前面，即可一屏看完，
          两项选择都按**路由**持久化。
          ⚠️ 不做「行密度切换」：本仓已按实测定过行高（TableActions 里 24px 按钮＝行高旋钮，
             再压会「观感偏挤」）—— 加个切换开关只会是无效花架子。
        -->
        <el-popover
          v-if="configurableCols.length >= 2"
          trigger="click"
          :width="264"
          placement="bottom-end"
        >
          <template #reference>
            <el-button size="small" :icon="Operation">
              列设置{{ hiddenCount ? ` · 隐藏 ${hiddenCount}` : '' }}
            </el-button>
          </template>
          <div class="crud-cols">
            <div class="crud-cols__head">
              <span class="crud-cols__title">
                显示 {{ configurableCols.length - hiddenCount }} / {{ configurableCols.length }}
              </span>
              <el-button
                link
                type="primary"
                size="small"
                :disabled="!isColsCustomized"
                @click="resetCols"
                >重置</el-button
              >
            </div>
            <p class="crud-cols__hint">拖动左侧手柄调整列顺序，勾选控制显示</p>
            <el-scrollbar max-height="264px">
              <!-- ref 挂在「只包住可拖行」的容器上：拖动时按本组件自己的行取坐标
                   （见 onColDragMove 关于 el-popover 留在 DOM 里的注释） -->
              <div ref="colsListRef">
                <div
                  v-for="(c, i) in orderedCols"
                  :key="c.key"
                  :data-col-key="c.key"
                  class="crud-cols__item"
                  :class="{
                    'is-dragging': dragKey === c.key,
                    'is-dropbefore': dropIndex === i,
                    'is-dropafter': dropIndex >= orderedCols.length && i === orderedCols.length - 1
                  }"
                >
                  <el-icon
                    class="crud-cols__handle"
                    :title="`拖动「${c.label}」调整顺序`"
                    tabindex="-1"
                    @pointerdown="onColDragStart($event, c.key)"
                  >
                    <Rank />
                  </el-icon>
                  <el-checkbox
                    :model-value="!hiddenCols.has(c.key)"
                    :title="c.label"
                    @change="(v: unknown) => toggleCol(c.key, v)"
                    >{{ c.label }}</el-checkbox
                  >
                </div>
                <!-- 操作列固定在右侧（fixed=right），位置不可改 ⇒ 不可拖，只可显隐 -->
                <div v-if="hasActions" class="crud-cols__item crud-cols__item--fixed">
                  <el-icon
                    class="crud-cols__handle crud-cols__handle--off"
                    title="操作列固定在右侧，不可移动"
                  >
                    <Lock />
                  </el-icon>
                  <el-checkbox
                    :model-value="!hiddenCols.has(ACTION_COL_KEY)"
                    @change="(v: unknown) => toggleCol(ACTION_COL_KEY, v)"
                    >操作（固定列）</el-checkbox
                  >
                </div>
              </div>
            </el-scrollbar>
          </div>
        </el-popover>
      </div>
    </div>

    <!-- 纵横滚动都收在本容器内（壳 .table-scroll 放行 visible）：
         ① 壳一旦自己横滚，上面的工具行与下面的分页行会随表体一起左移；
         ② 内滚收在这里，「表头 th」与「表体 td」的最近滚动容器才同源 ⇒ 右侧操作列两侧一致吸附。
         高度上限由 calcMaxHeight 写进本容器的 max-height。
         🔴 切勿改回把 max-height 交给 el-table：EP 的 body-wrapper/el-scrollbar__wrap 会因此
            另立滚动上下文，表体 td 的最近滚动容器变成「宽度=表格总宽」的纵向滚动容器，
            其 sticky right:0 只能钉在表格右缘＝自然位置 ⇒ 操作列不吸附，且与表头不一致。
         见 main.css「.crud-table__table」段落。 -->
    <!-- 静默刷新失败且有旧数据：非阻塞过期标记（同商户柜机页 MA-575），不弹 toast 打断操作 -->
    <div v-if="table.staleData && table.displayItems.length" class="crud-stale" role="status">
      <span>刷新失败，当前显示的是上次成功加载的数据</span>
      <el-button link type="primary" size="small" :loading="table.loading" @click="table.refresh()">
        重新加载
      </el-button>
    </div>
    <div
      ref="tableWrapRef"
      class="crud-table__table"
      :aria-busy="table.loading ? 'true' : 'false'"
      :class="{ 'is-fixshadow': fixShadowEnabled }"
      :style="tableMaxHeight ? { maxHeight: `${tableMaxHeight}px` } : undefined"
    >
      <el-table
        ref="tableRef"
        v-loading="table.loading"
        :data="table.displayItems"
        stripe
        border
        class="report-table"
        :row-key="rowKey || table.rowKey"
        empty-text=" "
        v-bind="$attrs"
        @selection-change="table.onSelectionChange"
      >
        <template #empty>
          <!--
            紧凑空态（原为 el-empty 大图，实测占 278–318px 且无出口动作）。
            小图标 + 一行说明 + 可选动作；页面可用 #empty-extra 插槽补「新建/上传」等出口。
          -->
          <div
            v-if="table.hydrated && !table.loading"
            class="crud-empty"
            :role="table.loadFailed || table.staleData ? 'alert' : 'status'"
          >
            <!-- 拉取失败与「真的没有数据」必须分开显示：以前失败也走空态，运营会以为库里没单。
                 静默刷新失败（staleData）且无旧数据时同理，不能显示「暂无数据」。 -->
            <el-icon class="crud-empty__icon">
              <WarningFilled v-if="table.loadFailed || table.staleData" />
              <Files v-else />
            </el-icon>
            <p class="crud-empty__text">
              {{ table.loadFailed || table.staleData ? '加载失败，数据可能未拉全' : emptyText }}
            </p>
            <!-- 失败文案说重试就必须给就近出口（审查 §三.3），不要让运营去找工具行刷新 -->
            <el-button
              v-if="table.loadFailed || table.staleData"
              size="small"
              type="primary"
              plain
              :icon="Refresh"
              :loading="table.loading"
              @click="table.refresh()"
              >重新加载</el-button
            >
            <!-- 真空引导出口只在真空时显：加载失败/过期时上面已显失败+重试，
                 不得再叠「暂无」引导。此门控收口在组件，页面插槽内不要再重复
                 写 !loadFailed && !staleData（此前进件/反馈两页各抄一份）。 -->
            <div
              v-if="$slots['empty-extra'] && !table.loadFailed && !table.staleData"
              class="crud-empty__extra"
            >
              <slot name="empty-extra" />
            </div>
          </div>
        </template>
        <el-table-column
          v-if="selectable"
          type="selection"
          :reserve-selection="!!table.reserveSelection"
          width="48"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <!-- 业务列由页面通过默认插槽传入（el-table-column 原样透传；列显示/隐藏在此统一过滤） -->
        <component :is="renderColumns" />
        <!-- 操作列：⚠️ 不要开 EP 的单元格溢出浮层（门禁 check:admin-anti-jitter 规则 H 全后台禁止该 prop，
             且它的 stripComments 只剥 JS 注释、不剥 HTML 注释 ⇒ 连注释里写出那个 prop 名都会判红）。
             单元格全文提示由全局 installTableCellNativeTitle() 用原生 title 兜底，
             它已显式跳过 .col-action / .el-table-fixed-column--right（浮层会盖邻列）。 -->
        <el-table-column
          v-if="hasActions && !hiddenCols.has('__action__')"
          label="操作"
          fixed="right"
          align="center"
          class-name="col-action"
          :width="actionWidth"
        >
          <template #default="{ row }">
            <TableActions
              :actions="visibleActions(row)"
              :test-id-prefix="actionsTestId"
              @action="(key: string) => onDataAction(key, row)"
            />
          </template>
        </el-table-column>
      </el-table>
    </div>

    <!--
      🔴 这里**不再**有「通用原始表的写入口」弹窗（即工具行的「新增」与行内的「编辑」）。

      2026-09-23 决策：通用原始表（`manage-table`）的写入口对任何表都「加上去也没用」——
      行内数据一律由业务侧的正规弹窗（新建设备 / 新建订单…）维护，绕过业务校验直接写原始列
      只会造脏行；编辑侧唯一存在的价值是排障时改一行，而这可以用 psql 做，
      不值得为此在 8 个业务页面上常驻一个能写任意列的入口。
      删除侧**保留**（能力由后端 capabilities 推导，见 canDataDelete），
      因为它对应「运营确实要清理一条脏记录」这个真实动作。
      ⚠️ 后端 /ops/admin/data/{schema,row} 与 POST/PUT 仍保留为 API，只是前端不再有入口 ——
         所以回归判据是「产物里不再出现这两个按钮文案」，而不是「接口 404」。
    -->

    <!-- 加载失败且无数据时 total 仍是初始 0，分页器「共 0 条」会与上方失败态矛盾（假 0）；
         有旧数据时保留分页（total 为上次成功口径，失败已由 toast/空态外标记说明） -->
    <div v-if="!(table.loadFailed && !table.displayItems.length)" class="crud-table__pager">
      <PagePager
        :hydrated="table.hydrated"
        v-model:current-page="table.page"
        v-model:page-size="table.size"
        :total="table.total"
        :page-sizes="table.pageSizes"
        layout="total, sizes, prev, pager, next, jumper"
        background
        @current-change="table.load()"
        @size-change="onSizeChangeRemember"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import {
  cloneVNode,
  Comment,
  computed,
  Fragment,
  isVNode,
  onBeforeUnmount,
  onMounted,
  ref,
  Text,
  useSlots,
  watch,
  type ComponentPublicInstance,
  type VNode
} from 'vue';
import { useRoute } from 'vue-router';
import type { TableInstance } from 'element-plus';
import {
  CaretBottom,
  CaretTop,
  Delete,
  Files,
  Lock,
  Operation,
  Rank,
  Refresh,
  WarningFilled
} from '@element-plus/icons-vue';
import PagePager from '@/components/PagePager.vue';
import TableActions, { type TableAction } from '@/components/TableActions.vue';
import AutoRefreshToggle from '@/components/AutoRefreshToggle.vue';
import { useListCsv, type CsvImportResult } from '@/composables/useListCsv';
import { useAuthStore } from '@/stores/auth';
import { ADMIN_LIST_PAGE_SIZES } from '@/utils/admin-list-pager';
import { readUiPref, readUiPrefList, writeUiPref } from '@/utils/ui-prefs';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { ElMessage } from 'element-plus';
import { confirmDanger } from '@/utils/danger-confirm';
import { errorMessage } from '@/utils/error-message';

/**
 * 全站统一表格壳：多选 / 升降序切换（无表头箭头）/ 固定操作列 / 分页 / 空态
 * / CSV 导入导出 / 刷新 / 按钮权限 一次收口。
 * 与 useCrudTable 配套；行为调整只改本组件（+useCrudTable），所有接入页面同步生效。
 *
 * 用法（页面只写业务列与 actions 配置）：
 *   const crud = useCrudTable({ rowKey: r => r.id, fetchPage: p => api…, sort: { prop: 'id', mode: 'local' } });
 *   <CrudTable :table="crud" row-key="id" selectable :actions="rowActions" :csv="csvOpts" @action="onAction">
 *     <el-table-column prop="title" label="标题" min-width="150" />
 *   </CrudTable>
 *
 * 权限：CrudRowAction.perm（string | string[]，OR 语义，与 v-hasPermi 同源）；
 *      无 perm = 不做权限过滤；有 perm = 无权限整项隐藏。
 */
export interface CrudRowAction extends TableAction {
  /** 权限码（OR）；缺省不做权限过滤 */
  perm?: string | string[];
}

export interface CrudCsvOptions {
  filePrefix: string;
  headers: string[];
  toRows: (rows: any[]) => Array<Array<unknown>>;
  /** lineNos 与 rows 对齐，为 CSV 物理行号；报错定位用它，不要按下标推算 */
  onImportRows?: (
    rows: Record<string, string>[],
    lineNos: number[]
  ) => Promise<number | CsvImportResult>;
  /** 内置导出按钮的权限码；缺省不拦截 */
  exportPerm?: string | string[];
  /** 内置导入按钮的权限码；缺省不拦截 */
  importPerm?: string | string[];
  /** 下载模板时的示例行 */
  templateSample?: Array<unknown>;
}

const props = withDefaults(
  defineProps<{
    /** useCrudTable 返回的控制器 */
    table: object;
    rowKey?: string;
    /** 是否内建多选列 */
    selectable?: boolean;
    /** 行操作配置（渲染在 fixed=right 操作列，TableActions 呈现） */
    actions?: (row: any) => CrudRowAction[];
    actionWidth?: number;
    actionsTestId?: string;
    emptyText?: string;
    /** 内建 CSV 导出/导入；传了才渲染工具条按钮 */
    csv?: CrudCsvOptions;
    /** 排序字段展示名；缺省用 sortProp */
    sortFieldLabel?: string;
    /** 是否内建刷新按钮 */
    showRefresh?: boolean;
    /**
     * 是否内建「自动刷新」开关（默认关）。
     * 只对**数据会自己变**的待办型列表开启；用户选择按路由持久化。
     */
    autoRefresh?: boolean;
    /**
     * 通用数据管理表名（传入即在行操作内建 删除/批量删除，挂 ops:data:manage）。
     * 只读 + 删：原始表的写入口已撤掉（2026-09-23 决策，见模板顶部说明）。
     */
    manageTable?: string;
    /**
     * 界面偏好（列显隐/顺序/每页条数/自动刷新）隔离键：同路由多张表必须各传一个，
     * 否则共用 route.path 一份偏好——在一张表藏列/改条数会串到同页另一张表（地基不一致）。
     * 单表页面可不传（沿用路由键，旧偏好不丢）。
     */
    prefKey?: string;
  }>(),
  {
    rowKey: '',
    selectable: false,
    actions: undefined,
    actionWidth: 120,
    actionsTestId: '',
    emptyText: '暂无数据',
    csv: undefined,
    sortFieldLabel: '',
    showRefresh: true,
    autoRefresh: false,
    manageTable: '',
    prefKey: ''
  }
);

const emit = defineEmits<{ action: [{ key: string; row: any }] }>();

defineOptions({ inheritAttrs: false, name: 'CrudTable' });

const table = props.table as any;

const tableRef = ref<TableInstance>();
const tableWrapRef = ref<HTMLElement>();

/**
 * 右侧吸附列的阴影该用**加重档**吗 —— 由**真实滚动容器**驱动，而非 EP 的 is-scrolling-* 状态类。
 *
 * 🔴 EP 那个状态类在本仓失效：横向滚动被收在 `.crud-table__table`（见模板上方注释），
 *    EP 自己的滚动事件收不到 ⇒ 实测 `el-table` 上的 class **恒为 `is-scrolling-left`**
 *    （横滚到最右也不变，见 .tmp/probe 实测：scrolledTo=476 后 classes 仍只有 is-scrolling-left）。
 *    后果：main.css 里「压根不可横滚 / 已滚到最右」两条规则**永不触发**。
 * 判据（与那两条规则同义）：可横滚 **且** 未滚到最右 ⇒ 吸附列下面确实压着内容 ⇒ 升加重档。
 *
 * ⚠️ 本 ref **不再**决定「有没有阴影」：2026-09-24 起固定列常驻一条很轻的阴影
 *    （产品要求，见 main.css「固定操作列的分隔」），它只负责在两档之间切换。
 *    故此 ref 为 false 时不是「无阴影」，而是「回到常驻档」。
 */
const fixShadowEnabled = ref(false);
function syncFixShadow() {
  const el = tableWrapRef.value;
  if (!el) return;
  /**
   * 🔴 「可横滚」判据必须看**内层真实表宽（EP 把列宽之和写在 table 上）**，
   *    不能用容器自己的 `scrollWidth`。
   *
   * 实测（.tmp/probe/wh-diag-spy2.log + wh-diag-signal.log，/replenishment@1092×606）：
   *   容器 `scrollWidth` 会因「吸附单元格瞬移到表格右缘外」那一帧虚增到 899（真实 799），
   *   而容器与 .el-table__inner-wrapper 的尺寸**始终没变** ⇒ 没有任何 ResizeObserver 会再被叫醒，
   *   于是这个瞬时值把 `is-fixshadow` 永远钉在「真」上（真机连续采样 2.8s 都是
   *   wrapSw=799/wrapCw=799 却挂着 is-fixshadow）。
   *   换成内层 table 宽（同场景恒为 799）后判据稳定；宽表（商品库 1104 / 订单 2182 / 设备 2436）
   *   两侧判据一致，且滚到最右仍能正确回落。
   */
  let tableW = 0;
  for (const t of Array.from(el.querySelectorAll('table'))) {
    tableW = Math.max(tableW, t.getBoundingClientRect().width);
  }
  if (!tableW) tableW = el.scrollWidth; // 表还没渲染出来时退回容器口径
  const scrollable = tableW > el.clientWidth + 1;
  const atEnd = el.scrollLeft >= el.scrollWidth - el.clientWidth - 1;
  fixShadowEnabled.value = scrollable && !atEnd;
}

/**
 * 🔴 只在 mount / scroll / resize / items / 列变化时算是不够的 —— 宽度可能由**别处**改掉：
 * EP 的列宽是异步落定的（table-layout.mjs：bodyMinWidth ≤ bodyWidth 时把差值摊给弹性列），
 * 容器变窄/变宽、侧栏折叠、列显隐都会让「是否能横滚」翻转。故用 ResizeObserver 盯住
 * **所有可能变宽的元素**：
 *  · 内滚容器本体 —— 可视宽（clientWidth）变化；
 *  · 内层 table（可能两张：表头 + 表体）—— EP 往它写列宽之和，判据就是读它（见 syncFixShadow）；
 *  · .el-table__inner-wrapper —— EP 写 inline width 的那层。
 * 表元素**可能晚于本组件挂载才出现**，所以回调里再补挂一次（只挂一次列表会漏）。
 * box-shadow 不影响布局 ⇒ 不会与 RO 自激。
 */
let wrapResizeObserver: ResizeObserver | null = null;
const observedTargets = new Set<Element>();
function observeWrapSize() {
  if (typeof ResizeObserver === 'undefined' || !tableWrapRef.value) return;
  const collect = (): Element[] => {
    const el = tableWrapRef.value;
    if (!el) return [];
    const list: Element[] = [el, ...Array.from(el.querySelectorAll('table'))];
    const innerWrap = el.querySelector('.el-table__inner-wrapper');
    if (innerWrap) list.push(innerWrap);
    return list;
  };
  wrapResizeObserver = new ResizeObserver(() => {
    for (const t of collect()) {
      if (!observedTargets.has(t)) {
        observedTargets.add(t);
        wrapResizeObserver?.observe(t);
      }
    }
    syncFixShadow();
  });
  for (const t of collect()) {
    observedTargets.add(t);
    wrapResizeObserver.observe(t);
  }
}

onMounted(() => {
  calcMaxHeight();
  window.addEventListener('resize', calcMaxHeight);
  tableWrapRef.value?.addEventListener('scroll', syncFixShadow, { passive: true });
  syncFixShadow();
  observeWrapSize();
});
onBeforeUnmount(() => {
  window.removeEventListener('resize', calcMaxHeight);
  tableWrapRef.value?.removeEventListener('scroll', syncFixShadow);
  wrapResizeObserver?.disconnect();
  wrapResizeObserver = null;
  observedTargets.clear();
  // 拖动到一半被卸载（弹层关闭 / 路由切换）：挂在 window 上的监听必须摘掉，否则残留到下次拖动
  detachDragListeners();
});
watch(
  () => table.items,
  () =>
    requestAnimationFrame(() => {
      calcMaxHeight();
      syncFixShadow();
    })
);
// ⚠️ 「列显示/隐藏 ⇒ 重算可横滚性」的那个 watch 放在列设置代码块之后
//    （filteredCols 在那一块才声明，提前引用会 TS2448/TDZ）
/**
 * 数据换新后勾选怎么处理。
 *
 * 默认沿用既有行为：**清空**（翻页 / 筛选 / 手动刷新一律跨页不保留选择）。
 * 但**静默刷新**（自动刷新 tick）不清 —— 运营一个动作都没做，勾选被冲掉就是干扰。
 *
 * 🔴 光「不调 clearSelection()」是不够的，必须**主动复原**，两条清空链路都要盖住：
 *   1) 本文件下面这行 `tableRef.clearSelection()`（历史行为）；
 *   2) `<el-table>` **自己**在 `:data` 换新数组实例时 `store.clearSelection()`
 *      （element-plus `table/src/store/index.mjs:36`：未开 reserve-selection 且 data 实例变了 ⇒ 清），
 *      并 emit `selection-change([])`，把 useCrudTable 的 selectedKeys 一起抹掉。
 *   所以用 `flush: 'post'`：EP 的 data watcher 是 pre，本 watcher 跑在它**之后**，
 *   复原结果才不会被随后再清一次。
 *
 * 实测（`.tmp/mp-auto/probe-admin-auto-refresh.mjs`）：只加 silent 参数、不做复原时，
 * 每次 tick 后 `checked=0`、「已选 N 项」消失（B7/C2 红）。
 */
watch(
  () => table.items,
  () => {
    const restore =
      typeof table.takeSelectionRestore === 'function' ? table.takeSelectionRestore() : null;
    if (restore?.length) {
      restoreRowSelection(restore);
      return;
    }
    if (table.reserveSelection && table.selectedKeys?.length) {
      // B11：EP reserve-selection 按 row-key 保留别页勾选；当前页行是新实例时补勾
      restoreRowSelection(table.selectedKeys);
      return;
    }
    tableRef.value?.clearSelection();
  },
  { flush: 'post' }
);

/**
 * 按主键快照复原勾选：只复原**当前页仍存在**的行（已消失的行自然丢弃，
 * 随后 EP 的 selection-change 会把 selectedKeys 收敛成本次实际勾中的集合）。
 */
function restoreRowSelection(keys: Array<string | number>) {
  const ref = tableRef.value;
  if (!ref) return;
  const want = new Set(keys.map(String));
  for (const row of table.displayItems) {
    if (want.has(rowId(row))) ref.toggleRowSelection(row, true);
  }
}

/** 清空必须同时清 EP 勾选态，只清 selectedKeys 会留下「看着勾着、实际没选」 */
function onClearSelection() {
  tableRef.value?.clearSelection();
  table.clearSelection();
}

/** B11 按筛选全选后，把当前页行补勾上（别页行只在 selectedKeys/快照里） */
async function onSelectAllFiltered() {
  await table.selectAllFiltered();
  restoreRowSelection(table.selectedKeys);
}

const auth = useAuthStore();

function toPermArray(perm: string | string[]): string[] {
  return Array.isArray(perm) ? perm : [perm];
}

function hasAnyPerm(perm?: string | string[]): boolean {
  if (!perm) return true;
  return toPermArray(perm).some((code) => auth.hasPerm(code));
}

/** 行操作：先做权限过滤（无权限整项隐藏），其余交给 TableActions 呈现 */
function visibleActions(row: any): TableAction[] {
  const list: TableAction[] = props.actions
    ? props.actions(row).filter((a) => a && a.key && hasAnyPerm(a.perm))
    : [];
  if (canDataManage.value && props.manageTable) {
    // 只留删除：编辑/新增已按 2026-09-23 决策撤掉（见模板顶部说明）
    // 删除可能被下游外键挡住（会话 / 订单 / 主数据等）⇒ 后端不开放删除时，干脆不渲染该入口
    if (canDataDelete.value) {
      list.push({
        key: 'data-delete',
        label: '删除数据',
        icon: Delete,
        type: 'danger',
        overflow: true
      });
    }
  }
  return list;
}

// —— 通用数据管理（ops:data:manage）——
const canDataManage = computed(() => auth.hasPerm('ops:data:manage'));

/**
 * 删除能力：由后端按 pg_constraint 推导（删除可能被下游外键挡住 ⇒ 不开放删除），
 * 前端不硬编码受保护表清单（手写清单必漂）。拉取失败按「不可删除」保守处理 ——
 * 宁可少给一个入口，也不给一个注定失败的入口。
 */
let deleteCapsPromise: Promise<Record<string, boolean>> | null = null;
function loadDeleteCaps(): Promise<Record<string, boolean>> {
  if (!deleteCapsPromise) {
    deleteCapsPromise = api
      .request<Record<string, boolean>>(AdminEndpoints.dataCapabilities, 'GET')
      .catch(() => ({}) as Record<string, boolean>);
  }
  return deleteCapsPromise;
}
const canDataDelete = ref(false);
watch(
  [() => props.manageTable, canDataManage],
  async ([tbl, manage]) => {
    if (!tbl || !manage) {
      canDataDelete.value = false;
      return;
    }
    const caps = await loadDeleteCaps();
    canDataDelete.value = caps[tbl] === true;
  },
  { immediate: true }
);
/**
 * 行主键取值。useCrudTable 的 rowKey 是**函数**（rowKey: row => row.id），
 * 直接写成 `row[table.rowKey || props.rowKey]` 会把函数当属性名 —— 取到 undefined，
 * 于是删除/编辑都请求到 `/ops/admin/data/<表>/`（没有 id），后端只能回 404「资源不存在」。
 * 这里按「函数 → 字段名 → id」依次取值，取不到就返回空串（调用方 fail-closed）。
 */
function rowId(row: any): string {
  // 审计批次4 复核：此处保持「table.rowKey（函数）优先」——props.rowKey 是字符串字段名、
  // 函数形态只在 useCrudTable 的 table 上（模板 :row-key 传给 el-table 的正是字符串）。
  // 两处顺序不同是类型语义使然，非缺陷。
  const key = table.rowKey ?? props.rowKey;
  if (typeof key === 'function') return String(key(row) ?? '');
  if (typeof key === 'string' && key) return String(row?.[key] ?? '');
  return String(row?.id ?? '');
}

/** 数据删除在途守卫：批量删除是逐行串行请求，期间按钮/行操作仍可点会重复发 DELETE。 */
const deletingData = ref(false);

async function dataDelete(row: any) {
  if (deletingData.value) return;
  const id = rowId(row);
  if (!id) {
    ElMessage.error('无法确定该行主键，已取消删除');
    return;
  }
  const confirmed = await confirmDanger({
    action: '删除数据',
    target: `${props.manageTable}.${id}`,
    consequence: '其可级联的下游数据会一并删除。'
  });
  if (!confirmed || deletingData.value) return;
  deletingData.value = true;
  try {
    await api.request(AdminEndpoints.dataDelete(props.manageTable, id), 'DELETE');
    ElMessage.success('已删除');
    await table.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '删除失败，请重试'));
  } finally {
    deletingData.value = false;
  }
}

async function dataBatchDelete() {
  if (deletingData.value) return;
  const rows = table.pickSelected(table.displayItems);
  if (!rows.length) return;
  const confirmed = await confirmDanger({
    action: '批量删除',
    target: `选中的 ${rows.length} 行（${props.manageTable}）`,
    consequence: '其可级联的下游数据会一并删除。'
  });
  if (!confirmed || deletingData.value) return;
  deletingData.value = true;
  let ok = 0;
  let noKey = 0;
  const failures: string[] = [];
  try {
    for (const row of rows) {
      const id = rowId(row);
      if (!id) {
        noKey++;
        continue;
      }
      try {
        await api.request(AdminEndpoints.dataDelete(props.manageTable, id), 'DELETE');
        ok++;
      } catch (e) {
        // 不静默吞错：留下首条失败原因，避免「已删除 N 行」掩盖真实失败
        if (failures.length === 0) failures.push(errorMessage(e, '删除失败'));
      }
    }
  } finally {
    deletingData.value = false;
  }
  const failed = rows.length - ok - noKey;
  const tail = [
    failed ? `失败 ${failed} 行${failures.length ? `（${failures[0]}）` : ''}` : '',
    noKey ? `无主键 ${noKey} 行` : ''
  ]
    .filter(Boolean)
    .join('，');
  const summary = `已删除 ${ok} 行${tail ? `，${tail}` : ''}`;
  if (failed || noKey) {
    ElMessage.warning(summary);
  } else {
    ElMessage.success(summary);
  }
  await table.load();
}

const sortFieldLabel = computed(() => {
  if (props.sortFieldLabel) return props.sortFieldLabel;
  // 页面漏传 sortFieldLabel 时，从列声明反查中文列名（key=prop 或重复列 prop#n）；
  // 反查不到或列声明本身也没写 label（label===prop）时回退通用词——
  // 🔴 绝不回退到原始 sortProp：那是「按billId」类变量名泄漏的起因（2026-12-02 单点修复）
  const hit = allCols.value.find(
    (c) => c.key === table.sortProp || c.key.startsWith(`${table.sortProp}#`)
  );
  const label = hit?.label;
  return label && label !== table.sortProp ? label : '编号';
});
const showMetaBar = computed(
  () =>
    Boolean(table.sortProp) ||
    props.selectable ||
    props.showRefresh ||
    Boolean(csvCtl) ||
    // 有可配置列时也出工具行：列设置不能只存在于「恰好有刷新按钮」的页面（原为二者解耦）
    configurableCols.value.length >= 2
);
const hasActions = computed(() => typeof props.actions === 'function');

/* ============================================================================
 * 列设置（显示 / 隐藏，按路由持久化）
 * ============================================================================
 * 业务列由页面用默认插槽传入。这里不改各页 910 处列声明，而是在渲染前对插槽
 * vnode 做一次过滤：保留原 vnode 的全部属性（prop / min-width / 自定义 #default
 * 插槽……），只丢掉被隐藏的那些 ⇒ 一处改动，全站 71 个表格页同时获得该能力。
 *
 * 🔴 陷阱一：必须给每个列 vnode 显式 `key`。
 *   Vue 对无 key 的子节点按**下标**做 diff ⇒ 隐藏中间一列时，后面的列会被
 *   「就地复用」（组件实例没换、props 换人），而 el-table-column 的 columnId
 *   只在 setup 里算一次 ⇒ 列身份错乱。加 key 后 Vue 才会真正卸载被隐藏的那列。
 *
 * 🔴 陷阱二：过滤结果必须是**扁平的 vnode 数组**，不能包一层 DOM 元素。
 *   el-table 把默认插槽渲染进 `.hidden-columns`（table.vue render:223），
 *   el-table-column 用 `getColumnElIndex()`（= `indexOf`，**只看直接子节点**）
 *   判断自己该不该 `insertColumn`（table-column/index:86-89）
 *   ⇒ 多包一层 div，所有列都注册失败、整张表变空。
 *   故 renderColumns 是**函数式组件**（返回数组＝Fragment，不产生 DOM 节点）。
 *
 * 持久化按**路由**隔离：不同页面的列集合不同，混存会互相污染。
 * 隐藏键只存声明用的 prop/label/type 组合，页面改列名后旧键自然失效（不报错）。
 */
const slots = useSlots();
const route = useRoute();
const ACTION_COL_KEY = '__action__';
/** 偏好隔离域：同路由多表靠 prefKey 分开，单表沿用路由（旧偏好不丢） */
const prefScope = () => (props.prefKey ? `${route.path}#${props.prefKey}` : route.path);

/**
 * 自动刷新开关的持久化键：按**路由**隔离，各列表页各自记住自己的开关与间隔。
 * tick 优先走 `silentRefresh()`（不闪 loading、不清勾选），旧控制器没有该方法时退回 refresh。
 */
const autoRefreshStorageKey = computed(() => `admin:auto-refresh:${prefScope()}`);
async function onAutoRefreshTick() {
  await (typeof table.silentRefresh === 'function' ? table.silentRefresh() : table.refresh());
}
/** 界面偏好的名字（键 = `admin.ui.<name>:<routePath>`，读写收口见 utils/ui-prefs） */
const PREF_HIDDEN = 'hiddenCols';
const PREF_ORDER = 'colOrder';
const PREF_PAGE_SIZE = 'pageSize';

type ColEntry = { key: string; label: string; node: VNode };

/** 展平插槽 vnode：剔除注释节点（v-if=false 的列）与空白文本，并展开 Fragment */
function flattenColVNodes(nodes: unknown[], out: VNode[] = []): VNode[] {
  for (const n of nodes) {
    if (!isVNode(n)) continue;
    if (n.type === Comment) continue;
    if (n.type === Text && !String(n.children ?? '').trim()) continue;
    if (n.type === Fragment && Array.isArray(n.children)) {
      flattenColVNodes(n.children as unknown[], out);
      continue;
    }
    out.push(n);
  }
  return out;
}

const hiddenCols = ref<Set<string>>(new Set(readUiPrefList(prefScope(), PREF_HIDDEN)));
/** 用户拖出来的列顺序（键数组）；空数组 = 未自定义，用页面的声明顺序 */
const colOrder = ref<string[]>(readUiPrefList(prefScope(), PREF_ORDER));

// 路由变化（含 keep-alive 复用同一实例）时整套偏好跟着换页 ——
// 否则会把上一页的列显示/顺序套到这一页（两页列集合不同，表现出来就是「列莫名其妙少了」）
watch(
  () => route.path,
  () => {
    hiddenCols.value = new Set(readUiPrefList(prefScope(), PREF_HIDDEN));
    colOrder.value = readUiPrefList(prefScope(), PREF_ORDER);
  }
);

const allCols = computed<ColEntry[]>(() => {
  const raw = flattenColVNodes((slots.default?.() ?? []) as unknown[]);
  const seen = new Map<string, number>();
  return raw.map((node) => {
    const p = (node.props ?? {}) as Record<string, unknown>;
    const base = String(p.prop ?? p.label ?? p.type ?? 'col');
    const n = (seen.get(base) ?? 0) + 1;
    seen.set(base, n);
    const key = n > 1 ? `${base}#${n}` : base;
    return {
      key,
      label: String(p.label ?? p.prop ?? p.type ?? '列'),
      node: cloneVNode(node, { key })
    };
  });
});

/**
 * 把用户保存的顺序套到**当前声明集合**上。
 * - 已记录的键按保存顺序排在前；
 * - **未记录的新列**（页面后来新增了列，或列名改了导致旧键失效）保持声明顺序排在最后 ——
 *   既不打断用户已排好的相对顺序，也不会因为多一列就把整套顺序冲掉。
 * 同 rank 时比声明下标（显式稳定排序，不依赖 Array#sort 的稳定性保证）。
 */
const orderedCols = computed<ColEntry[]>(() => {
  const all = allCols.value;
  if (colOrder.value.length === 0) return all;
  const rankOf = new Map<string, number>();
  colOrder.value.forEach((k, i) => rankOf.set(k, i));
  return all
    .map((col, declIndex) => ({
      col,
      declIndex,
      rank: rankOf.get(col.key) ?? Number.MAX_SAFE_INTEGER
    }))
    .sort((a, b) => a.rank - b.rank || a.declIndex - b.declIndex)
    .map((x) => x.col);
});

/** 弹层列出的可配置列（业务列 + 本组件自渲染的操作列）；只用于计数与「至少留一列」判定 */
const configurableCols = computed(() => {
  const list = orderedCols.value.map(({ key, label }) => ({ key, label }));
  if (hasActions.value) list.push({ key: ACTION_COL_KEY, label: '操作（固定列）' });
  return list;
});

const filteredCols = computed(() =>
  orderedCols.value.filter((c) => !hiddenCols.value.has(c.key)).map((c) => c.node)
);

/** 函数式组件：返回 vnode 数组 ⇒ Fragment，不引入任何 DOM 层级 */
const renderColumns = () => filteredCols.value;

const hiddenCount = computed(
  () => configurableCols.value.filter((c) => hiddenCols.value.has(c.key)).length
);

function persistHiddenCols() {
  writeUiPref(prefScope(), PREF_HIDDEN, [...hiddenCols.value]);
}

function toggleCol(key: string, visible: unknown) {
  const show = visible === true;
  const next = new Set(hiddenCols.value);
  // 至少保留一列：全藏掉后表格只剩空壳，用户会以为页面坏了
  const remain = configurableCols.value.filter((c) =>
    c.key === key ? show : !next.has(c.key)
  ).length;
  if (remain === 0) {
    ElMessage.warning('至少保留一列');
    return;
  }
  if (show) next.delete(key);
  else next.add(key);
  hiddenCols.value = next;
  persistHiddenCols();
}

/** 被用户改过（隐藏过列 或 调过顺序）⇒ 决定「重置」是否可点 */
const isColsCustomized = computed(() => hiddenCount.value > 0 || colOrder.value.length > 0);

function resetCols() {
  hiddenCols.value = new Set();
  colOrder.value = [];
  persistHiddenCols();
  writeUiPref(prefScope(), PREF_ORDER, []);
}

/* ── 列顺序拖拽 ─────────────────────────────────────────────────────────────
 * 为什么不引拖拽库：本仓 admin 依赖表里没有拖拽/排序库，为「十来个复选框排序」引一个库
 * 不划算（还会进产物预算）。自己写这几十行足够，且行为完全可控。
 *
 * 交互模型＝「插入位 + 落点线」，**不是**边拖边换位：
 *  · 后者要按指针坐标实时反推行号，列表一滚就漂；且行在指针下互换会自激振荡
 *    （换位后指针又落到原来那行上，来回跳）；
 *  · 这里拖动期间列表**不动**，落点由每行的实际矩形（getBoundingClientRect，已含滚动位移）
 *    判定 ⇒ 与列表滚动位置、行高都无关；松手才落地，一次成型。
 * 落点线用 inset box-shadow 画而不用 border：不改行高 ⇒ 拖动全程零布局抖动。
 *
 * 目标行必须按**本组件**的弹层取（el-popover 默认 teleport 到 body，且 persistent 默认 true
 * ⇒ 同页若有第二个 CrudTable，它的弹层内容打开过一次后仍留在 DOM 里，
 * 用 document.querySelectorAll 会把两套列表混在一起、算出行号错误）。
 */
const colsListRef = ref<HTMLElement>();
const dragKey = ref('');
/** 插入位 0..n（n = 业务列数，表示排到最后） */
const dropIndex = ref(-1);

/** 列表的滚动容器（el-scrollbar 的内层 wrap）—— 自动滚动要滚它，不是滚内容 div */
function dragScrollEl(): HTMLElement | null {
  return colsListRef.value?.closest('.el-scrollbar__wrap') as HTMLElement | null;
}

/** 指针 y → 插入位。行矩形（getBoundingClientRect）已含滚动位移 ⇒ 与滚到哪儿无关。 */
function updateDropIndex(y: number) {
  const rows = colsListRef.value?.querySelectorAll<HTMLElement>('.crud-cols__item[data-col-key]');
  if (!rows?.length) return;
  let idx = rows.length;
  for (let i = 0; i < rows.length; i += 1) {
    const rect = rows[i]!.getBoundingClientRect();
    if (y < rect.top + rect.height / 2) {
      idx = i;
      break;
    }
  }
  dropIndex.value = idx;
}

/*
 * 拖拽期「贴边自动滚动」。
 *
 * 🔴 必须有：本仓最长 19 列 ⇒ 列表 570px，而弹层可视高只有 264px。
 *    「把最后一列拖到最前」这类操作，在指针拖拽下**不会**自动滚（原生边缘滚动是 HTML5 DnD 的特性，
 *    而这里用的是 pointer 事件）⇒ 不自己驱动就只能拖到可视区内，长表等于不能排序。
 * 做法：指针停在可视区上下 24px 内 ⇒ 每帧滚 8px，并用**上一帧的指针 y** 重算插入位
 *      （指针不动时不会再收到 pointermove，插入位必须跟着滚动自己走）。
 */
let dragRaf = 0;
let dragAutoDir = 0;
let dragLastY = 0;
let dragHandleEl: HTMLElement | null = null;

function autoScrollTick() {
  dragRaf = 0;
  const wrap = dragScrollEl();
  if (!dragKey.value || !wrap || dragAutoDir === 0) return;
  const before = wrap.scrollTop;
  wrap.scrollTop = before + dragAutoDir * 8;
  // 已经滚到头（scrollTop 不再变）⇒ 自行收摊，别留一个 60fps 空转 rAF
  if (wrap.scrollTop === before) {
    dragAutoDir = 0;
    return;
  }
  updateDropIndex(dragLastY);
  dragRaf = requestAnimationFrame(autoScrollTick);
}

function syncAutoScroll(y: number) {
  dragLastY = y;
  const wrap = dragScrollEl();
  if (!wrap) return;
  const rect = wrap.getBoundingClientRect();
  const EDGE = 24;
  const dir = y < rect.top + EDGE ? -1 : y > rect.bottom - EDGE ? 1 : 0;
  const atTop = wrap.scrollTop <= 0;
  const atBottom = wrap.scrollTop + wrap.clientHeight >= wrap.scrollHeight - 1;
  dragAutoDir = (dir === -1 && atTop) || (dir === 1 && atBottom) ? 0 : dir;
  if (dragAutoDir !== 0 && !dragRaf) dragRaf = requestAnimationFrame(autoScrollTick);
}

function stopAutoScroll() {
  if (dragRaf) cancelAnimationFrame(dragRaf);
  dragRaf = 0;
  dragAutoDir = 0;
}

function detachDragListeners() {
  window.removeEventListener('pointermove', onColDragMove);
  window.removeEventListener('pointerup', onColDragEnd);
  window.removeEventListener('pointercancel', onColDragEnd);
  stopAutoScroll();
}

function onColDragStart(e: Event, key: string) {
  if (orderedCols.value.length < 2) return;
  e.preventDefault(); // 顺带阻止拖动过程中选中文本
  // preventDefault 同时挡掉了 pointerdown 的默认聚焦 ⇒ 拖完后焦点域丢在弹层外，
  // EP 弹层的 Esc 关闭收不到 keydown（实测：拖一下手柄后 Esc 失效，只能点外部关闭）。
  // 记住手柄，onColDragEnd 里把焦点还回去；tabindex="-1" 使其可编程聚焦但不进 Tab 序列。
  dragHandleEl = e.currentTarget instanceof HTMLElement ? e.currentTarget : null;
  dragKey.value = key;
  dragLastY = e instanceof MouseEvent ? e.clientY : 0;
  dropIndex.value = orderedCols.value.findIndex((c) => c.key === key);
  window.addEventListener('pointermove', onColDragMove, { passive: true });
  window.addEventListener('pointerup', onColDragEnd);
  window.addEventListener('pointercancel', onColDragEnd);
}

function onColDragMove(e: PointerEvent) {
  if (!dragKey.value) return;
  updateDropIndex(e.clientY);
  syncAutoScroll(e.clientY);
}

function onColDragEnd() {
  detachDragListeners();
  // 先还焦点再改状态：后面任何分支 return 都不能跳过它（否则 Esc 又失效）
  dragHandleEl?.focus();
  dragHandleEl = null;
  const key = dragKey.value;
  const to = dropIndex.value;
  dragKey.value = '';
  dropIndex.value = -1;
  if (!key || to < 0) return;
  const keys = orderedCols.value.map((c) => c.key);
  const from = keys.indexOf(key);
  if (from < 0) return;
  const next = keys.filter((k) => k !== key);
  // to 是「移除前」的插入位 ⇒ 往后拖（to > from）时左移一位
  next.splice(to > from ? to - 1 : to, 0, key);
  // 只是点了一下手柄、顺序没变：不写偏好，避免把「没改过」误记成「已自定义」（重置按钮会因此常亮）
  if (next.join('\u0000') === keys.join('\u0000')) return;
  colOrder.value = next;
  writeUiPref(prefScope(), PREF_ORDER, next);
}

/* ── 每页条数按路由记忆（与列设置共用同一套「按路由隔离的界面偏好」）───────────
 * 为什么在这里读、而不放进 useCrudTable：那个 composable 有单测在**无组件上下文**下直接调用它
 * （useCrudTable.test.ts 不 mount，并断言默认 size=20），在里面调 useRoute() 取不到路由。
 *
 * 时序：本组件 setup 早于页面的 onMounted / onActivated（全仓列表页的首查都在这两个钩子里，
 * 没有任何页面在 setup 体内直接 load）⇒ 此处改写 table.size 时**首查尚未发出**，
 * 不会出现「先按默认 20 查一次、再按记忆重查一次」的双请求。
 *
 * 只接受 ADMIN_LIST_PAGE_SIZES 里的值：脏数据（手改 / 旧版遗留）时回落页面默认值，
 * 顺便保证下拉候选与当前值一致（否则 EP 会显示一个不在候选里的条数）。
 */
const rememberedSize = Number(readUiPref<unknown>(prefScope(), PREF_PAGE_SIZE, 0));
// 页面显式 pageSize（如审计/字典 50）是产品口径，不被路由记忆值覆盖；
// 此前记忆值无条件盖掉显式值，同页多表还会互相改条数。
if (!table.sizeExplicit && (ADMIN_LIST_PAGE_SIZES as readonly number[]).includes(rememberedSize)) {
  table.size = rememberedSize;
}

/** 改每页条数：先记偏好，钳制与重查仍交给控制器（不在组件里重复实现） */
function onSizeChangeRemember(next: number) {
  if (!table.sizeExplicit) writeUiPref(prefScope(), PREF_PAGE_SIZE, next);
  void table.onSizeChange();
}

// 列显示/隐藏会改变列宽总和 ⇒ 可横滚性与「是否已到最右」都会变，须重算吸附列过渡带
watch(filteredCols, () => requestAnimationFrame(syncFixShadow));

function onDataAction(key: string, row: any) {
  if (key === 'data-delete') void dataDelete(row);
  else emit('action', { key, row });
}

// —— 表格内滚：给 el-table 设可用最大高度，页面（el-main）不再滚动，
//    工具行/分页行天然常驻可见，不再依赖 position: sticky（超宽表格页与壳横滚互斥的问题就此消除）
//
// ⚠ 只减分页行是不够的：吸附工具行（.crud-table__meta）也是同层占位元素，
//   分页行又是 sticky bottom:0 —— 少扣一点，它就会吸到表体上面盖住最后几行
//   （实测少扣工具行 39+8px ⇒ 表体与分页行重叠 58px）。故把同层非表体元素全扣掉，
//   再扣主滚动区自身的 padding-bottom（否则仍差 12px 重叠）。
//
// ⚠ 也不能只扣「上方 + 同层」：**表格之后**同在主区里的内容一样占位。漏掉它，填充高度
//   会把主区撑出可滚动范围，主区一可滚，吸附元素就又会盖住表体（实测 /sessions 残留 16.4px、
//   /vision-mappings 表后还有一整张卡片 ⇒ 主区高出 289px）。
//
// ⚠ 更不能「算出来多少就至少给 240」：主区放不下时抬高到 240 等于**保证**溢出。
//   实测 /system-configs 的 avail=102.2 被抬到 240 ⇒ 多出 137.4px，而实测被吸底分页行盖住的
//   正是 137px；/dashboard avail=52.7 ⇒ 多出 186.8px，实测盖住 186.8px —— 逐位吻合。
//   故主区放不下时**退回文档流（flow 模式）**：不设 max-height、且取消吸附
//   （见 .crud-table:not(.crud-table--fill) 的样式），表体与工具行/分页行都在流里，互不覆盖。
/**
 * 表格纵向滚动归谁 —— 两种模式都是完整实现，切换只改这一处。
 *
 * · 'page'（**当前产品决策**，2026-09-23）：不设 max-height、取消吸附 ⇒
 *   表格按内容展开，整页一起滚动，表头随页面滚走、分页排在表格之后。
 *   产品原话：「他的表头不固定，而且可以整页都可以动」—— 要的就是这个观感，
 *   并且参照「数据一致性」页（那页因主区放不下，一直是这个模式）。
 *   有意接受的代价：滚到下面看不见列名，也看不见排序/刷新按钮；翻页要滚到页面底部。
 * · 'table'：表格内滚 + 工具行/分页行吸附（方案 B，同日早些时候落地）。
 *   一屏内永远有列名与分页，但数据区被锁在主区剩余高度里
 *   （实测 1440×900 只有 402px ⇒ 可见 7 行，这正是「显示区域太小」的来源）。
 *
 * 🔴 calcMaxHeight 的整套算法（连同 MIN_FILL_HEIGHT）**只在 'table' 模式有意义**：
 *    它是为「吸附行不盖表体」逐像素实测出来的。'page' 模式下不要再设 max-height，
 *    否则立刻退回「小窗口内滚」，与产品要求相反。
 */
const VSCROLL_OWNER: 'page' | 'table' = 'page';
const MIN_FILL_HEIGHT = 240;
const rootRef = ref<HTMLElement>();
const tableMaxHeight = ref<number>();
/** 填充模式：表格吃满主区剩余高度并启用吸附行；false = 文档流模式（'page' 恒为此态） */
const fillMode = ref(false);
function calcMaxHeight() {
  // 'page' 模式：整页滚，表格按内容展开 —— 不设 max-height 即天然走这里
  if (VSCROLL_OWNER === 'page') {
    fillMode.value = false;
    tableMaxHeight.value = undefined;
    return;
  }
  const rootEl = rootRef.value;
  const main = rootEl?.closest('.layout-main-scroll') as HTMLElement | null;
  if (!rootEl || !main) return;
  const px = (v: string) => Number.parseFloat(v) || 0;
  // 主区已下滚时 getBoundingClientRect 的差会少算 scrollTop，补回来才是真实偏移
  const top =
    rootEl.getBoundingClientRect().top - main.getBoundingClientRect().top + main.scrollTop;
  let used = 0;
  for (const el of Array.from(rootEl.children) as HTMLElement[]) {
    // 表体自己不算占位；其余（页面工具栏 / 吸附工具行 / 分页行）都要扣
    if (el.classList.contains('crud-table__table')) continue;
    const cs = getComputedStyle(el);
    // 弹层（el-dialog 的 .el-overlay 也渲染在本容器内）是 fixed 全屏遮罩，不是占位元素：
    // 若在弹窗打开时重算，整屏高度会被当成占位 ⇒ 表格被压到最小值
    if (cs.position === 'fixed' || cs.position === 'absolute') continue;
    if (el.getBoundingClientRect().height === 0) continue;
    used +=
      el.getBoundingClientRect().height +
      (Number.parseFloat(cs.marginTop) || 0) +
      (Number.parseFloat(cs.marginBottom) || 0);
  }
  const padBottom = px(getComputedStyle(main).paddingBottom);
  // 「表格之后同在主区里的内容」必须沿 DOM 逐层累加，且一层都不能漏：
  //  · 根自身的下外边距（它的 border box 之后还有一段属于它）
  //  · 父容器的下内边距 / 下边框（排在最后一个子元素之后，同样占位）
  //  · 每层里根之后的流式兄弟（高度 + 上下外边距）
  // 🔴 不能用 main.scrollHeight − 组件底 来求 —— scrollHeight 会被**下限钳到 clientHeight**，
  //   内容不满一屏时会凭空多出一段「剩余空白」，代数化简后 avail 恒等于「当前表体高度」，
  //   于是填充高度自我循环：本来放得下的页面（实测 /fund-bills、/notifications）被误判成放不下。
  // 实测漏掉「父层下内边距/边框」这一项，/sessions 会在填充模式下仍残留 16px 纵滚
  //   （主区内容 10+785.6+24 = 819.6 > 804，而根自己的 margin 与后续兄弟都是 0）。
  let spaceAfter = 0;
  let node: HTMLElement | null = rootEl;
  while (node && node !== main) {
    spaceAfter += px(getComputedStyle(node).marginBottom);
    const parentEl: HTMLElement | null = node.parentElement;
    if (parentEl && parentEl !== main) {
      const pcs = getComputedStyle(parentEl);
      spaceAfter += px(pcs.paddingBottom) + px(pcs.borderBottomWidth);
    }
    let sib: HTMLElement | null = node.nextElementSibling as HTMLElement | null;
    while (sib) {
      const cs = getComputedStyle(sib);
      if (cs.position === 'fixed' || cs.position === 'absolute') {
        sib = sib.nextElementSibling as HTMLElement | null;
        continue;
      }
      const h = sib.getBoundingClientRect().height;
      if (h > 0) spaceAfter += h + px(cs.marginTop) + px(cs.marginBottom);
      sib = sib.nextElementSibling as HTMLElement | null;
    }
    node = parentEl;
  }
  const avail = main.clientHeight - Math.max(top, 0) - used - spaceAfter - padBottom;
  if (avail >= MIN_FILL_HEIGHT) {
    fillMode.value = true;
    tableMaxHeight.value = Math.round(avail);
  } else {
    fillMode.value = false;
    tableMaxHeight.value = undefined;
  }
}

function setSortDir(dir: 'asc' | 'desc') {
  if (table.sortDir !== dir) table.toggleSortDir();
}

// —— 内置 CSV 导出/导入（选中优先：勾选了就只导选中）——
const csvCtl = props.csv
  ? useListCsv({
      filePrefix: props.csv.filePrefix,
      headers: props.csv.headers,
      toRows: () => props.csv!.toRows(table.pickSelected(table.displayItems)),
      onImportRows: props.csv.onImportRows,
      // 内置导出只能拿到当前页数据；把服务端总量喂进去，让用户知道被截断了（P2-3/P2-4）
      scope: () => ({ total: Number(table.total) || 0, selected: Boolean(table.hasSelection) })
    })
  : null;

// 空列表不展示导出（点了只会弹「暂无数据可导出」的死按钮）；跨页勾选仍可导出选中项。
// 导入不随空列表隐藏——空表正是首次导入的场景。
const canExport = computed(
  () =>
    Boolean(csvCtl) &&
    hasAnyPerm(props.csv?.exportPerm) &&
    (table.displayItems.length > 0 || table.hasSelection)
);
const canImport = computed(
  () => Boolean(csvCtl && props.csv?.onImportRows) && hasAnyPerm(props.csv?.importPerm)
);

function bindCsvInput(el: Element | ComponentPublicInstance | null) {
  if (csvCtl) csvCtl.importInput.value = (el as HTMLInputElement) ?? null;
}
</script>

<style scoped>
.crud-table {
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.crud-table__toolbar {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: 10px;
}
/* 吸附工具行：页面滚动时钉在主滚动区顶部，排序/导出/刷新始终可见 */
.crud-table__meta {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  background: var(--layout-card, var(--el-bg-color, #fff));
  /* 纵向内边距收到最小：这一行与分页行都是「表格的自己人」，
     它们的上下空白同样从数据区高度里扣（见 calcMaxHeight 的 used 累加）。 */
  padding: 3px 0 5px;
  margin-bottom: 5px;
  border-bottom: 1px solid var(--layout-border, var(--el-border-color-light));
}
.crud-table__meta-left {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.crud-table__meta-right {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-left: auto;
  flex-wrap: wrap;
}
.crud-table__meta-label {
  color: var(--layout-muted, var(--el-text-color-secondary));
  font-size: var(--admin-font-size-table, 13px);
}
.crud-table__selection-hint {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: 2px 10px;
  border-radius: var(--radius-tag, 8px);
  background: color-mix(in srgb, var(--app-primary, #0f766e) 10%, transparent);
  color: var(--app-primary, #0f766e);
  font-size: var(--admin-font-size-table, 13px);
}
/* 吸附分页行：长表格滚动时钉在主滚动区底部 */
.crud-table__pager {
  position: sticky;
  bottom: 0;
  z-index: 20;
  background: var(--layout-card, var(--el-bg-color, #fff));
  /* 上内边距收到 0：它与内层 .page-pager 的 margin-top 叠起来会把分页整体推低，
     真机量出来就是「表体底边→分页内容」23px 纯白，看着像表格底下多一行空行
     （用户报「他们之间有空行」，取证见 .tmp/probe/wh-blank.log） */
  padding: 0 0 2px;
  border-top: 1px solid var(--layout-border, var(--el-border-color-light));
}
/*
 * 文档流模式（主区放不下整张表，见脚本里的 MIN_FILL_HEIGHT）：
 * 取消吸附。吸附元素是「悬浮」在内容之上的，一旦页面还得纵滚，
 * 吸底分页行就会横压在表体上 —— 那正是这套样式的原始缺陷。
 * 退回流式后表体与工具行/分页行互不覆盖，只是要跟着页面滚。
 */
.crud-table:not(.crud-table--fill) .crud-table__meta,
.crud-table:not(.crud-table--fill) .crud-table__pager {
  position: static;
}
.crud-table__csv-input {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

/*
 * 紧凑空态 —— 替代 el-empty 的大插图（实测占 278–318px，且整块没有出口动作）。
 * 高度改为内容驱动，表格区不再被撑成一大片空白；页面可用 #empty-extra 补「新建/上传」出口。
 */
.crud-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 22px var(--space-4) 26px;
  color: var(--layout-muted, var(--el-text-color-secondary));
}
.crud-empty__icon {
  font-size: 26px;
  color: var(--el-text-color-placeholder);
}
.crud-empty__text {
  margin: 0;
  font-size: var(--admin-font-size-table, 13px);
}
.crud-empty__extra {
  margin-top: var(--space-1);
}
.crud-stale {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: var(--space-1) 0;
  padding: 6px var(--space-3);
  border-radius: 6px;
  background: var(--el-color-warning-light-9, #fdf6ec);
  color: var(--el-color-warning-dark-2, #b88230);
  font-size: var(--admin-font-size-table, 13px);
}
/*
 * EP 的 .el-table__empty-text 自带 `width: 50%; line-height: 60px`，
 * 会把上面这套紧凑空态重新撑高、并让内容只在半宽内居中 ⇒ 一并放行。
 */
.crud-table :deep(.el-table__empty-text) {
  width: auto;
  line-height: 1.4;
}
</style>
