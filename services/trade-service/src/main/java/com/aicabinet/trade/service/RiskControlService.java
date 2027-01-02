package com.aicabinet.trade.service;

import com.aicabinet.common.dto.RiskRuntimeConfigDto;
import com.aicabinet.common.dto.SystemConfigDto;
import com.aicabinet.trade.config.RiskControlProperties;
import com.aicabinet.trade.domain.RiskEvent;
import com.aicabinet.trade.domain.UserBlacklist;
import com.aicabinet.trade.mapper.RiskEventMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.aicabinet.trade.support.ApiMessages;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

@Service
public class RiskControlService {
    private static final String REASON = "reason";


    private static final Logger log = LoggerFactory.getLogger(RiskControlService.class);

    private final RiskControlProperties properties;
    private final UserBlacklistMapper blacklistRepository;
    private final RiskEventMapper riskEventRepository;
    private final ShoppingSessionMapper sessionRepository;
    private final ObjectMapper objectMapper;
    private final DistributedLockService distributedLockService;

    /**
     * V325（CB-011）欠款催缴阶梯：判「是否已到冻结免密先享档」。
     *
     * <p>🔴 用 <b>setter 可选注入</b>而非构造器参数，原因是本类的既有单测
     * （{@code RiskControlServiceUnpaidTest}）按 6 参构造器实例化；
     * 改构造器会让「与本次改动无关的测试」被迫修改 ⇒ 掩盖真实破坏面。
     * 为 null 时阶梯校验整体跳过（退化为 V324 的行为），不阻断既有用法。
     */
    private UnpaidDunningService unpaidDunningService;

    /** 运行期配置可选注入，保留既有六参构造器的调用方；缺省时完全维持启动配置行为。 */
    private SystemConfigService systemConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /** 当前生效阈值：后台配置 > 启动配置（含环境变量）> RiskControlProperties 代码默认 3。 */
    public int maxDisputesPer7Days() {
        int fallback = properties.maxDisputesPer7Days();
        return systemConfigService == null
                ? fallback
                : systemConfigService.getPositiveLimit(
                        SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, fallback);
    }

    public RiskRuntimeConfigDto runtimeConfig() {
        int fallback = properties.maxDisputesPer7Days();
        String raw = systemConfigService == null
                ? null : systemConfigService.getValue(SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, null);
        int effective = maxDisputesPer7Days();
        boolean database = raw != null && raw.trim().equals(String.valueOf(effective));
        return new RiskRuntimeConfigDto(effective, fallback,
                database ? "DATABASE" : "STARTUP", null);
    }

    /** 写路径由 SystemConfigService 统一校验、版本留痕和 admin_audit_log。 */
    public RiskRuntimeConfigDto updateMaxDisputesPer7Days(Long operatorId, int value) {
        if (systemConfigService == null) {
            throw new IllegalStateException("系统配置服务未装配");
        }
        SystemConfigDto saved = systemConfigService.upsert(
                SystemConfigService.RISK_MAX_DISPUTES_PER_7_DAYS, String.valueOf(value),
                "近 7 天纠纷裁决驳回达到该次数后降级（须冻结预授权）并待人工确认拉黑；后台值优先，删除后回落启动配置", operatorId);
        return new RiskRuntimeConfigDto(maxDisputesPer7Days(), properties.maxDisputesPer7Days(),
                "DATABASE", saved.updatedAt());
    }

    /** 由 Spring 在容器装配完成后注入（{@code @Autowired(required=false)} 语义）。 */
    @org.springframework.beans.factory.annotation.Autowired
    public void setUnpaidDunningService(UnpaidDunningService unpaidDunningService) {
        this.unpaidDunningService = unpaidDunningService;
    }

    /** 启动即打印风控生效状态：enabled=false 时黑名单仍强制（见 validateCanOpenDoor），其余规则停用。 */
    @jakarta.annotation.PostConstruct
    void logRiskStateOnStartup() {
        if (properties.enabled()) {
            log.info("risk control enabled maxOpensPerHour={} maxDisputesPer7Days={} blacklist=ENFORCED",
                    properties.maxOpensPerHour(), properties.maxDisputesPer7Days());
        } else {
            log.warn("risk control DISABLED (aicabinet.risk.enabled=false): "
                    + "unpaid-tier/open-frequency/dispute rules off, blacklist still ENFORCED");
        }
    }

    public RiskControlService(RiskControlProperties properties,
                              UserBlacklistMapper blacklistRepository,
                              RiskEventMapper riskEventRepository,
                              ShoppingSessionMapper sessionRepository,
                              ObjectMapper objectMapper,
                              DistributedLockService distributedLockService) {
        this.properties = properties;
        this.blacklistRepository = blacklistRepository;
        this.riskEventRepository = riskEventRepository;
        this.sessionRepository = sessionRepository;
        this.objectMapper = objectMapper;
        this.distributedLockService = distributedLockService;
    }

