package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.JiangyiGatewayClient;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.DisputeTicketTransitions;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V611 录像保留期清理：隐私政策承诺「录像保存 90 天到期自动删除」的实现面。
 *
 * <p>覆盖两处录像存储（缺一处承诺就不成立）：</p>
 * <ul>
 *   <li>{@code jiangyi_order_video}（将邑柜 OSS 对象，trade 不持凭据，经 gateway 内部面删）；</li>
 *   <li>{@code shopping_session.video_uri / video_clips}（MinIO/本地对象，删后清空字段，
 *       会话/订单记录本身属交易留存不删）。</li>
 * </ul>
 *
 * <p><b>顺序铁律</b>：先删对象、成功后才删/清 DB。对象删失败（含非本桶外部引用——我方无权删，
 * 须追供应商留存）保留 DB 行，下轮重试，并落运营异常卡（同行去重，不刷屏）；
 * 成功后自动关卡。对象删除幂等（不存在视为已删），DB 删失败重试不会卡死。</p>
 *
 * <p><b>争议豁免（选「结案后 90 天」）</b>：会话 DISPUTED 或工单未结（OPEN/RESOLVED）期间不删；
 * 工单 CLOSED 后再保留 {@code retentionDays} 天才删——结案后仍可能申诉/审计复核，
 * 立即删会把刚结案的证据销毁。无工单的普通录像按上报/会话创建时间 + retentionDays 删。</p>
 *
 * <p>保留天数可配 {@code aicabinet.video.retention-days}（默认 90，与隐私政策承诺一致；
 * 改小须先改政策文案，改大即违约——配置只为测试/政策改版留口）。</p>
 */
@Service
public class VideoRetentionService {

    private static final Logger log = LoggerFactory.getLogger(VideoRetentionService.class);

    public static final String EXCEPTION_TYPE = "VIDEO_RETENTION_DELETE_FAILED";

    private static final Pattern STORAGE_URI_IN_CLIPS =
            Pattern.compile("(?:minio://|file://)[^\"'\\s,\\]]+");

    private final JiangyiOrderVideoMapper videoMapper;
    private final ShoppingSessionMapper sessionMapper;
    private final DisputeTicketMapper disputeTicketMapper;
    private final JiangyiGatewayClient gatewayClient;
    private final MinioVideoService minioVideoService;
    private final OpsExceptionService opsExceptionService;
    private final int retentionDays;
    private final int batchSize;

    /** 第五轮路A：单轮循环上限（批数/处理条数），防积压清仓打爆网关/存储。 */
    private final int maxRounds;
    private final int maxItemsPerRun;

    @org.springframework.beans.factory.annotation.Autowired
    public VideoRetentionService(JiangyiOrderVideoMapper videoMapper,
                                 ShoppingSessionMapper sessionMapper,
                                 DisputeTicketMapper disputeTicketMapper,
                                 JiangyiGatewayClient gatewayClient,
                                 MinioVideoService minioVideoService,
                                 OpsExceptionService opsExceptionService,
                                 @Value("${aicabinet.video.retention-days:90}") int retentionDays,
                                 @Value("${aicabinet.video.retention-batch-size:200}") int batchSize,
                                 @Value("${aicabinet.video.retention-max-rounds:50}") int maxRounds,
                                 @Value("${aicabinet.video.retention-max-items-per-run:10000}")
                                 int maxItemsPerRun) {
        this.videoMapper = videoMapper;
        this.sessionMapper = sessionMapper;
        this.disputeTicketMapper = disputeTicketMapper;
        this.gatewayClient = gatewayClient;
        this.minioVideoService = minioVideoService;
        this.opsExceptionService = opsExceptionService;
        this.retentionDays = Math.max(1, retentionDays);
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
        this.maxRounds = Math.max(1, maxRounds);
        this.maxItemsPerRun = Math.max(1, maxItemsPerRun);
    }

