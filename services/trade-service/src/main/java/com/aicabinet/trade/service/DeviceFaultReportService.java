package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DeviceFaultReportRequest;
import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.trade.domain.DeviceFaultReport;
import com.aicabinet.trade.mapper.DeviceFaultReportMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DeviceFaultReportService {
    private static final String DOOR_CLOSE = "DOOR_CLOSE";
    private static final String DOOR_OPEN = "DOOR_OPEN";
    private static final String OTHER = "OTHER";

    /** V666 报修状态值域（字典 device_fault_report_status 同步登记）。 */
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_HANDLED = "HANDLED";
    public static final String STATUS_WITHDRAWN = "WITHDRAWN";

    private static final Logger log = LoggerFactory.getLogger(DeviceFaultReportService.class);

    /** 历史/脚本别名 → 字典 canonical 值 */
    private static final Map<String, String> LEGACY_ISSUE_ALIASES = Map.of(
            "DOOR_WONT_OPEN", DOOR_OPEN,
            "DOOR_WONT_CLOSE", DOOR_CLOSE,
            "DOOR", DOOR_OPEN);

    private final DeviceFaultReportMapper repository;
    private final DeviceValidationService deviceValidationService;
    private final OpsExceptionService opsExceptionService;
    private final DistributedLockService distributedLockService;
    private final SysDictService sysDictService;
    private final ApiRateLimitService apiRateLimitService;

    /** V666 结案结果站内信（可选注入，不改既有构造器签名打挂测试桩）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;

    /** V666 撤回/结案回流审计（可选注入同上）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AdminAuditService auditService;

    public DeviceFaultReportService(DeviceFaultReportMapper repository,
                                    DeviceValidationService deviceValidationService,
                                    OpsExceptionService opsExceptionService,
                                    DistributedLockService distributedLockService,
                                    SysDictService sysDictService,
                                    ApiRateLimitService apiRateLimitService) {
        this.repository = repository;
        this.deviceValidationService = deviceValidationService;
        this.opsExceptionService = opsExceptionService;
        this.distributedLockService = distributedLockService;
        this.sysDictService = sysDictService;
        this.apiRateLimitService = apiRateLimitService;
    }

    /** V666 消费者本人报修视图：不下发 contactPhone 原文（本人已填，无回显必要）。 */
    public record FaultReportView(Long reportId, String deviceId, String issueType,
                                  String issueTypeLabel, String description, String status,
                                  String statusLabel, String handleNote,
                                  Instant handledAt, Instant createdAt) {}

    @Transactional
    public Map<String, String> report(Long userId, String deviceId, DeviceFaultReportRequest request) {
        // 低危：null 入参此前 deviceId.trim()/request.* 直接 NPE 500，先 400/401 收口。
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId required");
        }
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报修内容不能为空");
        }
        // deviceId 大小写敏感（与 device_info 原样一致）；旧版 toUpperCase 会把小写 ID 转成不存在的柜机
        String id = deviceId.trim();
        String issueType = normalizeIssue(request.issueType());
        String contactPhone = normalizeContactPhone(request.contactPhone());
        // V672 幂等键：超长 400；指纹按归一后意图字段（柜/类型/描述/电话）。
        String idempotencyKey = IdempotencyKeys.normalize(request.idempotencyKey());
        String payloadFingerprint = idempotencyKey == null ? null
                : IdempotencyKeys.fingerprint(id, issueType,
                        trimDesc(request.description()), contactPhone);
        if (idempotencyKey != null) {
            // 锁外预检：同键重试（含换柜误用同键）直接回放/409，不占锁、
            // 不消耗限流、不重复推异常卡；锁内再复检收口并发。
            var replay = repository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
            if (replay.isPresent()) {
                return replayFaultReport(replay.get(), payloadFingerprint);
            }
        }
        return runWithFaultReportLock(userId, id, () -> {
            if (idempotencyKey != null) {
                var replay = repository.findByUserIdAndIdempotencyKey(
                        userId, idempotencyKey);
                if (replay.isPresent()) {
                    return replayFaultReport(replay.get(), payloadFingerprint);
                }
            }
            // 中危18：同用户同柜同类型未结报修合并为既有行（双击/并发不双建单）；
            // 查重在 (user,device) 锁内且锁延后至事务提交后释放，第二笔必见第一笔。
            var existing = repository.findOpenByUserDeviceIssue(userId, id, issueType);
            if (existing.isPresent()) {
                return Map.of("reportId", String.valueOf(existing.get().getId()),
                        "message", "该故障已提交报修，我们会尽快处理");
            }
            // 限流在查重后：重复提交不消耗限流额度，真新建才计数。
            apiRateLimitService.assertFaultReportAllowed(userId);
            return doReport(userId, id, request, issueType, contactPhone,
                    idempotencyKey, payloadFingerprint);
        });
    }

    /** V672 回放核对：同键异载荷 409；同载荷回放原单（含已处理/已撤回终态）。 */
    private Map<String, String> replayFaultReport(DeviceFaultReport existing,
                                                  String payloadFingerprint) {
        if (payloadFingerprint == null
                || !payloadFingerprint.equals(existing.getPayloadFingerprint())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "idempotencyKey 已用于不同报修内容（报修号 " + existing.getId()
                            + "），请更换后重新提交");
        }
        return Map.of("reportId", String.valueOf(existing.getId()),
                "message", "该故障已提交报修，我们会尽快处理");
    }

    /** 低危：联系电话长度/字符校验（此前任意长字符串直落库，超列宽 500）。 */
    private static String normalizeContactPhone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String phone = raw.trim();
        if (phone.length() > 32 || !phone.matches("[0-9+\\-\\s()]+")
                || phone.replaceAll("[^0-9]", "").length() < 7) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "联系电话格式不正确");
        }
        return phone;
    }

    private Map<String, String> doReport(Long userId, String id, DeviceFaultReportRequest request,
                                         String issueType, String contactPhone,
                                         String idempotencyKey, String payloadFingerprint) {
        deviceValidationService.requireDevice(id);
        DeviceFaultReport row = new DeviceFaultReport();
        row.setUserId(userId);
        row.setDeviceId(id);
        row.setIssueType(issueType);
        row.setDescription(trimDesc(request.description()));
        row.setContactPhone(contactPhone);
        row.setStatus(STATUS_PENDING);
        OpsExceptionDto exception = opsExceptionService.report(
                "DEVICE_FAULT", "HIGH",
                new OpsExceptionService.ExceptionReport.ExceptionRefs(id, null, null, userId),
                "消费者设备报修",
                formatFaultDetail(row.getIssueType(), row.getDescription(), row.getContactPhone()));
        // V666 关联去重后的异常卡：运营领取/结案据此回流本行状态与结果。
        // 同柜已有未结卡时 report() 返回既有卡，多条报修共用一张卡、结案一并回流。
        // 先定 exceptionId/初始状态再单次 insert：不做 insert 后整行 updateById
        // （状态写无 CAS 嫌疑，且与撤回/回流 CAS 的状态真值只剩一处）。
        if (exception != null && exception.exceptionId() != null
                && !exception.exceptionId().isBlank()) {
            row.setExceptionId(exception.exceptionId());
            // 异常卡已被运营领取（PROCESSING）时新报修直接落处理中，不假报待处理
            if (STATUS_PROCESSING.equals(exception.status())) {
                row.setStatus(STATUS_PROCESSING);
            }
        }
        row.setIdempotencyKey(idempotencyKey);
        row.setPayloadFingerprint(payloadFingerprint);
        if (idempotencyKey != null) {
            // 报修行即幂等凭证：跨柜同键并发由部分唯一索引兜底，ON CONFLICT
            // DO NOTHING 返回 0 后回查核对指纹（禁 DuplicateKey 同事务回查）。
            if (repository.insertIfAbsent(row) == 0) {
                DeviceFaultReport concurrentExisting = repository
                        .findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "报修幂等键并发冲突，请重试"));
                return replayFaultReport(concurrentExisting, payloadFingerprint);
            }
        } else {
            repository.save(row);
        }
        log.info("device fault reported user={} device={} type={}", userId, id, row.getIssueType());
        return Map.of("reportId", String.valueOf(row.getId()), "message", "报修已提交，我们会尽快处理");
    }

    /** V666 消费者查本人报修进度（最近 50 条）。 */
    @Transactional(readOnly = true)
    public List<FaultReportView> listMine(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        return repository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(this::toView)
                .toList();
    }

    /**
     * V666 消费者撤回报修：仅本人、仅 PENDING（运营尚未领取）可撤回；
     * 已处理中/已处理不可撤回（运营已在跟进，撤回会让异常卡与报修行分叉）。
     * 撤回只改报修行，不关异常卡——同柜故障可能还有他人报修/系统上报在跟。
     */
    @Transactional
    public FaultReportView withdrawMine(Long userId, Long reportId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录");
        }
        if (reportId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reportId required");
        }
        DeviceFaultReport row = repository.selectById(reportId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "报修记录不存在");
        }
        if (!userId.equals(row.getUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权撤回他人的报修");
        }
        if (STATUS_WITHDRAWN.equals(row.getStatus())) {
            return toView(row);
        }
        if (!STATUS_PENDING.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    STATUS_HANDLED.equals(row.getStatus())
                            ? "该报修已处理完成，无需撤回"
                            : "运营已在处理该报修，不可撤回（当前 " + row.getStatus() + "）");
        }
        // CAS 撤回：与运营领取/结案回流并发时只有一个赢，输家重读按现状态回包/报错
        if (repository.updateStatusCas(reportId, List.of(STATUS_PENDING),
                STATUS_WITHDRAWN, null, null) == 0) {
            DeviceFaultReport fresh = repository.selectById(reportId);
            if (fresh != null && STATUS_WITHDRAWN.equals(fresh.getStatus())) {
                return toView(fresh);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "运营已在处理该报修，不可撤回（当前 "
                            + (fresh == null ? "未知" : fresh.getStatus()) + "）");
        }
        row.setStatus(STATUS_WITHDRAWN);
        if (auditService != null) {
            auditService.appendLog(userId, "DEVICE_FAULT_REPORT_WITHDRAW", "DEVICE_FAULT_REPORT",
                    String.valueOf(reportId), "device=" + row.getDeviceId()
                            + ",type=" + row.getIssueType());
        }
        return toView(row);
    }

    /**
     * V666 异常卡状态回流（OpsExceptionService 领取/结案路径调用，同事务）：
     * 领取 → 关联报修 PENDING→PROCESSING；结案 → 未终态报修→HANDLED +
     * 结果说明快照，提交后站内信通知每位报修人（bizType=FAULT_REPORT，
     * bizId=reportId，消息中心落报修页定位该条）。已撤回/已处理行 CAS 跳过，
     * 不覆盖终态。通知失败不阻断结案（报修页可查结果）。
     */
    @Transactional
    public void syncFromException(String exceptionId, boolean resolved,
                                  String resolution, Long operatorId) {
        if (exceptionId == null || exceptionId.isBlank()) {
            return;
        }
        String note = resolution == null ? null : resolution.trim();
        if (note != null && note.isEmpty()) {
            note = null;
        }
        if (note != null && note.length() > 512) {
            note = note.substring(0, 512);
        }
        Instant now = Instant.now();
        for (DeviceFaultReport row : repository.findOpenByExceptionId(exceptionId)) {
            if (!resolved) {
                repository.updateStatusCas(row.getId(), List.of(STATUS_PENDING),
                        STATUS_PROCESSING, null, null);
                continue;
            }
            String finalNote = note == null ? "运营已处理该故障" : note;
            if (repository.updateStatusCas(row.getId(),
                    List.of(STATUS_PENDING, STATUS_PROCESSING),
                    STATUS_HANDLED, finalNote, now) == 0) {
                continue;
            }
            if (auditService != null && operatorId != null) {
                auditService.appendLog(operatorId, "DEVICE_FAULT_REPORT_HANDLED",
                        "DEVICE_FAULT_REPORT", String.valueOf(row.getId()),
                        "device=" + row.getDeviceId() + ",exception=" + exceptionId);
            }
            notifyHandledAfterCommit(row, finalNote);
        }
    }

    private void notifyHandledAfterCommit(DeviceFaultReport row, String note) {
        if (notificationService == null || row.getUserId() == null) {
            return;
        }
        Long notifyUserId = row.getUserId();
        Long reportId = row.getId();
        String body = "您报修的柜机 " + row.getDeviceId() + "（" + issueTypeLabel(row.getIssueType())
                + "）已处理：" + note;
        Runnable notify = () -> {
            try {
                notificationService.notifyConsumerDirectInApp(notifyUserId,
                        "fault_report_handled", "报修处理结果", body, "FAULT_REPORT",
                        String.valueOf(reportId), "fault-report-handled:" + reportId);
            } catch (RuntimeException e) {
                log.warn("fault report handled notify failed report={} err={}",
                        reportId, e.getMessage());
            }
        };
        // 通知必须在结案事务提交后发（同 UserFeedbackService.reply 口径）：
        // notifyConsumerDirectInApp 是 REQUIRED 加入本事务，事务内调用并吞异常
        // 会毒化 PostgreSQL 事务，结案整单回滚。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            notify.run();
                        }
                    });
        } else {
            notify.run();
        }
    }

    private FaultReportView toView(DeviceFaultReport row) {
        String status = row.getStatus() == null || row.getStatus().isBlank()
                ? STATUS_PENDING : row.getStatus();
        return new FaultReportView(row.getId(), row.getDeviceId(), row.getIssueType(),
                issueTypeLabel(row.getIssueType()), row.getDescription(), status,
                statusLabel(status), row.getHandleNote(), row.getHandledAt(), row.getCreatedAt());
    }

    static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case STATUS_PENDING -> "待处理";
            case STATUS_PROCESSING -> "处理中";
            case STATUS_HANDLED -> "已处理";
            case STATUS_WITHDRAWN -> "已撤回";
            default -> "—";
        };
    }

    static String faultReportLockKey(Long userId, String deviceId) {
        return "device:fault-report:" + userId + ":" + deviceId;
    }

    private <T> T runWithFaultReportLock(Long userId, String deviceId, Supplier<T> action) {
        String lockKey = faultReportLockKey(userId, deviceId);
        if (!distributedLockService.tryLock(lockKey, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "报修处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(lockKey);
        }
    }

    private String normalizeIssue(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "issueType required");
        }
        String value = raw.trim().toUpperCase();
        if (sysDictService.isActiveDictValue(SysDictService.DEVICE_FAULT_ISSUE, value)) {
            return value;
        }
        String alias = LEGACY_ISSUE_ALIASES.get(value);
        if (alias != null && sysDictService.isActiveDictValue(SysDictService.DEVICE_FAULT_ISSUE, alias)) {
            return alias;
        }
        if (sysDictService.isActiveDictValue(SysDictService.DEVICE_FAULT_ISSUE, OTHER)) {
            return OTHER;
        }
        return switch (value) {
            case DOOR_OPEN, DOOR_CLOSE, "PRODUCT", "PAYMENT", OTHER -> value;
            default -> OTHER;
        };
    }

    private static String trimDesc(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t.substring(0, Math.min(512, t.length()));
    }

    private String issueTypeLabel(String code) {
        if (code == null || code.isBlank()) {
            return "其他";
        }
        String key = code.trim().toUpperCase();
        String canonical = LEGACY_ISSUE_ALIASES.getOrDefault(key, key);
        return sysDictService.labelOf(SysDictService.DEVICE_FAULT_ISSUE, canonical,
                fallbackIssueLabel(canonical));
    }

    static String fallbackIssueLabel(String code) {
        if (code == null || code.isBlank()) {
            return "其他";
        }
        return switch (code.trim().toUpperCase()) {
            case DOOR_OPEN, "DOOR_WONT_OPEN" -> "打不开门";
            case DOOR_CLOSE, "DOOR_WONT_CLOSE" -> "门关不上";
            case "PRODUCT" -> "商品异常";
            case "PAYMENT" -> "扣款问题";
            case OTHER -> "其他";
            default -> "其他";
        };
    }

    private String formatFaultDetail(String issueType, String description, String contactPhone) {
        String detail = "问题类型=" + issueTypeLabel(issueType);
        if (description != null && !description.isBlank()) {
            detail += "；补充说明=" + description.trim();
        }
        if (contactPhone != null && !contactPhone.isBlank()) {
            detail += "；联系电话=" + contactPhone.trim();
        }
        return detail;
    }
}
