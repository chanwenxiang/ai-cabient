package com.aicabinet.trade.service;

import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.CancelUnpaidOrderRequest;
import com.aicabinet.common.dto.MerchantOrderCorrectionDto;
import com.aicabinet.common.dto.OrderCorrectionActionRequest;
import com.aicabinet.common.dto.OrderCorrectionExtraRefundRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.UnpaidOrderActionResultDto;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantOrderCorrection;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MerchantOrderCorrectionMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Supplier;

/**
 * 订单纠错面（④，运营后台 admin-vue）：额外退款 / 关单 / 黑名单 / 未付催缴 / 纠错明细。
 *
 * <p>🔴 资金与状态机纪律（CB-112 官方口径）：
 * <ul>
 *   <li><b>权限双查 + 归属先于回放</b>：控制器注解 + 服务 {@code requirePermission}；订单与设备范围
 *       （及同操作人）校验<b>先于</b>幂等回放返回，防拿他人 requestNo 越权读结果。</li>
 *   <li><b>二次确认 + 幂等</b>：所有写动作要求 {@code confirm=true} 与 {@code clientRequestNo}
 *       （8-128 位），加订单级分布式锁（带心跳）后查重；撞全局唯一索引时事务外回放或 409。</li>
 *   <li><b>额外退款可退上限 = 支付流水净实收</b>（{@code netCompletedCents}，与支付层
 *       {@code prepareOrderRefund} 同源，已扣除全部历史正常退款与历史额外退款），
 *       <b>不再二次扣减台账已成功额外退款</b>；超额 409 拒绝，绝不静默按 Math.min 截断退另一个金额。</li>
 *   <li><b>同一请求恒用同一退款幂等键</b>：由 {@code orderId + clientRequestNo} SHA-256 确定性派生，
 *       渠道 {@code out_refund_no} 由支付层固定派生；{@code FAILED}/{@code PENDING} 同参重试复用
 *       同一行与原幂等键续跑，<b>绝不换新号重退</b>（微信/支付宝官方防双退铁则）。</li>
 *   <li><b>未决渠道退款阻断</b>：订单存在 {@code REFUND_INITIATED}/{@code REFUND_PROCESSING} 流水
 *       （未计入 netCompletedCents）时拒绝发起/重试新退款，等对账收口，防在途窗口双退。</li>
 *   <li><b>不改历史结算</b>：只调支付层原路退款与既有未付/风控服务，不改写结算单/分账；全程
 *       不加外层 {@code @Transactional}，HTTP 渠道退款与审计各自独立事务（防 rollback-only 与 tx-remote-call）。</li>
 * </ul>
 */
@Service
public class MerchantOrderCorrectionService {

    private static final Logger log = LoggerFactory.getLogger(MerchantOrderCorrectionService.class);

    public static final String TYPE_EXTRA_REFUND = "EXTRA_REFUND";
    public static final String TYPE_ORDER_CLOSE = "ORDER_CLOSE";
    public static final String TYPE_BLACKLIST = "BLACKLIST";
    public static final String TYPE_UNPAID_REMIND = "UNPAID_REMIND";

    private static final Set<String> REFUNDABLE_ORDER_STATUSES =
            Set.of("PAID", "COMPLETED", "PARTIAL_REFUNDED", "DISPUTED");
    private static final Set<String> UNRESOLVED_REFUND_STATUSES =
            Set.of("REFUND_INITIATED", "REFUND_PROCESSING");

    private final MerchantOrderCorrectionMapper correctionMapper;
    private final CabinetOrderMapper orderMapper;
    private final PaymentOperationMapper paymentOperationMapper;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final AdminAuditService auditService;
    private final OrderPaymentService orderPaymentService;
    private final UnpaidOrderService unpaidOrderService;
    private final OpsRiskAdminService riskAdminService;
    private final DistributedLockService distributedLockService;

    public MerchantOrderCorrectionService(MerchantOrderCorrectionMapper correctionMapper,
                                          CabinetOrderMapper orderMapper,
                                          PaymentOperationMapper paymentOperationMapper,
                                          PermissionService permissionService,
                                          MerchantScopeService merchantScopeService,
                                          AdminAuditService auditService,
                                          OrderPaymentService orderPaymentService,
                                          UnpaidOrderService unpaidOrderService,
                                          OpsRiskAdminService riskAdminService,
                                          DistributedLockService distributedLockService) {
        this.correctionMapper = correctionMapper;
        this.orderMapper = orderMapper;
        this.paymentOperationMapper = paymentOperationMapper;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.auditService = auditService;
        this.orderPaymentService = orderPaymentService;
        this.unpaidOrderService = unpaidOrderService;
        this.riskAdminService = riskAdminService;
        this.distributedLockService = distributedLockService;
    }

