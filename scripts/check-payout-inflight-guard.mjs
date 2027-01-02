#!/usr/bin/env node
/**
 * 门禁（⑤ 提现设置）：收款账户「在途守卫 + 仅商户管理员双查 + 掩码不出明文」契约。
 *
 * 背景（2026-12-31 P1 第二批实查根因）：
 *   现有打款 `MerchantWithdrawService.resolveSnapshotAccount` 回查 `payout_account` 实时密文出款：
 *   - 只改 accountNo 不改户名/渠道 ⇒ 在途提现的钱会被打去新账号（回调 expectedOpenid 也读新账号）；
 *   - 改户名/换渠道/停用 ⇒ 触发打款前一致性/ACTIVE 检查，把在途单判失败解冻。
 *   用户拍板口径：账户被在途提现（PENDING_REVIEW/APPROVED/PAYING）引用时，拒绝修改字段与停用（409），
 *   并且在账户行锁（FOR UPDATE）内复核在途计数，与申请侧行锁互斥消除 TOCTOU。
 *
 * 判据（注释/字符串花括号等长掩码后做方法体切片，防注释干扰假绿）：
 *   1. PayoutAccountService.update / disableWithVersion：必须行锁 requireOwnedForUpdate + 在途守卫
 *      requireNoInFlightWithdrawals + 条件 CAS 更新（updateWithVersion / disableWithVersion），
 *      禁止退回无条件 accountMapper.updateById；
 *      requireNoInFlightWithdrawals 必须查 countInFlightByPayoutAccountId 并抛 HttpStatus.CONFLICT。
 *   2. MerchantPayoutAccountService：create/update/setDefault/disable 四个写方法全部同时含
 *      requirePermission(..., "merchant:wallet:payout-account") + requireMerchantAdmin + 审计；
 *      整类禁止调用 resolveForPayout（商户设置接口永不解密明文）；toDto 只传 getAccountNoMask。
 *   3. MerchantPayoutAccountController：@RequiresPermissions + MerchantPortalGuard.requireAccess 双门。
 *   4. Mapper 状态一致性：countInFlightByPayoutAccountId 与 sumInTransitByMerchantAndChannel
 *      使用完全相同的三态集合（PENDING_REVIEW / APPROVED / PAYING），在途金额 SQL SUM 下推。
 *   5. 前端与登记：pages.json 注册 pages/wallet/wallet-settings；提现设置页有权限门、二次确认、
 *      showLongError、clientRequestNo 幂等号且禁止 console 打账号；WalletPage 入口可达。
 *   6. V685 权限种子：merchant:wallet:payout-account 授权语句只授 merchant / merchant_admin 角色。
 *
 * 负向夹具：scripts/check-payout-inflight-guard.test.mjs（纯内存变异，零文件残留）。
 *   node scripts/check-payout-inflight-guard.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-payout-inflight-guard]';

/** 注释替换为等长空格（保行号与偏移），并屏蔽字符串/字符字面量内的花括号干扰（返回 rawMask 保注释外原文）。 */
export function maskJavaComments(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    const ch = src[i];
    if (ch === '/' && src[i + 1] === '/') {
      while (i < src.length && src[i] !== '\n') {
        out += ' ';
        i++;
      }
    } else if (ch === '/' && src[i + 1] === '*') {
      while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) {
        out += '  ';
        i += 2;
      }
    } else if (ch === '"' || ch === "'") {
      const quote = ch;
      out += ch;
      i++;
      while (i < src.length && src[i] !== quote) {
        if (src[i] === '\\') {
          out += '  ';
          i += 2;
          continue;
        }
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) {
        out += quote;
        i++;
      }
    } else {
      out += ch;
      i++;
    }
  }
  return out;
}