    public void validateCanOpenDoor(Long userId, String deviceId) {
        if (userId == null) {
            return;
        }
        Instant now = Instant.now();
        // 🔴 黑名单是运营处置，不受风控总开关连带：enabled 漏配/关闭时黑名单仍必须拦，
        // 否则一次配置遗漏等于把已拉黑用户全部放行且无告警（2026-12-24 业务审查）。
        blacklistRepository.findById(userId).ifPresent(bl -> {
            if (bl.getExpiresAt() == null || bl.getExpiresAt().isAfter(now)) {
                // reason 可空：Map.of 不接受 null，原先空原因命中时先 NPE 而非 403
                recordEvent(userId, deviceId, "BLACKLIST_HIT", "BLOCK",
                        Map.of(REASON, bl.getReason() == null ? "" : bl.getReason()));
                // 黑名单原因是运营内部备注，不回显给消费者
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.USER_BLACKLISTED);
            }
        });
        if (!properties.enabled()) {
            return;
        }

        // V325（CB-011）：欠款阶梯达到「冻结免密先享」⇒ 限制再次开柜。
        // 🔴 为什么在这里拦而不是下单时：CB-011 的判据是「累计欠款次数」，
        //   而消费前那一刻用户还没产生新欠款，拦不住逃单 ⇒ 只能拦「再次开门」。
        // 🔴 绝不越界（CB-011 合规红线）：只做**本平台**行为限制，
        //   不跨商户/全平台、不上报征信 —— 我们无持牌资质。
        if (unpaidDunningService != null && unpaidDunningService.isPreauthRestricted(userId)) {
            recordEvent(userId, deviceId, "UNPAID_TIER_RESTRICTED", "WARN", Map.of());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    ApiMessages.USER_BLACKLISTED + "（存在多笔未支付订单，请先结清）");
        }

        Instant since1h = now.minus(1, ChronoUnit.HOURS);
        // 🔴 只数「真正开过门」的会话（FAILED / 未开门的 CANCELLED 不计）：
        //   开门失败不是「用户开门太频繁」，而是设备侧问题（占用/维护态/离线）。
        //   按全部会话计数会把设备故障放大成风控命中——2026-12-09 服务器真机：柜机 D 门占用
        //   连续拒开 5 次（5 条 FAILED），第 6 次直接被 429「开门过于频繁」锁死 1 小时，
        //   用户看到的是「我开太频繁」，实际是设备开不了门，排查方向被完全带偏。
        long recentOpens = sessionRepository.countRealOpensByUserIdAndCreatedAtAfter(userId, since1h);
        if (recentOpens >= properties.maxOpensPerHour()) {
            recordEvent(userId, deviceId, "MALICIOUS_OPEN", "WARN",
                    Map.of("opensLastHour", recentOpens));
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ApiMessages.TOO_MANY_OPENS);
        }
    }

    /**
     * 🔴 记一笔「欠款（待支付）订单」风控事件。
     *
     * <p><b>为什么必须记</b>：欠款路径此前<b>完全不写</b> {@code RiskEvent}
     * ⇒ 运营台的风控事件列表只能看到纠纷与黑名单命中，<b>看不到逃单</b>
     * ⇒ 逃单在风控视角是「隐形」的，既没法主动催缴，也没法统计逃单率。
     *
     * <p><b>为什么统一收口到这里</b>：欠款有<b>三个</b>落库点
     * （结算时余额不足、扣款失败转 PENDING、信号化不足收尾），
     * 各自散着记会漏；统一走本方法 ⇒ 事件语义一致、便于统计。
     *
     * @param stage 触发阶段（决定 severity）：
     *              {@code PRE_CHARGE} =扣款前就发现余额不足（还没扣）
     *              {@code CHARGE_FAILED} = 扣款失败转 PENDING（已尝试扣）
     * @param amountCents 欠款金额（分）
     */
    public void onUnpaidOrderCreated(Long userId,
                                      String deviceId,
                                      String orderId,
                                      String stage,
                                      long amountCents) {
        if (userId == null) {
            return;
        }
        // 🔴 刻意**只记不拦**：本方法绝不能抛异常 ——
        //   它在结算主流程里被调用，抛异常会让「欠款」升级成「结算失败」，
        //   而欠款本身是**可继续追缴的正常状态**，不该阻断交易收尾。
        try {
            recordEvent(userId, deviceId, "UNPAID_ORDER", "WARN", Map.of(
                    "orderId", orderId == null ? "" : orderId,
                    "stage", stage == null ? "" : stage,
                    // 🔴 金额记「元」而非分：风控事件详情是给人看的，1334 分不直观
                    "amountYuan", String.format("%.2f", amountCents / 100.0)));
        } catch (RuntimeException e) {
            log.warn("record UNPAID_ORDER risk event failed userId={} orderId={} err={}",
                    userId, orderId, e.getMessage());
        }
    }

    /**
     * 申诉创建只记事件，**不再自动拉黑**（2026-12-24 用户拍板）：按申诉次数拉黑不分责任，
     * 识别错扣的用户申诉满阈值反被拉黑，等于把厂商的错转嫁给用户并抑制正当申诉。
     * 计数改走裁决驳回 {@link #onDisputeRejected}。
     */
    public void onDisputeCreated(Long userId, String sessionId) {
        recordEvent(userId, null, "DISPUTE_CREATED", "INFO", Map.of("sessionId", sessionId));
    }

    /**
     * 裁决驳回（判定维持原账单/用户责任）时调用：近 7 天驳回达阈值 ⇒ 降级 + 待人工确认拉黑，
     * 不再自动拉黑。降级 = 必须冻结预授权才能开门（{@link #isDisputeDegraded} 供开门校验侧读取，
     * 有效期 30 天）；同时记 {@code DISPUTE_BLACKLIST_REVIEW} 事件进运营风控台，人工确认后走
     * {@link #confirmDisputeBlacklist} 真正拉黑。
     *
     * <p>⚠️ 接入点：争议裁决路径（DisputeService 维持原账单分支）须调用本方法；
     * 该文件由消费者结算路维护，本路只提供入口（见交付报告缺口）。
     */
    public void onDisputeRejected(Long userId, String sessionId) {
        if (userId == null) {
            return;
        }
        recordEvent(userId, null, "DISPUTE_REJECTED", "INFO",
                Map.of("sessionId", sessionId == null ? "" : sessionId));
        Instant since7d = Instant.now().minus(7, ChronoUnit.DAYS);
        long rejected = riskEventRepository.countByUserIdAndEventTypeAndCreatedAtAfter(
                userId, "DISPUTE_REJECTED", since7d);
        if (rejected < maxDisputesPer7Days()) {
            return;
        }
        if (!isDisputeDegraded(userId)) {
            recordEvent(userId, null, "DISPUTE_DEGRADED", "WARN", Map.of("count", rejected));
        }
        recordEvent(userId, null, "DISPUTE_BLACKLIST_REVIEW", "WARN", Map.of("count", rejected));
        log.warn("dispute rejected threshold hit userId={} rejected7d={} degraded=true pendingManualBlacklistReview",
                userId, rejected);
    }

    /** 近 30 天内被纠纷降级（驳回达阈值）：开门须冻结预授权，不得走免密先享。 */
    public boolean isDisputeDegraded(Long userId) {
        if (userId == null) {
            return false;
        }
        return riskEventRepository.countByUserIdAndEventTypeAndCreatedAtAfter(
                userId, "DISPUTE_DEGRADED", Instant.now().minus(30, ChronoUnit.DAYS)) > 0;
    }

    /** 人工确认拉黑（纠纷驳回降级后的运营处置）：记录操作人后落黑名单。 */
    @Transactional
    public void confirmDisputeBlacklist(Long operatorId, Long userId, String reason) {
        recordEvent(userId, null, "DISPUTE_BLACKLIST_CONFIRMED", "WARN",
                Map.of(REASON, reason == null ? "" : reason, "by", operatorId == null ? "" : operatorId));
        autoBlacklist(userId, reason);
    }

    @Transactional
    public void addBlacklist(Long operatorId, Long userId, String reason, Instant expiresAt) {
        runWithBlacklistLock(userId, () -> {
            UserBlacklist existing = blacklistRepository.findByIdForUpdate(userId).orElse(null);
            UserBlacklist bl = existing != null ? existing : new UserBlacklist();
            bl.setUserId(userId);
            bl.setReason(reason == null ? "" : reason.trim());
            bl.setSource("MANUAL");
            // 🔴 审查修复⑥：已存在黑名单时取较晚到期日（max），绝不把已有封禁缩短——
            //    旧实现直接覆盖 expiresAt，运营拉黑 30 天会把别人先拉的 365 天覆盖成 30 天，
            //    高危用户提前解封。expiresAt = null 语义为永久拉黑：已永久拉黑的用户再传
            //    1-30 天**保持 null 永久**，不缩短；已有到期时也不允许新请求抹成 null。
            Instant effectiveExpiresAt;
            if (existing != null && existing.getExpiresAt() == null) {
                effectiveExpiresAt = null;
            } else if (existing != null && existing.getExpiresAt() != null
                    && (expiresAt == null || expiresAt.isBefore(existing.getExpiresAt()))) {
                effectiveExpiresAt = existing.getExpiresAt();
            } else {
                effectiveExpiresAt = expiresAt;
            }
            bl.setExpiresAt(effectiveExpiresAt);
            blacklistRepository.save(bl);
            recordEvent(userId, null, "BLACKLIST_ADD", "INFO",
                    Map.of(REASON, bl.getReason(), "by", operatorId == null ? "" : operatorId));
            log.info("user blacklisted userId={} by={} expiresAt={} (prev={})",
                    userId, operatorId, effectiveExpiresAt,
                    existing == null ? null : existing.getExpiresAt());
            return null;
        });
    }

    /**
     * 解除黑名单。MA-097：原来 {@code addBlacklist} 记 {@code BLACKLIST_ADD}（带 by），
     * 而解除**一条事件都不记**——被收买的账号可以无声放行作弊用户，事后查不到是谁解的。
     * 现在与添加侧同规格：operatorId 进事件详情，且必须在行锁内（避免与加黑并发交错）。
     */
    @Transactional
    public void removeBlacklist(Long operatorId, Long userId) {
        runWithBlacklistLock(userId, () -> {
            blacklistRepository.findByIdForUpdate(userId).ifPresent(bl -> {
                blacklistRepository.delete(bl);
                recordEvent(userId, null, "BLACKLIST_REMOVE", "INFO", Map.of("by", operatorId));
                log.info("user unblacklisted userId={} by={}", userId, operatorId);
            });
            return null;
        });
    }

    private void autoBlacklist(Long userId, String reason) {
        String lockKey = blacklistLockKey(userId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            log.warn("blacklist auto lock busy userId={}", userId);
            return;
        }
        // P1-37（2026-12-04）：锁必须活到**事务结束**，不能活到方法结束。
        // 本方法常被带事务的调用方内联执行（DisputeService.saveOpenTicket → onDisputeCreated），
        // 而原实现 finally 里就 unlock：第二个线程抢到锁后读不到尚未提交的黑名单行
        // （findByIdForUpdate 返回空），于是继续 insert，撞 user_blacklist 主键 → 申诉 500。
        // 有事务同步时把释放挂到 afterCompletion（提交/回滚都会触发）；无事务形态当场释放。
        //
        // ⚠️ 已知边界（不是本次引入）：租约仍是 tryLock 的 60 秒。事务若超过 60 秒，
        // Redisson 会自动释放锁，保护随之失效（退回原竞态）。申诉创建事务正常远小于 60 秒；
        // 真要消除需给本调用链加 DistributedLockService 的 renew 续租（该能力已存在，三态语义），
        // 属于单独一轮改动，不在这里做。
        // 释放路径安全：DistributedLockService.unlock 内部先判 isHeldByCurrentThread()，
        // 租约已过期/已易主时只记 warn、不会误解锁他人锁，也不会向 afterCompletion 抛异常。
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean(false);
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                distributedLockService.unlock(lockKey);
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            release.run();
                        }
                    });
        }
        try {
            if (blacklistRepository.findByIdForUpdate(userId).isPresent()) {
                return;
            }
            UserBlacklist bl = new UserBlacklist();
            bl.setUserId(userId);
            bl.setReason(reason == null ? "" : reason.trim());
            bl.setSource("AUTO");
            bl.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
            blacklistRepository.save(bl);
            recordEvent(userId, null, "BLACKLIST_AUTO", "BLOCK", Map.of(REASON, bl.getReason()));
        } finally {
            // 无事务（同步未激活）时才在这里释放；有事务时交给 afterCompletion，
            // released 标记保证两条路径不会重复 unlock。
            if (!org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                release.run();
            }
        }
    }

    private void recordEvent(Long userId, String deviceId, String type, String severity, Map<String, ?> detail) {
        RiskEvent event = new RiskEvent();
        event.setUserId(userId);
        event.setDeviceId(deviceId);
        event.setEventType(type);
        event.setSeverity(severity);
        try {
            event.setDetail(objectMapper.writeValueAsString(detail));
        } catch (JsonProcessingException e) {
            event.setDetail("{}");
        }
        riskEventRepository.save(event);
    }

    static String blacklistLockKey(Long userId) {
        return "risk:blacklist:" + userId;
    }

    private void runWithBlacklistLock(Long userId, java.util.function.Supplier<Void> action) {
        if (!distributedLockService.tryLock(blacklistLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "黑名单处理中，请稍后重试");
        }
        try {
            action.get();
        } finally {
            distributedLockService.unlock(blacklistLockKey(userId));
        }
    }
}
