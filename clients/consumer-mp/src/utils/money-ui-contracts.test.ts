import { describe, expect, it } from 'vitest';
import {
  buildBalanceRefundBody,
  buildOrderRefundBody,
  buildOrderRefundLines,
  buildOrderRefundRows,
  buildRechargePrepayBody,
  canRefundOnOrderDetail,
  canRefundOnResultPage,
  DEFAULT_BALANCE_REFUND_REASON,
  refundConfirmContent,
  refundIntentFingerprint,
  resolveRefundClientId,
  resultOrderHeader,
  resultRefundConfirmContent,
  validatePositiveCents
} from './money-ui-contracts';

describe('money-ui-contracts · 订单退款门闩', () => {
  it('订单详情：PAID/COMPLETED/PARTIAL_REFUNDED；DISPUTE_ONLY 关', () => {
    expect(
      canRefundOnOrderDetail({
        status: 'PAID',
        orderId: 'O1',
        refundDone: false,
        refundPolicy: 'AUTO'
      })
    ).toBe(true);
    expect(
      canRefundOnOrderDetail({
        status: 'PARTIAL_REFUNDED',
        orderId: 'O1',
        refundDone: false
      })
    ).toBe(true);
    expect(
      canRefundOnOrderDetail({
        status: 'PAID',
        orderId: 'O1',
        refundDone: false,
        refundPolicy: 'DISPUTE_ONLY'
      })
    ).toBe(false);
    expect(canRefundOnOrderDetail({ status: 'REFUNDED', orderId: 'O1', refundDone: false })).toBe(
      false
    );
  });

  it('结果页：仅 PAID/COMPLETED，且需金额>0、未申诉', () => {
    expect(
      canRefundOnResultPage({
        status: 'PAID',
        orderId: 'O1',
        refundDone: false,
        disputeFiled: false,
        totalAmountCents: 100
      })
    ).toBe(true);
    expect(
      canRefundOnResultPage({
        status: 'PARTIAL_REFUNDED',
        orderId: 'O1',
        refundDone: false,
        disputeFiled: false,
        totalAmountCents: 100
      })
    ).toBe(false);
    expect(
      canRefundOnResultPage({
        status: 'PAID',
        orderId: 'O1',
        refundDone: false,
        disputeFiled: true,
        totalAmountCents: 100
      })
    ).toBe(false);
  });
});