/** 花括号配平提取方法体（含签名行）；找不到方法返回 null（调用方 fail-closed）。 */
export function extractMethod(src, name) {
  const masked = maskJavaComments(src);
  const re = new RegExp(`\\b${name}\\s*\\(`, 'g');
  let m;
  while ((m = re.exec(masked)) !== null) {
    // 排除调用点：向前跳过空白，检查前面的 token 不是 '.' 且后面能配到参数结束的 '{'
    const before = masked.slice(0, m.index).trimEnd();
    if (before.endsWith('.')) continue;
    let p = masked.indexOf('(', m.index);
    let depth = 0;
    while (p < masked.length) {
      if (masked[p] === '(') depth++;
      else if (masked[p] === ')') {
        depth--;
        if (depth === 0) {
          p++;
          break;
        }
      }
      p++;
    }
    const open = masked.indexOf('{', p);
    if (open < 0) continue;
    // 若括号后不是 { 而是 ; 或别的（如 lambda/语句），跳过
    if (masked.slice(p, open).trim() !== '') continue;
    let b = 0;
    let end = open;
    for (; end < masked.length; end++) {
      if (masked[end] === '{') b++;
      else if (masked[end] === '}') {
        b--;
        if (b === 0) {
          end++;
          break;
        }
      }
    }
    // 再确认方法修饰符存在（public/private/protected 或 default/构造器返回类型在声明前）
    const lineStart = masked.lastIndexOf('\n', m.index) + 1;
    const prefix = masked.slice(lineStart, m.index);
    if (/[a-zA-Z0-9_$<>?[\]]/.test(prefix) || /public|private|protected|default/.test(before)) {
      return { maskedBody: masked.slice(open, end), rawBody: src.slice(open, end), index: m.index };
    }
  }
  return null;
}

function needMethod(src, name, problems, label) {
  const hit = extractMethod(src, name);
  if (!hit) {
    problems.push(`${label}：找不到方法 ${name}（fail-closed，禁止删方法或改名绕过判据）`);
  }
  return hit ? hit.maskedBody : null;
}

function roleStatements(sql) {
  const stripped = String(sql || '')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/--[^\n]*/g, '');
  return stripped
    .split(';')
    .map((s) => s.trim())
    .filter((s) => /INSERT\s+INTO\s+ops_role_permission/i.test(s));
}

