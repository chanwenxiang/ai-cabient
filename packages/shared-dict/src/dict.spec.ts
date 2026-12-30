/**
 * node --import tsx/esm src/dict.spec.ts（与 shared-rbac 同口径）
 * 覆盖 shared-dict 运行时覆盖契约：label 优先级、ops 字典回落、runtime 载荷过滤。
 */
import {
  buildOverridesFromRuntime,
  clearDictOverrides,
  dictLabel,
  dictOptions,
  dictTagType,
  isOpsManagedDict,
  isRuntimeDictLoaded,
  setDictOverrides,
  auditActionLabel,
  auditTargetLabel,
  formatConsistencyMessage,
  formatConsistencyTableName,
  formatConsistencyValue,
  actorDisplayName,
  displayLabel,
  isPinnedLabelDict
} from './index.ts';

function assert(cond: unknown, msg: string) {
  if (!cond) throw new Error(msg);
}
function eq(actual: unknown, expected: unknown, msg: string) {
  if (actual !== expected) throw new Error(`${msg}: ${String(actual)} !== ${String(expected)}`);
}

// baseline label 与未知码兜底（不露英文枚举码）
clearDictOverrides();
eq(isRuntimeDictLoaded(), false, 'clear 后未加载');
assert(dictLabel('order_status', 'PAID') !== 'PAID', '已知码应有中文 label');
eq(dictLabel('order_status', 'NO_SUCH_CODE_XYZ'), '未知', '未知枚举码兜底');
eq(dictLabel('no_such_type', 'SOME_CODE'), '未知', '未知类型枚举码兜底');
eq(dictLabel('order_status', null), '暂无', '空码兜底');

// runtime 覆盖优先于 baseline
setDictOverrides({ order_status: { PAID: '已付款（运营改）' } });
eq(isRuntimeDictLoaded(), true, 'set 后已加载');
eq(dictLabel('order_status', 'PAID'), '已付款（运营改）', '覆盖优先');
clearDictOverrides();
assert(dictLabel('order_status', 'PAID') !== '已付款（运营改）', 'clear 后回 baseline');

// buildOverridesFromRuntime：只取 ACTIVE、缺值跳过、缺 label 回落 value
const built = buildOverridesFromRuntime({
  itemsByType: {
    route_code: [
      { dictValue: 'A', dictLabel: '甲', status: 'ACTIVE' },
      { dictValue: 'B', dictLabel: '乙', status: 'DISABLED' },
      { dictValue: '', dictLabel: '空', status: 'ACTIVE' },
      { dictValue: 'C', status: 'ACTIVE' }
    ]
  }
});
eq(built.route_code.A, '甲', 'ACTIVE 保留');
assert(!('B' in built.route_code), '非 ACTIVE 过滤');
eq(built.route_code.C, 'C', '缺 label 回落 value');
eq(Object.keys(buildOverridesFromRuntime(null)).length, 0, '空载荷空映射');

// ops 字典：runtime 有 ACTIVE 用 runtime，清空回落 baseline（V404）
assert(isOpsManagedDict('route_code'), 'route_code 是 ops 字典');
assert(!isOpsManagedDict('order_status'), 'order_status 不是 ops 字典');
setDictOverrides({ route_code: { ONLY: '唯一' } });
eq(dictOptions('route_code').length, 1, 'ops runtime 生效');
setDictOverrides({ route_code: {} });
assert(dictOptions('route_code').length !== 1, 'ops 清空回落 baseline');
clearDictOverrides();

// 系统枚举：runtime 覆盖替换下拉
setDictOverrides({ order_status: { PAID: '已付款' } });
eq(dictOptions('order_status').length, 1, '系统枚举 runtime 替换');
clearDictOverrides();
assert(dictOptions('order_status').length > 1, 'clear 后 baseline 选项恢复');

// tag 与审计 label 兜底
eq(dictTagType('FAILED'), 'danger', 'FAILED danger');
eq(dictTagType('whatever'), 'info', '未知 tag info');
eq(dictTagType(null), 'info', '空 tag info');
eq(auditActionLabel(null), '暂无', '空审计动作');
eq(auditActionLabel('NO_SUCH_ACTION_XYZ'), '其他操作', '未知审计动作兜底');
eq(auditTargetLabel('NO_SUCH_TARGET_XYZ'), '其他对象', '未知审计对象兜底');