describe('money-ui-contracts · 退款请求体', () => {
  it('全额：reason + evidence；可选 restoreInventory；无 lines', () => {
    expect(
      buildOrderRefundBody({
        reason: '没拿',
        evidenceFileIds: [1],
        restoreInventory: true
      })
    ).toEqual({ reason: '没拿', evidenceFileIds: [1], restoreInventory: true });
    expect(buildOrderRefundBody({ reason: '没拿', evidenceFileIds: [] })).toEqual({
      reason: '没拿',
      evidenceFileIds: []
    });
  });

  it('按行：lines 带 quantity；qty=0 剔除', () => {
    const lines = buildOrderRefundLines({
      rows: [
        { skuId: 'A', qty: 2 },
        { skuId: 'B', qty: 0 }
      ],
      restoreInventory: false
    });
    expect(lines).toEqual([{ skuId: 'A', quantity: 2, restoreInventory: false }]);
    expect(
      buildOrderRefundBody({
        reason: '部分',
        evidenceFileIds: [],
        lines,
        clientRefundId: 'refund-request-1'
      })
    ).toEqual({
      reason: '部分',
      evidenceFileIds: [],
      lines,
      clientRefundId: 'refund-request-1'
    });
  });

  it('退款范围：默认全额不预选数量；切换按行自动带入可退数量', () => {
    const lines = [
      { skuId: 'A', skuName: '商品A', quantity: 2 },
      { skuId: 'B', skuName: '商品B', quantity: 1 },
      { skuId: '', skuName: '无效行', quantity: 3 },
      { skuId: 'C', skuName: '零数量', quantity: 0 }
    ];
    expect(buildOrderRefundRows(lines, false)).toEqual([
      { skuId: 'A', skuName: '商品A', maxQty: 2, qty: 0 },
      { skuId: 'B', skuName: '商品B', maxQty: 1, qty: 0 }
    ]);
    expect(buildOrderRefundRows(lines, true)).toEqual([
      { skuId: 'A', skuName: '商品A', maxQty: 2, qty: 2 },
      { skuId: 'B', skuName: '商品B', maxQty: 1, qty: 1 }
    ]);
  });

  it('确认文案：全额/按行 × 回库三态', () => {
    expect(
      refundConfirmContent({ isPartial: false, restoreInventory: true, lineCount: 0 })
    ).toContain('回库');
    expect(
      refundConfirmContent({ isPartial: true, restoreInventory: false, lineCount: 2 })
    ).toContain('不回库');
    expect(resultRefundConfirmContent(undefined)).toContain('平台规则');
  });

  it('按行退款金额来自服务端预估（MA-512）：有则写、无则降级旧文案', () => {
    const withAmount = refundConfirmContent({
      isPartial: true,
      restoreInventory: true,
      lineCount: 2,
      refundAmountCents: 1234
    });
    expect(withAmount).toContain('退款金额 ¥12.34');
    expect(withAmount).toContain('并回库');
    const noAmount = refundConfirmContent({
      isPartial: true,
      restoreInventory: false,
      lineCount: 2
    });
    expect(noAmount).not.toContain('退款金额');
    expect(noAmount).toContain('不回库');
  });

  it('确认文案：全额退款带金额与去向（金额由调用方传服务端净实付，函数只负责格式化）', () => {
    expect(
      refundConfirmContent({
        isPartial: false,
        restoreInventory: true,
        lineCount: 0,
        refundAmountCents: 500,
        payChannelLabel: '微信'
      })
    ).toBe(
      '退款金额 ¥5.00，将按本单支付方式（微信）原路退回，并把本单商品回库（适用于没拿/误识别）。是否继续？'
    );
    expect(
      refundConfirmContent({
        isPartial: false,
        restoreInventory: false,
        lineCount: 0,
        refundAmountCents: 250,
        payChannelLabel: '余额'
      })
    ).toBe(
      '退款金额 ¥2.50，将按本单支付方式（余额）原路退回，但库存不回库（货已拿走/仅退款）。是否继续？'
    );
    expect(
      refundConfirmContent({
        isPartial: false,
        restoreInventory: undefined,
        lineCount: 0,
        refundAmountCents: 199,
        payChannelLabel: '支付宝'
      })
    ).toBe(
      '退款金额 ¥1.99，将按本单支付方式（支付宝）原路退回；是否回库由平台规则判定。是否继续？'
    );
  });

  it('确认文案：服务端没给金额/渠道标签时不硬凑（不写空金额、不带空括号、不写「未知」）', () => {
    // 金额缺省 ⇒ 不出现「退款金额」字样，也不出现孤立的逗号
    const noAmount = refundConfirmContent({
      isPartial: false,
      restoreInventory: true,
      lineCount: 0,
      payChannelLabel: '微信'
    });
    expect(noAmount).toBe(
      '将按本单支付方式（微信）原路退回，并把本单商品回库（适用于没拿/误识别）。是否继续？'
    );
    expect(noAmount).not.toContain('退款金额');
    // 渠道标签缺省/空白 ⇒ 去向说明不带括号
    for (const label of [undefined, null, '', '   ']) {
      expect(
        refundConfirmContent({
          isPartial: false,
          restoreInventory: false,
          lineCount: 0,
          refundAmountCents: 100,
          payChannelLabel: label
        })
      ).toBe(
        '退款金额 ¥1.00，将按本单支付方式原路退回，但库存不回库（货已拿走/仅退款）。是否继续？'
      );
    }
  });

  it('确认文案：按行退款金额来自服务端预估（MA-512），未给则降级不写，去向说明照常带', () => {
    expect(
      refundConfirmContent({
        isPartial: true,
        restoreInventory: true,
        lineCount: 2,
        refundAmountCents: 300,
        payChannelLabel: '微信'
      })
    ).toBe(
      '退款金额 ¥3.00，将退款所选 2 行商品并回库，款项按本单支付方式（微信）原路退回。是否继续？'
    );
    expect(
      refundConfirmContent({
        isPartial: true,
        restoreInventory: false,
        lineCount: 1,
        refundAmountCents: 300,
        payChannelLabel: '微信'
      })
    ).toBe(
      '退款金额 ¥3.00，将退款所选 1 行商品（不回库），款项按本单支付方式（微信）原路退回。是否继续？'
    );
    expect(
      refundConfirmContent({
        isPartial: true,
        restoreInventory: undefined,
        lineCount: 3,
        payChannelLabel: '微信'
      })
    ).toBe(
      '将退款所选 3 行商品，款项按本单支付方式（微信）原路退回；是否回库由平台规则判定。是否继续？'
    );
    // 无预估（接口失败/未给）⇒ 降级不写金额
    const partial = refundConfirmContent({
      isPartial: true,
      restoreInventory: true,
      lineCount: 2
    });
    expect(partial).not.toContain('退款金额');
    expect(partial).not.toContain('¥');
  });

  it('确认文案：结果页与订单详情是同一份（同族入口对齐），不再各写一套', () => {
    for (const restore of [true, false, undefined]) {
      expect(
        resultRefundConfirmContent(restore, {
          refundAmountCents: 500,
          payChannelLabel: '微信'
        })
      ).toBe(
        refundConfirmContent({
          isPartial: false,
          restoreInventory: restore,
          lineCount: 0,
          refundAmountCents: 500,
          payChannelLabel: '微信'
        })
      );
    }
  });
});

