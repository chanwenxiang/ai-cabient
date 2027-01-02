import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  matchTodoKpiCategory,
  merchantSafeTodoText,
  mergeTodoItems,
  sortTodoItems,
  summarizeTodoItems,
  todoBadgeAfterLoad,
  todoBadgeCount,
  todoExceptionsTruncationText,
  todoPartialFailureText,
  todoWorkbenchTruncationText
} from './todo-list';
import type {
  TodoKpiKey,
  TodoListItem,
  TodoSourceAction,
  TodoSourceException,
  TodoSourceExpiry
} from './todo-list';

/**
 * 只替换掉会牵出 uni 网络栈的两个展示函数，合并/去重逻辑全部走真实实现；
 * 用 mock 顺带断言「传进去的是哪个字段」（防参数传错）。
 */
const alertTypeLabelMock = vi.hoisted(() =>
  vi.fn((type: string) => `L:${String(type || '').toUpperCase()}`)
);
const merchantAlertTitleMock = vi.hoisted(() =>
  vi.fn((_type: string, title: string) => `T:${String(title || '')}`)
);

vi.mock('@/utils/merchant-api', () => ({
  alertTypeLabel: alertTypeLabelMock,
  merchantAlertTitle: merchantAlertTitleMock
}));

function exception(over: Partial<TodoSourceException> = {}): TodoSourceException {
  return {
    exceptionId: 'EX-1',
    exceptionType: 'DEVICE_FAULT',
    title: '柜机故障',
    detail: '门锁异常',
    deviceId: 'D1',
    ...over
  };
}

function action(over: Partial<TodoSourceAction> = {}): TodoSourceAction {
  return { type: 'DEVICE_FAULT', title: '工单标题', deviceId: 'D1', ...over };
}

function expiry(over: Partial<TodoSourceExpiry> = {}): TodoSourceExpiry {
  return {
    deviceId: 'D1',
    skuId: 'SKU-1',
    batchNo: 'B1',
    quantity: 2,
    reason: '临期',
    status: 'OPEN',
    ...over
  };
}

beforeEach(() => {
  alertTypeLabelMock.mockClear();
  merchantAlertTitleMock.mockClear();
});

describe('mergeTodoItems · 基础形态', () => {
  it('三源皆空返回空数组', () => {
    expect(mergeTodoItems({})).toEqual([]);
    expect(mergeTodoItems({ exceptions: [], actionItems: [], expiryRows: [] })).toEqual([]);
  });

  it('异常项按 exceptionType / title / detail / deviceId 映射，并把类型原样交给标签函数', () => {
    const items = mergeTodoItems({ exceptions: [exception()] });
    expect(items).toHaveLength(1);
    expect(items[0].type).toBe('DEVICE_FAULT');
    expect(items[0].typeLabel).toBe('L:DEVICE_FAULT');
    expect(items[0].title).toBe('T:柜机故障');
    expect(items[0].deviceId).toBe('D1');
    expect(items[0].exceptionId).toBe('EX-1');
    expect(alertTypeLabelMock).toHaveBeenCalledWith('DEVICE_FAULT');
    expect(merchantAlertTitleMock).toHaveBeenCalledWith('DEVICE_FAULT', '柜机故障');
  });

  it('异常类型缺失时用空串查标签，而不是把 title 当类型', () => {
    mergeTodoItems({ exceptions: [exception({ exceptionType: undefined })] });
    expect(alertTypeLabelMock).toHaveBeenCalledWith('');
  });

  it('工单项带上 ticketId / dueAt / severity', () => {
    const items = mergeTodoItems({
      actionItems: [
        action({ type: 'SALES_LOCKED', ticketId: 'TK-1', dueAt: '2026-09-20', severity: 'HIGH' })
      ]
    });
    expect(items).toHaveLength(1);
    expect(items[0].ticketId).toBe('TK-1');
    expect(items[0].dueAt).toBe('2026-09-20');
    expect(items[0].severity).toBe('HIGH');
  });
});

