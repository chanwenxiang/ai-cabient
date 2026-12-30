import { computed, onMounted, reactive, ref, type Ref } from 'vue';
import type { Sort } from 'element-plus';
import { ElMessage } from 'element-plus';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useTableSelection } from '@/composables/useTableSelection';
import { normalizeListPage, type ListPageLike } from '@/utils/normalize-list-page';
import { sortByPrimaryKey, type SortDirection } from '@/utils/sort-by-pk';
import { ADMIN_LIST_PAGE_SIZES, clampAdminPageSize } from '@/utils/admin-list-pager';

/**
 * 列表页统一状态机：分页 / 排序 / 多选 / 竞态防护一次收口。
 * 与 CrudTable.vue 配套使用；行为改动只改这里 + 组件，全站列表页同步生效。
 *
 * - wire 分页约定：后端 page 为 0 起（fetchPage 收到的 page 已是 0 起）；
 * - 排序：mode 'local' 页面内排序（配合 sortByPrimaryKey），'server' 把 sortProp/sortDir 透传给 fetchPage；
 * - 响应约定：{ items, total } 或纯数组（normalizeListPage 兼容）。
 */
export interface CrudPageParams {
  /** 后端页码（0 起，全站约定 page = 前端页 - 1） */
  page: number;
  size: number;
  sortProp?: string;
  sortDir?: SortDirection;
}

export interface CrudSortOptions<T = any> {
  prop: string;
  mode: 'local' | 'server';
  defaultDir?: SortDirection;
  /**
   * 置顶谓词（local 模式生效）：命中的行稳定排在最前，排序方向只影响其余行的相对顺序。
   * 典型用途：滞留会话置顶等「优先级分组 + 主键排序」。
   */
  pinned?: (row: T) => boolean;
}

export interface CrudTableOptions<T> {
  /** 行主键取值（多选 key 与 row-key 共用） */
  rowKey: (row: T) => string | number;
  /** 拉取一页；把页面筛选项合并进这里。返回 PageResult({items,total})/纯数组/可选字段形态均可 */
  fetchPage: (params: CrudPageParams) => Promise<ListPageLike<T>>;
  sort?: CrudSortOptions<T>;
  /** 默认每页条数，默认 20（上限 50，对齐 A-P1-002） */
  pageSize?: number;
  /** 组件挂载后自动加载，默认 true */
  autoLoad?: boolean;
  /** 加载失败提示文案 */
  errorMessage?: string;
  /**
   * B11 跨页保留勾选（默认关 = 既有单页行为，翻页/刷新清选）。
   * 开启后：翻页/改页大小/手动刷新保留已选（含别页行快照），
   * 只有 search()（筛选变更）与 clearSelection() 清空；
   * 工具行出现「全选筛选结果」（selectAllFiltered，上限 SELECT_ALL_MAX）。
   */
  reserveSelection?: boolean;
}

/** 按筛选全选的硬上限：防一次拉几万行卡死页面；超过时提示缩小筛选 */
export const SELECT_ALL_MAX = 1000;

