package com.aicabinet.trade.service;

import com.aicabinet.common.dto.AnnouncementDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.Announcement;
import com.aicabinet.trade.mapper.AnnouncementMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class AnnouncementService {
    private static final String STATUS_PUBLISHED = "PUBLISHED";
    private static final String LITERAL = "公告不存在";


    private static final Logger log = LoggerFactory.getLogger(AnnouncementService.class);
    private static final Set<String> AUDIENCES = Set.of("CONSUMER", "MERCHANT");

    private final AnnouncementMapper repository;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;

    public AnnouncementService(AnnouncementMapper repository,
                               DistributedLockService distributedLockService,
                               AdminAuditService auditService) {
        this.repository = repository;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
    }

    public List<Announcement> listAll() {
        return repository.findAll();
    }

    public PageResult<Announcement> listPage(String keyword, String status, String priority, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        var result = repository.searchPage(
                blankToNull(keyword), blankToNull(status), blankToNull(priority), p, s);
        return new PageResult<>(result.getRecords(), p, s, result.getTotal());
    }

    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    public List<Announcement> listPublished() {
        return repository.findByStatusOrderByPublishAtDesc(STATUS_PUBLISHED);
    }

    public List<Announcement> listByScope(String scope) {
        return repository.findByTargetScopeAndStatusOrderByPublishAtDesc(scope, STATUS_PUBLISHED);
    }

    public List<AnnouncementDto> listPublishedForAudience(String audience) {
        String scope = normalizeAudience(audience);
        Instant now = Instant.now();
        return repository.findPublishedForAudience(scope, now).stream()
                .sorted(audienceComparator())
                .map(this::toDto)
                .toList();
    }

    public AnnouncementDto getPublishedForAudience(Long announceId, String audience) {
        String scope = normalizeAudience(audience);
        Announcement a = repository.findById(announceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if (!STATUS_PUBLISHED.equals(a.getStatus())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
        }
        String target = a.getTargetScope() != null ? a.getTargetScope() : "ALL";
        if (!"ALL".equals(target) && !scope.equals(target)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL);
        }
        if (a.getExpireAt() != null && !a.getExpireAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "公告已过期");
        }
        return toDto(a);
    }

    private String normalizeAudience(String audience) {
        String scope = audience == null ? "" : audience.trim().toUpperCase(Locale.ROOT);
        if (!AUDIENCES.contains(scope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效的公告受众");
        }
        return scope;
    }

    private Comparator<Announcement> audienceComparator() {
        return Comparator
                .comparingInt((Announcement a) -> priorityRank(a.getPriority()))
                .thenComparing(Announcement::getPublishAt, Comparator.nullsLast(Comparator.reverseOrder()));
    }

    private int priorityRank(String priority) {
        if (priority == null) return 3;
        return switch (priority.toUpperCase(Locale.ROOT)) {
            case "URGENT" -> 0;
            case "HIGH" -> 1;
            case "NORMAL" -> 2;
            case "LOW" -> 3;
            default -> 3;
        };
    }

    private AnnouncementDto toDto(Announcement a) {
        return new AnnouncementDto(
                a.getAnnounceId(),
                a.getTitle(),
                a.getContent(),
                a.getAnnounceType(),
                a.getTargetScope(),
                a.getPriority(),
                a.getPublishAt(),
                a.getExpireAt()
        );
    }

    @Transactional
    public Announcement create(String title, String content, String targetScope, String priority, Long operatorId) {
        // MA-122：create 此前零校验——title>256 / priority>8 字符 22001→500，scope 拼错静默不可见
        requireAnnouncementFields(title, content, targetScope, priority);
        Announcement a = new Announcement();
        a.setTitle(title.trim());
        a.setContent(content);
        a.setAnnounceType("SYSTEM");
        a.setTargetScope(targetScope != null ? targetScope.trim().toUpperCase() : "ALL");
        a.setPriority(priority != null ? priority.trim().toUpperCase() : "NORMAL");
        a.setStatus("DRAFT");
        a.setOperatorId(operatorId);
        repository.save(a);
        // ADMIN_DEBT 销账：create 此前是公告写面唯一零留痕（update/publish/archive 均有）
        auditService.appendLog(operatorId, "ANNOUNCEMENT_CREATE", "ANNOUNCEMENT",
                String.valueOf(a.getAnnounceId()),
                "title=" + a.getTitle() + ",targetScope=" + a.getTargetScope()
                        + ",priority=" + a.getPriority() + ",status=" + a.getStatus());
        log.info("announcement created id={} title={}", a.getAnnounceId(), title);
        return a;
    }

    /** MA-122：标题 ≤256 / targetScope 与 priority 白名单（列宽 256/32/8，超限是 22001→500）。 */
    private void requireAnnouncementFields(String title, String content, String targetScope, String priority) {
        if (title == null || title.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题不能为空");
        }
        if (title.trim().length() > 256) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题最长 256 字");
        }
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内容不能为空");
        }
        if (targetScope != null && !targetScope.isBlank()
                && !Set.of("ALL", "MERCHANT", "CONSUMER")
                        .contains(targetScope.trim().toUpperCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "targetScope 仅支持 ALL/MERCHANT/CONSUMER");
        }
        if (priority != null && !priority.isBlank()
                && !Set.of("LOW", "NORMAL", "HIGH", "URGENT")
                        .contains(priority.trim().toUpperCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "priority 仅支持 LOW/NORMAL/HIGH/URGENT");
        }
    }

    @Transactional
    public Announcement update(Long operatorId, Long announceId, String title, String content,
                               String targetScope, String priority) {
        return runWithAnnouncementLock(announceId,
                () -> doUpdate(operatorId, announceId, title, content, targetScope, priority));
    }

    private Announcement doUpdate(Long operatorId, Long announceId, String title, String content,
                                  String targetScope, String priority) {
        Announcement a = repository.findByIdForUpdate(announceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if ("ARCHIVED".equals(a.getStatus()) || "DELETED".equals(a.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已归档/已删除公告不可编辑，请先恢复为草稿");
        }
        // MA-122：update 与 create 同一套字段校验
        requireAnnouncementFields(title, content, targetScope, priority);
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内容不能为空");
        }
        a.setTitle(title.trim());
        a.setContent(content.trim());
        if (targetScope != null && !targetScope.isBlank()) {
            a.setTargetScope(targetScope.trim().toUpperCase());
        }
        if (priority != null && !priority.isBlank()) {
            a.setPriority(priority.trim().toUpperCase());
        }
        a.setUpdatedAt(Instant.now());
        repository.save(a);
        // MA-123：编辑公告此前零留痕零操作者
        auditService.appendLog(operatorId, "ANNOUNCEMENT_UPDATE", "ANNOUNCEMENT",
                String.valueOf(announceId), "title=" + a.getTitle() + ",status=" + a.getStatus());
        log.info("announcement updated id={} title={}", announceId, a.getTitle());
        return a;
    }

    @Transactional
    public Announcement publish(Long operatorId, Long announceId) {
        return runWithAnnouncementLock(announceId, () -> {
            Announcement a = repository.findByIdForUpdate(announceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            // MA-123：已发布的再点「发布」原来会把 publishAt 刷新 ⇒ 消费端排序/置顶被重排。
            // 幂等返回，不重写时间戳、也不重复留痕。
            if (STATUS_PUBLISHED.equals(a.getStatus())) {
                return a;
            }
            // 批次2 状态守卫：只有草稿可发布；已归档/已删除须先恢复为草稿再发布，
            // 避免归档公告被一键直发绕过复核。
            if (!"DRAFT".equals(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅草稿公告可发布（当前 " + a.getStatus() + "），请先恢复为草稿");
            }
            a.setStatus(STATUS_PUBLISHED);
            a.setPublishAt(Instant.now());
            a.setUpdatedAt(Instant.now());
            repository.save(a);
            auditService.appendLog(operatorId, "ANNOUNCEMENT_PUBLISH", "ANNOUNCEMENT",
                    String.valueOf(announceId), "title=" + a.getTitle());
            log.info("announcement published id={} title={}", announceId, a.getTitle());
            return a;
        });
    }

    @Transactional
    public Announcement archive(Long operatorId, Long announceId) {
        return runWithAnnouncementLock(announceId, () -> {
            Announcement a = repository.findByIdForUpdate(announceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            if ("ARCHIVED".equals(a.getStatus())) {
                return a;
            }
            if ("DELETED".equals(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已删除公告不可归档，请先恢复");
            }
            a.setStatus("ARCHIVED");
            a.setUpdatedAt(Instant.now());
            repository.save(a);
            auditService.appendLog(operatorId, "ANNOUNCEMENT_ARCHIVE", "ANNOUNCEMENT",
                    String.valueOf(announceId), "title=" + a.getTitle());
            return a;
        });
    }

    /**
     * 批次2 公告删除（软删）：草稿/已归档可删，已发布须先归档（防线上公告被直接删掉
     * 无从追溯）；已删除重复调用幂等。删除只改状态不物理删行，可恢复。
     */
    @Transactional
    public Announcement delete(Long operatorId, Long announceId) {
        return runWithAnnouncementLock(announceId, () -> {
            Announcement a = repository.findByIdForUpdate(announceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            if ("DELETED".equals(a.getStatus())) {
                return a;
            }
            if (STATUS_PUBLISHED.equals(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已发布公告不可直接删除，请先归档");
            }
            String from = a.getStatus();
            a.setStatus("DELETED");
            a.setUpdatedAt(Instant.now());
            repository.save(a);
            auditService.appendLog(operatorId, "ANNOUNCEMENT_DELETE", "ANNOUNCEMENT",
                    String.valueOf(announceId), "title=" + a.getTitle() + ",from=" + from);
            log.info("announcement deleted id={} from={}", announceId, from);
            return a;
        });
    }

    /** 批次2 公告恢复：已归档/已删除恢复为草稿（不直接恢复发布，须重新发布复核）。 */
    @Transactional
    public Announcement restore(Long operatorId, Long announceId) {
        return runWithAnnouncementLock(announceId, () -> {
            Announcement a = repository.findByIdForUpdate(announceId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
            if ("DRAFT".equals(a.getStatus())) {
                return a;
            }
            if (!"ARCHIVED".equals(a.getStatus()) && !"DELETED".equals(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅已归档/已删除公告可恢复为草稿（当前 " + a.getStatus() + "）");
            }
            String from = a.getStatus();
            a.setStatus("DRAFT");
            a.setPublishAt(null);
            a.setUpdatedAt(Instant.now());
            // updateById 忽略 null 列：恢复草稿必须显式清 publish_at（否则旧发布时间残留）
            clearPublishAtOnRestore(announceId, a.getUpdatedAt());
            auditService.appendLog(operatorId, "ANNOUNCEMENT_RESTORE", "ANNOUNCEMENT",
                    String.valueOf(announceId), "title=" + a.getTitle() + ",from=" + from);
            log.info("announcement restored id={} from={}", announceId, from);
            return a;
        });
    }

    static String announcementLockKey(Long announceId) {
        return "announcement:" + announceId;
    }

    private <T> T runWithAnnouncementLock(Long announceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(announcementLockKey(announceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "公告处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(announcementLockKey(announceId));
        }
    }

    /** updateById 忽略 null 列：公告恢复草稿显式清 publish_at。 */
    private void clearPublishAtOnRestore(Long announceId, Instant updatedAt) {
        repository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<Announcement>lambdaUpdate()
                        .eq(Announcement::getAnnounceId, announceId)
                        .set(Announcement::getStatus, "DRAFT")
                        .set(Announcement::getPublishAt, null)
                        .set(Announcement::getUpdatedAt, updatedAt));
    }
}
