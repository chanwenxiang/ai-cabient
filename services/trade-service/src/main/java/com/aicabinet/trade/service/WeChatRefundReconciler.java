package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * H42(c): 对账调度内推进微信 PROCESSING 退款 —— 调 queryRefund 查单，
 * 将 SUCCESS/ABNORMAL 回写进流水 reason 标记；ABNORMAL 额外告警。
 *
 * <p>🔴 2026-12-12 审查补口：渠道终态 {@code CLOSED}（退款单已关闭，钱没退）此前不在
 * SUCCESS/ABNORMAL 两条分支里，落进兜底 else 只改 reason ⇒ 退款永久悬挂、每分钟重扫还计数
 * 「查单推进 1 笔」看起来像在推进。现在 CLOSED 与 ABNORMAL 同构收口（订单侧落 REFUND_FAILED、
 * 充值侧走回补），未覆盖组合不再假装推进，改报去重异常卡点。
 *
 * <p>背景：createRefund 发起后渠道可能返回 PROCESSING，且无退款回调 Controller
 * （无回调地址配置入口），故由每日对账兜底查单推进。
 * out_refund_no 存于流水 gateway_trade_no；out_trade_no：
 * 订单退款取 order_id，充值退款（order_id 为空，见 V98 FK 约束）从 reason 尾部 “#orderId” 解析
 * ——写入侧（PaymentService.recordRechargeRefundOperation）2026-11-12 起改拼 # 对齐本契约；
 * resolveOutTradeNo 同时兼容存量空格尾巴行（R22-1）。</p>
 */
@Component
public class WeChatRefundReconciler {

    private static final Logger log = LoggerFactory.getLogger(WeChatRefundReconciler.class);
    private static final String PENDING_MARKER = "[refund:PENDING]";
    private static final String PROCESSING_MARKER = "[refund:PROCESSING]";

    private final PaymentOperationMapper paymentOperationMapper;
    private final WeChatPayClient weChatPayClient;
    private final OpsAlertDispatcher opsAlertDispatcher;
    private final OrderPaymentService orderPaymentService;
    private final PaymentService paymentService;
    private final BalanceRefundService balanceRefundService;
    private final RefundResumeService refundResumeService;

    @org.springframework.beans.factory.annotation.Autowired
    public WeChatRefundReconciler(PaymentOperationMapper paymentOperationMapper,
                                  WeChatPayClient weChatPayClient,
                                  OpsAlertDispatcher opsAlertDispatcher,
                                  OrderPaymentService orderPaymentService,
                                  PaymentService paymentService,
                                  BalanceRefundService balanceRefundService,
                                  RefundResumeService refundResumeService) {
        this.paymentOperationMapper = paymentOperationMapper;
        this.weChatPayClient = weChatPayClient;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.orderPaymentService = orderPaymentService;
        this.paymentService = paymentService;
        this.balanceRefundService = balanceRefundService;
        this.refundResumeService = refundResumeService;
    }

    public WeChatRefundReconciler(PaymentOperationMapper paymentOperationMapper,
                                  WeChatPayClient weChatPayClient,
                                  OpsAlertDispatcher opsAlertDispatcher,
                                  OrderPaymentService orderPaymentService) {
        this.paymentOperationMapper = paymentOperationMapper;
        this.weChatPayClient = weChatPayClient;
        this.opsAlertDispatcher = opsAlertDispatcher;
        this.orderPaymentService = orderPaymentService;
        this.paymentService = null;
        this.balanceRefundService = null;
        this.refundResumeService = null;
    }