describe('mergeTodoItems · 临期行与 workbench EXPIRY 汇总的互斥', () => {
  it('没有结构化临期行时，保留 workbench 的 EXPIRY 汇总', () => {
    const items = mergeTodoItems({ actionItems: [action({ type: 'EXPIRY', title: '临期汇总' })] });
    expect(items).toHaveLength(1);
    expect(items[0].type).toBe('EXPIRY');
  });

  it('有结构化临期行时，丢弃 workbench 的 EXPIRY 汇总（避免同一批货重复出现两遍）', () => {
    const items = mergeTodoItems({
      actionItems: [action({ type: 'EXPIRY', title: '临期汇总' })],
      expiryRows: [expiry()]
    });
    expect(items).toHaveLength(1);
    expect(items[0].typeLabel).toBe('L:EXPIRY');
    expect(items[0].title).toContain('SKU-1');
    expect(items[0].title).not.toContain('汇总');
  });

  it('结构化行按 OPEN 过滤；全被过滤时 EXPIRY 汇总重新出现（两处判据必须联动）', () => {
    const items = mergeTodoItems({
      actionItems: [action({ type: 'EXPIRY', title: '临期汇总' })],
      expiryRows: [expiry({ status: 'DONE' })]
    });
    expect(items).toHaveLength(1);
    // 留下的必须是 workbench 那条（标题走 merchantAlertTitle），而不是结构化模板
    expect(items[0].title).toBe('T:临期汇总');
  });

  it('临期行标题带 SKU 与数量，明细按 柜机 · 批次 · 原因 · 待平台安排下架 拼接（缺项自动省略）', () => {
    const items = mergeTodoItems({
      expiryRows: [expiry({ skuId: 'SKU-9', quantity: 3, reason: '', batchNo: 'B7' })]
    });
    expect(items[0].title).toContain('SKU-9');
    expect(items[0].title).toContain('3');
    expect(items[0].detail).toBe('D1 · B7 · 待平台安排下架');
  });

  it('临期行原因码中文化：NEAR_EXPIRY→临期 / EXPIRED→过期 / 表外值原样（不吞成未知）', () => {
    const items = mergeTodoItems({
      expiryRows: [
        expiry({ deviceId: 'D1', reason: 'NEAR_EXPIRY' }),
        expiry({ deviceId: 'D2', reason: 'EXPIRED' }),
        expiry({ deviceId: 'D3', reason: 'NEW_CODE' })
      ]
    });
    expect(items[0].detail).toContain('临期');
    expect(items[1].detail).toContain('过期');
    expect(items[2].detail).toContain('NEW_CODE');
  });
});

describe('mergeTodoItems · 同源屏蔽', () => {
  it('异常已覆盖「类型|柜机」时，屏蔽同组合的工单', () => {
    const items = mergeTodoItems({
      exceptions: [exception({ exceptionType: 'DEVICE_FAULT', deviceId: 'D1' })],
      actionItems: [action({ type: 'DEVICE_FAULT', deviceId: 'D1', title: '重复工单' })]
    });
    expect(items).toHaveLength(1);
    expect(items[0].exceptionId).toBe('EX-1');
  });

  it('只屏蔽同组合：其它柜机、其它类型的工单必须保留', () => {
    const items = mergeTodoItems({
      exceptions: [exception({ exceptionType: 'DEVICE_FAULT', deviceId: 'D1' })],
      actionItems: [
        action({ type: 'DEVICE_FAULT', deviceId: 'D2', title: '别的柜机' }),
        action({ type: 'SALES_LOCKED', deviceId: 'D1', title: '销售锁定' })
      ]
    });
    expect(items).toHaveLength(3);
    expect(items.map((i) => i.title)).toContain('T:别的柜机');
    expect(items.map((i) => i.title)).toContain('T:销售锁定');
  });

  it('柜机号大小写/空白差异视为同一台，屏蔽仍然生效', () => {
    const items = mergeTodoItems({
      exceptions: [exception({ exceptionType: 'DEVICE_FAULT', deviceId: ' d1 ' })],
      actionItems: [action({ type: 'DEVICE_FAULT', deviceId: 'D1', title: '重复工单' })]
    });
    expect(items).toHaveLength(1);
    expect(items[0].exceptionId).toBe('EX-1');
  });

  it('故障/离线/锁定设备上的 DEVICE_OFFLINE 工单被屏蔽（故障优先于离线重复提示）', () => {
    const items = mergeTodoItems({
      exceptions: [exception({ exceptionType: 'DEVICE_FAULT', deviceId: 'D1' })],
      actionItems: [action({ type: 'DEVICE_OFFLINE', deviceId: 'D1', title: '离线提示' })]
    });
    expect(items).toHaveLength(1);
    expect(items[0].type).toBe('DEVICE_FAULT');
  });

  it('设备没有问题异常时，DEVICE_OFFLINE 工单正常保留', () => {
    const items = mergeTodoItems({
      actionItems: [action({ type: 'DEVICE_OFFLINE', deviceId: 'D1', title: '离线提示' })]
    });
    expect(items).toHaveLength(1);
    expect(items[0].type).toBe('DEVICE_OFFLINE');
  });
});

