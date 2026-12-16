package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PaymentOperation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * N-003（测试计划 §21 未纳入项）：渠道退款失败单笔挂账上报。
 *
 * <p>复用既有 {@code ops_exception} 作为单笔挂账台账（不新建表），类型
 * {@code REFUND_FAILED_MANUAL}（20 字符 ≤ varchar(32)）。</p>
 *
 * <p>🔴 只在「状态写入 REFUND_FAILED 成功」的迁移点调用一次（条件 UPDATE 影响行数 > 0 /
 * 新建痕迹行），不在周期巡检里重复报 ⇒ 重复任务不重复报（dedup=operationId），
 * 运营 resolve 后不会被再次拉起。</p>
 */
final class RefundFailedManualReport {

    private static final Logger log = LoggerFactory.getLogger(RefundFailedManualReport.class);
    /** ops_exception.exception_type 列宽 varchar(32)（两个字符余量；见 check:exception-type-dict）。 */
    static final String TYPE = "REFUND_FAILED_MANUAL";
    static final String TITLE = "渠道退款失败待人工处置";
    /** 对账 recon_date 统一按 Asia/Shanghai 口径（与 ReconciliationService 一致）。 */
    private static final ZoneId RECON_ZONE = ZoneId.of("Asia/Shanghai");

    private RefundFailedManualReport() {
    }

    /**
     * @param opsExceptionService 可选注入，未注入（测试/裁剪装配）时静默跳过
     * @param op                  失败的退款流水（{@code payment_operation} 行），dedup 锚定 operationId
     * @param channelStatus       渠道返回状态（ABNORMAL / CLOSED / NOT_FOUND 等），无渠道码时传 null
     * @param cause               失败原因/场景说明
     */
    static void report(OpsExceptionService opsExceptionService, PaymentOperation op,
                       String channelStatus, String cause) {
        if (opsExceptionService == null || op == null) {
            return;
        }
        try {
            opsExceptionService.report(TYPE, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(
                            null, null, op.getOrderId(), op.getUserId()),
                    op.getOperationId(),
                    TITLE,
                    detail(op, channelStatus, cause));
        } catch (Exception e) {
            // 挂账是「有人看得见」的兜底，报不上不得影响已经落库的 REFUND_FAILED 状态
            log.warn("refund failed manual report failed opId={}: {}", op.getOperationId(), e.toString());
        }
    }

    static String detail(PaymentOperation op, String channelStatus, String cause) {
        LocalDate reconDate = LocalDate.now(RECON_ZONE);
        return "opId=" + op.getOperationId()
                + " orderId=" + dashIfBlank(op.getOrderId())
                + " channel=" + dashIfBlank(op.getChannel())
                + " amountCents=" + op.getAmountCents()
                + " outRefundNo=" + dashIfBlank(op.getGatewayTradeNo())
                + " 渠道状态=" + dashIfBlank(channelStatus)
                + " 原因=" + dashIfBlank(cause)
                + "；对账指引：payment_reconciliation recon_date=" + reconDate
                + "（Asia/Shanghai） channel=" + dashIfBlank(op.getChannel())
                + "（按 recon_date+channel 聚合），核对当日 diff_cents/detail 是否已计入该笔；"
                + "处置路径：异常台 claim → resolve 填写处置结论与凭证";
    }

    private static String dashIfBlank(String v) {
        return v == null || v.isBlank() ? "-" : v;
    }
}
