import { describe, expect, it } from 'vitest';
import {
  blindReasonOptions,
  buildUpdateLineBody,
  changedStocktakeRows,
  stocktakeRowDraftKey,
  isValidCountedInput,
  stocktakeSubmitGate,
  stocktakeSubmitGateForRows,
  unenteredStocktakeCount,
  diffDirectionLabel,
  diffReasonLabel,
  diffReasonOptionsFor,
  isLineEditable,
  lineDiff,
  resolveWarehouseGate,
  stocktakeLineStateClass,
  stocktakeLineStatusLabel,
  stocktakeModeLabel,
  stocktakeStatusLabel,
  submitDiffReason,
  STOCKTAKE_STATUS_TABS
} from './warehouse-stocktake';

describe('diffReasonOptionsFor', () => {
  it('盘亏行只出盘亏类 + 其他（前置「未分类」可清空已选原因）', () => {
    const options = diffReasonOptionsFor(-3);
    expect(options.map((o) => o.value)).toEqual([
      '',
      'NORMAL_SHRINKAGE',
      'MISENTRY',
      'HANDLING_DAMAGE',
      'SUSPECTED_THEFT',
      'OTHER'
    ]);
  });

  it('盘盈行只出盘盈类 + 其他（方向填反在 UI 不可选，服务端 400 兜底）', () => {
    const options = diffReasonOptionsFor(2);
    expect(options.map((o) => o.value)).toEqual([
      '',
      'MISENTRY_GAIN',
      'UNRECORDED_RETURN',
      'SKU_MIXUP',
      'OTHER'
    ]);
  });

  it('差异为 0（一致）也给出盘盈侧集合 + 未分类（不可达路径兜底）', () => {
    expect(diffReasonOptionsFor(0).length).toBe(5);
  });
});

describe('labels', () => {
  it('diffReasonLabel：null = 未分类（与后端语义一致，非 OTHER）', () => {
    expect(diffReasonLabel(null)).toBe('未分类');
    expect(diffReasonLabel('')).toBe('未分类');
    expect(diffReasonLabel('NORMAL_SHRINKAGE')).toBe('正常损耗');
    expect(diffReasonLabel('UNKNOWN_X')).toBe('UNKNOWN_X');
  });

  it('diffDirectionLabel', () => {
    expect(diffDirectionLabel(-3)).toBe('盘亏');
    expect(diffDirectionLabel(2)).toBe('盘盈');
    expect(diffDirectionLabel(0)).toBe('一致');
    expect(diffDirectionLabel(null)).toBe('一致');
  });

  it('status/mode 文案', () => {
    // MA-136：改走 shared-dict 后与 admin 同词（盘点中），不再是自造的「录入中」
    expect(stocktakeStatusLabel('IN_PROGRESS')).toBe('盘点中');
    expect(stocktakeStatusLabel('WEIRD')).toBe('未知');
    expect(stocktakeModeLabel('BLIND')).toBe('盲盘');
    expect(stocktakeModeLabel('OPEN')).toBe('明盘');
    expect(stocktakeLineStateClass('DIFF')).toBe('diff');
    expect(stocktakeLineStateClass(undefined)).toBe('pending');
  });

  it('行状态文案走字典单源（未盘/相符/有差异/已调整）', () => {
    expect(stocktakeLineStatusLabel('PENDING')).toBe('未盘');
    expect(stocktakeLineStatusLabel(null)).toBe('未盘');
    expect(stocktakeLineStatusLabel('MATCHED')).toBe('相符');
    expect(stocktakeLineStatusLabel('DIFF')).toBe('有差异');
    expect(stocktakeLineStatusLabel('ADJUSTED')).toBe('已调整');
    // 未知码不外泄英文枚举（displayLabel 的既有语义：未知码 → 未知）
    expect(stocktakeLineStatusLabel('WEIRD')).toBe('未知');
  });

  it('筛选页签与状态徽章同一套词（防「草稿/待录入」两个词指一个状态）', () => {
    for (const tab of STOCKTAKE_STATUS_TABS) {
      if (tab.key === 'ALL') continue;
      expect(tab.label).toBe(stocktakeStatusLabel(tab.key));
    }
  });
});