describe('mergeTodoItems · 去重', () => {
  it('同类型+同柜机+同 exceptionId 的重复异常只留一条', () => {
    const items = mergeTodoItems({
      exceptions: [exception(), exception({ title: '另一条标题但同 ID' })]
    });
    expect(items).toHaveLength(1);
  });

  it('同类型+同柜机+同 ticketId 的重复工单只留一条', () => {
    const items = mergeTodoItems({
      actionItems: [action({ ticketId: 'TK-1' }), action({ ticketId: 'TK-1', title: '副本' })]
    });
    expect(items).toHaveLength(1);
  });

  it('既无 ticketId 也无 exceptionId 时按标题区分，标题不同则都保留', () => {
    const items = mergeTodoItems({
      actionItems: [action({ title: '甲' }), action({ title: '乙' })]
    });
    expect(items).toHaveLength(2);
  });
});

function todo(over: Partial<TodoListItem> = {}): TodoListItem {
  return {
    type: 'DISPUTE',
    typeLabel: 'L:DISPUTE',
    title: '待审核争议',
    detail: '模拟/兜底识别结果，非生产精度，需人工审核',
    deviceId: 'D1',
    ...over
  };
}

describe('summarizeTodoItems · 首屏待办聚合', () => {
  it('空输入返回空数组；limit 为 0 时不返回任何项', () => {
    expect(summarizeTodoItems([])).toEqual([]);
    expect(summarizeTodoItems([todo()], 0)).toEqual([]);
  });

  it('单条时原样透传 detail 与 deviceId（单条场景行为零变化）', () => {
    const [row] = summarizeTodoItems([
      todo({ type: 'LOW_STOCK', deviceId: 'D9', detail: 'SKU 当前 2 / 阈值 2' })
    ]);
    expect(row.count).toBe(1);
    expect(row.deviceCount).toBe(1);
    expect(row.detail).toBe('SKU 当前 2 / 阈值 2');
    expect(row.deviceId).toBe('D9');
  });

  it('同类型同柜机的多条合并为一行并报数量（回归：9 张待审核单曾占满首屏三行）', () => {
    const items = Array.from({ length: 9 }, (_, i) =>
      todo({ type: 'DISPUTE', deviceId: 'D1', title: `待审核争议${i}` })
    );
    const rows = summarizeTodoItems(items, 3);
    expect(rows).toHaveLength(1);
    expect(rows[0].count).toBe(9);
    expect(rows[0].deviceCount).toBe(1);
    expect(rows[0].detail).toBe('共 9 件待处理');
    expect(rows[0].deviceId).toBe('D1');
  });

  it('同类型跨多台柜机时 deviceId 置空、detail 同时报件数与台数（避免只指其中一台）', () => {
    const rows = summarizeTodoItems(
      [
        todo({ type: 'DISPUTE', deviceId: 'D1' }),
        todo({ type: 'DISPUTE', deviceId: 'D2' }),
        todo({ type: 'DISPUTE', deviceId: 'D2' })
      ],
      3
    );
    expect(rows).toHaveLength(1);
    expect(rows[0].count).toBe(3);
    expect(rows[0].deviceCount).toBe(2);
    expect(rows[0].detail).toBe('共 3 件 · 2 台柜机');
    expect(rows[0].deviceId).toBeUndefined();
  });

  it('按类型聚合后，首屏 3 行覆盖 3 个不同类型（不再三行同文）', () => {
    const rows = summarizeTodoItems(
      [
        ...Array.from({ length: 9 }, () => todo({ type: 'DISPUTE', deviceId: 'D1' })),
        ...Array.from({ length: 3 }, () => todo({ type: 'DISPUTE', deviceId: 'D2' })),
        todo({
          type: 'DEVICE_OFFLINE',
          deviceId: 'D2',
          title: '柜机离线',
          detail: '浏览器自动发号柜'
        }),
        todo({
          type: 'LOW_STOCK',
          deviceId: 'D1',
          title: '库存偏低',
          detail: 'SKU 当前 2 / 阈值 2'
        })
      ],
      3
    );
    expect(rows.map((r) => r.type)).toEqual(['DEVICE_OFFLINE', 'DISPUTE', 'LOW_STOCK']);
    expect(new Set(rows.map((r) => r.type)).size).toBe(3);
  });

  it('设备不可用类排在积压工单之前（离线 1 条也优先于 12 条争议）', () => {
    const rows = summarizeTodoItems(
      [
        ...Array.from({ length: 12 }, () => todo({ type: 'DISPUTE', deviceId: 'D1' })),
        todo({ type: 'DEVICE_FAULT', title: '柜机故障' })
      ],
      3
    );
    expect(rows[0].type).toBe('DEVICE_FAULT');
    expect(rows[1].type).toBe('DISPUTE');
  });

  it('同优先级按条数降序，未知类型排最后', () => {
    const rows = summarizeTodoItems(
      [
        todo({ type: 'SOMETHING_NEW', title: '新类型' }),
        todo({ type: 'LOW_STOCK', title: '库存偏低' }),
        todo({ type: 'LOW_STOCK', title: '库存偏低' }),
        todo({ type: 'LOW_STOCK', title: '库存偏低' })
      ],
      3
    );
    expect(rows.map((r) => r.type)).toEqual(['LOW_STOCK', 'SOMETHING_NEW']);
  });

  it('type 聚合后唯一 ⇒ 可作为列表 key（原 key `type+title` 在三行同文时会重复）', () => {
    const rows = summarizeTodoItems(
      Array.from({ length: 5 }, () => todo({ type: 'DISPUTE', title: '待审核争议' })),
      3
    );
    expect(new Set(rows.map((r) => r.type)).size).toBe(rows.length);
  });
});