    /** 兼容既有单测构造：循环上限取默认（50 批 / 10000 条）。 */
    public VideoRetentionService(JiangyiOrderVideoMapper videoMapper,
                                 ShoppingSessionMapper sessionMapper,
                                 DisputeTicketMapper disputeTicketMapper,
                                 JiangyiGatewayClient gatewayClient,
                                 MinioVideoService minioVideoService,
                                 OpsExceptionService opsExceptionService,
                                 int retentionDays, int batchSize) {
        this(videoMapper, sessionMapper, disputeTicketMapper, gatewayClient,
                minioVideoService, opsExceptionService, retentionDays, batchSize, 50, 10_000);
    }

    public record PurgeResult(int jiangyiDeleted, int sessionCleared, int heldForDispute,
                              int failed, int rounds, boolean backlogRemaining) {
        public PurgeResult(int jiangyiDeleted, int sessionCleared, int heldForDispute, int failed) {
            this(jiangyiDeleted, sessionCleared, heldForDispute, failed, 1, false);
        }

        public String summary() {
            return "将邑录像删 " + jiangyiDeleted + " 行，会话录像清 " + sessionCleared
                    + " 单，争议豁免 " + heldForDispute + "，删除失败待重试 " + failed
                    + "，循环 " + rounds + " 批"
                    + (backlogRemaining ? "，达单轮上限仍有积压（下轮继续）" : "");
        }
    }

    /** 单批处理计数（循环清积压的进展判定）。 */
    private record BatchOutcome(int deleted, int held, int failed, int seen) {
        int processed() {
            return deleted + held + failed;
        }
    }

    /**
     * 单轮清理（调度器每日调用；now 注入便于单测）。
     * 第五轮路A：循环分批直至无积压或达单轮上限（maxRounds/maxItemsPerRun 可配）——
     * 此前每轮只删一批（默认 200），积压时清理速度恒小于产生速度、永远追不上。
     * 争议豁免/删除失败行会留在候选集最前面：本轮 seen 去重防重复计数与重复报卡，
     * 整批无新进展（全是已见行）即停，避免死循环空转。
     */
    public PurgeResult purgeExpired(Instant now) {
        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        int jiangyiDeleted = 0;
        int sessionCleared = 0;
        int held = 0;
        int failed = 0;
        int rounds = 0;
        boolean backlogRemaining = false;

        java.util.Set<Long> seenJiangyi = new java.util.HashSet<>();
        while (rounds < maxRounds) {
            List<JiangyiOrderVideo> batch = videoMapper.findReportedBefore(cutoff, batchSize);
            if (batch.isEmpty()) {
                break;
            }
            rounds++;
            BatchOutcome outcome = purgeJiangyiBatch(batch, now, seenJiangyi);
            jiangyiDeleted += outcome.deleted();
            held += outcome.held();
            failed += outcome.failed();
            if (batch.size() < batchSize) {
                break;
            }
            if (outcome.processed() == 0) {
                backlogRemaining = true;
                break;
            }
            if (jiangyiDeleted + sessionCleared + failed >= maxItemsPerRun) {
                backlogRemaining = true;
                break;
            }
            if (rounds >= maxRounds) {
                backlogRemaining = true;
            }
        }

        java.util.Set<String> seenSessions = new java.util.HashSet<>();
        int sessionRounds = 0;
        while (sessionRounds < maxRounds) {
            List<ShoppingSession> batch = findExpiredSessionsWithVideo(cutoff);
            if (batch.isEmpty()) {
                break;
            }
            sessionRounds++;
            rounds = Math.max(rounds, sessionRounds);
            BatchOutcome outcome = purgeSessionBatch(batch, now, seenSessions);
            sessionCleared += outcome.deleted();
            held += outcome.held();
            failed += outcome.failed();
            if (batch.size() < batchSize) {
                break;
            }
            if (outcome.processed() == 0) {
                backlogRemaining = true;
                break;
            }
            if (jiangyiDeleted + sessionCleared + failed >= maxItemsPerRun) {
                backlogRemaining = true;
                break;
            }
            if (sessionRounds >= maxRounds) {
                backlogRemaining = true;
            }
        }

        PurgeResult result = new PurgeResult(jiangyiDeleted, sessionCleared, held, failed,
                Math.max(rounds, 1), backlogRemaining);
        log.info("video retention purge retentionDays={} {}", retentionDays, result.summary());
        return result;
    }

