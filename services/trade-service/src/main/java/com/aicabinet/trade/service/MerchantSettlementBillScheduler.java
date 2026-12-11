package com.aicabinet.trade.service;

import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.util.List;

/**
 * 商户月度结算单重建调度（CB-020 ②）。
 *
 * <p>每日 02:40 重建「上月 + 本月」两张账期：上月为关账终值，
 * 本月为滚动快照。错峰在资金域任务之后，避免与资金域任务抢连接池
 * （铁律：@Scheduled 并发数 ≤ Hikari 池上限）。</p>
 *
 * <p>WA-032：对账（ReconciliationScheduler）已从 01:30 改为 <b>10:30 主跑 + 14:30 重试</b>
 * （MA-406，微信 tradebill 次日 9 点后才生成，01:30 拉昨日账单必 500）。本任务 02:40
 * 与对账不再有「先对账后建单」的时序关系，但<b>无数据依赖</b>：结算单重建读的是
 * 订单/分账（order_revenue_split 按订单 created_at 聚合），不读 payment_reconciliation 表。
 * 唯一影响是<b>月末差异感知滞后一天</b>：月末最后一天 10:30 对账发现的差异，要到
 * 次日 02:40 的重建才会进上月关账终值 —— 运营核对上月账单时注意此窗口。</p>
 */
@Component
public class MerchantSettlementBillScheduler {
    private static final String SETTLEMENT_BILL = "settlement-bill";

    private static final Logger log = LoggerFactory.getLogger(MerchantSettlementBillScheduler.class);

private final MerchantSettlementBillService settlementBillService;
    private final ScheduledTaskService taskService;

    /**
     * #4（2026-12-10）：本月之外还要向前重算的未确认账期数，默认 3。
     *
     * <p>成本随 N 线性上涨（每月一次整月聚合 + 逐商户 upsert），跨月补缴/退款冲正的延迟
     * 实际集中在 1–2 个月，3 够用。</p>
     */
    @Value("${aicabinet.settlement-bill.rebuild-window-months:3}")
    private int rebuildWindowMonths = 3;

    public MerchantSettlementBillScheduler(MerchantSettlementBillService settlementBillService,
                                           ScheduledTaskService taskService) {
        this.settlementBillService = settlementBillService;
        this.taskService = taskService;
    }

    @Scheduled(
            cron = "${aicabinet.settlement-bill.scheduled-cron:0 40 2 * * *}",
            zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void rebuildMonthlyBills() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(SETTLEMENT_BILL, 1800)) {
            return;
        }
        boolean failed = false;
        String summary = "结算单重建未执行";
        try {
YearMonth current = YearMonth.now(ScheduleZones.ZONE);
            // #4（2026-12-10）：窗口不再写死「上月+本月」——按「本月 + 最近 N 个仍有未确认账单的账期」
            // 逐月重算。滑出窗口的月份若还有 PENDING 单，迟到落账的分账行就永远吸收不进来。
            List<YearMonth> months = settlementBillService.rebuildWindowMonths(rebuildWindowMonths);
            int merchants = 0;
            for (YearMonth month : months) {
                merchants += settlementBillService.rebuildMonth(month);
            }
            // 已确认账期冻结、重建不覆盖 → 用只读重算比对暴露迟到分账，落 ops_exception 由运营走调整单
            // 🔴 计数含「口径回填 LOW」与「真迟到分账 HIGH」两类（2026-12-11 审阅）：摘要不能统一写成
            // 「迟到分账差异」，否则运营按摘要去调账，正是 MA-587 要消除的误导。分级以异常台 severity 为准。
            int drift = settlementBillService.detectConfirmedBillDrift(rebuildWindowMonths);
            summary = "结算单重建 " + months + " 共 " + merchants + " 商户；已确认账期差异 "
                    + drift + " 单（含口径回填，按异常台 severity 分级处理）";
            log.info("scheduled settlement bill rebuild completed: {} window-months={}",
                    summary, rebuildWindowMonths);
        } catch (Exception e) {
            failed = true;
            taskService.finish(SETTLEMENT_BILL, "FAILED", e.getMessage(), start);
            log.error("scheduled settlement bill rebuild failed", e);
        } finally {
            if (!failed) {
                taskService.finish(SETTLEMENT_BILL, "SUCCESS", summary, start);
            }
        }
    }
}