export function evaluatePayoutInflightGuard(input) {
  const problems = [];
  const {
    payoutService = '',
    merchantPayoutService = '',
    merchantController = '',
    withdrawMapper = '',
    withdrawService = '',
    pagesJsonText = '',
    walletSettingsPage = '',
    walletPageVue = '',
    migrationSql = ''
  } = input || {};

  // fail-closed 体量锚点
  if (payoutService.length < 5000) problems.push('PayoutAccountService 内容异常短，扫描锚点失效');
  if (merchantPayoutService.length < 3000)
    problems.push('MerchantPayoutAccountService 内容异常短，扫描锚点失效');
  if (withdrawMapper.length < 1000)
    problems.push('MerchantWithdrawRequestMapper 内容异常短，扫描锚点失效');

  // ── 1. PayoutAccountService 在途守卫 + CAS + 行锁 ──
  const upd = needMethod(payoutService, 'update', problems, 'PayoutAccountService');
  if (upd) {
    if (!upd.includes('requireOwnedForUpdate('))
      problems.push('PayoutAccountService.update 未走 requireOwnedForUpdate 行锁');
    if (!upd.includes('requireNoInFlightWithdrawals('))
      problems.push('PayoutAccountService.update 缺少在途守卫 requireNoInFlightWithdrawals');
    if (!upd.includes('updateWithVersion('))
      problems.push('PayoutAccountService.update 缺少乐观锁 updateWithVersion');
  }
  const disV = needMethod(payoutService, 'disableWithVersion', problems, 'PayoutAccountService');
  if (disV) {
    if (!disV.includes('requireOwnedForUpdate('))
      problems.push('disableWithVersion 未走 requireOwnedForUpdate 行锁');
    if (!disV.includes('requireNoInFlightWithdrawals('))
      problems.push('disableWithVersion 缺少在途守卫');
    if (!disV.includes('accountMapper.disableWithVersion('))
      problems.push('disableWithVersion 未走条件 CAS disableWithVersion');
    if (disV.includes('.updateById('))
      problems.push('disableWithVersion 禁止回退无条件 updateById');
  }
  const disOld = extractMethod(payoutService, 'disable');
  if (disOld && disOld.maskedBody.includes('.updateById(')) {
    problems.push('PayoutAccountService.disable 旧重载禁止直接 updateById');
  }
  const guard = needMethod(
    payoutService,
    'requireNoInFlightWithdrawals',
    problems,
    'PayoutAccountService'
  );
  if (guard) {
    if (!guard.includes('countInFlightByPayoutAccountId('))
      problems.push('requireNoInFlightWithdrawals 未查 countInFlightByPayoutAccountId');
    if (!guard.includes('HttpStatus.CONFLICT')) problems.push('在途命中未抛 HttpStatus.CONFLICT');
  }

  // ── 2. MerchantPayoutAccountService 双查 + 审计 + 脱敏 ──
  const forbiddenPlaintext = maskJavaComments(merchantPayoutService).includes('resolveForPayout(');
  if (forbiddenPlaintext)
    problems.push('MerchantPayoutAccountService 禁止调用 resolveForPayout 解密明文账号');
  for (const m of ['create', 'update', 'setDefault', 'disable']) {
    const body = needMethod(
      merchantPayoutService,
      m,
      problems,
      `MerchantPayoutAccountService.${m}`
    );
    if (!body) continue;
    if (!body.includes('permissionService.requirePermission('))
      problems.push(`MerchantPayoutAccountService.${m} 缺服务层 requirePermission`);
    if (!body.includes('requireMerchantAdmin('))
      problems.push(`MerchantPayoutAccountService.${m} 缺 requireMerchantAdmin 角色双查`);
    if (!body.includes('audit('))
      problems.push(`MerchantPayoutAccountService.${m} 缺审计 audit 调用`);
  }
  const adminFn = needMethod(
    merchantPayoutService,
    'requireMerchantAdmin',
    problems,
    'requireMerchantAdmin'
  );
  if (adminFn) {
    if (!adminFn.includes('ADMIN_ROLE_KEYS') || !adminFn.includes('HttpStatus.FORBIDDEN')) {
      problems.push('requireMerchantAdmin 未按 ADMIN_ROLE_KEYS 校验或缺 FORBIDDEN');
    }
  }
  const toDto = extractMethod(merchantPayoutService, 'toDto');
  if (!toDto) problems.push('找不到 toDto（掩码组装点）');
  else {
    if (!toDto.maskedBody.includes('getAccountNoMask()'))
      problems.push('toDto 未传 getAccountNoMask()');
    if (toDto.maskedBody.includes('getAccountNo()'))
      problems.push('toDto 禁止把实体 getAccountNo()（密文/明文源）放进响应');
    // 🔴 P1 审查修复：税号脱敏——toDto 必须经 maskTaxNo，禁止直接透传 getTaxNo()
    if (!toDto.maskedBody.includes('maskTaxNo(')) problems.push('toDto 税号必须经 maskTaxNo 脱敏');
    if (/getTaxNo\(\)\s*,/.test(toDto.maskedBody))
      problems.push('toDto 禁止直接透传 getTaxNo()（税号明文泄露）');
  }
  const maskTaxNoFn = extractMethod(merchantPayoutService, 'maskTaxNo');
  if (!maskTaxNoFn) problems.push('找不到 maskTaxNo（税号脱敏辅助，禁止删除）');

  // ── 2b. list 管理员双查 + setDefault 行锁（P1 审查修复） ──
  const listFn = needMethod(
    merchantPayoutService,
    'list',
    problems,
    'MerchantPayoutAccountService.list'
  );
  if (listFn && !listFn.includes('requireMerchantAdmin('))
    problems.push('list 缺 requireMerchantAdmin 管理员双查（收款账户列表属敏感财务信息）');
  const setDef = needMethod(
    payoutService,
    'setDefault',
    problems,
    'PayoutAccountService.setDefault'
  );
  if (setDef && !setDef.includes('requireOwnedForUpdate('))
    problems.push('setDefault 未走 requireOwnedForUpdate 行锁（并发设默认互清默认标记）');

  // ── 2c. P0：update 守卫「提交账号即变更」+ 打款前掩码快照复核 ──
  if (upd && upd.includes('nextMask.equals(account.getAccountNoMask())'))
    problems.push(
      'P0：update 在途守卫禁止用「掩码变化」当账号变更判据（同尾号换账号掩码相同会绕过），必须提交账号即触发守卫（|| hasNewNo）'
    );
  if (upd && !/\|\|\s*hasNewNo/.test(upd))
    problems.push('P0：update fieldsChanged 判定缺 || hasNewNo（提交新账号必须触发在途守卫）');
  const snapAcc = needMethod(
    withdrawService,
    'resolveSnapshotAccount',
    problems,
    'MerchantWithdrawService.resolveSnapshotAccount'
  );
  if (snapAcc) {
    if (!snapAcc.includes('getPayeeAccountNoMask()'))
      problems.push(
        'P0：打款快照解析缺 payeeAccountNoMask 掩码复核（第二道防线，防未来编辑路径漏守卫）'
      );
    if (!snapAcc.includes('getAccountNoMask()'))
      problems.push('P0：打款快照解析缺账户当前掩码比对');
  }

  // ── 3. 控制器权限注解 + 门户准入闸 ──
  const ctrlMasked = maskJavaComments(merchantController);
  if (!ctrlMasked.includes('@RequiresPermissions'))
    problems.push('MerchantPayoutAccountController 缺 @RequiresPermissions');
  if ((ctrlMasked.match(/portalGuard\.requireAccess\(/g) || []).length < 5) {
    problems.push('MerchantPayoutAccountController portalGuard.requireAccess 覆盖不足 5 个端点');
  }

  // ── 4. Mapper 三态一致 + SUM 下推 ──
  const cnt = needMethod(
    withdrawMapper,
    'countInFlightByPayoutAccountId',
    problems,
    'withdrawMapper.countInFlight'
  );
  const sumRaw = /sumInTransitByMerchantAndChannel/.test(withdrawMapper)
    ? withdrawMapper.slice(
        Math.max(0, withdrawMapper.indexOf('sumInTransitByMerchantAndChannel') - 1600),
        withdrawMapper.indexOf('sumInTransitByMerchantAndChannel') + 60
      )
    : '';
  for (const st of ['PENDING_REVIEW', 'APPROVED', 'PAYING']) {
    if (cnt && !withdrawMapper.includes(st)) problems.push(`Mapper 缺在途状态 ${st}`);
    if (!sumRaw.includes(st)) problems.push(`sumInTransitByMerchantAndChannel SQL 缺状态 ${st}`);
  }
  // 🔴 P1 审查修复：FAILED 待重试（已登记备付自动重试）必须纳入在途口径——备付重试
  //    调度器会复用同一 payoutAccountId 重新打款，改账号会改重试目标，守卫与渠道在途同拦。
  const cntSlice = withdrawMapper.slice(
    Math.max(0, withdrawMapper.indexOf('default long countInFlightByPayoutAccountId')),
    Math.max(0, withdrawMapper.indexOf('default long countInFlightByPayoutAccountId')) + 1800
  );
  if (!cntSlice || !cntSlice.includes('"FAILED"'))
    problems.push('countInFlightByPayoutAccountId 缺 FAILED 待重试口径（备付重试复用原账户打款）');
  // 🔴 复审①收紧：FAILED 只排除 channelRejected，禁按 last_payout_block_reason 过滤
  //    （人工重试的 FAILED 没有 blockReason 登记，按它过滤会把人工重试漏出守卫）。
  if (cntSlice && !cntSlice.includes('getChannelRejected, true'))
    problems.push('countInFlightByPayoutAccountId FAILED 必须只排除 channelRejected=true');
  if (cntSlice && cntSlice.includes('getLastPayoutBlockReason'))
    problems.push(
      'countInFlightByPayoutAccountId 禁止按 LastPayoutBlockReason 过滤（人工重试 FAILED 也算在途）'
    );
  if (!sumRaw.includes('channel_rejected IS DISTINCT FROM TRUE'))
    problems.push('sumInTransitByMerchantAndChannel SQL 必须排除 channel_rejected=true');
  if (sumRaw.includes('last_payout_block_reason'))
    problems.push(
      'sumInTransitByMerchantAndChannel SQL 禁止按 last_payout_block_reason 过滤（与守卫同口径）'
    );
  if (!/SUM\s*\(/i.test(sumRaw))
    problems.push('sumInTransitByMerchantAndChannel 未用 SQL SUM 下推聚合');

  // ── 5. 前端页面与注册 ──
  let pagesOk = false;
  try {
    const pj = JSON.parse(pagesJsonText);
    for (const sp of pj.subPackages || []) {
      if (
        sp.root === 'pages/wallet' &&
        (sp.pages || []).some((p) => p.path === 'wallet-settings')
      ) {
        pagesOk = true;
      }
    }
  } catch {
    problems.push('pages.json 解析失败');
  }
  if (!pagesOk) problems.push('pages.json 未在 pages/wallet 分包注册 wallet-settings 页面');

  if (walletSettingsPage.length < 2000) problems.push('wallet-settings.vue 内容异常短');
  if (!walletSettingsPage.includes('merchant:wallet:payout-account'))
    problems.push('wallet-settings.vue 缺 merchant:wallet:payout-account 权限门');
  // 🔴 复审⑦：逐动作函数切片收紧——每个写动作独立提取函数体核查确认/busy，提取失败即红
  // （防整文件 includes 判据被「别处出现关键字」兜底假绿）。
  const needVueFn = (name, label) => {
    const body = extractVueFunction(walletSettingsPage, name);
    if (!body) problems.push(`${label}：找不到函数 ${name}（fail-closed，禁止删改函数名绕过判据）`);
    return body;
  };
  const withConfirmFn = needVueFn('withConfirm', 'wallet-settings.vue');
  if (withConfirmFn) {
    if (!withConfirmFn.includes('confirmPending.value = true'))
      problems.push('withConfirm 必须置位 confirmPending（确认弹窗期间门闩）');
    if (!withConfirmFn.includes('finally'))
      problems.push('withConfirm 必须 finally 释放 confirmPending（取消确认后恢复交互）');
  }
  const saveFn = needVueFn('saveForm', 'wallet-settings.vue');
  if (saveFn) {
    if (!saveFn.includes('withConfirm('))
      problems.push('saveForm（新增/编辑保存）缺 withConfirm 二次确认（资金敏感写操作）');
    if (!saveFn.includes('busy.value = true'))
      problems.push('saveForm 缺 busy 门闩（执行期防重复提交）');
    if (!saveFn.includes('if (busy.value) return;'))
      problems.push('saveForm 入口缺 busy 检查（防连点重复提交）');
  }
  const setDefFn = needVueFn('onSetDefault', 'wallet-settings.vue');
  if (setDefFn && !setDefFn.includes('withConfirm('))
    problems.push('onSetDefault 缺 withConfirm 二次确认');
  const disableFn = needVueFn('onDisable', 'wallet-settings.vue');
  if (disableFn && !disableFn.includes('withConfirm('))
    problems.push('onDisable 缺 withConfirm 二次确认');
  const pickFn = needVueFn('onMerchantPick', 'wallet-settings.vue');
  if (pickFn) {
    if (!pickFn.includes('confirmPending.value'))
      problems.push('onMerchantPick 未拦 confirmPending（确认弹窗期间切商户会读串上下文）');
    if (!pickFn.includes('busy.value'))
      problems.push('onMerchantPick 未拦 busy（执行期切商户会读串上下文）');
  }
  const chanFn = needVueFn('onChannelChange', 'wallet-settings.vue');
  if (chanFn && !chanFn.includes("formNo.value = ''"))
    problems.push('onChannelChange 换渠道必须清空 formNo 强制重填账号（密文 AAD 绑定渠道）');
  // 🔴 复审⑦：管理员角色授权白名单——ADMIN_ROLE_KEYS 必须恰为 {merchant, merchant_admin}，
  // 误授普通店员（merchant_staff）等角色必须判红。
  const adminKeysLine = (merchantPayoutService.match(/ADMIN_ROLE_KEYS\s*=\s*Set\.of\(([^)]*)\)/) ||
    [])[1];
  if (!adminKeysLine) {
    problems.push('找不到 ADMIN_ROLE_KEYS 定义（fail-closed，禁止删除角色白名单）');
  } else {
    const roles = adminKeysLine
      .split(',')
      .map((x) => x.trim().replace(/"/g, ''))
      .filter(Boolean);
    const allowed = ['merchant', 'merchant_admin'];
    if (roles.length !== allowed.length || roles.some((r) => !allowed.includes(r))) {
      problems.push(
        `ADMIN_ROLE_KEYS 白名单必须恰为 {${allowed.join(', ')}}，实际 {${roles.join(', ')}}（误授店员/其他角色会放大收款账户权限）`
      );
    }
  }
  if (!walletSettingsPage.includes('showLongError('))
    problems.push('wallet-settings.vue 缺 showLongError 长拒绝原因展示');
  if (!walletSettingsPage.includes('clientRequestNo'))
    problems.push('wallet-settings.vue 缺 clientRequestNo 幂等号');
  if (/console\.(log|info|warn|error)\s*\(/.test(walletSettingsPage))
    problems.push('wallet-settings.vue 禁止 console 输出（防泄露敏感信息）');

  if (
    !walletPageVue.includes('payout-settings-link') ||
    !walletPageVue.includes('/pages/wallet/wallet-settings')
  ) {
    problems.push('WalletPage.vue 提现设置入口或路由跳转缺失');
  }

  // ── 6. V685 权限最小授权 ──
  const grantStmts = roleStatements(migrationSql).filter((s) =>
    s.includes("'merchant:wallet:payout-account'")
  );
  if (grantStmts.length === 0)
    problems.push('V685 未给 merchant:wallet:payout-account 写角色授权 INSERT');
  for (const stmt of grantStmts) {
    if (!stmt.includes("'merchant'") || !stmt.includes("'merchant_admin'")) {
      problems.push(
        `V685 merchant:wallet:payout-account 授权未限定 merchant/merchant_admin：${stmt.slice(0, 120)}`
      );
    }
    for (const bad of ['merchant_staff', 'replenisher', 'finance', 'merchant_operator']) {
      if (stmt.includes(`'${bad}'`))
        problems.push(`V685 merchant:wallet:payout-account 越界授予角色 ${bad}`);
    }
  }

  return problems;
}

export function loadRealSources() {
  const read = (rel) => {
    const p = join(ROOT, rel);
    if (!existsSync(p)) throw new Error(`缺少必需文件：${rel}`);
    return readFileSync(p, 'utf8');
  };
  return {
    payoutService: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/PayoutAccountService.java'
    ),
    merchantPayoutService: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantPayoutAccountService.java'
    ),
    merchantController: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/api/MerchantPayoutAccountController.java'
    ),
    withdrawMapper: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/mapper/MerchantWithdrawRequestMapper.java'
    ),
    withdrawService: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantWithdrawService.java'
    ),
    pagesJsonText: read('clients/merchant-mp/src/pages.json'),
    walletSettingsPage: read('clients/merchant-mp/src/pages/wallet/wallet-settings.vue'),
    walletPageVue: read('clients/merchant-mp/src/components/WalletPage.vue'),
    migrationSql: read(
      'services/trade-service/src/main/resources/db/migration/V685__payout_account_settings_and_order_correction.sql'
    )
  };
}