    private BatchOutcome purgeJiangyiBatch(List<JiangyiOrderVideo> batch, Instant now,
                                           java.util.Set<Long> seen) {
        int deleted = 0;
        int held = 0;
        int failed = 0;
        for (JiangyiOrderVideo row : batch) {
            if (!seen.add(row.getId())) {
                continue;
            }
            if (isHeldForDispute(row.getOrderNo(), now)) {
                held++;
                continue;
            }
            if (deleteJiangyiObjects(row)) {
                videoMapper.deleteById(row.getId());
                resolveFailureCard("jiangyi-video:" + row.getId());
                deleted++;
            } else {
                failed++;
                reportFailureCard("jiangyi-video:" + row.getId(),
                        "录像到期删除失败（将邑 OSS）",
                        "jiangyi_order_video id=" + row.getId() + " orderNo=" + row.getOrderNo()
                                + " reportedAt=" + row.getReportedAt()
                                + " 对象删除失败或为非本桶外部引用，DB 行已保留待重试/追供应商留存");
            }
        }
        return new BatchOutcome(deleted, held, failed, seen.size());
    }

    private BatchOutcome purgeSessionBatch(List<ShoppingSession> batch, Instant now,
                                           java.util.Set<String> seen) {
        int cleared = 0;
        int held = 0;
        int failed = 0;
        for (ShoppingSession session : batch) {
            if (!seen.add(session.getSessionId())) {
                continue;
            }
            if (session.getState() == SessionState.DISPUTED
                    || isHeldForDispute(session.getSessionId(), now)) {
                held++;
                continue;
            }
            if (deleteSessionObjects(session)) {
                clearSessionVideo(session.getSessionId());
                resolveFailureCard("session-video:" + session.getSessionId());
                cleared++;
            } else {
                failed++;
                reportFailureCard("session-video:" + session.getSessionId(),
                        "录像到期删除失败（会话 MinIO）",
                        "sessionId=" + session.getSessionId() + " createdAt=" + session.getCreatedAt()
                                + " 对象删除失败或 video_clips 格式无法解析，字段已保留待重试");
            }
        }
        return new BatchOutcome(cleared, held, failed, seen.size());
    }

    /** 全部引用删成功才 true；任一失败/外部引用即 false（空引用=该片上传失败，无对象可删）。 */
    private boolean deleteJiangyiObjects(JiangyiOrderVideo row) {
        String raw = row.getVideoUrls() == null ? "" : row.getVideoUrls();
        for (String part : raw.split(",", -1)) {
            String ref = part.trim();
            if (ref.isEmpty()) {
                continue;
            }
            if (gatewayClient.deleteObject(ref) != JiangyiGatewayClient.DeleteObjectResult.DELETED) {
                return false;
            }
        }
        return true;
    }

    private List<ShoppingSession> findExpiredSessionsWithVideo(Instant cutoff) {
        return sessionMapper.selectList(Wrappers.<ShoppingSession>lambdaQuery()
                .lt(ShoppingSession::getCreatedAt, cutoff)
                .and(w -> w.isNotNull(ShoppingSession::getVideoUri)
                        .ne(ShoppingSession::getVideoUri, "")
                        .or()
                        .isNotNull(ShoppingSession::getVideoClips)
                        .ne(ShoppingSession::getVideoClips, "")
                        .ne(ShoppingSession::getVideoClips, "[]")
                        .ne(ShoppingSession::getVideoClips, "{}"))
                .orderByAsc(ShoppingSession::getCreatedAt)
                .last("LIMIT " + batchSize));
    }