    /** @return 推进的退款笔数 */
    public int advanceProcessingRefunds() {
        if (!isWeChatConfigured()) {
            return 0;
        }
        List<PaymentOperation> pending = paymentOperationMapper.findWechatRefundsAwaitingConfirmation();
        int advanced = 0;
        for (PaymentOperation op : pending) {
            String outTradeNo = resolveOutTradeNo(op);
            if (outTradeNo == null) {
                log.warn("refund reconcile cannot resolve out_trade_no opId={} reason={}",
                        op.getOperationId(), op.getReason());
                continue;
            }
            try {
                JsonNode resp;
                try {
                    resp = weChatPayClient.v3().queryRefund(outTradeNo, op.getGatewayTradeNo());
                } catch (ResponseStatusException e) {
                    if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                        advanced += handleRefundNotFound(op, outTradeNo);
                    } else {
                        log.warn("wechat refund query failed opId={}: {}", op.getOperationId(), e.getMessage());
                    }
                    continue;
                }
                String status = resp.path("status").asText("");
                if (status.isBlank() || "PROCESSING".equalsIgnoreCase(status)) {
                    continue;
                }
                String nextReason = op.getReason().replace(PROCESSING_MARKER, "[refund:" + status + "]");
                boolean channelFailed = isChannelFailure(status);
                if ("REFUND_PROCESSING".equals(op.getStatus())) {
                    if ("SUCCESS".equalsIgnoreCase(status)) {
                        if (op.getOrderId() != null) {
                            if (orderPaymentService.confirmProcessingOrderRefund(op)) {
                                advanced++;
                            }
                        } else if (advanceRechargeRefund(op, status, nextReason)) {
                            advanced++;
                        }
                    } else if (channelFailed) {
                        // ABNORMAL（异常）/ CLOSED（退款单已关闭）：钱都没退到用户，必须落终态 + 告警。
                        // 2026-12-12 审查：CLOSED 此前落进兜底 else，只改 reason、永不落 REFUND_FAILED、
                        // 每分钟重扫还计数「查单推进 1 笔」⇒ 退款永久悬挂且看起来在推进。
                        if (op.getOrderId() != null) {
                            int changed = paymentOperationMapper.finishProcessingRefund(
                                    op.getOperationId(), op.getReason(), nextReason, "REFUND_FAILED");
                            if (changed > 0) {
                                // N-003：仅在实际写入 REFUND_FAILED 的这一拍挂账一次（条件 UPDATE 得手 ⇒ 不重复报）
                                RefundFailedManualReport.report(opsExceptionService, op, status,
                                        "渠道退款查询返回 " + status + "，本地未记已退");
                                advanced++;
                            }
                        } else if (advanceRechargeRefund(op, status, nextReason)) {
                            advanced++;
                        }
                    } else {
                        // 未知渠道终态 + 本地仍 PROCESSING：不能自动收口，但也不能静默——
                        // 报去重异常卡点（不动资金状态、不假装推进）。
                        reportUnhandled(op, status, "渠道返回未知终态，本地仍 REFUND_PROCESSING，需人工核对");
                    }
                } else if ("COMPLETED".equals(op.getStatus()) && channelFailed) {
                    if ("ABNORMAL".equalsIgnoreCase(status) && refundResumeService != null) {
                        refundResumeService.recordLegacyAbnormalTrace(op);
                        advanced++;
                    } else if (!nextReason.equals(op.getReason())) {
                        // CLOSED（渠道已关闭退款单）：存量本地已记完成 ⇒ 只把渠道状态标进 reason
                        // 移出 PROCESSING 扫描臂，**绝不动 COMPLETED 资金行**；告警走去重。
                        op.setReason(nextReason);
                        paymentOperationMapper.updateById(op);
                        advanced++;
                    }
                } else if ("COMPLETED".equals(op.getStatus()) && "SUCCESS".equalsIgnoreCase(status)
                        && op.getOrderId() == null) {
                    if (advanceRechargeRefund(op, status, nextReason)) {
                        advanced++;
                    }
                } else if ("REFUND_FAILED".equals(op.getStatus()) && channelFailed
                        && op.getOrderId() == null) {
                    if (advanceRechargeRefund(op, status, nextReason)) {
                        advanced++;
                    }
                } else if ("COMPLETED".equals(op.getStatus()) && "SUCCESS".equalsIgnoreCase(status)
                        && op.getOrderId() != null) {
                    orderPaymentService.resumeCompletedOrderRefund(op.getIdempotencyKey());
                    advanced++;
                } else {
                    // 未覆盖组合（未知渠道终态 / 本地状态与渠道状态不匹配）：不自动收口，但必须显形。
                    // 不再每分钟「假装推进」：reason 没变就不写、不计数；告警走 ops_exception 去重。
                    if (!nextReason.equals(op.getReason())) {
                        op.setReason(nextReason);
                        paymentOperationMapper.updateById(op);
                        advanced++;
                    }
                    reportUnhandled(op, status, "未覆盖的渠道终态/本地状态组合，需人工核对");
                }
                if (channelFailed) {
                    boolean closed = "CLOSED".equalsIgnoreCase(status);
                    boolean legacyLocalRefund = "COMPLETED".equals(op.getStatus());
                    if (legacyLocalRefund && closed) {
                        // 存量本地已记完成 + 渠道已关闭：行可能仍在扫描集内，告警走去重（不刷屏）。
                        reportUnhandled(op, status,
                                "渠道退款单已关闭但本地已记完成（钱没退、账已退），须人工核对券/分账/订单冲正");
                    } else if (legacyLocalRefund && refundResumeService != null) {
                        // recordLegacyAbnormalTrace 自带 HIGH 告警，不重复发。
                    } else if (legacyLocalRefund) {
                        opsAlertDispatcher.send("WECHAT_REFUND_ABNORMAL_LEGACY_LOCAL_REVIEW",
                                "微信退款异常（对账确认）",
                                "opId=" + op.getOperationId() + " outRefundNo=" + op.getGatewayTradeNo()
                                        + " 存量本地已退，须人工核对券/分账/订单冲正");
                    } else {
                        log.error("wechat refund {} confirmed opId={} outRefundNo={}",
                                closed ? "closed" : "abnormal", op.getOperationId(), op.getGatewayTradeNo());
                        opsAlertDispatcher.send(closed ? "WECHAT_REFUND_CLOSED" : "WECHAT_REFUND_ABNORMAL",
                                closed ? "微信退款已关闭（对账确认）" : "微信退款异常（对账确认）",
                                "opId=" + op.getOperationId() + " outRefundNo=" + op.getGatewayTradeNo()
                                        + (closed ? " 渠道已关闭该退款单，不会再退；" : "")
                                        + " 本地未记已退");
                    }
                } else {
                    log.info("wechat refund advanced opId={} status={}", op.getOperationId(), status);
                }
            } catch (Exception e) {
                log.warn("wechat refund query failed opId={}: {}", op.getOperationId(), e.getMessage());
            }
        }
        return advanced;
    }

    private int handleRefundNotFound(PaymentOperation op, String outTradeNo) {
        // CONCURRENCY: 查单只读；终态写走「状态 + 旧 reason」条件 UPDATE（finishProcessingRefund 返回 0 即放弃，
        // 不覆盖别的实例已推进的终态）；存量 COMPLETED 分支只回写 reason 标记、不改状态与金额，重复执行幂等。
        String nextReason = op.getReason()
                .replace(PENDING_MARKER, "[refund:NOT_FOUND]")
                .replace(PROCESSING_MARKER, "[refund:NOT_FOUND]");
        if (op.getOrderId() != null) {
            if ("REFUND_PROCESSING".equals(op.getStatus())) {
                if (paymentOperationMapper.finishProcessingRefund(
                        op.getOperationId(), op.getReason(), nextReason, "REFUND_FAILED") == 0) {
                    return 0;
                }
                // N-003：NOT_FOUND 同样落 REFUND_FAILED 终态 ⇒ 挂账一次（条件 UPDATE 得手才报）
                RefundFailedManualReport.report(opsExceptionService, op, "NOT_FOUND",
                        "渠道查无此退款单（NOT_FOUND），本地未记已退");
                opsAlertDispatcher.send("WECHAT_REFUND_NOT_FOUND", "微信退款渠道未受理",
                        "opId=" + op.getOperationId() + " outRefundNo=" + op.getGatewayTradeNo()
                                + " 渠道未受理，本地未记已退");
                return 1;
            }
            if ("COMPLETED".equals(op.getStatus())) {
                op.setReason(nextReason);
                paymentOperationMapper.updateById(op);
                opsAlertDispatcher.send("WECHAT_REFUND_NOT_FOUND_LEGACY_LOCAL_REVIEW",
                        "微信退款渠道未受理但本地已记完成",
                        "opId=" + op.getOperationId() + " outRefundNo=" + op.getGatewayTradeNo()
                                + " 须人工核对本地退款冲正");
                return 1;
            }
            return 0;
        }
        if (paymentService != null
                && ("REFUND_PROCESSING".equals(op.getStatus()) || "REFUND_FAILED".equals(op.getStatus()))) {
            return advanceRechargeRefund(op, "NOT_FOUND", nextReason) ? 1 : 0;
        }
        if ("COMPLETED".equals(op.getStatus())) {
            op.setReason(nextReason);
            paymentOperationMapper.updateById(op);
            // WA-064：beb9357a 只把 reason marker 换成 [refund:NOT_FOUND]，能移出
            // 「reason LIKE %[refund:PROCESSING]%」扫描臂；但 refund_context.localStatus=
            // CHANNEL_FINALIZED 的行走的是「localStatus IN ('PENDING','CHANNEL_FINALIZED')」扫描臂，
            // 只改 reason 照样每轮重命中、重复告警。复用既有收尾机制（与 advanceRechargeRefund 成功路径
            // 同一把）把 localStatus CAS 成 DONE 移出扫描集；渠道 404 = 渠道查无此退款单，继续查单无意义。
            // 上下文缺失 / localStatus=PENDING / CAS 失败时保持旧行为（下轮再扫，宁重复告警不丢痕迹）。
            if (paymentService != null) {
                paymentService.markRechargeRefundContextDone(op);
            }
            opsAlertDispatcher.send("WECHAT_REFUND_NOT_FOUND_LEGACY_LOCAL_REVIEW",
                    "微信退款渠道未受理但本地已记完成",
                    "opId=" + op.getOperationId() + " outRefundNo=" + op.getGatewayTradeNo()
                            + " 须人工核对本地退款冲正");
            return 1;
        }
        return 0;
    }

    /**
     * 渠道终态失败：{@code ABNORMAL}（退款异常，可人工重发）/ {@code CLOSED}（退款单已关闭，不会再退）。
     * 两者都是「钱没退到用户」，本地必须落终态并告警。
     */
    private static boolean isChannelFailure(String status) {
        return "ABNORMAL".equalsIgnoreCase(status) || "CLOSED".equalsIgnoreCase(status);
    }

    /** 可选注入：未自动收口的组合走 ops_exception 去重告警（OPEN 期间不重发），避免每分钟刷屏。 */
    private OpsExceptionService opsExceptionService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    /**
     * 未自动收口（未知渠道终态 / 本地状态与渠道状态不匹配 / 存量已记完成但渠道失败）：
     * 只报异常卡点，**绝不改资金状态**。dedupScope=operationId，避开 ops_exception 外键列。
     */
    private void reportUnhandled(PaymentOperation op, String status, String note) {
        if (opsExceptionService == null) {
            log.error("wechat refund unhandled opId={} channelStatus={} localStatus={} {}",
                    op.getOperationId(), status, op.getStatus(), note);
            return;
        }
        try {
            opsExceptionService.report("WECHAT_REFUND_STATUS_UNHANDLED", "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, op.getOrderId(), op.getUserId()),
                    op.getOperationId(),
                    "微信退款渠道状态未自动收口",
                    "opId=" + op.getOperationId() + " 渠道状态=" + status + " 本地状态=" + op.getStatus()
                            + "；" + note);
        } catch (Exception e) {
            log.warn("ops exception report failed opId={}: {}", op.getOperationId(), e.toString());
        }
    }

    private boolean advanceRechargeRefund(PaymentOperation op, String status, String nextReason) {
        if (paymentService == null) {
            return false;
        }
        boolean hasBalanceSlice = balanceRefundService != null
                && balanceRefundService.hasChannelSlice(op.getGatewayTradeNo());
        boolean confirmed = hasBalanceSlice
                ? paymentService.confirmRechargeChannelRefundWithoutLocalCompensation(
                        resolveOutTradeNo(op), op, status, nextReason)
                : paymentService.confirmRechargeChannelRefund(
                        resolveOutTradeNo(op), op, status, nextReason);
        if (!confirmed) {
            return false;
        }
        boolean success = "SUCCESS".equalsIgnoreCase(status);
        if (hasBalanceSlice) {
            if (success) {
                balanceRefundService.confirmChannelSliceSuccess(op.getGatewayTradeNo());
            } else {
                balanceRefundService.failChannelSlice(op.getGatewayTradeNo(), nextReason);
            }
        }
        paymentService.markRechargeRefundContextDone(op);
        return true;
    }

    private boolean isWeChatConfigured() {
        try {
            return weChatPayClient.v3().properties().isConfigured();
        } catch (Exception e) {
            return false;
        }
    }

    private static String resolveOutTradeNo(PaymentOperation op) {
        if (op.getOrderId() != null && !op.getOrderId().isBlank()) {
            return op.getOrderId().trim();
        }
        // 充值退款流水 order_id 为空，reason 尾部带充值单号。R22-1（四端审计 2026-11-12）：
        // 写入侧此前拼的是「空格 + 单号」而本类只认 '#' ⇒ 充值 PROCESSING 行永被跳过。
        // 现兼容两种形态：新格式 "#orderId"（2026-11-12 起）与存量空格分隔尾部（纯数字）。
        String reason = op.getReason() == null ? "" : op.getReason().trim();
        int hash = reason.lastIndexOf('#');
        if (hash >= 0 && hash + 1 < reason.length()) {
            String candidate = reason.substring(hash + 1).trim();
            int space = candidate.indexOf(' ');
            String id = space > 0 ? candidate.substring(0, space) : candidate;
            if (!id.isEmpty()) {
                return id;
            }
        }
        // 存量旧格式：空格分隔的最后一个 token（充值单号是纯数字）
        int space = reason.lastIndexOf(' ');
        if (space >= 0 && space + 1 < reason.length()) {
            String tail = reason.substring(space + 1).trim();
            if (!tail.isEmpty() && tail.chars().allMatch(Character::isDigit)) {
                return tail;
            }
        }
        return null;
    }
}