export interface CrudTableController<T> {
  rowKey: (row: T) => string | number;
  items: T[];
  displayItems: T[];
  total: number;
  page: number;
  size: number;
  /** 页面显式传了 pageSize：CrudTable 不得用路由记忆值覆盖（地基口径一致） */
  sizeExplicit?: boolean;
  pageSizes: readonly number[];
  loading: boolean;
  hydrated: boolean;
  /** 最近一次**非静默**加载是否失败：组件层据此区分「真没数据」与「拉取失败」，不再拿空态骗运营 */
  loadFailed: boolean;
  /**
   * 静默刷新失败、屏幕上仍是上次成功数据（可选：手写 controller 的页面可不提供）。
   * 与 loadFailed 分开：静默失败不弹提示、不改空态语义，但必须有可见的过期标记，
   * 否则待办型列表自动刷新连着失败时，运营会把旧数据当最新（同商户柜机页 MA-575 口径）。
   */
  staleData?: boolean;
  selectedKeys: Array<string | number>;
  /** 跨页已选行快照（reserveSelection 时含别页行；单页模式为当前勾选行） */
  selectedRows: T[];
  /** 是否跨页保留勾选（CrudTable 据此开 reserve-selection 与全选按钮） */
  reserveSelection: boolean;
  /** 按当前筛选全选（逐页拉取，上限 SELECT_ALL_MAX）；返回实际选中条数 */
  selectAllFiltered: () => Promise<number>;
  selectingAll: boolean;
  hasSelection: boolean;
  exportButtonLabel: string;
  /** 排序字段（未配置排序时为空） */
  sortProp: string;
  /** 排序方向；CrudTable 工具栏按钮据此渲染升/降序 */
  sortDir: SortDirection;
  /** 翻转升降序；server 模式自动重查，local 模式由 displayItems 自动重排 */
  toggleSortDir: () => void;
  defaultSort?: { prop: string; order: 'ascending' | 'descending' };
  load: (opts?: { resetPage?: boolean; silent?: boolean }) => Promise<void>;
  refresh: () => Promise<void>;
  /**
   * 静默重拉当前页：**不闪 loading、失败不弹提示**，并在数据落地后**复原**刷新前的勾选。
   * 供「自动刷新」这类后台行为使用 —— 用 refresh() 会把运营的勾选和滚动周期性地冲掉。
   *
   * ⚠️ 「复原勾选」不能只靠「不调 clearSelection()」：`<el-table>` 在 `:data` 换成**新数组实例**
   *   时会自己 `store.clearSelection()`（element-plus `table/src/store/index.mjs:36`：未开
   *   reserve-selection 且 data 实例变了 ⇒ clearSelection），把 selectedKeys 一并清空。
   *   所以这里只负责**留下快照**，由 CrudTable 在数据落地后按快照 toggleRowSelection 复原。
   */
  silentRefresh: () => Promise<void>;
  /**
   * 取走一次性「勾选复原快照」（消费后即清空）。
   * 仅 `silentRefresh()` 会留下快照；CrudTable 在 items 变化后调用它决定「复原」还是「照旧清空」。
   */
  takeSelectionRestore: () => Array<string | number> | null;
  search: () => Promise<void>;
  onSizeChange: () => Promise<void>;
  onSortChange: (payload: Sort) => void;
  onSelectionChange: (rows: T[]) => void;
  clearSelection: () => void;
  pickSelected: (all: T[]) => T[];
}