/** Vue script 内函数体提取：先配平参数括号（TS 类型标注里可能有 { }），再配平函数体花括号。 */
export function extractVueFunction(src, name) {
  const anchor = src.indexOf(`function ${name}(`);
  if (anchor < 0) return '';
  const parenOpen = src.indexOf('(', anchor);
  let parenDepth = 0;
  let bodyOpen = -1;
  for (let i = parenOpen; i < src.length; i++) {
    const ch = src[i];
    if (ch === '(') parenDepth++;
    else if (ch === ')') {
      parenDepth--;
      if (parenDepth === 0) {
        bodyOpen = src.indexOf('{', i);
        break;
      }
    }
  }
  if (bodyOpen < 0) return '';
  let depth = 0;
  for (let i = bodyOpen; i < src.length; i++) {
    const ch = src[i];
    if (ch === '{') depth++;
    else if (ch === '}') {
      depth--;
      if (depth === 0) return src.slice(anchor, i + 1);
    }
  }
  return '';
}

export function formatReport(problems) {
  return problems.length === 0
    ? `${TAG} OK：⑤ 收款账户在途守卫（行锁+CAS+FAILED 待重试口径+提交账号即变更+打款前掩码复核）、管理员双查+税号脱敏+审计、掩码不出明文、前端二次确认门闩与 V685 最小授权全部满足`
    : `${TAG} FAIL：\n  - ${problems.join('\n  - ')}`;
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  let problems;
  try {
    problems = evaluatePayoutInflightGuard(loadRealSources());
  } catch (e) {
    console.error(`${TAG} FAIL（异常即失败）: ${e.message}`);
    process.exit(1);
  }
  if (problems.length > 0) {
    console.error(formatReport(problems));
    process.exit(1);
  }
  console.log(formatReport(problems));
}
