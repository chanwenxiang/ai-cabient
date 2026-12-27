package com.aicabinet.trade.service;

import com.aicabinet.trade.support.ScheduleZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 每日凌晨固化前一日毛利快照（改成本不回溯）。 */
@Component
public class FinanceMarginLockScheduler {
    private static final String FINANCE_MARGIN = "finance-margin";


    private static final Logger log = LoggerFactory.getLogger(FinanceMarginLockScheduler.class);

    /** R19-B：回扫窗口（天）。停机/漏跑超过一天时，旧实现只补昨日，更早的业务日永久缺固化行。 */
    static final int BACKFILL_DAYS = 7;

    private final FundBillService fundBillService;
    private final ScheduledTaskService taskService;
    /** 可选 setter 注入（免改构造器签名与既有单测）：判「哪些业务日缺固化行」。 */
    private com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper marginLockMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMarginLockMapper(com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper marginLockMapper) {
        this.marginLockMapper = marginLockMapper;
    }

    public FinanceMarginLockScheduler(FundBillService fundBillService,
                                      ScheduledTaskService taskService) {
        this.fundBillService = fundBillService;
        this.taskService = taskService;
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void solidifyYesterday() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(FINANCE_MARGIN, 1800)) {
            return;
        }
        boolean failed = false;
        String summary = "本次未固化毛利快照";
        try {
            LocalDate yesterday = LocalDate.now(ScheduleZones.ZONE).minusDays(1);
            // R19-B：只补缺失日，已固化日不重算（改成本不回溯）；单日失败不阻断其余日期，
            // 但任务结果记 FAILED，避免部分失败被 SUCCESS 掩盖。
            List<LocalDate> targets = new ArrayList<>();
            if (marginLockMapper == null) {
                targets.add(yesterday);
            } else {
                // 一次 selectBatchIds 查出窗口内已固化日，避免逐日 selectById 的 N+1（保持由远及近顺序）
                List<LocalDate> candidates = new ArrayList<>();
                for (int i = BACKFILL_DAYS - 1; i >= 0; i--) {
                    candidates.add(yesterday.minusDays(i));
                }
                java.util.Set<LocalDate> lockedDays = new java.util.HashSet<>();
                for (var lock : marginLockMapper.selectBatchIds(candidates)) {
                    if (lock != null && lock.getBizDate() != null) {
                        lockedDays.add(lock.getBizDate());
                    }
                }
                for (LocalDate day : candidates) {
                    if (!lockedDays.contains(day)) {
                        targets.add(day);
                    }
                }
            }
            long orders = 0;
            int done = 0;
            List<String> failedDays = new ArrayList<>();
            for (LocalDate day : targets) {
                taskService.ensureLeaseHeld();
                try {
                    var dto = fundBillService.solidifyMargin(null, day);
                    orders += dto.orderCount();
                    done++;
                } catch (Exception e) {
                    failedDays.add(day.toString());
                    log.warn("finance margin solidify failed day={}", day, e);
                }
            }
            summary = targets.isEmpty()
                    ? "近 " + BACKFILL_DAYS + " 天毛利快照均已固化"
                    : "已固化 " + done + " 个业务日毛利快照（至 " + yesterday + "），订单 "
                            + orders + " 笔" + (failedDays.isEmpty() ? "" : "，失败日期 " + failedDays);
            failed = !failedDays.isEmpty();
            log.info("finance margin solidify done: {}", summary);
        } catch (Exception e) {
            failed = true;
            summary = e.getMessage();
            log.warn("finance margin solidify failed", e);
        } finally {
            taskService.finish(FINANCE_MARGIN, failed ? "FAILED" : "SUCCESS", summary, start);
        }
    }
}
