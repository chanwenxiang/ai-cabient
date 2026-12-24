package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.OpsMonitoringProperties;
import com.aicabinet.trade.domain.PayScoreOrder;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.PayScoreOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class OpsExceptionScannerService {
    private static final String OPS_EXCEPTION_SCANNER = "ops-exception-scanner";

    /** 单次扫描每种状态最多处理条数，避免积压时一次打爆库。 */
    private static final int SCAN_BATCH = 500;

    private final ShoppingSessionMapper sessionRepository;
    private final PayScoreOrderMapper payScoreOrderRepository;
    private final OpsExceptionService exceptionService;
    private final OpsMonitoringProperties properties;
    private final ScheduledTaskService taskService;
    private final SystemConfigService systemConfigService;

    /** V604 发票超期/待红冲扫描的 mapper（setter 注入，避免改构造签名波及存量装配/单测）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.mapper.InvoiceRequestMapper invoiceRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.mapper.CabinetOrderMapper orderRepository;

    public OpsExceptionScannerService(ShoppingSessionMapper sessionRepository,
                                      PayScoreOrderMapper payScoreOrderRepository,
                                      OpsExceptionService exceptionService,
                                      OpsMonitoringProperties properties,
                                      ScheduledTaskService taskService,
                                      SystemConfigService systemConfigService) {
        this.sessionRepository = sessionRepository;
        this.payScoreOrderRepository = payScoreOrderRepository;
        this.exceptionService = exceptionService;
        this.properties = properties;
        this.taskService = taskService;
        this.systemConfigService = systemConfigService;
    }

    @Scheduled(fixedDelayString = "${aicabinet.ops-monitoring.scan-interval-ms:30000}", initialDelay = 15000)
    public void scan() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(OPS_EXCEPTION_SCANNER, 600)) {
            return;
        }
        boolean failed = false;
        boolean finished = false;
        String summary = "运维监控未启用";
        try {
        if (!properties.enabled()) {
            // P3-72（2026-12-05）：开关关闭不是「执行成功」——原实现落到 finally 的 finish(SUCCESS)
            // 假绿且推进 last_run_at，看护永不告警。记 SKIPPED（调度台渲染 warning 色），
            // 沿用 OpsFeeBillJob/ReconciliationScheduler 的 finish(SKIPPED) 先例。
            taskService.finish(OPS_EXCEPTION_SCANNER, ScheduledTaskService.RESULT_SKIPPED,
                    "运维监控未启用（ops-monitoring.enabled=false）", start);
            finished = true;
            return;
        }
        // WAITING_UPLOAD → UPLOAD_STUCK 那一路扫描已删（2026-10-17 拍板「A 全撤」）：该状态在全代码
        // 无任何写入者，扫描恒为 0 条。状态枚举与字典标签刻意保留，历史 UPLOAD_STUCK 异常行仍要渲染中文。
        int door = scanDoorOpen();
        int recognizing = scanUpdatedState(SessionState.RECOGNIZING,
                systemConfigService.getInt(SystemConfigService.OPS_SCAN_RECOGNITION_STUCK_MINUTES,
                        properties.recognitionStuckMinutes()),
                "RECOGNITION_STUCK", "HIGH", "商品识别滞留");
        int settling = scanUpdatedState(SessionState.SETTLING,
                systemConfigService.getInt(SystemConfigService.OPS_SCAN_SETTLEMENT_STUCK_MINUTES,
                        properties.settlementStuckMinutes()),
                "SETTLEMENT_STUCK", "CRITICAL", "订单结算滞留");
        int payScore = scanPayScoreOrders();
        int invoice = scanInvoices();
        summary = "开门滞留 " + door + "，识别 " + recognizing + "，结算 " + settling
                + "，支付分待处置 " + payScore + "，发票超期/待红冲 " + invoice;
    } catch (Exception e) {
        failed = true;
        finished = true;
        taskService.finish(OPS_EXCEPTION_SCANNER, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
        throw e;
    } finally {
        if (!finished) {
            taskService.finish(OPS_EXCEPTION_SCANNER, ScheduledTaskService.RESULT_SUCCESS, summary, start);
        }
    }
    }

    private int scanDoorOpen() {
        Instant cutoff = Instant.now().minus(
                systemConfigService.getInt(SystemConfigService.OPS_SCAN_DOOR_OPEN_MINUTES,
                        properties.doorOpenMinutes()),
                ChronoUnit.MINUTES);
        int n = 0;
        for (ShoppingSession session : sessionRepository.findByStateAndOpenTimeBefore(
                SessionState.SHOPPING, cutoff, SCAN_BATCH)) {
            report(session, "DOOR_OPEN_TOO_LONG", "CRITICAL",
                    "柜门长时间未关闭", "柜门开启超过 " + properties.doorOpenMinutes() + " 分钟");
            n++;
        }
        return n;
    }

    private int scanUpdatedState(SessionState state, int minutes, String type,
                                  String severity, String title) {
        Instant cutoff = Instant.now().minus(minutes, ChronoUnit.MINUTES);
        int n = 0;
        for (ShoppingSession session : sessionRepository.findByStateAndUpdatedAtBefore(
                state, cutoff, SCAN_BATCH)) {
            report(session, type, severity, title,
                    "会话在 " + state.name() + " 状态停留超过 " + minutes + " 分钟");
            n++;
        }
        return n;
    }

    /**
     * 批次B（2026-12-24）：支付分取消链的两个「只留状态+日志」终点落运营异常卡。
     * CANCEL_FAILED=渠道取消调用失败（微信侧服务单可能仍在）；REFUND_REQUIRED=会话取消时
     * 已扣款、渠道退款 API 未接入需人工退款。此前靠人工翻日志，已扣款单会沉底。
     * dedupScope=payscoreOrderId 防周期扫描刷屏；refs 只带 userId（session/order 外键
     * 不保证存在，标识写进 detail）。渠道释放/退款 API 本身未接入，不在此自动处置。
     */
    private int scanPayScoreOrders() {
        int n = 0;
        for (PayScoreOrder po : payScoreOrderRepository.findByOrderStates(
                java.util.List.of("CANCEL_FAILED", "REFUND_REQUIRED"), SCAN_BATCH)) {
            String detail = "payscoreOrderId=" + po.getPayscoreOrderId()
                    + " outOrderNo=" + po.getOutOrderNo()
                    + " orderId=" + po.getOrderId()
                    + " state=" + po.getOrderState()
                    + " amountCents=" + po.getTotalAmountCents()
                    + "，渠道释放/退款需人工跟进";
            var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, po.getUserId());
            if ("REFUND_REQUIRED".equals(po.getOrderState())) {
                exceptionService.report("PAYSCORE_REFUND_REQUIRED", "CRITICAL", refs,
                        po.getPayscoreOrderId(), "支付分已扣款待渠道退款", detail);
            } else {
                exceptionService.report("PAYSCORE_CANCEL_FAILED", "HIGH", refs,
                        po.getPayscoreOrderId(), "支付分订单渠道取消失败待人工处置", detail);
            }
            n++;
        }
        return n;
    }

    /**
     * V604 发票两路对账扫描（复用 OpsException 异常卡，dedupScope=invoiceId 防刷屏）：
     * 1) 超承诺时限未交付（PENDING/ISSUED 且 promised_deliver_at 已过）→ INVOICE_DELIVERY_OVERDUE；
     * 2) 已开具/已交付后订单发生退款 → 标记 RED_FLUSH_PENDING + INVOICE_RED_FLUSH_PENDING 卡。
     * 退款入口多路（消费者争议退款/部分退款/免单/运营处置），逐路埋点易漏，故以扫描对账
     * cabinet_order.refunded_cents 为统一接入点，覆盖全部路径与历史存量；先落状态再建卡，
     * 建卡失败时下轮凭 RED_FLUSH_PENDING 状态重试（dedup 保证不重复建卡）。
     */
    private int scanInvoices() {
        if (invoiceRepository == null || orderRepository == null) {
            return 0;
        }
        int n = 0;
        Instant now = Instant.now();
        for (var inv : invoiceRepository.findOverdueUndelivered(now, SCAN_BATCH)) {
            var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(
                    null, null, inv.getOrderId(), inv.getUserId());
            exceptionService.report("INVOICE_DELIVERY_OVERDUE", "HIGH", refs,
                    String.valueOf(inv.getInvoiceId()), "发票超承诺时限未交付",
                    "invoiceId=" + inv.getInvoiceId() + " orderId=" + inv.getOrderId()
                            + " status=" + inv.getStatus()
                            + " promisedDeliverAt=" + inv.getPromisedDeliverAt()
                            + " amountCents=" + inv.getAmountCents()
                            + "，请尽快开具交付或联系用户说明");
            n++;
        }
        for (var inv : invoiceRepository.findIssuedForRedFlushCheck(SCAN_BATCH)) {
            var order = orderRepository.findById(inv.getOrderId()).orElse(null);
            // 只认受理后新增退款：部分退款后按未退金额开的票，refunded 不超过受理快照，不误标
            if (order == null || order.getRefundedCents() <= inv.getRefundedCentsSnapshot()) {
                continue;
            }
            if (!InvoiceService.STATUS_RED_FLUSH_PENDING.equals(inv.getStatus())
                    || inv.getRedFlushRefundCents() == null
                    || inv.getRedFlushRefundCents() != order.getRefundedCents()) {
                if (!InvoiceService.STATUS_RED_FLUSH_PENDING.equals(inv.getStatus())) {
                    inv.setRedFlushPendingAt(now);
                }
                inv.setStatus(InvoiceService.STATUS_RED_FLUSH_PENDING);
                inv.setRedFlushRefundCents(order.getRefundedCents());
                inv.setUpdatedAt(now);
                invoiceRepository.updateById(inv);
            }
            var refs = new OpsExceptionService.ExceptionReport.ExceptionRefs(
                    null, null, inv.getOrderId(), inv.getUserId());
            exceptionService.report("INVOICE_RED_FLUSH_PENDING", "HIGH", refs,
                    String.valueOf(inv.getInvoiceId()), "已开票订单退款待红冲",
                    "invoiceId=" + inv.getInvoiceId() + " orderId=" + inv.getOrderId()
                            + " amountCents=" + inv.getAmountCents()
                            + " refundedCents=" + order.getRefundedCents()
                            + "，请在税控侧红冲/作废并确认交付状态");
            n++;
        }
        return n;
    }

    private void report(ShoppingSession session, String type, String severity,
                        String title, String detail) {
        exceptionService.report(type, severity, new OpsExceptionService.ExceptionReport.ExceptionRefs(session.getDeviceId(), session.getSessionId(), session.getOrderId(), session.getUserId()), title, detail);
    }
}