describe('lineDiff（未录入 ≠ 填 0）', () => {
  it('空输入返回 null，不得当成 0 ⇒ 不得显示「盘亏 = 整批账面」', () => {
    expect(lineDiff('', 12)).toBeNull();
    expect(lineDiff('   ', 12)).toBeNull();
    expect(lineDiff(null, 12)).toBeNull();
    expect(lineDiff(undefined, 12)).toBeNull();
    // 反证：旧实现 Number('') === 0 ⇒ 12 - 12... 实际是 0 - 12 = -12（整批盘亏）
    expect(0 - 12).toBe(-12);
  });

  it('合法整数按「实盘 − 账面」给符号', () => {
    expect(lineDiff('10', 12)).toBe(-2);
    expect(lineDiff(14, 12)).toBe(2);
    expect(lineDiff('12', 12)).toBe(0);
    expect(lineDiff('0', 12)).toBe(-12);
    expect(lineDiff('0', 0)).toBe(0);
  });

  it('非整数/负数归 null（录入在途的临时态，不产生方向结论）', () => {
    expect(lineDiff('1.5', 12)).toBeNull();
    expect(lineDiff('abc', 12)).toBeNull();
    expect(lineDiff('-1', 12)).toBeNull();
  });
});

describe('buildUpdateLineBody', () => {
  it('负数/非整数/漏传拒绝；null 是显式清空实盘、合法', () => {
    expect(buildUpdateLineBody(-1, '', null)).toMatchObject({ ok: false });
    expect(buildUpdateLineBody(1.5, '', null)).toMatchObject({ ok: false });
    expect(buildUpdateLineBody(undefined, '', null)).toMatchObject({ ok: false });
    expect(buildUpdateLineBody(null, ' 复核中 ', 'NORMAL_SHRINKAGE')).toEqual({
      ok: true,
      body: { countedQty: null, notes: '复核中', diffReason: null }
    });
  });

  it('空备注/空原因显式发送（空串/null），让服务端真正清空', () => {
    const r = buildUpdateLineBody(7, '  ', '');
    expect(r).toEqual({
      ok: true,
      body: { countedQty: 7, notes: '', diffReason: null }
    });
  });

  it('合法值透传且备注去空白', () => {
    const r = buildUpdateLineBody(0, ' 摇机 2 件 ', 'NORMAL_SHRINKAGE');
    expect(r).toEqual({
      ok: true,
      body: { countedQty: 0, notes: '摇机 2 件', diffReason: 'NORMAL_SHRINKAGE' }
    });
  });

  it('超长备注拒绝', () => {
    expect(buildUpdateLineBody(1, 'x'.repeat(81), null)).toMatchObject({ ok: false });
  });
});

describe('isLineEditable', () => {
  it('仅 DRAFT/IN_PROGRESS 且未过账的行可编辑', () => {
    expect(isLineEditable('DRAFT', 'PENDING')).toBe(true);
    expect(isLineEditable('IN_PROGRESS', 'DIFF')).toBe(true);
    expect(isLineEditable('COMPLETED', 'PENDING')).toBe(false);
    expect(isLineEditable('ADJUSTED', 'MATCHED')).toBe(false);
    expect(isLineEditable('CANCELLED', 'PENDING')).toBe(false);
    expect(isLineEditable('IN_PROGRESS', 'ADJUSTED')).toBe(false);
  });
});

describe('blindReasonOptions', () => {
  it('盲盘给全量选项（未分类+盘亏类+盘盈类+其他），不按账面方向泄露', () => {
    const options = blindReasonOptions();
    expect(options.map((o) => o.value)).toEqual([
      '',
      'NORMAL_SHRINKAGE',
      'MISENTRY',
      'HANDLING_DAMAGE',
      'SUSPECTED_THEFT',
      'MISENTRY_GAIN',
      'UNRECORDED_RETURN',
      'SKU_MIXUP',
      'OTHER'
    ]);
  });

  it('与方向集互斥性成立：盲盘全集 ⊇ 任一方向集', () => {
    const blind = new Set(blindReasonOptions().map((o) => o.value));
    for (const o of diffReasonOptionsFor(-1)) expect(blind.has(o.value)).toBe(true);
    for (const o of diffReasonOptionsFor(1)) expect(blind.has(o.value)).toBe(true);
  });
});