    /** video_uri + video_clips 内全部 minio/file 对象删成功才 true。 */
    private boolean deleteSessionObjects(ShoppingSession session) {
        Set<String> uris = new LinkedHashSet<>();
        if (session.getVideoUri() != null && !session.getVideoUri().isBlank()) {
            uris.add(session.getVideoUri().trim());
        }
        String clips = session.getVideoClips() == null ? "" : session.getVideoClips().trim();
        if (!clips.isEmpty() && !clips.equals("[]") && !clips.equals("{}")) {
            Matcher matcher = STORAGE_URI_IN_CLIPS.matcher(clips);
            int found = 0;
            while (matcher.find()) {
                uris.add(matcher.group());
                found++;
            }
            if (found == 0) {
                // 格式未知（如外部 http 地址）：删不了就保留字段告警，绝不假装已删
                log.warn("video retention: unparseable video_clips sessionId={}", session.getSessionId());
                return false;
            }
        }
        for (String uri : uris) {
            if (uri.startsWith("file://") && !minioVideoService.objectExists(uri)) {
                continue; // 本地回退对象本就不存在 = 已删（removeObject 对不存在返回 false）
            }
            if (!minioVideoService.removeObject(uri)) {
                return false;
            }
        }
        return true;
    }

    private void clearSessionVideo(String sessionId) {
        sessionMapper.update(null, Wrappers.<ShoppingSession>lambdaUpdate()
                .eq(ShoppingSession::getSessionId, sessionId)
                .set(ShoppingSession::getVideoUri, null)
                .set(ShoppingSession::getVideoClips, null)
                .set(ShoppingSession::getUploadStatus, "NONE"));
    }

    /**
     * 争议豁免：会话 DISPUTED / 工单未结 / 结案未满保留期 ⇒ true。
     * orderNo 即 sessionId（将邑枢纽约定）；查不到会话/工单不豁免（无争议证据）。
     */
    boolean isHeldForDispute(String sessionId, Instant now) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        boolean disputed = sessionMapper.findById(sessionId.trim())
                .map(s -> s.getState() == SessionState.DISPUTED)
                .orElse(false);
        if (disputed) {
            return true;
        }
        return disputeTicketMapper.findBySessionId(sessionId.trim())
                .map(ticket -> isTicketHolding(ticket, now))
                .orElse(false);
    }

    private boolean isTicketHolding(DisputeTicket ticket, Instant now) {
        if (!DisputeTicketTransitions.CLOSED.equals(DisputeTicketTransitions.normalize(ticket.getStatus()))) {
            return true; // OPEN / RESOLVED 未结案
        }
        Instant closedAt = ticket.getClosedAt() != null ? ticket.getClosedAt() : ticket.getResolvedAt();
        // 结案时刻缺失时保守豁免（宁可多留并靠异常巡检发现，不误删争议证据）
        return closedAt == null || closedAt.plus(Duration.ofDays(retentionDays)).isAfter(now);
    }

    private void reportFailureCard(String dedupScope, String title, String detail) {
        try {
            // refs 全 null + 自定义 dedupScope：orderNo/session 未必有 FK 行，严禁借位塞外键列
            opsExceptionService.reportIndependent(EXCEPTION_TYPE, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    dedupScope, title, detail);
        } catch (Exception e) {
            log.error("video retention failure card report failed scope={}", dedupScope, e);
        }
    }

    private void resolveFailureCard(String dedupScope) {
        try {
            opsExceptionService.resolveSystem(EXCEPTION_TYPE, dedupScope, "录像对象已删除，自动关卡");
        } catch (Exception e) {
            log.warn("video retention failure card resolve failed scope={}", dedupScope, e);
        }
    }

    /** 单测/排障可见的保留天数（已夹下限）。 */
    int retentionDays() {
        return retentionDays;
    }

    // 供单测构造候选列表时复用引用拆分口径
    static List<String> splitRefs(String videoUrls) {
        List<String> refs = new ArrayList<>();
        if (videoUrls == null) {
            return refs;
        }
        for (String part : videoUrls.split(",", -1)) {
            if (!part.isBlank()) {
                refs.add(part.trim());
            }
        }
        return refs;
    }
}
