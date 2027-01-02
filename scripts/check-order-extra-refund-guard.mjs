#!/usr/bin/env node
/**
 * 门禁（④ 订单纠错面）：额外退款可退上限 / 原幂等键续跑 / 在途未决阻断 / 二次确认与权限最小化。
 *
 * 背景（2026-12-31 P1 第二批接手时抓出的 StepCode 初稿两处资金隐患）：
 *   ① 上限写成 `totalAmountCents - refundedCents - sumSucceededExtraRefund`：但 `refundOrder` 成功后
 *      本身会累加订单 `refunded_cents` / COMPLETED REFUND 流水（MA-300），第二笔起把历史额外退款
 *      **减了两遍**（且未扣正常退款口径不一致）。正解：与支付层 `prepareOrderRefund` 同源用
 *      `netCompletedCents`（已扣全部 COMPLETED 退款），且禁止静默 Math.min 截断；
 *   ② 每次失败换新 requestNo / 随机 correctionNo 当渠道退款幂等键：网络超时或「状态未确认」后换号
 *      重试会生成**新的渠道退款单号**双退。正解：幂等键由 `orderId + clientRequestNo` 确定性 SHA-256
 *      派生，同参 FAILED/PENDING 在原行重开 CAS 续跑复用原 `refundIdemKey`，且拒绝在
 *      `REFUND_INITIATED`/`REFUND_PROCESSING` 在途痕迹存在时新发起。
 *   另：UnpaidOrderService.remind 冷却跳过返回 `notified=false` 不抛异常，禁把未送达记成成功；
 *      关单必须走 UnpaidOrderService.cancel 既有守卫，禁直接 setStatus('CANCELLED')。
 *
 * 负向夹具：scripts/check-order-extra-refund-guard.test.mjs（纯内存变异，零文件残留）。
 *   node scripts/check-order-extra-refund-guard.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { extractMethod, maskJavaComments } from './check-payout-inflight-guard.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-order-extra-refund-guard]';

function need(src, name, problems) {
  const hit = extractMethod(src, name);
  if (!hit) problems.push(`找不到方法 ${name}（fail-closed，禁止删改方法名绕过判据）`);
  return hit;
}

function roleGrantStatements(sql) {
  return String(sql || '')
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/--[^\n]*/g, '')
    .split(';')
    .map((s) => s.trim())
    .filter((s) => /INSERT\s+INTO\s+ops_role_permission/i.test(s));
}