// 一致性巡检中文化：表名/说明/null/异常类型不外露英文
clearDictOverrides();
eq(formatConsistencyTableName('payment_operation'), '支付流水表', '表名中文');
eq(formatConsistencyTableName('no_such_table'), '其他表', '未知表名兜底');
eq(formatConsistencyTableName(null), '暂无', '空表名暂无');
eq(
  formatConsistencyMessage('BALANCE 流水存在但 user_account 无此账户，order_id=null'),
  '余额渠道流水存在但用户账户表无此账户，订单号=暂无',
  '说明清洗'
);
eq(formatConsistencyValue('WALLET_BALANCE', 'actual', 'null'), '暂无', '字面 null 暂无');
// 未知/长名/member 前缀：不外露、不截断（下划线是标识符字符，中文紧邻仍替换）
eq(formatConsistencyTableName('toString'), '其他表', '原型链键不算已知表');
eq(
  formatConsistencyMessage('cabinet_order_line 明细与 cabinet_order 不一致'),
  '订单明细表明细与订单表不一致',
  '长表名优先不被短名前缀截断'
);
eq(formatConsistencyMessage('表cabinet_order_line不存在'), '表订单明细表不存在', '中文紧邻长表名');
eq(
  formatConsistencyMessage('member_level_rule 未收录，member 已收录'),
  'member_level_rule 未收录，会员表已收录',
  'member 前缀不截断未收录表名'
);
eq(
  formatConsistencyMessage('cabinet_order_lines 未收录'),
  'cabinet_order_lines 未收录',
  '后缀标识符字符不截断'
);
setDictOverrides({
  consistency_table_name: { payment_operation: '支付流水（运营改）', brand_new_table: '新表' }
});
eq(formatConsistencyTableName('payment_operation'), '支付流水（运营改）', '表名 runtime 覆盖优先');
eq(formatConsistencyTableName('brand_new_table'), '新表', 'runtime 新增表名按覆盖展示');
clearDictOverrides();
eq(dictLabel('exception_type', 'NOTIFICATION_DEAD'), '通知重试达上限未送达', '通知死信类型中文');
eq(
  dictLabel('exception_type', 'PLATFORM_FUND_PAYOUT_MISSING'),
  '提现已打款但资金池无出款流水',
  '资金池出款类型中文'
);

// 中危：渠道标签钉死 baseline，运行时覆盖不得改渠道事实
assert(isPinnedLabelDict('pay_channel'), 'pay_channel 钉死');
setDictOverrides({
  pay_channel: { WECHAT: '支付宝', ALIPAY: '微信' },
  verify_channel: { WECHAT: '短信' }
});
eq(dictLabel('pay_channel', 'WECHAT'), '微信', '渠道覆盖不生效 WECHAT');
eq(dictLabel('pay_channel', 'ALIPAY'), '支付宝', '渠道覆盖不生效 ALIPAY');
eq(displayLabel('pay_channel', 'PAYSCORE'), '微信支付分', '支付分 baseline');
eq(dictLabel('verify_channel', 'WECHAT'), '微信', '验证渠道覆盖不生效');
assert(
  dictOptions('pay_channel').every((o) => o.label !== '支付宝' || o.value === 'ALIPAY'),
  '渠道下拉不被覆盖改名'
);
clearDictOverrides();

// 中危：操作人无姓名回退脱敏手机号，绝不全号
eq(actorDisplayName({ phone: '13812341234' }), '138****1234', '操作人手机号脱敏');
eq(actorDisplayName({ name: '13812341234' }), '138****1234', '姓名是手机号也脱敏');
eq(actorDisplayName({ name: '张三', phone: '13812341234' }), '张三', '有姓名用姓名');
eq(actorDisplayName({ name: '张三13812341234' }), '张三138****1234', '姓名嵌手机号脱敏');
assert(isPinnedLabelDict('platform_bill_trade_type'), '账单 trade_type 渠道钉死');
setDictOverrides({ platform_bill_trade_type: { WECHAT: '支付宝支付' } });
eq(dictLabel('platform_bill_trade_type', 'WECHAT'), '微信支付', '账单渠道覆盖不生效');
clearDictOverrides();
eq(actorDisplayName({}), '系统', '无信息系统');
eq(actorDisplayName({ userId: 9 }), '账号 9', '账号兜底');

console.log('shared-dict dict.spec: 全部通过');