export function useCrudTable<T>(options: CrudTableOptions<T>): CrudTableController<T> {
  const loadSeq = createLoadSeq();
  const loading = ref(false);
  const hydrated = ref(false);
  const loadFailed = ref(false);
  const staleData = ref(false);
  const page = ref(1);
  const size = ref(clampAdminPageSize(options.pageSize ?? 20));
  const items: Ref<T[]> = ref([]);
  const sortDir = ref<SortDirection>(options.sort?.defaultDir ?? 'asc');
  const total = ref(0);

  const reserveSelection = !!options.reserveSelection;
  const selectingAll = ref(false);
  // 筛选代际：search() 递增；全选途中筛选变更则整批作废，防新旧筛选混选
  let filterGeneration = 0;
  const {
    selectedKeys,
    selectedRows,
    onSelectionChange,
    selectRows,
    pickSelected,
    exportButtonLabel,
    clearSelection
  } = useTableSelection<T>(options.rowKey, {
    reserve: reserveSelection,
    getPageRows: () => displayItems.value
  });
  const hasSelection = computed(() => selectedKeys.value.length > 0);

  const displayItems = computed(() => {
    const sort = options.sort;
    if (!sort || sort.mode !== 'local') return items.value;
    const sorted = sortByPrimaryKey(items.value, sort.prop as keyof T, sortDir.value);
    const pinned = sort.pinned;
    if (!pinned) return sorted;
    const top = sorted.filter(pinned);
    // 稳定分组：置顶行保持其排序后的相对顺序，其余行紧随其后
    return top.length && top.length < sorted.length
      ? [...top, ...sorted.filter((r) => !pinned(r))]
      : sorted;
  });

  const defaultSort = computed(() => {
    const sort = options.sort;
    if (!sort) return undefined;
    return {
      prop: sort.prop,
      order: sortDir.value === 'desc' ? ('descending' as const) : ('ascending' as const)
    };
  });

  /** 在途的非静默加载数。loading 的关闭只看它，**不**受过时守卫影响——
   *  否则「保存/切页触发的更新请求把旧请求顶成过时」时，旧请求的 finally
   *  连 loading=false 一起跳过，遮罩永久卡住，整页按钮假死只剩 F5（2026-09-30 用户实测）。 */
  let nonSilentInflight = 0;

  /** 上一次**成功落地**的页码：加载失败时把分页器拉回它，杜绝「页码 3 + 第 2 页数据」的错位显示。 */
  let shownPage = 1;

  /** 上次 fetchPage 是否返回全量数组（假分页收口切片）：local 排序切换时必须重查再切片，
   *  否则只把本页切片倒序，跨页顺序断裂（第 1 页升序前 20 条倒过来冒充降序前 20 条）。 */
  let lastFetchWasFullArray = false;

  async function load(opts?: { resetPage?: boolean; silent?: boolean; clamped?: boolean }) {
    if (opts?.resetPage) page.value = 1;
    const silent = !!opts?.silent;
    // 非静默路径不参与「勾选复原」，顺手丢掉可能残留的旧快照，
    // 否则一次失败的静默刷新会把快照留到下一次翻页时才被消费（复原出早已过期的勾选）。
    if (!silent) selectionRestore = null;
    const seq = loadSeq.begin();
    if (!silent) {
      nonSilentInflight += 1;
      loading.value = true;
      if (reserveSelection) {
        // B11：翻页/刷新保留勾选；留快照供 CrudTable 在 EP 清选后复原当前页勾选态
        selectionRestore = [...selectedKeys.value];
      } else {
        clearSelection();
      }
    }
    try {
      const data = await options.fetchPage({
        page: page.value - 1,
        size: size.value,
        sortProp: options.sort?.prop,
        sortDir: sortDir.value
      });
      if (!loadSeq.isCurrent(seq)) return;
      let norm = normalizeListPage<T>(data);
      // 假分页收口（高危13）：fetchPage 返回纯数组且长于本页 size ⇒ 它是全量集
      // （PlatformFund/DeviceRental/SettlementBillAdjustments/Finance 等无分页接口），
      // 不是一页。此前整集塞进 items、total=全量，翻到第 2 页仍显示全部行，分页器撒谎。
      // 地基统一：先（local 排序时）对全量排序，再按当前页切片，total 报全量。
      lastFetchWasFullArray = Array.isArray(data) && data.length > size.value;
      if (lastFetchWasFullArray && Array.isArray(data)) {
        let full =
          options.sort?.mode === 'local'
            ? sortByPrimaryKey(data, options.sort.prop as keyof T, sortDir.value)
            : data;
        // pinned 必须在切片前对全量生效，否则置顶行在别页时本页看不到、跨页重复
        const pinned = options.sort?.mode === 'local' ? options.sort.pinned : undefined;
        if (pinned) {
          const top = full.filter(pinned);
          if (top.length && top.length < full.length) {
            full = [...top, ...full.filter((r) => !pinned(r))];
          }
        }
        const start = (page.value - 1) * size.value;
        norm = { items: full.slice(start, start + size.value), total: full.length };
      }
      // 页码越界收口：删除末行/筛选收窄后停在空尾页时，钳到末页重查一次，
      // 不让运营对着「共 N 条 + 空表 + 第 9 页」猜。clamped 防 total 口径异常时死循环。
      const maxPage = Math.max(1, Math.ceil(norm.total / size.value));
      if (!opts?.clamped && page.value > maxPage) {
        page.value = maxPage;
        if (norm.total === 0) {
          items.value = [];
          total.value = 0;
          shownPage = 1;
          loadFailed.value = false;
          staleData.value = false;
          return;
        }
        await load({ silent, clamped: true });
        return;
      }
      if (!loadSeq.isCurrent(seq)) return;
      items.value = norm.items;
      total.value = norm.total;
      shownPage = page.value;
      loadFailed.value = false;
      staleData.value = false;
    } catch (e) {
      if (!loadSeq.isCurrent(seq)) return;
      // 静默刷新失败不弹提示：运营没主动点，弹窗只会打断；
      // 但要置 staleData 让组件层挂「显示的是上次数据」标记，不能无声过期。
      if (silent) {
        staleData.value = true;
      } else {
        loadFailed.value = true;
        // 非静默失败但屏幕上仍是旧数据：toast 消失后必须留常驻过期标记，
        // 否则运营把旧行当最新（此前只有 silent 路径置 staleData）。
        if (items.value.length) staleData.value = true;
        // 数据还是上一次成功的那页 ⇒ 页码必须跟着回去，否则分页器在撒谎
        page.value = shownPage;
        ElMessage.error(
          e instanceof Error ? e.message : options.errorMessage || '加载失败，请重试'
        );
      }
    } finally {
      if (!silent) {
        nonSilentInflight = Math.max(0, nonSilentInflight - 1);
        if (nonSilentInflight === 0) loading.value = false;
      }
      if (loadSeq.isCurrent(seq)) hydrated.value = true;
    }
  }

  function onSortChange(payload: Sort) {
    const sort = options.sort;
    if (!sort || !payload.prop || payload.prop !== sort.prop) return;
    // 取消排序时回到默认方向
    sortDir.value = payload.order === 'descending' ? 'desc' : 'asc';
    if (sort.mode === 'server' || lastFetchWasFullArray) void load();
  }

  /** 升/降序切换按钮：server 模式翻转后重查；local 模式 displayItems 自动重排，
   *  但全量数组切片时必须重查（见 lastFetchWasFullArray） */
  function toggleSortDir() {
    sortDir.value = sortDir.value === 'desc' ? 'asc' : 'desc';
    if (options.sort?.mode === 'server' || lastFetchWasFullArray) void load();
  }

  function onSizeChange() {
    size.value = clampAdminPageSize(size.value);
    return load({ resetPage: true });
  }

  /**
   * 一次性「勾选复原快照」：静默刷新出发前拍下 selectedKeys，等数据落地后由 CrudTable 复原。
   * 用**闭包变量**而不是 ref：它不参与渲染，读写都在同一次 items 变化周期内完成。
   */
  let selectionRestore: Array<string | number> | null = null;

  function silentRefresh() {
    selectionRestore = [...selectedKeys.value];
    return load({ silent: true });
  }

  function takeSelectionRestore() {
    const keys = selectionRestore;
    selectionRestore = null;
    return keys;
  }

  /**
   * B11 按筛选全选：用同一 fetchPage（即同一筛选）逐页拉到 total 或上限。
   * 不改当前页码/数据；拉取失败不清空既有勾选。
   */
  async function selectAllFiltered(): Promise<number> {
    if (!reserveSelection || selectingAll.value) return selectedKeys.value.length;
    if (total.value > SELECT_ALL_MAX) {
      ElMessage.warning(
        `筛选结果共 ${total.value} 条，超过全选上限 ${SELECT_ALL_MAX} 条，请缩小筛选后再全选`
      );
      return selectedKeys.value.length;
    }
    selectingAll.value = true;
    const generation = filterGeneration;
    const totalAtStart = total.value;
    try {
      const pageSize = ADMIN_LIST_PAGE_SIZES[ADMIN_LIST_PAGE_SIZES.length - 1];
      const rows: T[] = [];
      for (let pageNo = 0; rows.length < totalAtStart; pageNo += 1) {
        const data = await options.fetchPage({
          page: pageNo,
          size: pageSize,
          sortProp: options.sort?.prop,
          sortDir: sortDir.value
        });
        if (generation !== filterGeneration) {
          ElMessage.warning('筛选已变更，本次全选已取消，请按新筛选重新全选');
          return selectedKeys.value.length;
        }
        const norm = normalizeListPage<T>(data);
        if (!norm.items.length) break;
        // 全量数组接口（见 load 假分页收口）：一次即全集，再翻页只会重复拉同一集
        if (Array.isArray(data) && data.length > pageSize) {
          rows.push(...data);
          break;
        }
        rows.push(...norm.items);
        if (norm.items.length < pageSize) break;
      }
      if (generation !== filterGeneration) {
        ElMessage.warning('筛选已变更，本次全选已取消，请按新筛选重新全选');
        return selectedKeys.value.length;
      }
      selectRows(rows.slice(0, SELECT_ALL_MAX));
      // 当前页勾选态由 CrudTable watch selectedKeys 复原（EP reserve-selection 只认行实例）
      selectionRestore = [...selectedKeys.value];
      return selectedKeys.value.length;
    } catch (e) {
      ElMessage.error(e instanceof Error ? e.message : '全选失败，请重试');
      return selectedKeys.value.length;
    } finally {
      selectingAll.value = false;
    }
  }

  if (options.autoLoad !== false) {
    onMounted(() => {
      void load();
    });
  }

  return reactive({
    rowKey: options.rowKey,
    items,
    displayItems,
    total,
    page,
    size,
    sizeExplicit: options.pageSize != null,
    pageSizes: ADMIN_LIST_PAGE_SIZES,
    loading,
    hydrated,
    loadFailed,
    staleData,
    selectedKeys,
    selectedRows,
    reserveSelection,
    selectAllFiltered,
    selectingAll,
    hasSelection,
    exportButtonLabel,
    sortProp: options.sort?.prop ?? '',
    sortDir,
    toggleSortDir,
    defaultSort,
    load,
    refresh: () => load(),
    silentRefresh,
    takeSelectionRestore,
    // 筛选变更 = 勾选语境失效，跨页模式也必须清（防拿旧筛选的已选做批量）
    search: () => {
      filterGeneration += 1;
      clearSelection();
      return load({ resetPage: true });
    },
    onSizeChange,
    onSortChange,
    onSelectionChange,
    clearSelection,
    pickSelected
  }) as unknown as CrudTableController<T>;
}
