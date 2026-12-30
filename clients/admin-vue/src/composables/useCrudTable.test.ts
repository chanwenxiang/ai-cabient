import { describe, expect, it, vi, beforeEach } from 'vitest';

vi.mock('element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn(), warning: vi.fn() }
}));

import { ElMessage } from 'element-plus';
import { useCrudTable, type CrudPageParams } from './useCrudTable';

type Row = { id: number; name: string };

function makeRows(ids: number[]): Row[] {
  return ids.map((id) => ({ id, name: `row-${id}` }));
}

describe('useCrudTable', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('加载一页：fetchPage 收到 0 起页码，items/total 落位，hydrated 置位', async () => {
    const fetchPage = vi.fn().mockResolvedValue({ items: makeRows([2, 1]), total: 42 });
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();

    expect(fetchPage).toHaveBeenCalledWith({
      page: 0,
      size: 20,
      sortProp: undefined,
      sortDir: 'asc'
    });
    expect(crud.items).toHaveLength(2);
    expect(crud.total).toBe(42);
    expect(crud.hydrated).toBe(true);
    expect(crud.loading).toBe(false);
  });

  it('search() 重置回第一页（wire 页码为 0）', async () => {
    const fetchPage = vi.fn().mockResolvedValue([]);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    crud.page = 3;
    await crud.search();

    const params = fetchPage.mock.calls[fetchPage.mock.calls.length - 1]![0] as CrudPageParams;
    expect(crud.page).toBe(1);
    expect(params.page).toBe(0);
  });

  it('local 排序：displayItems 按主键升/降序重排，翻页数据不变', async () => {
    const fetchPage = vi.fn().mockResolvedValue(makeRows([3, 1, 2]));
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      sort: { prop: 'id', mode: 'local' },
      autoLoad: false
    });

    await crud.load();
    expect(crud.displayItems.map((r) => r.id)).toEqual([1, 2, 3]);

    crud.toggleSortDir();
    expect(crud.sortDir).toBe('desc');
    expect(crud.displayItems.map((r) => r.id)).toEqual([3, 2, 1]);
    expect(fetchPage).toHaveBeenCalledTimes(1); // local 模式不重查
  });

  it('local 排序 defaultDir=desc：最新一条排最前（异常中心 2026-10-21 反馈「没按时间排」）', async () => {
    // 真机单号形态：BizIds = 13 位毫秒 + 9 位随机，定长纯数字 ⇒ 编号降序即时间降序
    type ExRow = { exceptionId: string };
    const OLDER = '1792576399120886364007';
    const MIDDLE = '1792577459658639504457';
    const NEWEST = '1792577482545710798672';
    const fetchPage = vi
      .fn()
      .mockResolvedValue([OLDER, NEWEST, MIDDLE].map((exceptionId) => ({ exceptionId })));
    const crud = useCrudTable<ExRow>({
      rowKey: (r) => r.exceptionId,
      fetchPage,
      sort: { prop: 'exceptionId', mode: 'local', defaultDir: 'desc' },
      autoLoad: false
    });

    await crud.load();

    expect(crud.sortDir).toBe('desc');
    expect(crud.displayItems.map((r) => r.exceptionId)).toEqual([NEWEST, MIDDLE, OLDER]);
  });

  it('sort.pinned：置顶行稳定排在最前，升降序只影响其余行相对顺序', async () => {
    type StuckRow = Row & { stuck?: boolean };
    const rows: StuckRow[] = [
      { id: 3, name: 'r3' },
      { id: 1, name: 'r1', stuck: true },
      { id: 5, name: 'r5', stuck: true },
      { id: 2, name: 'r2' }
    ];
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<StuckRow>({
      rowKey: (r) => r.id,
      fetchPage,
      sort: { prop: 'id', mode: 'local', pinned: (r) => Boolean(r.stuck) },
      autoLoad: false
    });

    await crud.load();
    // 升序：置顶组内升序 [1,5]，其余组升序 [2,3]
    expect(crud.displayItems.map((r) => r.id)).toEqual([1, 5, 2, 3]);

    crud.toggleSortDir();
    // 降序：置顶组内降序 [5,1]，其余组降序 [3,2]
    expect(crud.displayItems.map((r) => r.id)).toEqual([5, 1, 3, 2]);
  });

  it('sort.pinned：全部命中（或全部未命中）时不改变排序结果', async () => {
    const fetchPage = vi.fn().mockResolvedValue(makeRows([3, 1, 2]));
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      sort: { prop: 'id', mode: 'local', pinned: () => true },
      autoLoad: false
    });

    await crud.load();
    expect(crud.displayItems.map((r) => r.id)).toEqual([1, 2, 3]);
  });

  it('server 排序：翻转方向后带 sortDir 重查', async () => {
    const fetchPage = vi.fn().mockResolvedValue({ items: makeRows([1]), total: 1 });
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      sort: { prop: 'id', mode: 'server' },
      autoLoad: false
    });

    await crud.load();
    crud.toggleSortDir();

    expect(fetchPage).toHaveBeenCalledTimes(2);
    const params = fetchPage.mock.calls[fetchPage.mock.calls.length - 1]![0] as CrudPageParams;
    expect(params.sortDir).toBe('desc');
    expect(params.sortProp).toBe('id');
  });

  it('多选：onSelectionChange 记录 rowKey，pickSelected 选中优先，clearSelection 清空', async () => {
    const rows = makeRows([1, 2, 3]);
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0], rows[2]]);

    expect(crud.selectedKeys).toEqual([1, 3]);
    expect(crud.hasSelection).toBe(true);
    expect(crud.exportButtonLabel).toBe('导出选中 (2)');
    expect(crud.pickSelected(rows).map((r) => r.id)).toEqual([1, 3]);

    crud.clearSelection();
    expect(crud.selectedKeys).toEqual([]);
    expect(crud.pickSelected(rows)).toHaveLength(3);
  });

  it('加载失败：提示 errorMessage 并置 loadFailed（组件层据此不再拿「暂无数据」骗运营）', async () => {
    const fetchPage = vi.fn().mockRejectedValue(new Error('网络炸了'));
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      autoLoad: false,
      errorMessage: '加载失败'
    });

    await crud.load();

    expect(ElMessage.error).toHaveBeenCalledWith('网络炸了');
    expect(crud.loading).toBe(false);
    expect(crud.hydrated).toBe(true);
    expect(crud.loadFailed).toBe(true);
  });

  it('翻页失败：页码回退到上一次成功落地的页，不留「页码 3 + 第 1 页数据」', async () => {
    const fetchPage = vi
      .fn()
      .mockResolvedValueOnce({ items: makeRows([1, 2]), total: 2 })
      .mockRejectedValueOnce(new Error('超时'));
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.page = 3;
    await crud.load();

    expect(crud.page).toBe(1); // 屏幕上还是第 1 页的两行
    expect(crud.items).toHaveLength(2);
    expect(crud.loadFailed).toBe(true);
  });

  it('失败后重查成功：loadFailed 复位', async () => {
    const fetchPage = vi
      .fn()
      .mockRejectedValueOnce(new Error('超时'))
      .mockResolvedValueOnce({ items: makeRows([1]), total: 1 });
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    expect(crud.loadFailed).toBe(true);
    await crud.load();

    expect(crud.loadFailed).toBe(false);
    expect(crud.items).toHaveLength(1);
  });

  it('静默刷新失败：不置 loadFailed，但置 staleData（旧数据必须有可见过期标记）', async () => {
    const fetchPage = vi
      .fn()
      .mockResolvedValueOnce({ items: makeRows([1]), total: 1 })
      .mockRejectedValueOnce(new Error('后台超时'))
      .mockResolvedValueOnce({ items: makeRows([1, 2]), total: 2 });
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    expect(crud.staleData).toBe(false);
    await crud.silentRefresh();

    expect(crud.loadFailed).toBe(false);
    expect(crud.staleData).toBe(true);
    expect(crud.items).toHaveLength(1); // 仍是上次成功的那页

    await crud.silentRefresh();
    expect(crud.staleData).toBe(false); // 恢复成功即清标记
    expect(crud.items).toHaveLength(2);
  });

  it('onSizeChange：钳制 size 并重置页码', async () => {
    const fetchPage = vi.fn().mockResolvedValue([]);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    crud.size = 999 as unknown as 20;
    crud.page = 5;
    await crud.onSizeChange();

    const params = fetchPage.mock.calls[fetchPage.mock.calls.length - 1]![0] as CrudPageParams;
    expect(crud.page).toBe(1);
    expect(params.size).toBe(50); // ADMIN_LIST_MAX_PAGE_SIZE
  });

  // ---- 自动刷新（CrudTable 的 auto-refresh）走的静默通道 ----
  // 自动刷新是**后台行为**：不能闪 loading、不能清掉运营正在勾的行、失败不能弹提示，
  // 否则「每 30 秒把正在审单的人打断一次」，开关本身就是个坑。

  it('silentRefresh：不置 loading、不清选择、保留当前页', async () => {
    const rows = makeRows([1, 2]);
    // total 须撑得起第 3 页（size=20）：纯数组 total=2 时页码越界收口会钳回第 1 页，
    // 那是 load 的正确行为（见「页码越界」用例），本用例要测的是静默刷新保留当前页。
    const fetchPage = vi.fn().mockResolvedValue({ items: rows, total: 60 });
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0]]);
    crud.page = 3;
    expect(crud.selectedKeys).toEqual([1]);

    await crud.silentRefresh();

    expect(crud.loading).toBe(false); // 全程没有 loading 态（不闪遮罩）
    expect(crud.selectedKeys).toEqual([1]); // 勾选保留
    expect(crud.page).toBe(3); // 当前页保留
    const params = fetchPage.mock.calls[fetchPage.mock.calls.length - 1]![0] as CrudPageParams;
    expect(params.page).toBe(2); // wire 页码 = 前端页 - 1
  });

  it('silentRefresh 失败：不弹提示、不残留 loading', async () => {
    const fetchPage = vi.fn().mockRejectedValue(new Error('后台超时'));
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.silentRefresh();

    expect(ElMessage.error).not.toHaveBeenCalled();
    expect(crud.loading).toBe(false);
  });

  it('refresh（手动按钮）：仍会闪 loading 并清选择 —— 与静默通道刻意区分', async () => {
    const rows = makeRows([1, 2]);
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0]]);
    await crud.refresh();

    expect(crud.selectedKeys).toEqual([]);
  });

  // ---- 勾选复原快照 ----
  // ⚠️ 本层测不出真实勾选是否被冲掉：`<el-table>` 在 `:data` 换新数组实例时会**自己**
  //    store.clearSelection()（与我们的 selectedKeys 无关），这一层根本看不到。
  //    所以这里只固化「快照协议」；端到端「tick 后勾选还在」由
  //    `.tmp/mp-auto/probe-admin-auto-refresh.mjs` 在真实浏览器里判（B7/C2）。
  it('silentRefresh：留下勾选快照，供组件层复原（一次性消费）', async () => {
    const rows = makeRows([1, 2]);
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0], rows[1]]);
    await crud.silentRefresh();

    expect(crud.takeSelectionRestore()).toEqual([1, 2]);
    expect(crud.takeSelectionRestore()).toBeNull(); // 消费一次即失效，避免污染下一次数据变更
  });

  it('普通 load：不留快照（翻页/筛选仍按既有行为清空勾选）', async () => {
    const rows = makeRows([1, 2]);
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0]]);
    await crud.load();

    expect(crud.takeSelectionRestore()).toBeNull();
  });

  it('静默刷新后紧跟一次普通 load：陈旧快照被丢弃（不到下一次翻页才被消费）', async () => {
    const rows = makeRows([1, 2]);
    const fetchPage = vi.fn().mockResolvedValue(rows);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    crud.onSelectionChange([rows[0]]);
    await crud.silentRefresh(); // 留下 [1] 快照（模拟组件层还没消费：如请求后被竞态提前 return）
    await crud.load(); // 非静默路径应顺手丢弃

    expect(crud.takeSelectionRestore()).toBeNull();
  });

  // ---- B11 跨页勾选底座 ----
  it('reserveSelection：翻页保留已选，本页取消不影响别页，pickSelected 返回跨页行', async () => {
    const page1 = makeRows([1, 2]);
    const page2 = makeRows([3, 4]);
    const fetchPage = vi
      .fn()
      .mockResolvedValueOnce({ items: page1, total: 4 })
      .mockResolvedValueOnce({ items: page2, total: 4 })
      .mockResolvedValueOnce({ items: page1, total: 4 });
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      autoLoad: false,
      // 每页 2 条、total=4 才有第 2 页；默认 size=20 时页码越界收口会钳回第 1 页并多耗一次 mock
      pageSize: 2,
      reserveSelection: true
    });

    await crud.load();
    crud.onSelectionChange([page1[0]]);
    crud.page = 2;
    await crud.load();
    expect(crud.selectedKeys).toEqual([1]); // 翻页不清
    crud.onSelectionChange([page2[1]]);
    expect(crud.selectedKeys).toEqual([1, 4]);
    expect(crud.pickSelected(crud.displayItems).map((r) => r.id)).toEqual([1, 4]);

    crud.page = 1;
    await crud.load();
    crud.onSelectionChange([]); // 本页全取消：只去掉 1，保留别页 4
    expect(crud.selectedKeys).toEqual([4]);
  });

  it('reserveSelection：search（筛选变更）清选，refresh 不清', async () => {
    const rows = makeRows([1, 2]);
    const fetchPage = vi.fn().mockResolvedValue({ items: rows, total: 2 });
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      autoLoad: false,
      reserveSelection: true
    });
    await crud.load();
    crud.onSelectionChange([rows[0]]);
    await crud.refresh();
    expect(crud.selectedKeys).toEqual([1]);
    await crud.search();
    expect(crud.selectedKeys).toEqual([]);
  });

  it('selectAllFiltered：按同一筛选逐页拉全并选中；超上限拒绝且不改已选', async () => {
    const all = makeRows(Array.from({ length: 60 }, (_, i) => i + 1));
    const fetchPage = vi.fn(async (params: CrudPageParams) => ({
      items: all.slice(params.page * params.size, params.page * params.size + params.size),
      total: all.length
    }));
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      autoLoad: false,
      reserveSelection: true
    });
    await crud.load();
    const count = await crud.selectAllFiltered();
    expect(count).toBe(60);
    expect(crud.selectedRows).toHaveLength(60);

    const big = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage: vi.fn().mockResolvedValue({ items: makeRows([1]), total: 5000 }),
      autoLoad: false,
      reserveSelection: true
    });
    await big.load();
    expect(await big.selectAllFiltered()).toBe(0);
    expect(ElMessage.warning).toHaveBeenCalled();
  });

  it('假分页收口：fetchPage 返回全量数组时按页切片，翻页不重复整集', async () => {
    const all = makeRows(Array.from({ length: 45 }, (_, i) => i + 1));
    const fetchPage = vi.fn().mockResolvedValue(all);
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    expect(crud.total).toBe(45);
    expect(crud.items.map((r) => r.id)).toEqual(all.slice(0, 20).map((r) => r.id));

    crud.page = 3;
    await crud.load();
    expect(crud.items.map((r) => r.id)).toEqual([41, 42, 43, 44, 45]);
  });

  it('假分页+local 排序：先全量排序再切片，切换方向重查不只倒本页', async () => {
    const all = makeRows(Array.from({ length: 30 }, (_, i) => 30 - i));
    const fetchPage = vi.fn().mockResolvedValue(all);
    const crud = useCrudTable<Row>({
      rowKey: (r) => r.id,
      fetchPage,
      sort: { prop: 'id', mode: 'local' },
      autoLoad: false
    });

    await crud.load();
    expect(crud.displayItems[0]!.id).toBe(1);
    expect(crud.displayItems).toHaveLength(20);

    crud.toggleSortDir();
    // toggleSortDir 内部 void load()，等微任务落地
    await vi.waitFor(() => expect(crud.displayItems[0]!.id).toBe(30));
    expect(fetchPage).toHaveBeenCalledTimes(2);
  });

  it('页码越界：停在空尾页时钳到末页重查一次', async () => {
    const fetchPage = vi.fn(async (params: CrudPageParams) => ({
      items: params.page === 1 ? makeRows([21, 22]) : [],
      total: 22
    }));
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    crud.page = 9;
    await crud.load();
    expect(crud.page).toBe(2);
    expect(crud.items.map((r) => r.id)).toEqual([21, 22]);
    expect(crud.total).toBe(22);
  });

  it('非静默加载失败且有旧数据：置 staleData 留常驻过期标记', async () => {
    const fetchPage = vi
      .fn()
      .mockResolvedValueOnce({ items: makeRows([1]), total: 1 })
      .mockRejectedValueOnce(new Error('网络错误'));
    const crud = useCrudTable<Row>({ rowKey: (r) => r.id, fetchPage, autoLoad: false });

    await crud.load();
    expect(crud.staleData).toBe(false);
    await crud.load();
    expect(crud.loadFailed).toBe(true);
    expect(crud.staleData).toBe(true);
    expect(crud.items.map((r) => r.id)).toEqual([1]);
  });
});
