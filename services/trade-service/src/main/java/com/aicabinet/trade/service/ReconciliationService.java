package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.PaymentPlatformBillLineDto;
import com.aicabinet.common.dto.PaymentReconciliationDetailDto;
import com.aicabinet.common.dto.PaymentReconciliationDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.util.SensitiveMask;
import com.aicabinet.trade.domain.PaymentPlatformBillLine;
import com.aicabinet.trade.domain.PaymentReconciliation;
import com.aicabinet.trade.reconciliation.PlatformBillLine;
import com.aicabinet.trade.reconciliation.PlatformBillNotProvidedException;
import com.aicabinet.trade.service.support.ReconciliationServiceSupport;
import com.aicabinet.trade.mapper.PaymentReconciliationMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class ReconciliationService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final PaymentReconciliationMapper reconRepository;
    private final ReconciliationServiceSupport support;
    private final ReconciliationService self;
    private final OpsAlertDispatcher alertDispatcher;
    /** CB-020③：读配置通道费率（bps）做实结/配置差异告警；null 容错走默认 60bps（同 FundBillService）。 */
    private final SystemConfigService systemConfigService;
    private final AdminAuditService auditService;
    private final ChannelFeeLedgerService channelFeeLedgerService;

    /**
     * 2026-12-10 复审 #6：对账差异的运营异常台账（可选注入）。
     *
     * <p>用 setter 注入而非构造器参数：本类构造器被多处测试直接 {@code new}，
     * 加参数会波及全部测试桩；未注入时 MISMATCH 仍只走告警 + metrics（与修复前一致，不会炸）。
     */
    private OpsExceptionService opsExceptionService;

    /** 费率差异告警的绝对阈值（bps）：实结费率与配置费率差超过 1% 即提示复核。 */
    static final long FEE_RATE_ALERT_ABS_BPS = 100;
    /** 费率差异告警的相对阈值：超过配置费率的 25%（低费率下绝对 100bps 过钝的补充）。 */
    static final double FEE_RATE_ALERT_REL_RATIO = 0.25d;

    public ReconciliationService(PaymentReconciliationMapper reconRepository,
                                 ReconciliationServiceSupport support,
                                 @Lazy ReconciliationService self,
                                 OpsAlertDispatcher alertDispatcher,
                                 SystemConfigService systemConfigService,
                                 AdminAuditService auditService,
                                 ChannelFeeLedgerService channelFeeLedgerService) {
        this.reconRepository = reconRepository;
        this.support = support;
        this.self = self;
        this.alertDispatcher = alertDispatcher;
        this.systemConfigService = systemConfigService;
        this.auditService = auditService;
        this.channelFeeLedgerService = channelFeeLedgerService;
    }

    /** 2026-12-10 复审 #6：可选注入（未装配时 MISMATCH 只告警，行为与修复前一致）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOpsExceptionService(OpsExceptionService opsExceptionService) {
        this.opsExceptionService = opsExceptionService;
    }

    @Transactional(readOnly = true)
    public List<PaymentReconciliationDto> list(Long operatorId, LocalDate from, LocalDate to, String channel) {
        return self.list(operatorId, from, to, channel, null, null);
    }

    @Transactional(readOnly = true)
    public List<PaymentReconciliationDto> list(Long operatorId, LocalDate from, LocalDate to,
                                             String channel, String status, String keyword) {
        LocalDate end = to != null ? to : LocalDate.now(ZONE);
        LocalDate start = from != null ? from : end.minusDays(30);
        String ch = channel != null && !channel.isBlank() ? channel.trim().toUpperCase() : null;
        return reconRepository.findByReconDateBetweenOrderByReconDateDesc(start, end).stream()
                .filter(r -> ch == null || ch.equalsIgnoreCase(r.getChannel()))
                .filter(r -> status == null || status.isBlank()
                        || status.trim().equalsIgnoreCase(r.getStatus()))
                .filter(r -> matchesReconKeyword(r, keyword))
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResult<PaymentReconciliationDto> listPage(Long operatorId, ReconListPageQuery query) {
        LocalDate end = query.to() != null ? query.to() : LocalDate.now(ZONE);
        LocalDate start = query.from() != null ? query.from() : end.minusDays(30);
        int p = Math.max(query.page(), 0);
        int s = Math.min(Math.max(query.size(), 1), 100);
        var result = reconRepository.searchPage(start, end, query.channel(), query.status(), query.keyword(), p, s);
        List<PaymentReconciliationDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    public record ReconListPageQuery(
            LocalDate from, LocalDate to, String channel, String status, String keyword, int page, int size) {}

    private static boolean matchesReconKeyword(PaymentReconciliation r, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String kw = keyword.trim().toLowerCase();
        return String.valueOf(r.getReconId()).contains(kw)
                || (r.getReconDate() != null && r.getReconDate().toString().contains(kw))
                || (r.getChannel() != null && r.getChannel().toLowerCase().contains(kw));
    }

    @Transactional(readOnly = true)
    public PaymentReconciliationDetailDto getDetail(Long operatorId, Long reconId) {
        PaymentReconciliation recon = reconRepository.findById(reconId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, ApiMessages.RECONCILIATION_NOT_FOUND));
        List<PaymentPlatformBillLineDto> lines = support.billLineRepository().findByReconId(reconId).stream()
                .map(this::toLineDto)
                .toList();
        return new PaymentReconciliationDetailDto(toDto(recon), maskDetailJson(recon.getDetail()), lines);
    }

    /**
     * 三段式：分布式锁内先<b>事务外</b>下载渠道账单（HTTP 不占 DB 连接/事务/advisory lock），
     * 再经 self 代理进短事务落库。此前 runDaily 整段 @Transactional 且 doReconcile 内含
     * fetchBill HTTP，渠道慢/挂时事务与连接被长时间占用，advisory lock 也随之久持。
     */
    public PaymentReconciliationDto runDaily(Long operatorId, LocalDate date, String channel) {
        if (date == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "对账日期不能为空");
        }
        // 空渠道不得默认微信：调用方漏传渠道会把支付宝/聚合账单记到微信台账假平账。
        if (channel == null || channel.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "对账渠道不能为空");
        }
        String ch = channel.trim().toUpperCase();
        // 渠道白名单：未知渠道此前直达账单注册表/台账过滤，可能落一行假对账批次。
        if (!Set.of("WECHAT", "ALIPAY", "MOCK").contains(ch)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "对账渠道不在支持范围（WECHAT/ALIPAY/MOCK）：" + ch);
        }
        // 未来日期无账单可对：拒绝静默落 EMPTY/MISMATCH 假批次（当天由渠道 T+1 规则拦）。
        if (date.isAfter(LocalDate.now(ZONE))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "对账日期不能晚于今天：" + date);
        }
        return runWithDailyLock(date, ch, () -> {
            FetchedBill bill = fetchBillOutsideTx(date, ch);
            return self.persistDailyRecon(operatorId, date, ch, bill.lines(), bill.missingPreview());
        });
    }

    private record FetchedBill(List<PlatformBillLine> lines, String missingPreview) {}

    /** 渠道账单下载（事务外 HTTP）。平台未提供账单按「平台侧无数据」继续，口径见 doReconcile 注释。 */
    private FetchedBill fetchBillOutsideTx(LocalDate date, String channel) {
        try {
            return new FetchedBill(support.billProviderRegistry().fetchBill(channel, date), null);
        } catch (PlatformBillNotProvidedException e) {
            log.warn("reconciliation platform bill not provided date={} channel={} reason={} preview={}",
                    date, channel, e.getMessage(), e.preview());
            return new FetchedBill(List.of(), e.preview());
        }
    }

    /** 落库短事务：advisory lock + 明细重写 + 对账计算，事务内无 HTTP。 */
    @Transactional
    public PaymentReconciliationDto persistDailyRecon(Long operatorId, LocalDate date, String ch,
                                                      List<PlatformBillLine> platformLines,
                                                      String platformBillMissingPreview) {
        // 2026-12-10 复审 #23：先拿事务级 advisory lock（随本事务提交/回滚释放），再走明细重写。
        // 分布式锁的解锁点早于事务提交，那段窗口里第二个执行体的 deleteByReconId 看不到未提交明细，
        // 会把同一份对账导入两遍。数据库这把锁的释放点 = 事务边界，窗口消失。
        // 用 try 版本：拿不到立刻 409，与分布式锁同款快速失败。阻塞版会让「立即对账」一直挂到网关超时。
        if (!Boolean.TRUE.equals(reconRepository.tryLockDailyRecon(date.toString(), ch))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "对账任务处理中，请稍后重试");
        }
        boolean rebuilt = false;
        var existing = reconRepository.findByReconDateAndChannel(date, ch);
        if (existing.isPresent()) {
            // P3-待定②（口径 C，拍板材料 docs/PENDING_DECISIONS_5_2026-11-13.md，2026-11-13）：
            // 重跑不再「删除重建主行」——主行原地更新（reconId/createdAt 保留），audit 按 reconId
            // 关联的人工处置痕迹不脱链；仅明细行按 reconId 清后重写。审计 rebuilt 标记照旧。
            support.billLineRepository().deleteByReconId(existing.get().getReconId());
            rebuilt = true;
        }
        PaymentReconciliationDto dto = toDto(doReconcile(date, ch, existing.orElse(null),
                platformLines, platformBillMissingPreview));
        auditService.appendLog(operatorId, "RECONCILIATION_RUN", "PAYMENT_RECONCILIATION",
                String.valueOf(dto.reconId()),
                "date=" + date + ",channel=" + ch + ",rebuilt=" + rebuilt
                        + ",diffCents=" + dto.diffCents() + ",status=" + dto.status());
        return dto;
    }

    static String dailyReconciliationLockKey(LocalDate date, String channel) {
        return "reconciliation:run:" + date + ":" + channel;
    }

    private PaymentReconciliationDto runWithDailyLock(LocalDate date, String channel,
                                                      java.util.function.Supplier<PaymentReconciliationDto> action) {
        if (!support.distributedLockService().tryLock(dailyReconciliationLockKey(date, channel), 120, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "对账任务处理中，请稍后重试");
        }
        // 锁内含渠道账单下载 HTTP，120s 租约无看门狗时慢下载会被第二执行体接管重跑。
        java.util.concurrent.ScheduledFuture<?> heartbeat = support.distributedLockService()
                .startHeartbeat(dailyReconciliationLockKey(date, channel), 120);
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            // 2026-12-10 复审 #24：失败必须留痕 —— 否则对账页只显示「成功的那些天」，
            // 运营看不出某天根本没对过。
            registerFailedRunAfterTx(date, channel, e.getMessage());
            throw e;
        } catch (Exception e) {
            registerFailedRunAfterTx(date, channel, e.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            support.distributedLockService().stopHeartbeat(heartbeat);
            support.distributedLockService().unlock(dailyReconciliationLockKey(date, channel));
        }
    }

    /**
     * 失败留痕必须等外层事务结束再写。
     *
     * <p>外层事务可能已 INSERT 了本 {@code (date, channel)} 的 recon 行但尚未提交（唯一索引
     * {@code idx_recon_date_channel}）；此时独立事务读不到它、又会去插同一键，于是阻塞在
     * 外层未提交的索引项上，而外层正挂起等它返回 ⇒ 死锁，PG 杀掉一方后留痕静默失败。
     * afterCompletion 时外层已回滚、唯一键已释放，写入才安全。
     */
    /** 提交后执行（无事务同步时立即执行，单测直调口径不变）；异常只记日志不回滚已提交对账。 */
    private void runAfterCommit(Runnable action) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager
                .isSynchronizationActive()) {
            action.run();
            return;
        }
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            action.run();
                        } catch (Exception e) {
                            log.warn("recon after-commit action failed", e);
                        }
                    }
                });
    }

    private void registerFailedRunAfterTx(LocalDate date, String channel, String message) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            self.recordFailedRun(date, channel, message);
            return;
        }
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        self.recordFailedRun(date, channel, message);
                    }
                });
    }

    /**
     * 2026-12-10 复审 #24：失败落一行 {@code FAILED}（独立事务）。
     *
     * <p>原实现失败时整个事务回滚，对账页上「那天」直接消失；而 {@code FAILED} 虽然写在
     * V493 的 CHECK 白名单里，全仓却没有任何写入点 —— 差异不可见是资金核查里最贵的缺陷。
     *
     * <p>两条路径：当天还没有行 ⇒ 插入一行 {@code FAILED} + 错误摘要；已有行（重跑失败）⇒
     * <b>不动</b>原状态与金额（保留处置痕迹），只记审计。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void recordFailedRun(LocalDate date, String channel, String message) {
        // CONCURRENCY: 调用方 runWithDailyLock 持 (date,channel) 日分布式锁串行化对账执行体；
        // 本方法 REQUIRES_NEW 独立事务只做失败留痕——已有行不动 status/金额、仅合并 detail.error
        // （并发合并后写覆盖先写，每次失败另有 appendLog 审计保全）；无行插入靠唯一索引
        // idx_recon_date_channel 兜底，撞键异常被下方 catch 记录、不掩盖原始失败。
        try {
            var existing = reconRepository.findByReconDateAndChannel(date, channel);
            if (existing.isPresent()) {
                // 状态/金额不动（保留处置痕迹），但把本次失败原因合并进 detail.error：
                // 此前只记审计，批次详情页看不到为什么重跑失败（2026-12-30 验收）。
                mergeErrorIntoDetail(existing.get(), message);
                auditService.appendLog(null, "RECONCILIATION_RUN_FAILED", "PAYMENT_RECONCILIATION",
                        String.valueOf(existing.get().getReconId()),
                        "date=" + date + ",channel=" + channel + ",existingStatus="
                                + existing.get().getStatus() + ",error=" + brief(message));
                // 主行状态与金额刻意不动（保留处置痕迹），但必须告警：否则运营页仍显示旧的
                // MATCHED，重跑失败只有翻审计日志才看得见。
                alertDispatcher.trySend("RECON_FAILED", "对账重跑失败",
                        "date=" + date + " channel=" + channel + " existingStatus="
                                + existing.get().getStatus() + " error=" + brief(message), Map.of());
                return;
            }
            PaymentReconciliation row = new PaymentReconciliation();
            row.setReconDate(date);
            row.setChannel(channel);
            row.setStatus("FAILED");
            row.setMatchedCount(0);
            row.setUnmatchedCount(0);
            row.setDiffCents(0L);
            Map<String, Object> detail = new HashMap<>();
            detail.put("error", brief(message));
            detail.put("failedAt", Instant.now().toString());
            try {
                row.setDetail(support.objectMapper().writeValueAsString(detail));
            } catch (Exception ignore) {
                row.setDetail("{\"error\":\"(detail 序列化失败)\"}");
            }
            reconRepository.save(row);
            alertDispatcher.trySend("RECON_FAILED", "对账任务失败",
                    "date=" + date + " channel=" + channel + " error=" + brief(message), Map.of());
        } catch (Exception e) {
            // 留痕本身失败不得掩盖原始异常，只告警
            log.error("record failed reconciliation row error date={} channel={}", date, channel, e);
        }
    }

    /** 把失败原因合并进既有批次 detail（保留原有勾稽字段，只覆写 error/failedAt）。 */
    private void mergeErrorIntoDetail(PaymentReconciliation row, String message) {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode detail;
            if (row.getDetail() != null && !row.getDetail().isBlank()
                    && support.objectMapper().readTree(row.getDetail()).isObject()) {
                detail = (com.fasterxml.jackson.databind.node.ObjectNode)
                        support.objectMapper().readTree(row.getDetail());
            } else {
                detail = support.objectMapper().createObjectNode();
            }
            detail.put("error", brief(message));
            detail.put("failedAt", Instant.now().toString());
            row.setDetail(support.objectMapper().writeValueAsString(detail));
            reconRepository.save(row);
        } catch (Exception e) {
            log.warn("merge recon error into detail failed reconId={}", row.getReconId(), e);
        }
    }

    private static String brief(String message) {
        if (message == null || message.isBlank()) {
            return "(no message)";
        }
        // 异常消息可嵌渠道响应/账单预览/download_url（签名地址），落 detail/审计/告警前先脱敏再截断
        String s = SensitiveMask.freeText(message.trim());
        return s.length() <= 300 ? s : s.substring(0, 300) + "…";
    }

    /**
     * detail JSON 出口脱敏：只掩自由文本字段（error / platformBillMissingPreview，
     * 存量行写入时未脱敏），计数与 ledgerOnlyOrderIds 等勾稽字段原样保留。
     * 解析失败（历史脏数据）整串过 freeText，宁可多掩不透传原文。
     */
    private String maskDetailJson(String detail) {
        if (detail == null || detail.isBlank()) {
            return detail;
        }
        try {
            var node = support.objectMapper().readTree(detail);
            if (node.isObject()) {
                var obj = (com.fasterxml.jackson.databind.node.ObjectNode) node;
                for (String field : List.of("error", "platformBillMissingPreview")) {
                    var v = obj.get(field);
                    if (v != null && v.isTextual()) {
                        obj.put(field, SensitiveMask.freeText(v.asText()));
                    }
                }
                return support.objectMapper().writeValueAsString(obj);
            }
        } catch (Exception ignore) {
            // 落到整串脱敏
        }
        return SensitiveMask.freeText(detail);
    }

    private PaymentReconciliation doReconcile(LocalDate date, String channel,
                                              PaymentReconciliation existing,
                                              List<PlatformBillLine> platformLines,
                                              String platformBillMissingPreview) {
        Instant start = date.atStartOfDay(ZONE).toInstant();
        Instant end = date.plusDays(1).atStartOfDay(ZONE).toInstant();

        long ledgerTotal = sumLedger(start, end, channel);
        // 2026-12-15：平台「未提供账单」（零交易日/账单未生成）与「解析失败」分开处理。
        // 支付宝对无账单不给明确信号，而是给一个下载地址、内容却是 HTML 错误页（实测 25 字节
        // `<h1>Error</h1> <p>`）。若当解析失败，零支付宝交易的日子会天天落 FAILED + 每天 2 封告警，
        // 真问题被噪音埋掉；若当空账单静默过，又回到 MA-649 的假绿。
        // ⇒ 平台没给账单时按「平台侧无数据」继续算：台账也空 ⇒ EMPTY 不告警；台账有交易 ⇒
        // 自然算出差额落 MISMATCH 并告警（这才是真问题）。原始摘要落 detail 可回溯。
        // 账单已由 fetchBillOutsideTx 在事务外下载，本方法只做 DB 计算/落库。
        long platformTotal = platformLines.stream().mapToLong(PlatformBillLine::amountCents).sum();
        // CB-020③：实结手续费聚合。feeProvided=false（通道不提供，如 Mock/支付宝未映射）⇒ 存 null
        // 与 0 区分——上层 FundBillService 据此走估算兜底而非误显示「实结 0 元」。
        long feeTotalCents = platformLines.stream()
                .map(PlatformBillLine::feeCents)
                .filter(java.util.Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum();
        boolean feeProvided = platformLines.stream().anyMatch(l -> l.feeCents() != null);
        long positiveGross = platformLines.stream()
                .filter(line -> line.amountCents() > 0)
                .mapToLong(PlatformBillLine::amountCents)
                .sum();
        ChannelFeeLedgerService.FeePosting feePosting = isChannelFeeLedgerChannel(channel)
                ? channelFeeLedgerService.recordDailyFee(date, channel, feeProvided ? feeTotalCents : null, positiveGross)
                : new ChannelFeeLedgerService.FeePosting(0L, "NONE");

        Set<String> ledgerOrderIds = collectLedgerOrderIds(start, end, channel);
        // 高危5逐单勾稽：只看单号存在+总额差为零时，逐单金额差可互相抵消假 MATCHED。
        // 平台侧按商户单号聚合净额，与台账逐单净额（购物/退款/充值毛额/充值退款）比对。
        Map<String, Long> ledgerAmountByOrder = collectLedgerAmountByOrder(start, end, channel);
        Map<String, Long> platformAmountByOrder = new HashMap<>();
        Set<String> seenPlatformLineKeys = new HashSet<>();
        int duplicatePlatformLines = 0;
        for (PlatformBillLine line : platformLines) {
            String lineKey = String.valueOf(line.platformTradeNo()) + "|"
                    + String.valueOf(line.platformRefundNo()) + "|"
                    + String.valueOf(line.merchantOrderNo()) + "|" + line.amountCents();
            if (!seenPlatformLineKeys.add(lineKey)) {
                duplicatePlatformLines++;
            }
            if (line.merchantOrderNo() != null && !line.merchantOrderNo().isBlank()) {
                platformAmountByOrder.merge(line.merchantOrderNo().trim(), line.amountCents(), Long::sum);
            }
        }
        Set<String> amountMismatchOrderIds = new HashSet<>();
        for (Map.Entry<String, Long> e : platformAmountByOrder.entrySet()) {
            Long ledgerAmount = ledgerAmountByOrder.get(e.getKey());
            if (ledgerAmount != null && !ledgerAmount.equals(e.getValue())) {
                amountMismatchOrderIds.add(e.getKey());
            }
        }
        Set<String> platformOrderIds = new HashSet<>();
        int matched = 0;
        int unmatched = 0;

        PaymentReconciliation recon = new PaymentReconciliation();
        if (existing != null) {
            // 口径 C：原地更新——reconId/createdAt 承接旧行（audit 处置痕迹按 reconId 不脱链）
            recon.setReconId(existing.getReconId());
            recon.setCreatedAt(existing.getCreatedAt());
        }
        recon.setReconDate(date);
        recon.setChannel(channel);
        recon.setLedgerTotal(ledgerTotal);
        recon.setPlatformTotal(platformTotal);
        recon.setDiffCents(platformTotal - ledgerTotal);
        recon.setChannelFeeCents(feeProvided ? feeTotalCents : null);
        recon = reconRepository.save(recon);

        for (PlatformBillLine line : platformLines) {
            boolean isMatched = line.merchantOrderNo() != null
                    && ledgerOrderIds.contains(line.merchantOrderNo().trim())
                    && !amountMismatchOrderIds.contains(line.merchantOrderNo().trim());
            if (line.merchantOrderNo() != null && !line.merchantOrderNo().isBlank()) {
                platformOrderIds.add(line.merchantOrderNo().trim());
            }
            if (isMatched) {
                matched++;
            } else {
                unmatched++;
            }
            PaymentPlatformBillLine entity = new PaymentPlatformBillLine();
            entity.setReconId(recon.getReconId());
            entity.setChannel(channel);
            entity.setPlatformTradeNo(line.platformTradeNo());
            entity.setPlatformRefundNo(line.platformRefundNo());
            entity.setMerchantOrderNo(line.merchantOrderNo());
            entity.setAmountCents(line.amountCents());
            entity.setFeeCents(line.feeCents());
            entity.setTradeTime(line.tradeTime());
            entity.setTradeType(line.tradeType());
            entity.setMatched(isMatched);
            entity.setRawDetail(line.rawDetail());
            support.billLineRepository().save(entity);
        }

        Set<String> ledgerOnlyOrderIds = new HashSet<>(ledgerOrderIds);
        ledgerOnlyOrderIds.removeAll(platformOrderIds);
        Map<String, Object> categories = classifyMismatch(recon.getDiffCents(), unmatched, ledgerOnlyOrderIds.size());
        if (!amountMismatchOrderIds.isEmpty()) {
            categories.put("AMOUNT_MISMATCH", amountMismatchOrderIds.size());
        }
        if (duplicatePlatformLines > 0) {
            categories.put("DUPLICATE_PLATFORM_LINES", duplicatePlatformLines);
        }
        recon.setMatchedCount(matched);
        recon.setUnmatchedCount(unmatched);
        // R22 §8.4（2026-11-16 按推荐修）：两侧都无数据不再冒充 MATCHED（核对过且相等），
        // 单独记 EMPTY；资金判定不变，只让运营台能区分「无交易」与「已平账」。
        // 两侧无单号但金额合计非零（无单号流水/汇总口径漂移）不是「无交易」，
        // 旧判据会落 EMPTY 把真实差额掩掉；EMPTY 必须同时差额为零。
        boolean empty = platformLines.isEmpty() && ledgerOrderIds.isEmpty()
                && recon.getDiffCents() == 0;
        recon.setStatus(empty ? "EMPTY"
                : (recon.getDiffCents() == 0 && unmatched == 0 && ledgerOnlyOrderIds.isEmpty()
                && amountMismatchOrderIds.isEmpty() && duplicatePlatformLines == 0
                ? "MATCHED" : "MISMATCH"));
        if ("MISMATCH".equals(recon.getStatus())) {
            // 告警+异常卡延到事务提交后：事务内 catch 下游 REQUIRED 事务异常会把本事务
            // 标 rollback-only 整笔回滚；提交前发告警则回滚后成假告警。
            long diffSnapshot = recon.getDiffCents();
            int unmatchedSnapshot = unmatched;
            int ledgerOnlySnapshot = ledgerOnlyOrderIds.size();
            runAfterCommit(() -> {
            support.cabinetMetrics().recordReconciliationMismatch();
            // V1：仅打指标运营无感知——补发运营告警（dispatcher 投递失败内部自吞，不影响主流程）
            if (alertDispatcher != null) {
                try {
                    alertDispatcher.send("RECON_MISMATCH", "对账差异待人工处置",
                            "date=" + date + " channel=" + channel
                                    + " platformTotal=" + platformTotal
                                    + " ledgerTotal=" + ledgerTotal
                                    + " diffCents=" + diffSnapshot
                                    + " unmatched=" + unmatchedSnapshot
                                    + "，请到运营后台对账页查看明细");
                } catch (Exception alertEx) {
                    log.warn("recon mismatch alert failed", alertEx);
                }
            }
            // 2026-12-10 复审 #6：差异落运营异常台账。此前只有告警 + metric，运营端没有处置入口，
            // 而重跑会原地覆盖 diff ⇒「当天差多少、谁查过」库里查不到。dedup 键 = recon:date:channel，
            // 已存在 OPEN 卡时复用（不重复建）；detail 带两侧总额与未匹配数，人工处置后可 resolve/archive。
            if (opsExceptionService != null) {
                try {
                    opsExceptionService.report("RECON_MISMATCH", "HIGH",
                            new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                            "recon:" + date + ":" + channel,
                            "对账差异待处置（" + date + " " + channel + "）",
                            "diffCents=" + diffSnapshot
                                    + "; platformTotal=" + platformTotal
                                    + "; ledgerTotal=" + ledgerTotal
                                    + "; unmatched=" + unmatchedSnapshot
                                    + "; ledgerOnly=" + ledgerOnlySnapshot);
                } catch (Exception exCard) {
                    log.warn("recon mismatch exception card failed", exCard);
                }
            }
            });
        }
        // CB-020③：费率异常检测（金额对平≠费率正常）。只告警不改 status——MISMATCH 语义留给金额/单据不平，
        // 费率异常复用 RECON_MISMATCH 告警通道投递（台账结论：差异告警复用 RECON_MISMATCH）。
        if (feeProvided) {
            // 费率分母用正向毛额：手续费按支付毛额计收，退款负行混入净额会把
            // 实结费率系统性抬高（退款越多越误报），与 recordDailyFee 的 positiveGross 同口径。
            PaymentReconciliation reconSnapshot = recon;
            runAfterCommit(() -> checkChannelFeeAnomaly(
                    reconSnapshot, date, channel, positiveGross, feeTotalCents));
        }
        recon.setCompletedAt(Instant.now());
        try {
            Map<String, Object> detail = new HashMap<>();
            detail.put("platformLineCount", platformLines.size());
            detail.put("ledgerOrderCount", ledgerOrderIds.size());
            detail.put("platformUnmatchedCount", unmatched);
            detail.put("ledgerOnlyCount", ledgerOnlyOrderIds.size());
            detail.put("ledgerOnlyOrderIds", ledgerOnlyOrderIds.stream().sorted().limit(50).toList());
            detail.put("amountMismatchCount", amountMismatchOrderIds.size());
            detail.put("amountMismatchOrderIds", amountMismatchOrderIds.stream().sorted().limit(50).toList());
            detail.put("duplicatePlatformLineCount", duplicatePlatformLines);
            detail.put("mismatchCategories", categories);
            detail.put("channelFeeCents", feeProvided ? feeTotalCents : null);
            detail.put("channelFeeProvided", feeProvided);
            detail.put("channelFeeLedgerCents", feePosting.amountCents());
            detail.put("channelFeeLedgerSource", feePosting.source());
            detail.put("cashNetCents", platformTotal - feePosting.amountCents());
            // 2026-12-15：平台未提供账单的留证（零交易日不告警，但运营要能看出当天没拿到账单）
            detail.put("platformBillMissing", platformBillMissingPreview != null);
            if (platformBillMissingPreview != null) {
                detail.put("platformBillMissingPreview", brief(platformBillMissingPreview));
            }
            detail.put("reviewAction", categories.isEmpty()
                    ? "NONE"
                    : "FILTER_DETAIL_AND_RERUN_AFTER_GATEWAY_OR_LEDGER_FIX");
            recon.setDetail(support.objectMapper().writeValueAsString(detail));
        } catch (Exception e) {
            log.warn("recon detail json failed", e);
        }
        log.info("reconciliation date={} channel={} platform={} ledger={} diff={} matched={} unmatched={}",
                date, channel, platformTotal, ledgerTotal, recon.getDiffCents(), matched, unmatched);
        return reconRepository.save(recon);
    }

    /**
     * CB-020③：账单实结费率 vs 运营台配置费率的差异检测。
     * <p>口径：{@code actualBps = feeTotal / platformTotal}（platformTotal 为当日账单正向毛额，
     * 不含退款负行，与手续费计收基数同口径）。告警条件（<b>同时</b>满足，双阈值互补防噪）：
     * 绝对差 >{@link #FEE_RATE_ALERT_ABS_BPS}（1%，低配置费率下防 0.2% 级噪音）<b>且</b>
     * 相对差 >{@link #FEE_RATE_ALERT_REL_RATIO}（配置的 25%，高配置费率下绝对阈值防钝）。
     * <p>不比较 ledger 口径——费率是「渠道收了多少」的属性，与账本无关；platformTotal<=0（当日净退款）
     * 费率无意义，跳过。阈值硬编码常量首版即定，detail/告警记录两侧 bps 供人工复核，配置化留后续需要。
     */
    private void checkChannelFeeAnomaly(PaymentReconciliation recon, LocalDate date, String channel,
                                        long platformTotal, long feeTotalCents) {
        if (platformTotal <= 0) {
            return;
        }
        long actualBps = Math.round((double) feeTotalCents * 10_000d / (double) platformTotal);
        long configBps = FundBillService.resolveChannelFeeBps(systemConfigService);
        long absDiff = Math.abs(actualBps - configBps);
        boolean anomalous = absDiff > FEE_RATE_ALERT_ABS_BPS
                && absDiff > Math.round(configBps * FEE_RATE_ALERT_REL_RATIO);
        log.info("reconciliation fee rate date={} channel={} actualBps={} configBps={}",
                date, channel, actualBps, configBps);
        if (!anomalous) {
            return;
        }
        support.cabinetMetrics().recordReconciliationMismatch();
        if (alertDispatcher != null) {
            try {
                alertDispatcher.send("RECON_MISMATCH", "渠道费率与配置差异待复核",
                        "date=" + date + " channel=" + channel
                                + " actualFeeBps=" + actualBps
                                + " configFeeBps=" + configBps
                                + " feeTotalCents=" + feeTotalCents
                                + " platformTotalCents=" + platformTotal
                                + "，请核对渠道账单手续费列与运营台费率配置");
            } catch (Exception alertEx) {
                log.warn("recon fee rate alert failed", alertEx);
            }
        }
    }

    private Map<String, Object> classifyMismatch(long diffCents, int platformUnmatched, int ledgerOnly) {
        Map<String, Object> categories = new HashMap<>();
        if (platformUnmatched > 0) {
            categories.put("PLATFORM_ONLY", platformUnmatched);
        }
        if (ledgerOnly > 0) {
            categories.put("LEDGER_ONLY", ledgerOnly);
        }
        if (diffCents != 0) {
            categories.put(diffCents > 0 ? "PLATFORM_AMOUNT_GREATER" : "LEDGER_AMOUNT_GREATER", diffCents);
        }
        return categories;
    }

    /**
     * 本账合计：渠道净现金流入 + 充值毛额 − 网关充值退款。
     * <p>
     * 充值原单多记在 BALANCE 入账流水（{@code BalanceLedgerService} 固定写 {@code channel=BALANCE}），
     * {@code sumNetCashflowBetween} 按渠道过滤时抓不到毛额，须另加 {@code sumPaidAmountBetween}；
     * 退款流水则记在真渠道上，已含在净流水的负向里。
     * <p>
     * <b>R20-P2-7（2026-11-12）</b>：旧实现「扣**全部**网关退款 + 加回本渠道已计入部分」，
     * 在单渠道对账（微信/支付宝）下等于把别家渠道的退款也扣进本账——产出可抵消真差异的假差异。
     * 现按 scope 对齐：单渠道只扣本渠道；Mock 渠道的账单由 {@code MockPlatformBillProvider}
     * 用 WECHAT/ALIPAY/MOCK 三渠道记录拼成（聚合视图），必须保持全量口径，
     * 否则充值（只可能记在 WECHAT/ALIPAY）会被滤空。单渠道下「− 本渠道 + 本渠道」相消后，
     * 净效果 = 本渠道购物净流水 + 本渠道充值毛额。
     */
    private long sumLedger(Instant start, Instant end, String channel) {
        long net = support.paymentOperationRepository().sumNetCashflowBetween(start, end, channel);
        if (!isGatewayReconChannel(channel)) {
            return net;
        }
        String scope = isAggregateBillChannel(channel) ? null : channel;
        long rechargeGross = support.rechargeRepository().sumPaidAmountBetween(start, end, scope);
        long refundsToDeduct = scope == null
                ? support.paymentOperationRepository().sumGatewayRechargeRefundBetween(start, end)
                : support.paymentOperationRepository().sumRechargeRefundByChannel(start, end, scope);
        long refundsAlreadyInNet = support.paymentOperationRepository()
                .sumRechargeRefundByChannel(start, end, channel);
        return net + rechargeGross - refundsToDeduct + refundsAlreadyInNet;
    }

    private static boolean isGatewayReconChannel(String channel) {
        return CabinetConstants.PAY_CHANNEL_WECHAT.equals(channel)
                || "MOCK".equals(channel)
                || "ALIPAY".equals(channel);
    }

    /**
     * Mock 账单是对「全网关」的聚合视图（见 {@code MockPlatformBillProvider.GATEWAY_PAY_CHANNELS}），
     * 不代表单一渠道 ⇒ 对它的求和不得按 channel 过滤。
     */
    private static boolean isAggregateBillChannel(String channel) {
        return "MOCK".equals(channel);
    }

    private static boolean isChannelFeeLedgerChannel(String channel) {
        return CabinetConstants.PAY_CHANNEL_WECHAT.equals(channel) || "ALIPAY".equals(channel);
    }

    /**
     * 台账逐单净额：payment_operation 逐单净额 + 充值毛额（充值单维度）。
     * scope 与 sumLedger/collectLedgerOrderIds 同口径（单渠道/本渠道，Mock 聚合）。
     */
    private Map<String, Long> collectLedgerAmountByOrder(Instant start, Instant end, String channel) {
        String scope = isAggregateBillChannel(channel) ? null : channel;
        Map<String, Long> byOrder = new HashMap<>();
        support.paymentOperationRepository().sumReconNetByOrderBetween(start, end, scope)
                .forEach((id, cents) -> {
                    if (id != null && !id.isBlank()) {
                        byOrder.merge(id.trim(), cents, Long::sum);
                    }
                });
        if (isGatewayReconChannel(channel)) {
            for (var recharge : support.rechargeRepository().findPaidBetween(start, end)) {
                if (scope != null && (recharge.getChannel() == null
                        || !scope.equalsIgnoreCase(recharge.getChannel()))) {
                    continue;
                }
                if (recharge.getOrderId() != null && !recharge.getOrderId().isBlank()) {
                    byOrder.merge(recharge.getOrderId().trim(), (long) recharge.getAmountCents(), Long::sum);
                }
            }
        }
        return byOrder;
    }

    private Set<String> collectLedgerOrderIds(Instant start, Instant end, String channel) {
        Set<String> ids = new HashSet<>(support.paymentOperationRepository().findDistinctCabinetOrderIdsBetween(
                start, end, channel));
        if (isGatewayReconChannel(channel)) {
            // R20-P2-7：与 sumLedger 同 scope——单渠道只收本渠道充值单，否则别家充值单会全被判 LEDGER_ONLY
            ids.addAll(support.rechargeRepository().findPaidOrderIdsBetween(
                    start, end, isAggregateBillChannel(channel) ? null : channel));
            ids.addAll(support.paymentOperationRepository().findRechargeRefundOrderIdsBetween(
                    start, end, isAggregateBillChannel(channel) ? null : channel));
        }
        return ids;
    }

    private PaymentPlatformBillLineDto toLineDto(PaymentPlatformBillLine line) {
        return new PaymentPlatformBillLineDto(
                line.getLineId(), line.getPlatformTradeNo(), line.getMerchantOrderNo(),
                line.getAmountCents(), line.getTradeTime(), line.getTradeType(), line.isMatched(),
                // WA-035：读侧把 JSONB 字符串字面量反解回 CSV 行供肉眼比对；原文含用户标识/
                // 对方账户/备注 PII，下发前按形态脱敏（库内原值不动，单号有结构化列）
                SensitiveMask.freeText(PlatformBillLine.unwrapRawDetail(line.getRawDetail()))
        );
    }

    private PaymentReconciliationDto toDto(PaymentReconciliation r) {
        return new PaymentReconciliationDto(
                r.getReconId(), r.getReconDate(), r.getChannel(),
                r.getPlatformTotal(), r.getLedgerTotal(), r.getDiffCents(),
                r.getMatchedCount(), r.getUnmatchedCount(), r.getStatus(),
                r.getCreatedAt(), r.getCompletedAt(), errorMessageOf(r)
        );
    }

    /**
     * 从 detail JSON 提取最近失败原因透传给运营台（此前 detailJson 前端从不解析，
     * FAILED 批次详情页看不到错误，只能翻审计）。出口过 SensitiveMask（存量行未脱敏）。
     */
    private String errorMessageOf(PaymentReconciliation r) {
        if (r.getDetail() == null || r.getDetail().isBlank()) {
            return null;
        }
        try {
            var node = support.objectMapper().readTree(r.getDetail());
            var error = node == null ? null : node.get("error");
            if (error != null && error.isTextual() && !error.asText().isBlank()) {
                return SensitiveMask.freeText(error.asText());
            }
        } catch (Exception ignore) {
            // 历史脏 detail 不透传原文
        }
        return null;
    }
}