describe('matchTodoKpiCategory', () => {
  it('maps dispute / offline / stock / expiry buckets', () => {
    expect(matchTodoKpiCategory('DISPUTE', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('RECOGNITION_LOW', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('DEVICE_OFFLINE', 'offline')).toBe(true);
    expect(matchTodoKpiCategory('LOW_STOCK', 'stock')).toBe(true);
    expect(matchTodoKpiCategory('EXPIRY', 'expiry')).toBe(true);
    expect(matchTodoKpiCategory('DISPUTE', 'stock')).toBe(false);
  });
  it('OPEN_TIMEOUT 归故障卡——否则徽标≠待办总数（2026-10-27 实测 37 vs 41）', () => {
    expect(matchTodoKpiCategory('OPEN_TIMEOUT', 'offline')).toBe(true);
  });
  it('LATE_RECOGNITION 归审核卡——旧实现 startsWith("RECOGNITION") 匹配不到（R19-10）', () => {
    expect(matchTodoKpiCategory('LATE_RECOGNITION', 'dispute')).toBe(true);
  });
  it('SETTLEMENT_FAILED / SETTLEMENT_FINALIZE_PENDING / BALANCE_INSUFFICIENT 归审核卡', () => {
    expect(matchTodoKpiCategory('SETTLEMENT_FAILED', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('SETTLEMENT_FINALIZE_PENDING', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('SETTLEMENT_STUCK', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('BALANCE_INSUFFICIENT', 'dispute')).toBe(true);
  });
  it('JIANGYI_* 归故障卡（将邑对接/识别参数异常是设备侧）', () => {
    expect(matchTodoKpiCategory('JIANGYI_CLASS_MAPPING_MISS', 'offline')).toBe(true);
    expect(matchTodoKpiCategory('JIANGYI_PARAMS_NOT_READY', 'offline')).toBe(true);
  });
  it('2026-12-30 新码归审核卡：撤回争议收尾失败（带 deviceId 进商户待办）/ 线长提现票据缺失', () => {
    // 与 DISPUTE_FINALIZE_FAILED / LINE_WITHDRAW_PAYING_MANUAL 同为资金人工处置类，
    // 不是设备故障/库存/临期——明确钉住归类，不靠未知兜底碰巧落对。
    expect(matchTodoKpiCategory('DISPUTE_WITHDRAW_FINALIZE_FAILED', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('DISPUTE_WITHDRAW_FINALIZE_FAILED', 'offline')).toBe(false);
    expect(matchTodoKpiCategory('LINE_WITHDRAW_TICKET_MISSING', 'dispute')).toBe(true);
    expect(matchTodoKpiCategory('LINE_WITHDRAW_TICKET_MISSING', 'offline')).toBe(false);
  });
});

/**
 * R19-10（2026-11-12）：MA-030 同形缺陷第三次复发。根因从「少加一个类型」升级为
 * 「归类靠白名单枚举，而后端字典 35 类且持续增加」⇒ 新类型既不进卡也不计徽标。
 * 修法改为**穷尽划分**（故障/库存/临期显式，其余兜底审核），并用字典全集快照钉住。
 *
 * <p>快照与后端 `SysDictBootstrap.exception_type` 的一致性由
 * `scripts/check-todo-type-coverage.mjs`（`pnpm check:todo-type-coverage`）看守：后端新增类型而
 * 本清单没跟，门禁直接红——这类跨端契约纯前端用例护不住。
 */
describe('todoBadgeCount · 徽标 = 四卡合计 = 列表行数（R19-10 穷尽划分）', () => {
  /**
   * 后端 `SysDictBootstrap.exception_type` 全集（2026-11-13 抄录，共 42 类；欠账修复批补 R20/R22 漏抄 2 码，
   * 2026-11-17 F3a 补 `CHARGE_SETTLED_NOT_BOOKED`）。数量不是判据——判据是与后端字典逐码对齐，
   * 漏一个 `check:todo-type-coverage` 就红。
   * 2026-12-07 催付三段式补 `UNPAID_DEBT_HOLD`/`UNPAID_CALL_REQUIRED`（均落「审核」卡，人工跟进）。
   * ⚠️ 数组内不得插行间注释：门禁按「code, 逗号, 下一个引号」配对提取，注释会误断序列。
   */
  const DICT_TYPES = [
    'DISPUTE',
    'LOW_STOCK',
    'EXPIRY',
    'REPLENISHMENT_REQUIRED',
    'DEVICE_OFFLINE',
    'DEVICE_FAULT',
    'DOOR_OPEN_TOO_LONG',
    'OPEN_TIMEOUT',
    'UPLOAD_STUCK',
    'RECOGNITION_STUCK',
    'RECOGNITION_TIMEOUT',
    'RECOGNITION_FAILED',
    'LATE_RECOGNITION',
    'JIANGYI_CLASS_MAPPING_MISS',
    'JIANGYI_PARAMS_NOT_READY',
    'RECOGNITION_UNAVAILABLE',
    'BALANCE_INSUFFICIENT',
    'SETTLEMENT_FAILED',
    'SETTLEMENT_STUCK',
    'SETTLEMENT_FINALIZE_PENDING',
    'INVENTORY_MISMATCH',
    'TEMP_ABNORMAL',
    'RESTOCK_SESSION_TIMEOUT',
    'RESTOCK_RECOGNITION_TIMEOUT',
    'RESTOCK_TASK_TIMEOUT',
    'FAILED_SESSION_HOLD_CLEAR',
    'DISPUTE_ADJUST_MISMATCH',
    'DISPUTE_FINALIZE_FAILED',
    'COUPON_MARKUSED_FAILED',
    'CHARGE_PENDING_STALE',
    'CHARGE_PENDING_UNRESOLVED',
    'CHARGE_SETTLED_NOT_BOOKED',
    'PAYSCORE_ORDER_UNLINKED',
    'PAYSCORE_ORDER_PAID_NO_EVIDENCE',
    'CHARGE_PENDING_RECONCILE_MANUAL',
    'REFUND_SYNC_NOT_ADVANCED',
    'UNPAID_CANCEL_NET_BLOCKED',
    'UNPAID_DEBT_HOLD',
    'UNPAID_CALL_REQUIRED',
    'UNPAID_DUNNING_ACTION_FAILED',
    'SCHEDULED_TASK_STALE',
    'SCHEDULING_POOL_CAPACITY_RISK',
    'XXL_JOB_WIRING_BROKEN',
    'SPLIT_EXCEPTION',
    'VISION_ANOMALY',
    'SMS_DELIVERY_FAILURE_HIGH',
    'JIANGYI_AUTO_RESTOCK_SYNC_FAIL',
    'JIANGYI_MULTI_SHELF_FAIL',
    'PAYSCORE_DONE_ON_TERMINAL_ORDER',
    'WITHDRAW_PAYING_MANUAL',
    'LINE_WITHDRAW_PAYING_MANUAL',
    'ALERT_CHANNEL_UNCONFIGURED',
    'RECON_MISMATCH',
    'SETTLEMENT_LATE_SPLIT',
    'REFUND_INITIATED_UNRESOLVED',
    'WECHAT_REFUND_STATUS_UNHANDLED',
    'REFUND_FAILED_MANUAL',
    'PULL_OFF_TASK_OVERDUE',
    'EXPIRY_UNTRACKED_SKU',
    'SPLIT_REVERSAL_FROZEN_STUCK',
    'PLATFORM_FUND_PAYOUT_MISSING',
    'NOTIFICATION_DEAD',
    'SWEEP_PREAUTH_RELEASE_FAILED',
    'NOTIFICATION_NO_CARRIER',
    'APPROVAL_TIMEOUT',
    'BAD_CABINET_SUSPECT',
    'CABINET_PNL_NEGATIVE_3M',
    'DEVICE_EMPTY_ORDER_RATE',
    'DEVICE_EVENT_OUTBOX_DEAD',
    'INVENTORY_DRIFT_DEVICE',
    'INVOICE_DELIVERY_OVERDUE',
    'INVOICE_RED_FLUSH_PENDING',
    'PAYSCORE_CANCEL_FAILED',
    'PAYSCORE_RECONCILE_STUCK',
    'PAYSCORE_REFUND_REQUIRED',
    'POINTS_REFUND_MEMBER_ABSENT',
    'RECOGNITION_CONTRADICTION',
    'RECOGNITION_SKU_DRIFT',
    'RESTOCK_TASK_OVERDUE',
    'SETTLEMENT_ANOMALY',
    'SUPPLIER_CREDENTIAL',
    'TRANSFER_IN_TRANSIT_OVERDUE',
    'WH_TRANSFER_OVERDUE',
    'WRITE_OFF_UNDETERMINED',
    'DISPUTE_WITHDRAW_FINALIZE_FAILED',
    'LINE_WITHDRAW_TICKET_MISSING',
    'CHARGE_BLOCKED_UNMAT_BASE',
    'FINALIZE_PAID_BASE_UNVERIFIED',
    'FINALIZE_UNDERPAID',
    'PAYSCORE_DONE_UNDERPAID',
    'REFUND_HISTORICAL_NO_LEDGER',
    'WAIVE_UNREFUNDABLE_BASE'
  ];
  const KPI_KEYS: TodoKpiKey[] = ['dispute', 'offline', 'stock', 'expiry'];
  const rows = (types: string[]) =>
    types.map((t, i) => ({
      type: t,
      typeLabel: t,
      title: 'T:' + t,
      detail: 'D',
      deviceId: 'DEV-' + i
    })) as unknown as TodoListItem[];

  it('字典全集：徽标 == 行数', () => {
    const items = rows(DICT_TYPES);
    expect(todoBadgeCount(items)).toBe(items.length);
  });

  it('字典全集：每个类型恰属一张卡（互斥 + 穷尽）', () => {
    for (const t of DICT_TYPES) {
      const hits = KPI_KEYS.filter((k) => matchTodoKpiCategory(t, k));
      expect(hits, `${t} 应恰属一张卡，实际 ${hits.join('/') || '无'}`).toHaveLength(1);
    }
  });

  it('未知类型不再漏计（兜底归审核卡）——R19-10 前这里是「徽标 < 行数」', () => {
    const items = rows(['SOME_FUTURE_TYPE']);
    expect(matchTodoKpiCategory('SOME_FUTURE_TYPE', 'dispute')).toBe(true);
    expect(todoBadgeCount(items)).toBe(items.length);
  });

  it('RESTOCK_TASK_TIMEOUT 归库存/补货卡（此前未归卡 ⇒ 60 vs 58）', () => {
    expect(matchTodoKpiCategory('RESTOCK_TASK_TIMEOUT', 'stock')).toBe(true);
    expect(todoBadgeCount(rows(['RESTOCK_TASK_TIMEOUT']))).toBe(1);
  });
});

describe('merchantSafeTodoText · 商户端待办术语脱敏', () => {
  it('自动同步失败标题与详情不得暴露厂商名、floorNum、接口名、HTTP 状态与内部商品 ID', () => {
    const slot = '\u8d27\u9053';
    const title = merchantSafeTodoText(`将邑${slot}自动同步失败`);
    const detail = merchantSafeTodoText(
      `补货后自动同步将邑${slot}未成功（floorNum=1 全量覆盖语义），厂商侧在售面可能与我方台账不一致，` +
        '请到运营台手动面板重新提交最终库存。原因: restockSubmit fail status=503 msg=商品不存在: 6928804014570'
    );
    expect(title).toBe('商品上架同步失败');
    expect(detail).toBe(
      '补货后商品上架同步未完成，柜机展示可能与系统记录不一致，请联系平台核实处理。'
    );
    for (const jargon of [
      '将邑',
      'floorNum',
      'restockSubmit',
      'status=',
      '503',
      '6928804014570',
      '运营台',
      '厂商侧',
      '我方台账'
    ]) {
      expect(title + detail).not.toContain(jargon);
    }
  });

  it('离线/心跳/故障码术语转为用户可理解表述', () => {
    expect(merchantSafeTodoText('故障码：离线超时')).toBe('设备离线超时');
    expect(merchantSafeTodoText('连续 2 分钟未收到 WS 心跳')).toBe('连续 2 分钟未连接上柜机');
  });

  it('多柜同步失败旧字典文案也脱敏（含 typeLabel 兜底：字典缓存未刷新时仍不露厂商名）', () => {
    expect(merchantSafeTodoText('将邑多柜同步上架失败')).toBe('多柜商品上架失败');
    alertTypeLabelMock.mockReturnValueOnce('将邑货道自动同步失败');
    const items = mergeTodoItems({
      exceptions: [
        exception({ exceptionType: 'JIANGYI_AUTO_RESTOCK_SYNC_FAIL', title: '待办标题' })
      ]
    });
    expect(items[0].typeLabel).toBe('商品上架同步失败');
    expect(items[0].typeLabel).not.toContain('将邑');
  });

  it('普通中文文案不被误改', () => {
    expect(merchantSafeTodoText('门未关好')).toBe('门未关好');
    expect(merchantSafeTodoText('')).toBe('');
  });
});

describe('sortTodoItems 默认排序：逾期 > 截止 > 优先级', () => {
  const item = (patch: Partial<TodoListItem>): TodoListItem => ({
    type: 'X',
    typeLabel: 'X',
    title: 't',
    detail: '',
    ...patch
  });
  it('逾期最前且逾期越久越靠前，无截止靠后，同档按优先级', () => {
    const now = new Date('2026-12-24T12:00:00+08:00').getTime();
    const sorted = sortTodoItems(
      [
        item({ title: 'no-due-high', severity: 'HIGH' }),
        item({ title: 'due-later', dueAt: '2026-12-25T12:00:00+08:00', severity: 'CRITICAL' }),
        item({ title: 'overdue-1h', dueAt: '2026-12-24T11:00:00+08:00' }),
        item({ title: 'overdue-1d', dueAt: '2026-12-23T12:00:00+08:00' }),
        item({ title: 'due-soon', dueAt: '2026-12-24T13:00:00+08:00', severity: 'LOW' })
      ],
      now
    );
    expect(sorted.map((i) => i.title)).toEqual([
      'overdue-1d',
      'overdue-1h',
      'due-soon',
      'due-later',
      'no-due-high'
    ]);
  });
});

describe('部分失败/截断/角标（不静默少报）', () => {
  it('逐源点名失败来源', () => {
    expect(todoPartialFailureText(['异常待办', '临期提醒', '异常待办'])).toContain(
      '异常待办、临期提醒'
    );
    expect(todoPartialFailureText([])).toBe('');
  });

  it('部分失败时角标不下降，全成功时以新计数为准', () => {
    expect(todoBadgeAfterLoad({ previousBadge: 12, computedBadge: 5, partialFailure: true })).toBe(
      12
    );
    expect(todoBadgeAfterLoad({ previousBadge: 12, computedBadge: 15, partialFailure: true })).toBe(
      15
    );
    expect(todoBadgeAfterLoad({ previousBadge: 12, computedBadge: 5, partialFailure: false })).toBe(
      5
    );
  });

  it('M-18 封顶截断明示最近 N 条与已加载口径，未截断不提示', () => {
    const text = todoExceptionsTruncationText(900, 600, { canLoadMore: true });
    expect(text).toContain('共 900 条');
    expect(text).toContain('仅加载最近 600 条');
    expect(text).toContain('只统计已加载条目');
    expect(text).toContain('加载更多');
    expect(todoExceptionsTruncationText(900, 600)).toContain('已达单次加载上限');
    expect(todoExceptionsTruncationText(600, 600)).toBe('');
    expect(todoExceptionsTruncationText(0, 0)).toBe('');
    expect(todoExceptionsTruncationText(Number.NaN, 0)).toBe('');
  });

  it('M-18 工作台/临期封顶按服务端总数逐类点名，未封顶不提示', () => {
    const actionItems = [
      ...Array.from({ length: 50 }, () => ({ type: 'DISPUTE' })),
      { type: 'DEVICE_OFFLINE' },
      { type: 'LOW_STOCK' }
    ];
    const text = todoWorkbenchTruncationText({
      openDisputes: 80,
      offlineDevices: 1,
      lowStockItems: 3,
      expiryAlerts: 700,
      actionItems,
      expiryRowsShown: 500
    });
    expect(text).toContain('待审核争议共 80 条、仅加载 50 条');
    expect(text).toContain('库存偏低共 3 条、仅加载 1 条');
    expect(text).toContain('临期提醒共 700 条、仅加载 500 条');
    expect(text).not.toContain('离线柜机');
    expect(
      todoWorkbenchTruncationText({
        openDisputes: 1,
        offlineDevices: 1,
        lowStockItems: 1,
        expiryAlerts: 0,
        actionItems: [{ type: 'DISPUTE' }, { type: 'DEVICE_OFFLINE' }, { type: 'LOW_STOCK' }],
        expiryRowsShown: 0
      })
    ).toBe('');
    // 计数缺失（源失败）不臆测截断
    expect(todoWorkbenchTruncationText({ actionItems: [] })).toBe('');
    // 离线柜被异常源补齐时不误报工作台封顶（按柜机并集）
    expect(
      todoWorkbenchTruncationText({
        offlineDevices: 2,
        actionItems: [{ type: 'DEVICE_OFFLINE', deviceId: 'D1' }],
        exceptionItems: [
          { type: 'DEVICE_OFFLINE', deviceId: 'D1' },
          { type: 'DEVICE_OFFLINE', deviceId: 'D2' }
        ]
      })
    ).toBe('');
  });
});