describe('submitDiffReason（MA-517：diff 归零不传原因，防 400 卡死整单）', () => {
  it('差异为 0 时丢弃原因（含残留旧值），避免 matchesDirection(0, reason) 抛 400', () => {
    expect(submitDiffReason(0, 'NORMAL_SHRINKAGE')).toBeUndefined();
    expect(submitDiffReason(0, '')).toBeUndefined();
    expect(submitDiffReason(0, null)).toBeUndefined();
  });

  it('差异为 null（未录入）时也不传原因', () => {
    expect(submitDiffReason(null, 'NORMAL_SHRINKAGE')).toBeUndefined();
  });

  it('差异非 0 时原样透传，空串归 undefined', () => {
    expect(submitDiffReason(-2, 'NORMAL_SHRINKAGE')).toBe('NORMAL_SHRINKAGE');
    expect(submitDiffReason(3, '  ')).toBeUndefined();
    expect(submitDiffReason(-1, null)).toBeUndefined();
  });
});

describe('resolveWarehouseGate', () => {
  it('解析成功 → ready 且可发起盘点', () => {
    const gate = resolveWarehouseGate('演示中心仓', '');
    expect(gate).toEqual({ state: 'ready', nameText: '演示中心仓', enabled: true });
  });

  it('解析失败 → error，且文案不得再是「加载中…」（2026-10-28 永久加载态缺陷）', () => {
    const gate = resolveWarehouseGate('', '没有已指定您为负责人的分仓');
    expect(gate.state).toBe('error');
    expect(gate.nameText).not.toContain('加载中');
    expect(gate.enabled).toBe(false);
  });

  it('失败后即使残留空白的仓库名也判 error（不回落成 loading）', () => {
    expect(resolveWarehouseGate('   ', '没有已指定您为负责人的分仓').state).toBe('error');
  });

  it('未回包（无名字、无错误）才是 loading，且禁用发起盘点', () => {
    const gate = resolveWarehouseGate('', '');
    expect(gate.state).toBe('loading');
    expect(gate.nameText).toBe('加载中…');
    expect(gate.enabled).toBe(false);
  });
});

describe('changedStocktakeRows / stocktakeSubmitGate（清空与未录完）', () => {
  const saved = { lineId: 1, countedInput: '7', notesInput: '', diffReason: '' };
  const baseline = new Map([[1, stocktakeRowDraftKey(saved)]]);

  it('已保存实盘被清空算改动，必须落库 null', () => {
    expect(changedStocktakeRows([{ ...saved, countedInput: '' }], baseline)).toHaveLength(1);
  });

  it('只改备注或只改原因也算改动', () => {
    expect(changedStocktakeRows([{ ...saved, notesInput: '破损' }], baseline)).toHaveLength(1);
    expect(
      changedStocktakeRows([{ ...saved, diffReason: 'NORMAL_SHRINKAGE' }], baseline)
    ).toHaveLength(1);
    expect(changedStocktakeRows([saved], baseline)).toHaveLength(0);
  });

  it('未录入单独计数，未录完禁止提交', () => {
    expect(
      unenteredStocktakeCount([{ countedInput: '' }, { countedInput: '0' }, { countedInput: ' ' }])
    ).toBe(2);
    expect(stocktakeSubmitGate(3, 2)).toMatchObject({ ok: false, unentered: 1 });
    expect(stocktakeSubmitGate(3, 3)).toMatchObject({ ok: true, unentered: 0 });
  });

  it('小数/负数/非数字不算已录入，确认文案不得称全部一致', () => {
    expect(isValidCountedInput('0')).toBe(true);
    expect(isValidCountedInput(' 7 ')).toBe(true);
    for (const v of ['', ' ', '1.5', '-1', 'abc', null, undefined]) {
      expect(isValidCountedInput(v)).toBe(false);
    }
    const gate = stocktakeSubmitGateForRows([
      { countedInput: '7' },
      { countedInput: '1.5' },
      { countedInput: '' }
    ]);
    expect(gate).toMatchObject({ ok: false, unentered: 1, invalid: 1 });
    expect(gate.message).toContain('未录入');
    expect(gate.message).toContain('不合法');
    expect(stocktakeSubmitGateForRows([{ countedInput: '0' }])).toMatchObject({
      ok: true,
      unentered: 0,
      invalid: 0
    });
  });

  it('空盘点单（无明细）提交门闩不通过并给中文下一步', () => {
    const gate = stocktakeSubmitGateForRows([]);
    expect(gate.ok).toBe(false);
    expect(gate.message).toContain('没有盘点明细');
    expect(gate.message).toContain('添加盘盈行');
    expect(gate.message).not.toContain('采购收货入库');
  });
});
