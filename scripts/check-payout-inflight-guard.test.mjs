import assert from 'node:assert/strict';
import {
  evaluatePayoutInflightGuard,
  extractMethod,
  loadRealSources
} from './check-payout-inflight-guard.mjs';

let passed = 0;
const cases = [];
function test(name, fn) {
  cases.push({ name, fn });
}

test('注入：P0 恢复「掩码变化」旧守卫判据（同尾号换账号绕过）判红', () => {
  const bad = clone();
  bad.payoutService = mutatePayoutAccountBody(
    bad.payoutService,
    'update',
    '|| hasNewNo;',
    '|| (hasNewNo && !nextMask.equals(account.getAccountNoMask()));'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('掩码变化') || x.includes('|| hasNewNo')),
    JSON.stringify(problems)
  );
});

test('注入：打款快照解析去掉掩码复核（第二道防线）判红', () => {
  const bad = clone();
  bad.withdrawService = bad.withdrawService
    .split('request.getPayeeAccountNoMask()')
    .join('request.getPayeeAccountNoMaskDisabled()');
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('掩码复核')),
    JSON.stringify(problems)
  );
});

test('注入：countInFlight 去掉 FAILED 待重试口径判红', () => {
  const bad = clone();
  // 全局移除 FAILED 状态字面量（等效恢复旧三态口径），任何兜底文本都拦不住判红
  bad.withdrawMapper = bad.withdrawMapper.split('"FAILED"').join('"FAIL_ED"');
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('FAILED 待重试口径') || x.includes('必须含 FAILED')),
    JSON.stringify(problems)
  );
});

test('注入：list 去掉管理员双查判红', () => {
  const bad = clone();
  bad.merchantPayoutService = mutatePayoutAccountBody(
    bad.merchantPayoutService,
    'list',
    'requireMerchantAdmin(userId);',
    '// requireMerchantAdmin(userId);'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('list 缺 requireMerchantAdmin')),
    JSON.stringify(problems)
  );
});

test('注入：toDto 税号恢复明文透传判红', () => {
  const bad = clone();
  bad.merchantPayoutService = mutatePayoutAccountBody(
    bad.merchantPayoutService,
    'toDto',
    'maskTaxNo(a.getTaxNo())',
    'a.getTaxNo()'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('税号')),
    JSON.stringify(problems)
  );
});

test('注入：setDefault 回退无行锁判红', () => {
  const bad = clone();
  bad.payoutService = mutatePayoutAccountBody(
    bad.payoutService,
    'setDefault',
    'requireOwnedForUpdate(ownerType, ownerId, accountId)',
    'requireOwned(ownerType, ownerId, accountId)'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('setDefault 未走 requireOwnedForUpdate')),
    JSON.stringify(problems)
  );
});

test('注入：onMerchantPick 去掉 confirmPending 门闩判红（Vue 函数切片）', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage.replace(
    'if (busy.value || confirmPending.value) return;',
    'if (busy.value) return;'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('onMerchantPick 未拦 confirmPending')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ 删保存确认（saveForm 移除 withConfirm）判红', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage.replace(
    'const confirmOk = await withConfirm({',
    'const confirmOk = true; void 0;'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('saveForm') && x.includes('withConfirm')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ 删 busy 门闩（saveForm 移除 busy.value = true）判红', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage.replace(
    '  if (!confirmOk) return;\n  busy.value = true;',
    '  if (!confirmOk) return;'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('saveForm 缺 busy 门闩')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ withConfirm 函数改名（定义消失）判红', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage.replace(
    'async function withConfirm(',
    'async function withConfirmRenamed('
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('找不到函数 withConfirm')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ 三处确认全部删除（保存/设默认/停用）各判红', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage
    .split('const confirmOk = await withConfirm({')
    .join('const confirmOk = true; void 0;')
    .split('const ok = await withConfirm({')
    .join('const ok = true; void 0;');
  const problems = evaluatePayoutInflightGuard(bad);
  for (const frag of ['saveForm', 'onSetDefault', 'onDisable']) {
    assert.ok(
      problems.some((x) => x.includes(frag) && x.includes('withConfirm')),
      `缺 ${frag} 确认判红：${JSON.stringify(problems)}`
    );
  }
});

test('注入：复审⑦ ADMIN_ROLE_KEYS 误授店员角色判红', () => {
  const bad = clone();
  bad.merchantPayoutService = bad.merchantPayoutService.replace(
    'ADMIN_ROLE_KEYS = Set.of("merchant", "merchant_admin")',
    'ADMIN_ROLE_KEYS = Set.of("merchant", "merchant_admin", "merchant_staff")'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('ADMIN_ROLE_KEYS 白名单')),
    JSON.stringify(problems)
  );
});

test('注入：复审⑦ onMerchantPick 去掉 busy 拦截判红', () => {
  const bad = clone();
  bad.walletSettingsPage = bad.walletSettingsPage.replace(
    'if (busy.value || confirmPending.value) return;',
    'if (confirmPending.value) return;'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('onMerchantPick 未拦 busy')),
    JSON.stringify(problems)
  );
});