describe('money-ui-contracts · 充值 / 余额退', () => {
  it('充值预下单体', () => {
    expect(
      buildRechargePrepayBody({
        channel: 'WECHAT',
        amountCents: 2000,
        idempotencyKey: 'k1'
      })
    ).toEqual({ channel: 'WECHAT', amountCents: 2000, idempotencyKey: 'k1' });
  });

  it('支付宝小程序支付体带 payScene=MINI_APP', () => {
    // 服务端只认这个字段来区分「trade.create + my.tradePay」与 wap 表单：
    // 漏掉 ⇒ 支付宝小程序里拿到 HTML 表单，收银台永远拉不起来（且没有报错）。
    expect(
      buildRechargePrepayBody({
        channel: 'ALIPAY',
        amountCents: 2000,
        idempotencyKey: 'k2',
        payScene: 'MINI_APP'
      })
    ).toEqual({
      channel: 'ALIPAY',
      amountCents: 2000,
      idempotencyKey: 'k2',
      payScene: 'MINI_APP'
    });
  });

  it('未声明 payScene 时体里不得出现该键（H5/微信口径）', () => {
    const body = buildRechargePrepayBody({
      channel: 'ALIPAY',
      amountCents: 2000,
      idempotencyKey: 'k3'
    });
    expect(Object.prototype.hasOwnProperty.call(body, 'payScene')).toBe(false);
  });

  it('余额退申请体 + 默认原因', () => {
    expect(buildBalanceRefundBody({ amountCents: 500 })).toEqual({
      amountCents: 500,
      reason: DEFAULT_BALANCE_REFUND_REASON
    });
    expect(buildBalanceRefundBody({ amountCents: 500, reason: ' 自定义 ' })).toEqual({
      amountCents: 500,
      reason: '自定义'
    });
  });

  it('余额退申请体带幂等键（V343）；空键不落字段', () => {
    expect(buildBalanceRefundBody({ amountCents: 500, idemKey: 'k-1' })).toEqual({
      amountCents: 500,
      reason: DEFAULT_BALANCE_REFUND_REASON,
      idemKey: 'k-1'
    });
    expect(buildBalanceRefundBody({ amountCents: 500, idemKey: '' })).not.toHaveProperty('idemKey');
  });

  it('正数分校验与上限', () => {
    expect(validatePositiveCents({ amountCents: 0 })).toBe('INVALID_AMOUNT');
    // 小数分（元误传）不是整数分契约，必须拦下
    expect(validatePositiveCents({ amountCents: 10.5 })).toBe('INVALID_AMOUNT');
    expect(validatePositiveCents({ amountCents: 100, maxCents: 50 })).toBe('EXCEEDS_MAX');
    expect(validatePositiveCents({ amountCents: 100, maxCents: 200 })).toBeNull();
  });
});

describe('refundIntentFingerprint / resolveRefundClientId（幂等键绑意图）', () => {
  const base = {
    orderId: 'O1',
    scope: 'PARTIAL' as const,
    lines: [
      { skuId: 'B', quantity: 1 },
      { skuId: 'A', quantity: 2 }
    ],
    reason: '少拿一件'
  };

  it('行顺序不影响指纹；数量/原因/范围/订单变化都换指纹', () => {
    const fp = refundIntentFingerprint(base);
    expect(refundIntentFingerprint({ ...base, lines: [...base.lines].reverse() })).toBe(fp);
    expect(refundIntentFingerprint({ ...base, lines: [{ skuId: 'A', quantity: 1 }] })).not.toBe(fp);
    expect(refundIntentFingerprint({ ...base, reason: '拿错了' })).not.toBe(fp);
    expect(refundIntentFingerprint({ ...base, scope: 'FULL', lines: [] })).not.toBe(fp);
    expect(refundIntentFingerprint({ ...base, orderId: 'O2' })).not.toBe(fp);
  });

  it('同意图复用原键（响应丢失重试），异意图新建', () => {
    const fp = refundIntentFingerprint(base);
    const saved = { fingerprint: fp, clientRefundId: 'k-old' };
    expect(resolveRefundClientId(saved, fp, () => 'k-new')).toEqual({
      clientRefundId: 'k-old',
      reused: true
    });
    expect(resolveRefundClientId(saved, fp + 'x', () => 'k-new')).toEqual({
      clientRefundId: 'k-new',
      reused: false
    });
    expect(resolveRefundClientId(null, fp, () => 'k-new').reused).toBe(false);
  });
});

describe('resultOrderHeader（未知状态不包装成功）', () => {
  it('已知成功态才显示购物完成', () => {
    expect(resultOrderHeader('PAID', 100)).toMatchObject({ tone: 'ok', title: '购物完成' });
    expect(resultOrderHeader('COMPLETED', 0)).toMatchObject({ tone: 'ok', title: '感谢使用' });
  });

  it('未知/空状态明示待确认，不给 ✓', () => {
    expect(resultOrderHeader('SOME_NEW_STATUS', 100)).toEqual({
      tone: 'unknown',
      icon: '?',
      title: '订单状态待确认'
    });
    expect(resultOrderHeader('', 100).tone).toBe('unknown');
    expect(resultOrderHeader('UNPAID', 100).title).toBe('待支付');
  });
});