    public PageResult<MerchantOrderCorrectionDto> list(Long operatorId, String orderId,
                                                       String merchantId, String type, String state,
                                                       int page, int size) {
        permissionService.requirePermission(operatorId, "ops:order-correction:list");
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Set<String> deviceScope = merchantScopeService.allowedDeviceIds(operatorId);
        if (deviceScope != null && deviceScope.isEmpty()) {
            return new PageResult<>(List.of(), safePage, safeSize, 0L);
        }
        long total = correctionMapper.count(orderId, merchantId, type, state, deviceScope);
        if (total <= 0L) {
            return new PageResult<>(List.of(), safePage, safeSize, 0L);
        }
        List<MerchantOrderCorrectionDto> items = correctionMapper
                .search(orderId, merchantId, type, state, deviceScope, safePage, safeSize)
                .stream().map(MerchantOrderCorrectionService::toDto).toList();
        return new PageResult<>(items, safePage, safeSize, total);
    }

    /**
     * 额外退款：按订单原路退回指定金额（整数分），不超支付流水净实收，不改历史结算。
     * 同 clientRequestNo 同参：SUCCEEDED 直接回放；FAILED/遗留 PENDING 在原行上复用原退款幂等键重试。
     */
    public MerchantOrderCorrectionDto extraRefund(Long operatorId, String orderId,
                                                  OrderCorrectionExtraRefundRequest req) {
        permissionService.requirePermission(operatorId, "ops:order-correction:refund");
        // 🔴 P1 审查修复：权限码之外再加平台超管角色硬校验——权限码可能被误配给
        //    其他运营角色，资金级动作两把锁独立生效（任一不过即 403）。
        permissionService.requireSuperAdmin(operatorId);
        requireConfirm(req == null ? null : req.confirm());
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体必填");
        }
        String requestNo = requireRequestNo(req.clientRequestNo());
        String reason = requireReason(req.reason());
        long amountCents = req.amountCents() == null ? 0L : req.amountCents();
        if (amountCents <= 0 || amountCents > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款金额必须为正整数（分）");
        }
        String normalizedOrderId = requireOrderId(orderId);
        String refundIdemKey = extraRefundIdemKey(normalizedOrderId, requestNo);
        return withOrderLock(normalizedOrderId, () -> {
            CabinetOrder order = requireOrder(normalizedOrderId);
            requireOrderScope(operatorId, order);
            MerchantOrderCorrection existing = findByRequestNo(requestNo);
            if (existing != null) {
                requireSameIntent(existing, normalizedOrderId, TYPE_EXTRA_REFUND, amountCents, operatorId);
                if ("SUCCEEDED".equals(existing.getCorrectionState())) {
                    return toDto(existing);
                }
            }
            // ① 本键已有退款流水（基键或任一本地腿键 COMPLETED）的对账入口——复审③④：
            //    · 合计 == 请求额 ⇒ 上次崩在台账标记前，零副作用对账补标成功（**短路不调渠道**）；
            //    · 合计 < 请求额 ⇒ 支付层静默截断/拆腿中断只退了部分，**不得标成功**：
            //      落入下方执行路径按剩余校验续退，同键重试直至补满；
            //    · 合计 > 请求额 ⇒ 超出本请求意图，fail-closed 转人工，绝不自动收口。
            long reconciledRefunded = completedRefundCentsForIntent(refundIdemKey);
            if (reconciledRefunded > amountCents) {
                rejectRefund(operatorId, normalizedOrderId, amountCents, requestNo,
                        "本请求编号历史退款流水合计 " + reconciledRefunded + " 分已超过本次请求 "
                                + amountCents + " 分，超出请求意图，请人工核对台账，勿重复发起");
            }
            if (reconciledRefunded == amountCents) {
                MerchantOrderCorrection row = existing != null
                        ? reopenRowForExecution(existing)
                        : insertRow(order, TYPE_EXTRA_REFUND, amountCents, req.reasonCode(), reason,
                                requestNo, operatorId);
                String refundNo = nonBlank(completedOpByKey(refundIdemKey)
                        .map(PaymentOperation::getGatewayTradeNo).orElse(null))
                        ? completedOpByKey(refundIdemKey).map(PaymentOperation::getGatewayTradeNo).orElse(refundIdemKey)
                        : refundIdemKey;
                String msg = "支付流水已确认该幂等键退款完成（含本地腿合计），对账补标台账";
                markSuccess(row, refundNo, msg);
                safeAudit(operatorId, "ORDER_CORRECTION_EXTRA_REFUND", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";amountCents=" + row.getAmountCents()
                                + ";clientRequestNo=" + requestNo + ";reconciled=true");
                return toDto(row);
            }
            // reconciledRefunded < amountCents：已退部分 ⇒ 续退剩余（执行路径内按剩余校验）
            // ② 状态与上限与在途未决校验——全部先于改台账行状态，拒绝时不留下伪 PENDING
            if (!REFUNDABLE_ORDER_STATUSES.contains(String.valueOf(order.getStatus()))) {
                rejectRefund(operatorId, normalizedOrderId, amountCents, requestNo,
                        "当前订单状态不可额外退款（" + order.getStatus() + "）");
            }
            long unresolvedCount = countUnresolvedRefunds(normalizedOrderId);
            if (unresolvedCount > 0) {
                rejectRefund(operatorId, normalizedOrderId, amountCents, requestNo,
                        "该订单存在未确认的渠道退款在途（不计入净实收），为防止重复退款，请等待查单/对账收口后再重试");
            }
            long netBefore = Math.max(0L, orderPaymentService.netCompletedCents(normalizedOrderId));
            // 🔴 P1 ④ 拆腿重试按剩余校验：组合单的余额腿在 prepareOrderRefund 事务内就地落账
            //    （流水键 = 本键 + ":BALANCE"），净实收随之变小。同键重试续跑时若仍按原
            //    「amountCents > netBefore」判超限，会把尚未退出的渠道腿误判成超上限卡死，
            //    用户退款永远停在半途。改为校验「本 intent 仍需退的金额」。
            long alreadyRefunded = completedRefundCentsForIntent(refundIdemKey);
            long remainingToRefund = amountCents - alreadyRefunded;
            if (remainingToRefund > 0 && remainingToRefund > netBefore) {
                rejectRefund(operatorId, normalizedOrderId, amountCents, requestNo,
                        "扣除本请求已退的 " + alreadyRefunded
                                + " 分后仍超出可退上限（按支付流水净实收最多还可退 " + netBefore + " 分）");
            }

            MerchantOrderCorrection row = existing != null
                    ? reopenRowForExecution(existing)
                    : insertRow(order, TYPE_EXTRA_REFUND, amountCents, req.reasonCode(), reason,
                            requestNo, operatorId);
            boolean refundCallFailed = false;
            RuntimeException refundError = null;
            boolean executed = false;
            long netAfter = netBefore;
            try {
                // 🔴 复审③：渠道退款键按「本次续退金额」派生（baseKey + ":RM" + 剩余）——
                //    支付层同键天然幂等（prepare 对 COMPLETED 基键短路），同键无法续退不同
                //    金额；派生键让每笔续退在渠道侧有独立可重放的 out_refund_no，台账同一行
                //    reopen 续退，合计对账把全部 RM 键计入，绝不双退。
                executed = orderPaymentService.refundOrder(
                        order, (int) remainingToRefund, reason, refundIdemKey + ":RM" + remainingToRefund);
                netAfter = Math.max(0L, orderPaymentService.netCompletedCents(normalizedOrderId));
            } catch (RuntimeException e) {
                refundCallFailed = true;
                refundError = e;
                netAfter = Math.max(0L, orderPaymentService.netCompletedCents(normalizedOrderId));
            }
            long delta = netBefore - netAfter;
            // 🔴 复审③④ 成功判定以本键流水合计（基键+全部本地腿键）为准：
            //    订单级净额变化（delta）会被并发其他请求号的退款干扰，不得用于判定。
            //    · 合计 == 请求额 ⇒ 资金事实成功（即使后续非资金步骤抛错）；
            //    · 合计 < 请求额 ⇒ 支付层静默截断退了部分，**绝不标 SUCCEEDED**（台账请求额
            //      必须与实际出款一致）：标 FAILED + 409，同键重试经崩溃恢复分支只续退剩余；
            //    · 合计 > 请求额 ⇒ 超出意图 fail-closed 转人工。
            long keyRefunded = completedRefundCentsForIntent(refundIdemKey);
            if (keyRefunded > amountCents) {
                String overMsg = "本请求退款流水合计 " + keyRefunded + " 分超过请求 " + amountCents
                        + " 分，超出请求意图，已拒绝记成功，请人工核对台账";
                markFailure(row, overMsg);
                safeAudit(operatorId, "ORDER_CORRECTION_EXTRA_REFUND_FAILED", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                                + ";detail=" + overMsg);
                throw new ResponseStatusException(HttpStatus.CONFLICT, overMsg);
            }
            if (keyRefunded == amountCents) {
                String refundNo = resolveGatewayTradeNo(refundIdemKey);
                String msg = refundCallFailed
                        ? "支付流水已确认退款成功（后续非资金步骤异常）"
                        : "原路退款已按支付流水确认（金额 " + amountCents + " 分）";
                markSuccess(row, refundNo, msg);
                auditService.appendLog(operatorId, "ORDER_CORRECTION_EXTRA_REFUND", "ORDER", orderId,
                        "correctionNo=" + row.getCorrectionNo() + ";amountCents=" + amountCents
                                + ";clientRequestNo=" + requestNo
                                + ";reason=" + reason + ";noSettlementRewrite=true");
                log.info("order extra refund succeeded order={} correction={} amountCents={} netDelta={} operator={}",
                        orderId, row.getCorrectionNo(), amountCents, delta, operatorId);
                return toDto(row);
            }
            if (keyRefunded > 0) {
                // 🔴 复审③：截断部分退 ⇒ 标 FAILED（真实未退满），409 让操作员同键重试续退剩余；
                //    重试时崩溃恢复分支按已退合计只补差额，不会双退。
                String truncatedMsg = "支付层实际出款 " + keyRefunded + " 分 < 请求 " + amountCents
                        + " 分（静默截断或拆腿中断），未标成功；同请求编号重试将只续退剩余 "
                        + (amountCents - keyRefunded) + " 分";
                markFailure(row, truncatedMsg);
                safeAudit(operatorId, "ORDER_CORRECTION_EXTRA_REFUND_FAILED", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                                + ";keyRefunded=" + keyRefunded + ";requested=" + amountCents
                                + ";detail=" + truncatedMsg);
                throw new ResponseStatusException(HttpStatus.CONFLICT, truncatedMsg);
            }
            String failMsg = refundCallFailed
                    ? errText(refundError)
                    : (executed
                            ? "退款流水金额与请求不一致（预期 " + amountCents + "，实际变动 " + delta + "），已拒绝记成功"
                            : "支付层跳过退款（可退净额已被并发退款占用），未重复出款，请刷新核对");
            markFailure(row, failMsg);
            safeAudit(operatorId, "ORDER_CORRECTION_EXTRA_REFUND_FAILED", normalizedOrderId,
                    "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                            + ";detail=" + failMsg);
            if (refundCallFailed) {
                if (refundError instanceof ResponseStatusException rse) {
                    throw rse;
                }
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, failMsg, refundError);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, failMsg);
        });
    }

    /** 关单（仅待支付订单）：复用 UnpaidOrderService.cancel 全部资金/库存/券/预授权守卫。 */
    public MerchantOrderCorrectionDto closeOrder(Long operatorId, String orderId,
                                                 OrderCorrectionActionRequest req) {
        permissionService.requirePermission(operatorId, "ops:order:cancel");
        requireConfirm(req == null ? null : req.confirm());
        String requestNo = requireRequestNo(req.clientRequestNo());
        String reason = requireReason(req.reason());
        String normalizedOrderId = requireOrderId(orderId);
        return withOrderLock(normalizedOrderId, () -> {
            CabinetOrder order = requireOrder(normalizedOrderId);
            requireOrderScope(operatorId, order);
            MerchantOrderCorrection existing = findByRequestNo(requestNo);
            if (existing != null) {
                requireSameIntent(existing, normalizedOrderId, TYPE_ORDER_CLOSE, 0L, operatorId);
                if ("SUCCEEDED".equals(existing.getCorrectionState())) {
                    return toDto(existing);
                }
            }
            MerchantOrderCorrection row = existing != null
                    ? reopenRowForExecution(existing)
                    : insertRow(order, TYPE_ORDER_CLOSE, 0L, null, reason, requestNo, operatorId);
            try {
                // 🔴 复审⑤：订单已是 CANCELLED ⇒ 无论首次还是同号重试一律 409 明示并落 FAILED
                //    行——关单动作没有发生（订单本来就被他人/流程关闭），标「本请求关单成功」
                //    是假功；同号重试也不得放行（复审：继续 409 不得标 SUCCEEDED）。真正的
                //    部分执行不存在（cancel 是单事务原子操作），无需崩溃恢复对账分支。
                String freshStatus = String.valueOf(orderMapper.selectById(normalizedOrderId).getStatus());
                UnpaidOrderActionResultDto result = null;
                if ("CANCELLED".equals(freshStatus)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "订单已是关闭状态（可能已被其他运营或流程关闭），本次未执行任何关单或拉黑动作，"
                                    + "请刷新核对；如确认无需操作请勿重复提交");
                }
                result = unpaidOrderService.cancel(operatorId, normalizedOrderId,
                        new CancelUnpaidOrderRequest(reason, Boolean.TRUE.equals(req.blacklist())));
                // 🔴 复审⑤附带：cancel 返回的 blacklist 标志以实际执行为准（result.blacklistFlag），
                //    订单缺用户信息时拉黑不会执行，结果消息也不得称「已拉黑」。
                boolean blacklistRequested = Boolean.TRUE.equals(req.blacklist());
                boolean blacklistExecuted = result != null && result.blacklisted();
                if (blacklistRequested && !blacklistExecuted) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "关单已执行，但附带拉黑未执行（订单缺少用户信息），本次不记成功——"
                                    + "如需拉黑请改用用户维度拉黑并确认目标用户");
                }
                String msg = result != null && nonBlank(result.message())
                        ? result.message() : "订单已关闭";
                markSuccess(row, null, msg);
                auditService.appendLog(operatorId, "ORDER_CORRECTION_CLOSE", "ORDER", orderId,
                        "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                                + ";reason=" + reason
                                + ";blacklistRequested=" + blacklistRequested
                                + ";blacklistExecuted=" + blacklistExecuted);
                return toDto(row);
            } catch (RuntimeException e) {
                markFailure(row, errText(e));
                safeAudit(operatorId, "ORDER_CORRECTION_CLOSE_FAILED", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";detail=" + truncate(errText(e), 200));
                throw e;
            }
        });
    }

    /** 未付催缴：复用 UnpaidOrderService.remind（30 分钟冷却/公众号/订阅消息守卫）。 */
    public MerchantOrderCorrectionDto remindUnpaid(Long operatorId, String orderId,
                                                   OrderCorrectionActionRequest req) {
        permissionService.requirePermission(operatorId, "ops:order:remind");
        requireConfirm(req == null ? null : req.confirm());
        String requestNo = requireRequestNo(req.clientRequestNo());
        String reason = requireReason(req.reason());
        String normalizedOrderId = requireOrderId(orderId);
        return withOrderLock(normalizedOrderId, () -> {
            CabinetOrder order = requireOrder(normalizedOrderId);
            requireOrderScope(operatorId, order);
            MerchantOrderCorrection existing = findByRequestNo(requestNo);
            if (existing != null) {
                requireSameIntent(existing, normalizedOrderId, TYPE_UNPAID_REMIND, 0L, operatorId);
                if ("SUCCEEDED".equals(existing.getCorrectionState())) {
                    return toDto(existing);
                }
            }
            MerchantOrderCorrection row = existing != null
                    ? reopenRowForExecution(existing)
                    : insertRow(order, TYPE_UNPAID_REMIND, 0L, null, reason, requestNo, operatorId);
            try {
                UnpaidOrderActionResultDto result = unpaidOrderService.remind(operatorId, normalizedOrderId);
                String msg = result == null ? "催缴返回空结果" : String.valueOf(result.message());
                if (result == null || !result.notified()) {
                    // 冷却跳过 / 未绑定微信 / 模板未配 / 发送失败：notified=false 绝不伪装「催缴成功」
                    markFailure(row, msg, msg);
                    safeAudit(operatorId, "ORDER_CORRECTION_REMIND_NOT_SENT", normalizedOrderId,
                            "correctionNo=" + row.getCorrectionNo() + ";message=" + msg);
                    throw new ResponseStatusException(HttpStatus.CONFLICT, msg);
                }
                markSuccess(row, null, msg);
                auditService.appendLog(operatorId, "ORDER_CORRECTION_REMIND", "ORDER", orderId,
                        "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                                + ";reason=" + reason + ";message=" + msg);
                return toDto(row);
            } catch (ResponseStatusException e) {
                throw e;
            } catch (RuntimeException e) {
                markFailure(row, errText(e));
                safeAudit(operatorId, "ORDER_CORRECTION_REMIND_FAILED", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";detail=" + truncate(errText(e), 200));
                throw e;
            }
        });
    }

    /** 黑名单：按订单用户拉黑（默认 30 天，1-365 天），复用 OpsRiskAdminService 权限与审计。 */
    public MerchantOrderCorrectionDto blacklistUser(Long operatorId, String orderId,
                                                    OrderCorrectionActionRequest req) {
        permissionService.requirePermission(operatorId, "ops:risk:blacklist");
        requireConfirm(req == null ? null : req.confirm());
        String requestNo = requireRequestNo(req.clientRequestNo());
        String reason = requireReason(req.reason());
        String normalizedOrderId = requireOrderId(orderId);
        int days = req.blacklistDays() == null ? 30 : req.blacklistDays();
        if (days < 1 || days > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "拉黑天数须在 1-365 之间");
        }
        return withOrderLock(normalizedOrderId, () -> {
            CabinetOrder order = requireOrder(normalizedOrderId);
            requireOrderScope(operatorId, order);
            if (order.getUserId() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "订单缺少用户信息，无法拉黑");
            }
            MerchantOrderCorrection existing = findByRequestNo(requestNo);
            if (existing != null) {
                requireSameIntent(existing, normalizedOrderId, TYPE_BLACKLIST, 0L, operatorId);
                if ("SUCCEEDED".equals(existing.getCorrectionState())) {
                    return toDto(existing);
                }
            }
            MerchantOrderCorrection row = existing != null
                    ? reopenRowForExecution(existing)
                    : insertRow(order, TYPE_BLACKLIST, 0L, null, reason, requestNo, operatorId);
            try {
                riskAdminService.addBlacklist(operatorId, order.getUserId(), reason,
                        Instant.now().plus(days, ChronoUnit.DAYS));
                String msg = "已拉黑用户 " + order.getUserId() + "（" + days + " 天）";
                markSuccess(row, null, msg);
                auditService.appendLog(operatorId, "ORDER_CORRECTION_BLACKLIST", "ORDER", orderId,
                        "correctionNo=" + row.getCorrectionNo() + ";clientRequestNo=" + requestNo
                                + ";userId=" + order.getUserId()
                                + ";days=" + days + ";reason=" + reason);
                return toDto(row);
            } catch (RuntimeException e) {
                markFailure(row, errText(e));
                safeAudit(operatorId, "ORDER_CORRECTION_BLACKLIST_FAILED", normalizedOrderId,
                        "correctionNo=" + row.getCorrectionNo() + ";detail=" + truncate(errText(e), 200));
                throw e;
            }
        });
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private void rejectRefund(Long operatorId, String orderId, long amountCents, String requestNo,
                              String message) {
        safeAudit(operatorId, "ORDER_CORRECTION_EXTRA_REFUND_REJECTED", orderId,
                "amountCents=" + amountCents + ";clientRequestNo=" + requestNo + ";reason=" + message);
        throw new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    /** 返回行状态置 PENDING 供本次执行；FAILED 行用 CAS 重开（0 行 = 并发已处理，409）。 */
    private MerchantOrderCorrection reopenRowForExecution(MerchantOrderCorrection row) {
        if ("FAILED".equals(row.getCorrectionState())) {
            int updated = correctionMapper.reopenIfFailed(row.getCorrectionId(), Instant.now());
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该纠错请求已被并发处理，请刷新后查看结果");
            }
        }
        row.setCorrectionState("PENDING");
        row.setErrorMessage(null);
        row.setResultMessage(null);
        return row;
    }

    private void markSuccess(MerchantOrderCorrection row, String refundNo, String resultMessage) {
        Instant now = Instant.now();
        int n = correctionMapper.finishIfPending(row.getCorrectionId(), "SUCCEEDED",
                refundNo, truncate(resultMessage, 240), null, now);
        if (n == 0) {
            MerchantOrderCorrection fresh = correctionMapper.selectById(row.getCorrectionId());
            if (fresh != null) {
                copyState(row, fresh);
                return;
            }
        }
        row.setCorrectionState("SUCCEEDED");
        row.setRefundNo(refundNo);
        row.setResultMessage(truncate(resultMessage, 240));
        row.setErrorMessage(null);
        row.setUpdatedAt(now);
    }

    private void markFailure(MerchantOrderCorrection row, String errorMessage) {
        markFailure(row, errorMessage, errorMessage);
    }

    private void markFailure(MerchantOrderCorrection row, String errorMessage, String resultMessage) {
        String safeErr = truncate(errorMessage == null ? "执行失败" : errorMessage, 240);
        correctionMapper.finishIfPending(row.getCorrectionId(), "FAILED", null,
                truncate(resultMessage, 240), safeErr, Instant.now());
        row.setCorrectionState("FAILED");
        row.setErrorMessage(safeErr);
        row.setResultMessage(truncate(resultMessage, 240));
    }

    private static void copyState(MerchantOrderCorrection target, MerchantOrderCorrection src) {
        target.setCorrectionState(src.getCorrectionState());
        target.setRefundNo(src.getRefundNo());
        target.setResultMessage(src.getResultMessage());
        target.setErrorMessage(src.getErrorMessage());
        target.setUpdatedAt(src.getUpdatedAt());
    }

    private MerchantOrderCorrection insertRow(CabinetOrder order, String type, long amountCents,
                                              String reasonCode, String reason,
                                              String requestNo, Long operatorId) {
        MerchantOrderCorrection row = newCorrection(order, type, amountCents, reasonCode, reason,
                requestNo, operatorId);
        try {
            correctionMapper.insert(row);
            return row;
        } catch (DuplicateKeyException e) {
            // 全局唯一索引兜底（如锁租约外并发）：不加外层事务，PG 单语句回滚不影响后续查询
            MerchantOrderCorrection existing = findByRequestNo(requestNo);
            if (existing != null) {
                requireSameIntent(existing, order.getOrderId(), type, amountCents, operatorId);
                return reopenRowForExecution(existing);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "并发创建纠错记录冲突，请刷新后重试");
        }
    }

    private void requireSameIntent(MerchantOrderCorrection existing, String orderId, String type,
                                   long amountCents, Long operatorId) {
        boolean sameIntent = orderId.equals(existing.getOrderId())
                && type.equals(existing.getCorrectionType())
                && amountCents == (existing.getAmountCents() == null ? 0L : existing.getAmountCents())
                && Objects.equals(operatorId, existing.getOperatorId());
        if (!sameIntent) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该请求编号已用于另一纠错请求（或另一操作人），请更换后重试");
        }
    }

    private MerchantOrderCorrection findByRequestNo(String requestNo) {
        Optional<MerchantOrderCorrection> opt = correctionMapper.findByClientRequestNo(requestNo);
        return opt == null ? null : opt.orElse(null);
    }

    private long countUnresolvedRefunds(String orderId) {
        Long n = paymentOperationMapper.selectCount(Wrappers.<PaymentOperation>lambdaQuery()
                .eq(PaymentOperation::getOrderId, orderId)
                .in(PaymentOperation::getStatus, UNRESOLVED_REFUND_STATUSES));
        return n == null ? 0L : n;
    }

    private Optional<PaymentOperation> findOpByKey(String key) {
        Optional<PaymentOperation> opt = paymentOperationMapper.findByIdempotencyKey(key);
        return opt == null ? Optional.empty() : opt;
    }

    private Optional<PaymentOperation> completedOpByKey(String key) {
        return findOpByKey(key).filter(op -> "COMPLETED".equals(op.getStatus()));
    }

    /**
     * 🔴 复审③④：本退款 intent（幂等键）已完成的退款金额合计（分）——本地腿键集**全查** +
     * 续退派生键前缀兜全。
     *
     * <p>键集 = 基键 + 四个本地腿键 + {@code ":RM<剩余>"} 续退派生键（OrderPaymentService
     * 落账键）：支付层同一幂等键天然幂等（prepare 对 COMPLETED 基键短路），同键无法续退
     * 不同金额 ⇒ 续退按剩余金额派生 {@code baseKey + ":RM" + remaining} 渠道键，台账同一行
     * reopen 续退；对账合计必须把基键、腿键（余额/微信/支付宝/mock 本地腿）与全部 RM 派生键
     * 一并计入，其他幂等键（并发他笔）与此 intent 无关。
     */
    private long completedRefundCentsForIntent(String baseKey) {
        long total = 0L;
        for (String key : new String[] {baseKey,
                baseKey + ":" + PayChannels.BALANCE,
                baseKey + ":" + PayChannels.WECHAT,
                baseKey + ":" + PayChannels.ALIPAY,
                baseKey + ":" + "MOCK"}) {
            total += completedOpByKey(key)
                    .map(op -> (long) op.getAmountCents())
                    .orElse(0L);
        }
        for (PaymentOperation rm : paymentOperationMapper
                .findByIdempotencyKeyStartingWith(baseKey + ":RM")) {
            if ("COMPLETED".equals(rm.getStatus())) {
                total += rm.getAmountCents();
            }
        }
        return total;
    }

    private String resolveGatewayTradeNo(String key) {
        return findOpByKey(key)
                .map(PaymentOperation::getGatewayTradeNo)
                .filter(MerchantOrderCorrectionService::nonBlank)
                .orElse(key);
    }

    /**
     * 订单级互斥锁 + 看门狗心跳（HTTP 渠道退款耗时超固定租约时仍不失锁）；finally 先停心跳再解锁。
     */
    private <T> T withOrderLock(String orderId, Supplier<T> body) {
        String lockKey = "order-correction:" + orderId;
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该订单纠错处理中，请稍后重试");
        }
        ScheduledFuture<?> heartbeat = null;
        try {
            heartbeat = distributedLockService.startHeartbeat(lockKey, 60);
            return body.get();
        } finally {
            distributedLockService.stopHeartbeat(heartbeat);
            distributedLockService.unlock(lockKey);
        }
    }

    /** 额外退款支付层幂等键：SHA-256 前 16 字节 hex（32 位）+ 前缀共 37 字符（≤64/128 列宽）。 */
    public static String extraRefundIdemKey(String orderId, String clientRequestNo) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((orderId.trim() + "|" + clientRequestNo.trim())
                    .getBytes(StandardCharsets.UTF_8));
            byte[] first16 = new byte[16];
            System.arraycopy(digest, 0, first16, 0, 16);
            return "CORR:" + HexFormat.of().formatHex(first16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private void safeAudit(Long operatorId, String action, String orderId, String detail) {
        try {
            auditService.appendLog(operatorId, action, "ORDER", orderId, truncate(detail, 450));
        } catch (RuntimeException e) {
            // 失败/拒绝分支的审计留痕自身独立事务（调用方无外层事务）：不因留痕异常掩盖原始业务拒绝
            log.warn("order correction audit failed action={} orderId={} err={}", action, orderId, e.toString());
        }
    }

    private static boolean nonBlank(String s) {
        return s != null && !s.isBlank();
    }

    private MerchantOrderCorrection newCorrection(CabinetOrder order, String type, long amountCents,
                                                  String reasonCode, String reason,
                                                  String requestNo, Long operatorId) {
        MerchantOrderCorrection row = new MerchantOrderCorrection();
        row.setCorrectionNo("OC" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        row.setClientRequestNo(requestNo);
        row.setCorrectionType(type);
        row.setCorrectionState("PENDING");
        row.setOrderId(order.getOrderId());
        row.setSessionId(order.getSessionId());
        row.setMerchantId(order.getMerchantId());
        row.setDeviceId(order.getDeviceId());
        row.setAmountCents(amountCents);
        row.setReasonCode(nonBlank(reasonCode) ? reasonCode.trim() : null);
        row.setReason(reason);
        row.setOperatorId(operatorId);
        row.setCreatedAt(Instant.now());
        row.setUpdatedAt(Instant.now());
        return row;
    }

    private static String requireOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单号必填");
        }
        return orderId.trim();
    }

    private CabinetOrder requireOrder(String orderId) {
        return orderMapper.selectById(orderId);
    }

    private void requireOrderScope(Long operatorId, CabinetOrder order) {
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "订单不存在");
        }
        if (order.getDeviceId() == null || order.getDeviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "订单缺少柜机信息，无法校验数据范围");
        }
        merchantScopeService.requireDeviceAccess(operatorId, order.getDeviceId());
    }

    private static void requireConfirm(Boolean confirm) {
        if (!Boolean.TRUE.equals(confirm)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请二次确认后再提交");
        }
    }

    private static String requireRequestNo(String clientRequestNo) {
        if (clientRequestNo == null || !clientRequestNo.trim().matches("[A-Za-z0-9_-]{8,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "缺少有效幂等请求号（8-128 位字母数字下划线连字符）");
        }
        return clientRequestNo.trim();
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.trim().length() < 4) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写至少 4 字纠错原因");
        }
        String trimmed = reason.trim();
        if (trimmed.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "纠错原因不能超过 200 字");
        }
        return trimmed;
    }

    private static String errText(RuntimeException e) {
        if (e instanceof ResponseStatusException rse && nonBlank(rse.getReason())) {
            return rse.getReason();
        }
        return e.getMessage() == null ? "执行失败" : e.getMessage();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    static MerchantOrderCorrectionDto toDto(MerchantOrderCorrection c) {
        return new MerchantOrderCorrectionDto(
                c.getCorrectionId(), c.getCorrectionNo(), c.getClientRequestNo(), c.getCorrectionType(),
                c.getCorrectionState(), c.getOrderId(), c.getSessionId(), c.getMerchantId(),
                c.getDeviceId(), c.getAmountCents(), c.getReasonCode(), c.getReason(),
                c.getRefundNo(), c.getResultMessage(), c.getOperatorId(), c.getOnBehalfMerchantId(),
                c.getErrorMessage(), c.getCreatedAt(), c.getUpdatedAt());
    }
}