export function evaluateOrderExtraRefundGuard(input) {
  const problems = [];
  const {
    serviceSrc = '',
    controllerSrc = '',
    migrationSql = '',
    dtoSrc = '',
    riskControlSrc = '',
    adminEndpointsSrc = '',
    adminMenuSrc = '',
    adminRouterSrc = '',
    adminViewSrc = ''
  } = input || {};

  if (serviceSrc.length < 10000)
    problems.push('MerchantOrderCorrectionService 内容异常短（<10000），扫描锚点失效');
  if (controllerSrc.length < 1000)
    problems.push('MerchantOrderCorrectionController 内容异常短，扫描锚点失效');

  // 全文件禁止引用重复扣减辅助（历史上 sumSucceededExtraRefund 曾为上限组件）
  if (maskJavaComments(serviceSrc).includes('sumSucceededExtraRefund')) {
    problems.push(
      '禁止再引用 sumSucceededExtraRefund 计算可退上限（支付流水 netCompletedCents 已扣过历史退款，再减即双扣）'
    );
  }

  const extra = need(serviceSrc, 'extraRefund', problems);
  if (extra) {
    const m = extra.maskedBody;
    if (
      !m.includes('permissionService.requirePermission(') ||
      !extra.rawBody.includes('"ops:order-correction:refund"')
    ) {
      problems.push('extraRefund 缺少 ops:order-correction:refund 服务层权限校验');
    }
    // 🔴 P1 审查修复：权限码之外必须加平台超管角色硬校验（权限码可能被误配给其他角色）
    if (!m.includes('requireSuperAdmin('))
      problems.push('extraRefund 缺 requireSuperAdmin 平台超管角色硬校验（仅权限码不算双检）');
    if (!m.includes('requireConfirm(')) problems.push('extraRefund 缺少 requireConfirm 二次确认');
    if (!m.includes('requireOrderScope('))
      problems.push('extraRefund 缺少 requireOrderScope 归属校验');
    if (!m.includes('withOrderLock(')) problems.push('extraRefund 缺少 withOrderLock 订单级串行锁');
    if (!m.includes('requireSameIntent('))
      problems.push('extraRefund 缺少同键异参复核 requireSameIntent');
    if (!m.includes('netCompletedCents('))
      problems.push('extraRefund 未以支付流水 netCompletedCents 为可退上限');
    // 🔴 P1 ④ 拆腿重试按剩余校验：余额腿落账后净额变小，同键重试须按「本 intent 已退部分」折算
    if (!m.includes('remainingToRefund'))
      problems.push('extraRefund 缺 remainingToRefund 剩余校验（拆腿重试会误判超上限卡死）');
    if (!m.includes('completedRefundCentsForIntent('))
      problems.push('extraRefund 成功判定必须以本键流水合计 completedRefundCentsForIntent 为准');
    // 🔴 P1 ③ 禁止订单级 delta 恰好相等误判成功（并发他键部分退款会干扰 delta）
    if (/delta\s*==\s*amountCents/.test(m))
      problems.push(
        'extraRefund 禁止用订单级 delta == amountCents 判定成功（并发部分退款会使 delta 误判），成功判定以本键 COMPLETED 流水为准'
      );
    if (!m.includes('countUnresolvedRefunds('))
      problems.push(
        'extraRefund 缺少 countUnresolvedRefunds 在途未决阻断（REFUND_INITIATED/REFUND_PROCESSING）'
      );
    if (!m.includes('completedOpByKey('))
      problems.push('extraRefund 缺少 completedOpByKey 崩溃后流水对账补标分支');
    if (!/refundOrder\s*\([^;]*refundIdemKey/s.test(m)) {
      problems.push('extraRefund 调 refundOrder 必须传确定性派生的 refundIdemKey（禁用随机号）');
    }
    if (m.includes('UUID.randomUUID') || m.includes('UUID.random')) {
      problems.push('extraRefund 方法内禁止用 UUID 随机生成渠道退款幂等键（换号重试=双退风险）');
    }
    if (/settlementService|settlementBill|rewriteSettlement|recalcSettlement/i.test(m)) {
      problems.push('extraRefund 禁止改写历史结算/分账（不改历史结算纪律）');
    }
  }
  // 🔴 P1 ③② 本键流水合计辅助：基键 + ":BALANCE" 余额腿键（组合单余额腿在 prepare 内落账）
  const intentFn = need(serviceSrc, 'completedRefundCentsForIntent', problems);
  if (intentFn && !intentFn.maskedBody.includes('PayChannels.BALANCE')) {
    problems.push('completedRefundCentsForIntent 必须把余额腿键（:BALANCE）并入本键口径');
  }

  const idemKeyFn = need(serviceSrc, 'extraRefundIdemKey', problems);
  if (
    idemKeyFn &&
    (!idemKeyFn.maskedBody.includes('MessageDigest.getInstance(') ||
      !idemKeyFn.rawBody.includes('SHA-256'))
  ) {
    problems.push('extraRefundIdemKey 必须使用 SHA-256 确定性派生（禁止随机或递增随机源）');
  }

  const remind = need(serviceSrc, 'remindUnpaid', problems);
  if (remind) {
    const m = remind.maskedBody;
    for (const req of [
      'requirePermission(',
      'requireConfirm(',
      'requireOrderScope(',
      'withOrderLock('
    ]) {
      if (!m.includes(req)) problems.push(`remindUnpaid 缺少 ${req}`);
    }
    if (!m.includes('.notified()') || !m.includes('markFailure(')) {
      problems.push(
        'remindUnpaid 必须检查 result.notified() 并在未送达（冷却/未绑微信）时 markFailure，禁止假成功'
      );
    }
  }

  const close = need(serviceSrc, 'closeOrder', problems);
  if (close) {
    const m = close.maskedBody;
    for (const req of [
      'requirePermission(',
      'requireConfirm(',
      'requireOrderScope(',
      'withOrderLock('
    ]) {
      if (!m.includes(req)) problems.push(`closeOrder 缺少 ${req}`);
    }
    if (!m.includes('unpaidOrderService.cancel('))
      problems.push('closeOrder 必须复用 UnpaidOrderService.cancel 既有资金/库存/券守卫');
    if (m.includes('.setStatus(') || m.includes('orderMapper.updateById(')) {
      problems.push('closeOrder 禁止绕过 UnpaidOrderService.cancel 直接 setStatus/updateById 关单');
    }
    // 🔴 复审⑤收紧：订单已 CANCELLED ⇒ 首次与同号重试一律 409 明示（关单动作未发生，
    //    标成功即假功；cancel 是单事务原子操作，无崩溃恢复对账分支）。文案在字符串
    //    字面量里，掩码体看不到，须查 rawBody。附带拉黑未执行不得报成功。
    if (
      !close.rawBody.includes('"CANCELLED".equals(freshStatus)') ||
      !close.rawBody.includes('未执行任何关单或拉黑动作')
    ) {
      problems.push(
        'closeOrder 缺「已 CANCELLED ⇒ 一律 409 明示（首次与同号重试都不得标 SUCCEEDED）」分支'
      );
    }
    if (!m.includes('blacklistExecuted') || !close.rawBody.includes('附带拉黑未执行')) {
      problems.push('closeOrder 缺「附带拉黑未执行 ⇒ 409 不记成功」分支（复审⑤）');
    }
  }

  // 🔴 P1 审查修复：拉黑到期取 max 不缩短（RiskControlService.addBlacklist 行锁内比较）
  const addBl = need(riskControlSrc, 'addBlacklist', problems);
  if (addBl) {
    if (!addBl.maskedBody.includes('effectiveExpiresAt'))
      problems.push('addBlacklist 缺 effectiveExpiresAt 取 max 逻辑（不得直接覆盖缩短既有到期日）');
    if (!addBl.maskedBody.includes('existing.getExpiresAt()'))
      problems.push('addBlacklist 必须与 existing.getExpiresAt() 比较取较晚到期');
  }

  const bl = need(serviceSrc, 'blacklistUser', problems);
  if (bl) {
    const m = bl.maskedBody;
    for (const req of [
      'requirePermission(',
      'requireConfirm(',
      'requireOrderScope(',
      'withOrderLock('
    ]) {
      if (!m.includes(req)) problems.push(`blacklistUser 缺少 ${req}`);
    }
    if (!m.includes('riskAdminService.addBlacklist('))
      problems.push('blacklistUser 必须复用 riskAdminService.addBlacklist');
  }

  // 控制器权限双门（注解层）
  const ctrlMasked = maskJavaComments(controllerSrc);
  const postCount = (ctrlMasked.match(/@PostMapping\b/g) || []).length;
  const reqPermCount = (ctrlMasked.match(/@RequiresPermissions\b/g) || []).length;
  if (postCount !== 4)
    problems.push(
      `控制器 @PostMapping 数量预期 4（extra-refund/close/remind/blacklist），实际 ${postCount}`
    );
  if (reqPermCount < 5)
    problems.push(`控制器 @RequiresPermissions 数量预期 ≥5（1 读 + 4 写），实际 ${reqPermCount}`);
  if (!controllerSrc.includes('/api/v2/ops/admin/order-corrections')) {
    problems.push('控制器 RequestMapping 前缀预期 /api/v2/ops/admin/order-corrections');
  }

  // V685 最小权限：ops:order-correction:refund 仅授 admin 角色
  const grants = roleGrantStatements(migrationSql).filter((s) =>
    s.includes("'ops:order-correction:refund'")
  );
  if (grants.length === 0) problems.push('V685 未找到 ops:order-correction:refund 的角色授权语句');
  for (const stmt of grants) {
    if (!/role_key\s*=\s*'admin'/.test(stmt)) {
      problems.push(
        `ops:order-correction:refund 授权语句必须限定 role_key = 'admin'（最小权限），实际：${stmt.slice(0, 140)}`
      );
    }
  }

  // ④ 前端跨文件接线契约：路由/菜单/端点与后端 @RequestMapping 对齐，页面用 CrudTable + 二次确认 + 分权限按钮
  if (adminViewSrc.length < 3000) {
    problems.push('OrderCorrectionsView.vue 内容异常短或缺失（④ 前端页面未就位）');
  } else {
    if (
      !adminRouterSrc.includes("path: 'order-corrections'") ||
      !adminRouterSrc.includes('OrderCorrectionsView.vue')
    ) {
      problems.push('admin router 未注册 order-corrections 路由指向 OrderCorrectionsView.vue');
    }
    if (
      !adminMenuSrc.includes("path: '/order-corrections'") ||
      !adminMenuSrc.includes("perm: 'ops:order-correction:list'")
    ) {
      problems.push('admin menu.ts 未登记 /order-corrections 且权限码非 ops:order-correction:list');
    }
    for (const key of [
      'orderCorrections',
      'orderCorrectionExtraRefund',
      'orderCorrectionClose',
      'orderCorrectionRemind',
      'orderCorrectionBlacklist'
    ]) {
      if (!adminEndpointsSrc.includes(`${key}:`)) problems.push(`AdminEndpoints 缺 ${key}`);
    }
    if (!adminViewSrc.includes('<CrudTable') || /<el-table[\s>]/.test(adminViewSrc)) {
      problems.push('OrderCorrectionsView 必须使用 CrudTable 且不得直接写裸 <el-table>');
    }
    if (
      !adminViewSrc.includes('confirmDanger({') ||
      !adminViewSrc.includes('resolveClientRequestNo(')
    ) {
      problems.push(
        'OrderCorrectionsView 必须走 confirmDanger 二次确认并复用幂等键决策 resolveClientRequestNo'
      );
    }
    for (const code of [
      'ops:order-correction:refund',
      'ops:order:cancel',
      'ops:order:remind',
      'ops:risk:blacklist'
    ]) {
      if (!adminViewSrc.includes(code)) problems.push(`OrderCorrectionsView 按钮缺权限码 ${code}`);
    }
    if (!adminViewSrc.includes("path: '/exceptions'") || !adminViewSrc.includes('orderId:')) {
      problems.push('OrderCorrectionsView 缺异常订单处理入口跳转 /exceptions（带订单定位参数）');
    }
  }

  if (!dtoSrc.includes('clientRequestNo') || !dtoSrc.includes('resultMessage')) {
    problems.push(
      'MerchantOrderCorrectionDto 必须包含 clientRequestNo 与 resultMessage 字段供追溯'
    );
  }

  return problems;
}

export function loadOrderCorrectionSources() {
  const read = (rel) => {
    const p = join(ROOT, rel);
    if (!existsSync(p)) throw new Error(`缺少必需文件：${rel}`);
    return readFileSync(p, 'utf8');
  };
  return {
    serviceSrc: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantOrderCorrectionService.java'
    ),
    controllerSrc: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/api/MerchantOrderCorrectionController.java'
    ),
    migrationSql: read(
      'services/trade-service/src/main/resources/db/migration/V685__payout_account_settings_and_order_correction.sql'
    ),
    dtoSrc: read(
      'services/common/common-core/src/main/java/com/aicabinet/common/dto/MerchantOrderCorrectionDto.java'
    ),
    riskControlSrc: read(
      'services/trade-service/src/main/java/com/aicabinet/trade/service/RiskControlService.java'
    ),
    adminEndpointsSrc: read('clients/admin-vue/src/api/endpoints.ts'),
    adminMenuSrc: read('clients/admin-vue/src/config/menu.ts'),
    adminRouterSrc: read('clients/admin-vue/src/router/index.ts'),
    adminViewSrc: read('clients/admin-vue/src/views/orders/OrderCorrectionsView.vue')
  };
}

export function formatOrderExtraRefundReport(problems) {
  return problems.length === 0
    ? `${TAG} OK：④ 额外退款上限不双扣、原幂等键续跑、在途未决阻断、催缴未送达不假成功、关单走守卫、退款码仅授 admin 全部满足`
    : `${TAG} FAIL：\n  - ${problems.join('\n  - ')}`;
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  let problems;
  try {
    problems = evaluateOrderExtraRefundGuard(loadOrderCorrectionSources());
  } catch (e) {
    console.error(`${TAG} FAIL（异常即失败）: ${e.message}`);
    process.exit(1);
  }
  if (problems.length > 0) {
    console.error(formatOrderExtraRefundReport(problems));
    process.exit(1);
  }
  console.log(formatOrderExtraRefundReport(problems));
}
