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
        // 深链/直调传小写或拼错的状态/优先级此前静默空列表，运营误判「公告没了」
        String normalizedStatus = normalizeFilter(status, Set.of("DRAFT", "PUBLISHED", "ARCHIVED", "DELETED"), "status");
        String normalizedPriority = normalizeFilter(priority, Set.of("LOW", "NORMAL", "HIGH", "URGENT"), "priority");
        var result = repository.searchPage(
                blankToNull(keyword), normalizedStatus, normalizedPriority, p, s);
        return new PageResult<>(result.getRecords(), p, s, result.getTotal());
    }

    private static String normalizeFilter(String value, Set<String> allowed, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 不支持: " + value.trim());
        }
        return normalized;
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
        a.setContent(content.trim());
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

    /** CSV 批量导入行（rowNo 为 CSV 行号，仅用于报错定位，可空）。 */
    public record ImportItem(Integer rowNo, String title, String content,
                             String targetScope, String priority, String status) {
    }

    /**
     * 公告 CSV 批量导入（2026-12-27）：此前前端逐行 create(+publish)，中途失败前几行已落库、
     * 重试整文件重复建公告。改为整批一个事务：先全量校验（任一行不合法整批拒绝、零写入），
     * 再逐行落库；已发布行要求调用方另有 publish 权限（canPublish 由控制器按权限码判定）。
     * 与单条 create 不同，导入行 targetScope/priority/status 必须显式给出且在白名单内，
     * 不做 ALL/NORMAL/草稿静默回落。残留：响应丢失（已提交但前端未收到）时重试仍会重复，
     * 无幂等键存储前无法根除，前端已提示先刷新核对。
     */
    @Transactional
    public List<Announcement> importBatch(List<ImportItem> items, Long operatorId, boolean canPublish) {
        if (items == null || items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "导入行不能为空");
        }
        if (items.size() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单批导入不能超过 5000 行，请拆分后导入");
        }
        for (int i = 0; i < items.size(); i++) {
            ImportItem item = items.get(i);
            String at = "第 " + (item != null && item.rowNo() != null ? item.rowNo() : i + 1) + " 行：";
            if (item == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, at + "行数据为空");
            }
            try {
                requireAnnouncementFields(item.title(), item.content(), item.targetScope(), item.priority());
            } catch (ResponseStatusException e) {
                throw new ResponseStatusException(e.getStatusCode(), at + e.getReason());
            }
            if (item.targetScope() == null || item.targetScope().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, at + "targetScope 不能为空（导入不默认全部用户）");
            }
            if (item.priority() == null || item.priority().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, at + "priority 不能为空（导入不默认普通）");
            }
            String status = item.status() == null ? "" : item.status().trim().toUpperCase(Locale.ROOT);
            if (!"DRAFT".equals(status) && !STATUS_PUBLISHED.equals(status)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        at + "status 仅支持 DRAFT/PUBLISHED（导入不默认草稿）");
            }
            if (STATUS_PUBLISHED.equals(status) && !canPublish) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        at + "已发布行需要发布权限（ops:announcement:publish）");
            }
        }
        Instant now = Instant.now();
        List<Announcement> created = new java.util.ArrayList<>(items.size());
        for (ImportItem item : items) {
            Announcement a = new Announcement();
            a.setTitle(item.title().trim());
            a.setContent(item.content().trim());
            a.setAnnounceType("SYSTEM");
            a.setTargetScope(item.targetScope().trim().toUpperCase(Locale.ROOT));
            a.setPriority(item.priority().trim().toUpperCase(Locale.ROOT));
            boolean publish = STATUS_PUBLISHED.equals(item.status().trim().toUpperCase(Locale.ROOT));
            a.setStatus(publish ? STATUS_PUBLISHED : "DRAFT");
            if (publish) {
                a.setPublishAt(now);
            }
            a.setOperatorId(operatorId);
            repository.save(a);
            auditService.appendLog(operatorId, "ANNOUNCEMENT_CREATE", "ANNOUNCEMENT",
                    String.valueOf(a.getAnnounceId()),
                    "title=" + a.getTitle() + ",targetScope=" + a.getTargetScope()
                            + ",priority=" + a.getPriority() + ",status=" + a.getStatus()
                            + ",source=CSV_IMPORT");
            if (publish) {
                auditService.appendLog(operatorId, "ANNOUNCEMENT_PUBLISH", "ANNOUNCEMENT",
                        String.valueOf(a.getAnnounceId()), "title=" + a.getTitle() + ",source=CSV_IMPORT");
            }
            created.add(a);
        }
        log.info("announcement import batch created={} operatorId={}", created.size(), operatorId);
        return created;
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
        if (content.trim().length() > 10000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "内容最长 10000 字");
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
        return update(operatorId, announceId, title, content, targetScope, priority, false);
    }

    /**
     * 编辑已发布公告保存即对客户端可见，等同重新发布：除 edit 外另需 publish 权限
     * （canPublish 由控制器按权限码判定），防只有 edit 的账号绕过发布复核改线上公告。
     */
    @Transactional
    public Announcement update(Long operatorId, Long announceId, String title, String content,
                               String targetScope, String priority, boolean canPublish) {
        return runWithAnnouncementLock(announceId,
                () -> doUpdate(operatorId, announceId, title, content, targetScope, priority, canPublish));
    }

    private Announcement doUpdate(Long operatorId, Long announceId, String title, String content,
                                  String targetScope, String priority, boolean canPublish) {
        Announcement a = repository.findByIdForUpdate(announceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, LITERAL));
        if ("ARCHIVED".equals(a.getStatus()) || "DELETED".equals(a.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已归档/已删除公告不可编辑，请先恢复为草稿");
        }
        if (STATUS_PUBLISHED.equals(a.getStatus()) && !canPublish) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "编辑已发布公告需要发布权限（ops:announcement:publish）");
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
            if (!STATUS_PUBLISHED.equals(a.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "仅已发布公告可归档（当前 " + a.getStatus() + "）");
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