test('注入：onChannelChange 去掉强制清空账号判红', () => {
  const bad = clone();
  // onChannelChange 末尾的清空语句后紧跟函数结束（全文件唯一形态），删除它即变异
  const before = bad.walletSettingsPage;
  bad.walletSettingsPage = bad.walletSettingsPage.replace("formNo.value = '';\n}", '}');
  assert.notEqual(before, bad.walletSettingsPage, 'fixture must actually mutate');
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((x) => x.includes('onChannelChange 换渠道必须清空 formNo')),
    JSON.stringify(problems)
  );
});

// 纯内存变异：深拷贝真实仓库文本（不碰任何磁盘文件，保证零残留）
const base = loadRealSources();
const clone = () => ({ ...base });

function mutatePayoutAccountBody(src, methodName, from, to) {
  const m = extractMethod(src, methodName);
  assert.ok(m, `fixture method ${methodName} must exist`);
  const start = src.indexOf('{', m.index);
  const body = src.slice(start, start + m.rawBody.length);
  assert.ok(body.includes(from), `fixture slice ${methodName} must contain ${from}`);
  return src.slice(0, start) + body.replace(from, to) + src.slice(start + m.rawBody.length);
}

test('真实仓库源码基线通过（0 违规）', () => {
  assert.deepEqual(evaluatePayoutInflightGuard(base), []);
});

test('注入：update 去掉在途守卫判红，且同文件别处注释写 isOffShelf 字样不兜底', () => {
  const bad = clone();
  bad.payoutService = mutatePayoutAccountBody(
    bad.payoutService,
    'update',
    'requireNoInFlightWithdrawals(ownerType, accountId);',
    '// requireNoInFlightWithdrawals(ownerType, accountId);'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('update 缺少在途守卫')),
    JSON.stringify(problems)
  );
});

test('注入：disableWithVersion 回退无条件 updateById 判红', () => {
  const bad = clone();
  bad.payoutService = mutatePayoutAccountBody(
    bad.payoutService,
    'disableWithVersion',
    'int updated = accountMapper.disableWithVersion(accountId, baseVersion, operatorId, now);',
    'int updated = 1; accountMapper.updateById(account);'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('禁止回退无条件 updateById')),
    JSON.stringify(problems)
  );
});

test('注入：delete 端点漏 requireMerchantAdmin 双查判红', () => {
  const bad = clone();
  bad.merchantPayoutService = mutatePayoutAccountBody(
    bad.merchantPayoutService,
    'disable',
    'requireMerchantAdmin(userId);',
    '// removed admin check'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('disable 缺 requireMerchantAdmin')),
    JSON.stringify(problems)
  );
});

test('注入：toDto 返回 getAccountNo() 或调用 resolveForPayout 判红', () => {
  const bad = clone();
  bad.merchantPayoutService = bad.merchantPayoutService.replace(
    'a.getAccountNoMask(), a.getBankName()',
    'a.getAccountNo(), a.getBankName()'
  );
  let problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('getAccountNo()')),
    JSON.stringify(problems)
  );

  const bad2 = clone();
  bad2.merchantPayoutService = bad2.merchantPayoutService.replace(
    'private static PayoutAccountDto toDto(',
    'private void dec(PayoutAccountService s) { s.resolveForPayout(null); }\n    private static PayoutAccountDto toDto('
  );
  problems = evaluatePayoutInflightGuard(bad2);
  assert.ok(
    problems.some((p) => p.includes('resolveForPayout')),
    JSON.stringify(problems)
  );
});

test('注入：控制器去掉 MerchantPortalGuard 双门判红', () => {
  const bad = clone();
  bad.merchantController = bad.merchantController.replaceAll(
    'portalGuard.requireAccess(userId);',
    ''
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('portalGuard.requireAccess')),
    JSON.stringify(problems)
  );
});

test('注入：pages.json 去掉 wallet-settings 登记判红', () => {
  const bad = clone();
  bad.pagesJsonText = bad.pagesJsonText.replace(
    '"path": "wallet-settings"',
    '"path": "wallet-renamed-away"'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('未在 pages/wallet 分包注册 wallet-settings')),
    JSON.stringify(problems)
  );
});

test('注入：V685 把账户管理权限误授普通店员角色判红', () => {
  const bad = clone();
  bad.migrationSql = bad.migrationSql.replace(
    "WHERE r.role_key IN ('merchant', 'merchant_admin')",
    "WHERE r.role_key IN ('merchant', 'merchant_admin', 'merchant_staff')"
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('越界授予角色 merchant_staff')),
    JSON.stringify(problems)
  );
});

test('fail-closed：关键方法被整体删除判红', () => {
  const bad = clone();
  bad.payoutService = bad.payoutService.replace(
    'requireNoInFlightWithdrawals(String ownerType, long accountId)',
    'renamedGuardAway(String ownerType, long accountId)'
  );
  const problems = evaluatePayoutInflightGuard(bad);
  assert.ok(
    problems.some((p) => p.includes('requireNoInFlightWithdrawals')),
    JSON.stringify(problems)
  );
});

for (const { name, fn } of cases) {
  fn();
  passed++;
  console.log(`  ok ${passed} - ${name}`);
}
console.log(`[check-payout-inflight-guard.test] ${passed}/${cases.length} 通过`);
