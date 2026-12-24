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
  auditTargetLabel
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

console.log('shared-dict dict.spec: 全部通过');
