package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OpsExceptionDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.OpsExceptionActionDto;
import com.aicabinet.common.dto.OpsExceptionDetailDto;
import com.aicabinet.trade.util.BizIds;
import com.aicabinet.trade.domain.OpsException;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.service.support.OpsExceptionServiceSupport;
import com.aicabinet.common.dto.ResolveDisputeRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.mapper.OpsExceptionMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OpsExceptionService {
    private static final Logger log = LoggerFactory.getLogger(OpsExceptionService.class);
    private static final String OPS_EXCEPTION = "OPS_EXCEPTION";
    /** 审计明细里的幂等成功标记：仅成功落账后写入，控制器回放判定只认它（MA-112）。 */
    public static final String IDEMPOTENCY_MARKER = "idempotencyKey=";
    /** 尝试标记：动作执行前留痕，失败后同 key 必须能重跑，绝不能当已处理回放 200。 */
    public static final String IDEMPOTENCY_ATTEMPT_MARKER = "idempotencyAttemptKey=";
    private static final String PROCESSING = "PROCESSING";
    private static final String STATUS_RESOLVED = "RESOLVED";
    /** 离线超时自动锁机产生的故障标题；设备恢复在线且未锁机/解锁后应自动关闭，避免商户待办滞后。 */
    public static final String OFFLINE_AUTO_LOCK_TITLE = "离线超时自动停售";

    /**
     * 异常标题写入归一化：各 report 站点拼接标题时曾把英文枚举拼进标题
     * （如死信状态 DEAD、类型码 NOTIFICATION_DEAD），异常中心直显即裸露英文。
     * 写入侧统一译为中文；前端 exception-title.ts 同口径兜存量行。
     * 只替换独立出现的已知状态枚举 token，不动 SKU/SLA 等正常缩写与编号。
     * OPEN/CLOSED/OFFLINE/ONLINE 是通用英文词（OPEN API、ONLINE 支付等专名/短语），
     * 不入替换集，避免把正常标题改写成「待处理 API」之类；仅新建卡走本归一化，
     * 去重命中已有卡不改写其标题，存量标题靠前端展示侧同口径归一化。
     * 两份词表由 scripts/check-exception-type-dict.mjs 逐项对账（有序序列 +
     * 通用词禁入），改词表必须前后端同批改，否则门禁红。
     */
    static String normalizeTitle(String title) {
        if (title == null || title.isBlank()) {
            return title;
        }
        String text = title.trim();
        text = text.replaceAll("\\bNOTIFICATION_DEAD\\b", "通知重试达上限未送达");
        text = text.replaceAll("\\bDEVICE_EVENT_OUTBOX_DEAD\\b", "设备事件投递死信");
        text = text.replaceAll("\\b[A-Z][A-Z0-9]*_DEAD\\b", "死信");
        text = text.replaceAll("\\bDEAD_[A-Z][A-Z0-9]*\\b", "死信");
        text = text.replaceAll("\\bDEAD\\b", "死信（重试超限）");
        text = text.replaceAll("\\bFAILED\\b", "失败");
        text = text.replaceAll("\\bPENDING\\b", "待处理");
        text = text.replaceAll("\\bSENT\\b", "已投递");
        text = text.replaceAll("\\bPROCESSING\\b", "处理中");
        text = text.replaceAll("\\bRESOLVED\\b", "已解决");
        text = text.replaceAll("\\bARCHIVED\\b", "已归档");
        text = text.replaceAll("\\bTIMEOUT\\b", "超时");
        return text;
    }

    private static final List<String> OPEN = List.of("OPEN", PROCESSING);
    private final OpsExceptionMapper repository;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final OpsExceptionServiceSupport support;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final OpsExceptionService self;
    /**
     * V620 路B 建卡告警：setter 注入（存量构造器/单测不变）。为 null 时不发告警，
     * 生产由 Spring 注入 OpsAlertDispatcher + SystemConfigService（配置可调模式/开关）。
     */
    private OpsAlertDispatcher alertDispatcher;
    private SystemConfigService systemConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAlertDispatcher(OpsAlertDispatcher alertDispatcher) {
        this.alertDispatcher = alertDispatcher;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    /**
     * V666 消费者报修状态回流：setter + @Lazy 注入（DeviceFaultReportService
     * 构造器依赖本类，@Lazy 代理断开循环；为 null 时不回流，生产由 Spring 注入）。
     */
    private DeviceFaultReportService deviceFaultReportService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeviceFaultReportService(@Lazy DeviceFaultReportService deviceFaultReportService) {
        this.deviceFaultReportService = deviceFaultReportService;
    }

    /** V666 仅 DEVICE_FAULT 卡回流消费者报修行（领取→处理中，结案→已处理+通知）。 */
    private void syncFaultReports(OpsException item, boolean resolved,
                                  String resolution, Long operatorId) {
        if (deviceFaultReportService != null
                && "DEVICE_FAULT".equalsIgnoreCase(item.getExceptionType())) {
            deviceFaultReportService.syncFromException(
                    item.getExceptionId(), resolved, resolution, operatorId);
        }
    }

    public OpsExceptionService(OpsExceptionMapper repository, PermissionService permissionService,
                               MerchantScopeService merchantScopeService,
                               OpsExceptionServiceSupport support,
                               DistributedLockService distributedLockService, @Lazy OpsExceptionService self) {
        this.repository = repository;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.support = support;
        this.distributedLockService = distributedLockService;
        this.self = self;
    }

    public record ExceptionReport(String type, String severity, ExceptionRefs refs, String title, String detail) {
        public record ExceptionRefs(String deviceId, String sessionId, String orderId, Long userId) {}

        public static ExceptionReport of(String type, String severity, ExceptionRefs refs, String title, String detail) {
            return new ExceptionReport(type, severity, refs, title, detail);
        }
    }

    @Transactional
    public OpsExceptionDto report(String type, String severity, ExceptionReport.ExceptionRefs refs,
                                  String title, String detail) {
        return self.report(ExceptionReport.of(type, severity, refs, title, detail));
    }

    /**
     * 按自定义业务去重键上报异常（无订单/会话/设备外键的域，如提现单 requestId）。
     *
     * <p>🔴 {@code ops_exception.order_id/session_id/device_id/user_id} 均有真实外键约束（V215/V217），
     * 严禁把提现单 ID 等非订单主键值塞进 {@code refs.orderId} 借位去重（真实 PG INSERT 必炸 FK 违例）。
     * 本重载将 {@code dedupScope} 仅写入 {@code dedup_key = type + ":" + dedupScope}，不污染外键列。</p>
     */
    @Transactional
    public OpsExceptionDto report(String type, String severity, ExceptionReport.ExceptionRefs refs,
                                  String dedupScope, String title, String detail) {
        return self.doReport(ExceptionReport.of(type, severity, refs, title, detail), dedupScope);
    }

    /**
     * 独立事务上报（REQUIRES_NEW）：供退款回库等主流程在 catch 后留痕——上报失败只回滚本上报事务，
     * 不会把外层主事务标成 rollback-only 导致主流程提交失败；上报成功也不随外层事务回滚丢失。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OpsExceptionDto reportIndependent(String type, String severity, ExceptionReport.ExceptionRefs refs,
                                             String dedupScope, String title, String detail) {
        return self.doReport(ExceptionReport.of(type, severity, refs, title, detail), dedupScope);
    }

    /**
     * 独立事务 HIGH 上报（P1-1，2026-12-31 复审）：主事务随后回滚/抛错时 HIGH 卡仍落盘、可追踪。
     *
     * <ul>
     *   <li><b>独立事务</b>：走 REQUIRES_NEW（{@link #reportIndependent}），不随主事务回滚丢失，
     *       也不会把主事务标 rollback-only（不会让主流程提交失败）；</li>
     *   <li><b>不重复报告</b>：dedupScope 为 null 时与 {@code report(...)} 同一 dedup_key 口径
     *       （type + 首个非空 sessionId/orderId/deviceId/userId），同 type+scope 已有未关闭卡
     *       则复用/升级，不新建卡；</li>
     *   <li><b>不掩盖原异常</b>：上报自身异常只 log，返回 null，调用方照旧抛原异常/走原分支；</li>
     *   <li><b>不误报成功</b>：只落卡，不修改任何业务状态，调用方控制流不变。</li>
     * </ul>
     */
    public OpsExceptionDto reportHighIndependent(String type, ExceptionReport.ExceptionRefs refs,
                                                 String dedupScope, String title, String detail) {
        // 去重 scope 先算出来：两条路径（带外键列 / 去外键列降级）必须写同一个 dedup_key，
        // 否则降级卡与正常卡会各自建卡（重复报告）。
        String scope = (dedupScope != null && !dedupScope.isBlank())
                ? dedupScope.trim()
                : first(refs == null ? null : refs.sessionId(), refs == null ? null : refs.orderId(),
                        refs == null ? null : refs.deviceId(),
                        refs == null || refs.userId() == null ? null : String.valueOf(refs.userId()));
        try {
            return self.reportIndependentBounded(type, "HIGH", refs, scope, title, detail);
        } catch (RuntimeException e) {
            log.warn("independent HIGH report blocked/failed, retry without FK columns type={} scope={}",
                    type, scope, e);
        }
        // 降级：外键列（order/session/device/user）置空，标识写进 detail——不碰被引用行 ⇒ 不等行锁。
        // B（第三轮复审）：降级路径同样带 lock_timeout 上限（同一把 dedup 锁/其它行仍可能被占）。
        try {
            return self.reportIndependentBounded(type, "HIGH", stripFkRefs(refs), scope, title,
                    prependRefsToDetail(detail, refs));
        } catch (RuntimeException e2) {
            log.error("independent HIGH exception report failed type={} dedupScope={}", type, scope, e2);
            return null;
        }
    }

    /** 独立 HIGH 上报用的 lock_timeout 上限：外键等锁最多等这么久，超时即走降级路径。 */
    static final String HIGH_REPORT_LOCK_TIMEOUT = "250ms";

    /**
     * 带 lock_timeout 上限的独立事务上报（B，2026-12-31 第三轮复审）。
     *
     * <p>为什么需要：`ops_exception.order_id/session_id/device_id/user_id` 都有真实外键
     * （V215/V217）。外层主事务若正持有 {@code SELECT ... FOR UPDATE} 行锁（`prepareOrderRefund`
     * / 争议收口 / 关单守卫都在锁内上报 HIGH），独立事务 INSERT 的外键检查要拿父行 FOR KEY SHARE，
     * 与外层 FOR UPDATE 冲突 ⇒ 内层等锁、外层等内层返回 —— PG 检测不到这种应用级死锁，
     * 请求一直挂着，HIGH 卡丢失。这里把等待上限压到 {@link #HIGH_REPORT_LOCK_TIMEOUT}：
     * 等不到就抛错回滚，由 {@link #reportHighIndependent} 走「去外键列」降级落卡。</p>
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OpsExceptionDto reportIndependentBounded(String type, String severity,
                                                    ExceptionReport.ExceptionRefs refs,
                                                    String dedupScope, String title, String detail) {
        repository.setLocalLockTimeout(HIGH_REPORT_LOCK_TIMEOUT);
        return self.doReport(ExceptionReport.of(type, severity, refs, title, detail), dedupScope);
    }

    /** 降级用：去掉全部外键列（order/session/device/user）——不触达被引用行 ⇒ 不等行锁。 */
    private static ExceptionReport.ExceptionRefs stripFkRefs(ExceptionReport.ExceptionRefs refs) {
        return new ExceptionReport.ExceptionRefs(null, null, null, null);
    }

    /**
     * 降级用：把被去掉的外键标识写进 detail，卡片仍可按订单号/会话号搜索定位（detail 参与 keyword 匹配）。
     *
     * <p>B（第三轮复审）：**前置**到 detail 开头。detail 列 VARCHAR(1000) 且写入时按 1000 截断，
     * 追加在尾部时长 detail 会把标识切掉（卡就再也搜不到了）。</p>
     */
    private static String prependRefsToDetail(String detail, ExceptionReport.ExceptionRefs refs) {
        if (refs == null) {
            return detail;
        }
        String prefix = "[降级上报·行锁占用未写外键列] orderId=" + refs.orderId()
                + " sessionId=" + refs.sessionId()
                + " deviceId=" + refs.deviceId()
                + " userId=" + refs.userId();
        if (detail == null || detail.isEmpty()) {
            return prefix;
        }
        return prefix + " " + detail;
    }

    /** 是否已存在同 type + dedupScope 的未关闭（OPEN/PROCESSING）异常卡点，用于抑制周期性重复审计日志。 */    @Transactional(readOnly = true)
    public boolean hasOpen(String type, String dedupScope) {
        if (type == null || type.isBlank() || dedupScope == null || dedupScope.isBlank()) {
            return false;
        }
        return repository.findFirstByDedupKeyAndStatusIn(type + ":" + dedupScope.trim(), OPEN).isPresent();
    }

    @Transactional
    public OpsExceptionDto report(ExceptionReport request) {
        return self.doReport(request, null);
    }

    @Transactional
    public OpsExceptionDto doReport(ExceptionReport request, String dedupScope) {
        String scope = (dedupScope != null && !dedupScope.isBlank())
                ? dedupScope.trim()
                : first(request.refs().sessionId(), request.refs().orderId(),
                        request.refs().deviceId(), String.valueOf(request.refs().userId()));
        String dedup = request.type() + ":" + scope;
        OpsExceptionSeverity severity = OpsExceptionSeverity.normalize(request.severity());
        boolean invalidSeverity = OpsExceptionSeverity.parse(request.severity()) == null;
        return runWithDedupLock(dedup, () -> repository.findFirstByDedupKeyAndStatusIn(dedup, OPEN)
                .map(existing -> upgradeIfSeverityRaised(existing, request, severity, invalidSeverity))
                .orElseGet(() -> {
            Instant now = Instant.now();
            OpsException item = new OpsException();
            item.setExceptionId(BizIds.nextNumeric());
            item.setExceptionType(request.type());
            item.setSeverity(severity.name());
            item.setStatus("OPEN");
            item.setDeviceId(request.refs().deviceId());
            item.setSessionId(request.refs().sessionId());
            item.setOrderId(request.refs().orderId());
            item.setUserId(request.refs().userId());
            item.setTitle(normalizeTitle(request.title()));
            item.setDetail(trim(request.detail()));
            item.setDedupKey(dedup);
            item.setOccurrenceCount(1);
            item.setLastSeenAt(now);
            item.setSlaStartedAt(now);
            item.setSlaDueAt(severity.slaDueFrom(now));
            OpsException saved = repository.save(item);
            alertOnCreated(saved, invalidSeverity ? request.severity() : null);
            return toDto(saved);
        }));
    }

    /**
     * 去重命中已有未关闭卡点时：若本次上报的严重度**升级**（如结算漂移先记「口径回填 LOW」、
     * 后续同账期真的出现迟到分账 HIGH），必须就地升级 severity/详情/SLA —— 否则旧卡
     * 一直顶着 LOW 级别，运营永远看不到更高一级的处置要求（MA-587 分级失效）。
     * 标题不改写：写入归一化只作用于新建卡，已有卡保留首建标题（存量英文枚举靠前端
     * 展示侧归一化），避免去重更新把既有标题（含 OPEN API 等正常短语）改掉。
     * 同级或更低直接复用旧卡，避免周期性上报刷屏。
     */
    private OpsExceptionDto upgradeIfSeverityRaised(OpsException existing, ExceptionReport request,
                                                    OpsExceptionSeverity incoming,
                                                    boolean invalidSeverity) {
        // V620 去重命中恒计数+更新最近出现；同级/更低不重复告警（防刷），仅升级才告警。
        Instant now = Instant.now();
        existing.setOccurrenceCount(
                (existing.getOccurrenceCount() == null ? 1 : existing.getOccurrenceCount()) + 1);
        existing.setLastSeenAt(now);
        // B（第三轮复审）：去重命中**回填外键列** —— 降级卡（行锁占用时建）外键列是 NULL，
        // 商户范围（device_id ∈ allowedDeviceIds）看不到它、跳转定位也落空。后续同 scope 上报
        // 带着真实标识进来时把空列补上（只补空，不覆盖已有值），卡自愈为可见。
        backfillRefs(existing, request.refs());
        if (incoming.rank() <= OpsExceptionSeverity.normalize(existing.getSeverity()).rank()) {
            return toDto(repository.save(existing));
        }
        existing.setSeverity(incoming.name());
        // 不 setTitle：去重更新不改写已有卡标题（见方法注释）。
        existing.setDetail(trim(request.detail()));
        // SLA 起点保留首次建卡（slaStartedAt/createdAt），截止按新严重度从起点重算且不晚于原截止。
        Instant started = existing.getSlaStartedAt() != null
                ? existing.getSlaStartedAt() : existing.getCreatedAt();
        if (started != null) {
            Instant recomputed = incoming.slaDueFrom(started);
            if (existing.getSlaDueAt() == null || recomputed.isBefore(existing.getSlaDueAt())) {
                existing.setSlaDueAt(recomputed);
            }
        }
        OpsException saved = repository.save(existing);
        alertOnCreated(saved, invalidSeverity ? request.severity() : null);
        return toDto(saved);
    }

    /**
     * 去重命中时把请求里带的真实标识回填到卡的空外键列（B，第三轮复审：降级卡自愈）。
     * 只补 null/空白列，绝不覆盖已有值；无变化返回 false。
     */
    private static boolean backfillRefs(OpsException existing, ExceptionReport.ExceptionRefs refs) {
        if (refs == null) {
            return false;
        }
        boolean changed = false;
        if (isBlank(existing.getOrderId()) && !isBlank(refs.orderId())) {
            existing.setOrderId(refs.orderId());
            changed = true;
        }
        if (isBlank(existing.getSessionId()) && !isBlank(refs.sessionId())) {
            existing.setSessionId(refs.sessionId());
            changed = true;
        }
        if (isBlank(existing.getDeviceId()) && !isBlank(refs.deviceId())) {
            existing.setDeviceId(refs.deviceId());
            changed = true;
        }
        if (existing.getUserId() == null && refs.userId() != null) {
            existing.setUserId(refs.userId());
            changed = true;
        }
        return changed;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    /**
     * V620 建卡/升级告警：CRITICAL/HIGH 即时；MEDIUM/LOW 按配置 DIGEST（留待 SLA 调度聚合，
     * 不在此发）/OFF（不发）/IMMEDIATE（即时）。去重键进 extra 供渠道侧防刷；同卡同级重复
     * 上报不进本方法。事务提交后发送，告警失败不回滚建卡。非法 severity 归一后额外标注告警。
     */
    private void alertOnCreated(OpsException item, String invalidRawSeverity) {
        if (alertDispatcher == null) {
            return;
        }
        boolean enabled = systemConfigService == null
                || systemConfigService.getBoolean(SystemConfigService.OPS_EXCEPTION_ALERT_ENABLED, true);
        if (!enabled) {
            return;
        }
        OpsAlertDispatcher.ChannelStatus channelStatus = alertDispatcher.channelStatus();
        if (channelStatus != null && !channelStatus.anyConfigured()) {
            // 无可用渠道不标记 lastAlertedAt：配好后低级卡仍可进摘要、高级卡靠 SLA 催办补发
            return;
        }
        OpsExceptionSeverity severity = OpsExceptionSeverity.normalize(item.getSeverity());
        boolean immediate = severity.rank() >= OpsExceptionSeverity.HIGH.rank();
        if (!immediate) {
            String mode = systemConfigService == null ? "DIGEST"
                    : systemConfigService.getValue(
                            SystemConfigService.OPS_EXCEPTION_ALERT_LOW_MODE, "DIGEST");
            if (!"IMMEDIATE".equalsIgnoreCase(mode == null ? "" : mode.trim())) {
                return;
            }
        }
        String title = "【异常卡 " + severity.name() + "】" + item.getTitle();
        String message = "类型=" + item.getExceptionType()
                + " 异常ID=" + item.getExceptionId()
                + " SLA截止=" + item.getSlaDueAt()
                + (item.getDetail() == null ? "" : "\n" + item.getDetail())
                + (invalidRawSeverity == null ? ""
                        : "\n⚠️ 上报 severity 非法（" + invalidRawSeverity + "），已归一为 " + severity.name());
        Map<String, Object> extra = new HashMap<>();
        extra.put("dedupKey", item.getDedupKey());
        extra.put("exceptionId", item.getExceptionId());
        extra.put("severity", severity.name());
        item.setLastAlertedAt(Instant.now());
        repository.save(item);
        alertDispatcher.sendAfterCommit("OPS_EXCEPTION_CREATED", title, message, extra);
    }

    private static String normalizeSeverity(String severity) {
        return OpsExceptionSeverity.normalize(severity).name();
    }

    /** 严重度排序（枚举单源，非法归一 MEDIUM）。 */
    private static int severityRank(String severity) {
        return OpsExceptionSeverity.normalize(severity).rank();
    }

    @Transactional(readOnly = true)
    public OpsExceptionDetailDto detail(Long operatorId, String exceptionId) {
        requireExceptionRead(operatorId);
        OpsException item = require(exceptionId);
        requireScopedDeviceAccess(operatorId, item.getDeviceId());
        var actions = support.auditRepository().findByTargetTypeAndTargetIdOrderByCreatedAtAsc(OPS_EXCEPTION, exceptionId)
                .stream().map(log -> new OpsExceptionActionDto(log.getLogId(), log.getOperatorId(),
                        log.getAction(), log.getDetail(), log.getCreatedAt())).toList();
        return new OpsExceptionDetailDto(toDto(item), actions);
    }


    private static Instant slaDueFor(String severity, Instant from) {
        String s = severity == null ? "" : severity.trim().toUpperCase();
        long hours = switch (s) {
            case "CRITICAL", "HIGH" -> 4;
            case "MEDIUM" -> 24;
            default -> 48;
        };
        return from.plusSeconds(hours * 3600);
    }

    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity,
                                            boolean overdueOnly, Boolean archived, int page, int size) {
        return self.list(operatorId, status, severity, null, overdueOnly, false, archived,
                page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity,
                                            String type, boolean overdueOnly,
                                            boolean unresolvedOnly, Boolean archived,
                                            int page, int size) {
        return listInternal(operatorId, status, severity, type, overdueOnly, unresolvedOnly,
                archived, false, null, null, null, page, size);
    }

    /**
     * 带定位过滤的列表：keyword 精确匹配 exceptionId/sessionId/deviceId/orderId、
     * 包含匹配 title/detail/dedupKey；sessionId/deviceId 为精确过滤（争议行无
     * exceptionId，跳转带 sessionId 落当前记录、deviceId 兜底）。定位过滤与既有
     * 状态/类型/归档过滤及商户设备范围取交集，不放宽权限与范围。
     */
    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity,
                                            String type, boolean overdueOnly,
                                            boolean unresolvedOnly, Boolean archived,
                                            String keyword, String sessionId, String deviceId,
                                            int page, int size) {
        return listInternal(operatorId, status, severity, type, overdueOnly, unresolvedOnly,
                archived, false, keyword, sessionId, deviceId, page, size);
    }

    /**
     * includeArchived：定位跳转的目标可能已归档，无 archived 参数时默认仅未归档会把
     * 目标藏掉；true 时归档与未归档都看。默认（false）行为不变；archived=true 仍
     * 仅看已归档（显式归档过滤优先于 includeArchived 的放宽）。
     */
    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity,
                                            String type, boolean overdueOnly,
                                            boolean unresolvedOnly, Boolean archived,
                                            boolean includeArchived,
                                            String keyword, String sessionId, String deviceId,
                                            int page, int size) {
        return listInternal(operatorId, status, severity, type, overdueOnly, unresolvedOnly,
                archived, includeArchived, keyword, sessionId, deviceId, page, size);
    }

    private PageResult<OpsExceptionDto> listInternal(Long operatorId, String status,
                                            String severity, String type, boolean overdueOnly,
                                            boolean unresolvedOnly, Boolean archived,
                                            boolean includeArchived,
                                            String keyword, String sessionId, String deviceId,
                                            int page, int size) {
        requireExceptionRead(operatorId);
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        String severityFilter = severity == null || severity.isBlank() ? null : severity.trim().toUpperCase();
        String typeFilter = type == null || type.isBlank() ? null : type.trim().toUpperCase();
        // 状态/级别未知值直接 400，不静默返回空列表误导运营以为「没有异常」；
        // 类型保留自由筛选（前端 allow-create 查新类型未登记字典的卡）。
        if (statusFilter != null && !Set.of("OPEN", PROCESSING, STATUS_RESOLVED, "CLOSED")
                .contains(statusFilter)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "异常状态无效");
        }
        if (severityFilter != null && !Set.of("CRITICAL", "HIGH", "MEDIUM", "LOW")
                .contains(severityFilter)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "异常级别无效");
        }
        Set<String> scopedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (scopedDevices != null && scopedDevices.isEmpty()) {
            return new PageResult<>(List.of(), pageable.getPageNumber(), pageable.getPageSize(), 0);
        }
        String keywordFilter = keyword == null || keyword.isBlank() ? null : keyword.trim();
        String sessionFilter = sessionId == null || sessionId.isBlank() ? null : sessionId.trim();
        String deviceFilter = deviceId == null || deviceId.isBlank() ? null : deviceId.trim();
        // 无定位过滤且不含归档走原查询（行为不变）；有定位过滤或 includeArchived 时
        // 走带定位键的查询并与 scopedDevices 取交集，范围外设备/会话只能查到空页，
        // 不借跳转参数越权看全平台异常；includeArchived 只放宽归档维度，不放宽范围。
        var result = keywordFilter == null && sessionFilter == null && deviceFilter == null
                && !includeArchived
                ? repository.findFiltered(statusFilter, severityFilter, typeFilter,
                        overdueOnly, unresolvedOnly, archived, scopedDevices, pageable)
                : repository.findFiltered(statusFilter, severityFilter, typeFilter,
                        overdueOnly, unresolvedOnly, archived, includeArchived, scopedDevices,
                        keywordFilter, sessionFilter, deviceFilter, pageable);
        return new PageResult<>(toListDtos(result.getContent()),
                result.getNumber(), result.getSize(), result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity,
                                            boolean overdueOnly, int page, int size) {
        return self.list(operatorId, status, severity, overdueOnly, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> list(Long operatorId, String status, String severity, int page, int size) {
        return self.list(operatorId, status, severity, false, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<OpsExceptionDto> listForDevices(Set<String> deviceIds, String status, int page, int size) {
        var pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        if (deviceIds != null && deviceIds.isEmpty()) return new PageResult<>(List.of(), page, size, 0);
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        Page<OpsException> result;
        if (deviceIds == null) {
            result = repository.findFiltered(statusFilter, null, false, pageable);
        } else if (statusFilter == null) {
            result = repository.findByDeviceIdInOrderByCreatedAtDesc(deviceIds, pageable);
        } else {
            result = repository.findByDeviceIdInAndStatusOrderByCreatedAtDesc(deviceIds, statusFilter, pageable);
        }
        return new PageResult<>(toListDtos(result.getContent()),
                result.getNumber(), result.getSize(), result.getTotalElements());
    }

    @Transactional
    public OpsExceptionDto claim(Long operatorId, String exceptionId) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            // 已解决/已关闭/未知状态不可领取：此前 RESOLVED 直接回成功 DTO，单条 toast 与
            // 批量结果都报「已领取」假状态；CLOSED 则落到 CAS 失败误报「已被他人认领」。
            if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该异常已" + (STATUS_RESOLVED.equals(item.getStatus()) ? "解决" : "关闭或状态未知")
                                + "，无需领取（当前 " + item.getStatus() + "）");
            }
            // V620 CAS 认领：他人已认领不得覆盖（转派走 transfer），并发下只有一个成功。
            if (repository.claimCas(exceptionId, operatorId) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "异常已被他人认领（处理人=" + item.getAssigneeUserId() + "），请走转派");
            }
            item.setAssigneeUserId(operatorId); item.setStatus(PROCESSING);
            syncFaultReports(item, false, null, operatorId);
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_CLAIM", OPS_EXCEPTION, exceptionId, item.getExceptionType());
            return toDto(item);
        });
    }

    /** 批量动作逐条结果（B4）：失败不连坐，逐条回原因。 */
    public record BatchItemResult(String id, boolean ok, String message) {}

    /**
     * 非涉钱异常白名单（B4）：只有设备/库存提示类可进批量领取/归档。
     * 结算/退款/识别/余额/发票等涉钱或需人工核对的类型一律逐条拒绝、走单条处置，
     * 未知新类型默认拒绝（fail-closed），新增类型须显式评估后加白。
     */
    private static final Set<String> BATCHABLE_EXCEPTION_TYPES = Set.of(
            "DEVICE_FAULT", "DEVICE_OFFLINE", "DOOR_OPEN_TOO_LONG",
            "LOW_STOCK", "REPLENISHMENT_REQUIRED");

    private static List<String> normalizeBatchIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要批量处理的异常");
        }
        List<String> out = new java.util.ArrayList<>(new LinkedHashSet<>(
                ids.stream().filter(id -> id != null && !id.isBlank()).map(String::trim).toList()));
        if (out.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要批量处理的异常");
        }
        if (out.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "单次批量最多 100 条");
        }
        return out;
    }

    private BatchItemResult batchOne(Long operatorId, String exceptionId, boolean archive) {
        try {
            OpsException item = require(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            String type = item.getExceptionType() == null ? ""
                    : item.getExceptionType().trim().toUpperCase(java.util.Locale.ROOT);
            if (!BATCHABLE_EXCEPTION_TYPES.contains(type)) {
                return new BatchItemResult(exceptionId, false,
                        "涉钱或需单条核对的异常不进批量，请单条处理");
            }
            if (archive) {
                self.archive(operatorId, exceptionId);
            } else {
                self.claim(operatorId, exceptionId);
            }
            return new BatchItemResult(exceptionId, true, archive ? "已归档" : "已领取");
        } catch (ResponseStatusException e) {
            return new BatchItemResult(exceptionId, false,
                    e.getReason() == null ? "处理失败" : e.getReason());
        } catch (RuntimeException e) {
            // 逐条独立事务：单条运行时失败不得中断整批——此前异常上抛，前几条已提交
            // 却整批报失败，运营重试会重复处理且看不到逐条结果。
            log.warn("批量{}异常失败 exceptionId={} reason={}", archive ? "归档" : "领取",
                    exceptionId, e.toString());
            return new BatchItemResult(exceptionId, false, "处理失败，请单条重试");
        }
    }

    /** 批量领取（B4）：逐条独立事务（self.claim）；本人已领取幂等成功，已解决/已关闭逐条拒绝。 */
    public List<BatchItemResult> batchClaim(Long operatorId, List<String> exceptionIds) {
        requireExceptionHandle(operatorId);
        return normalizeBatchIds(exceptionIds).stream()
                .map(id -> batchOne(operatorId, id, false)).toList();
    }

    /** 批量归档（B4）：仅已解决可归档（单条 archive 内校验），重复归档幂等。 */
    public List<BatchItemResult> batchArchive(Long operatorId, List<String> exceptionIds) {
        requireExceptionHandle(operatorId);
        return normalizeBatchIds(exceptionIds).stream()
                .map(id -> batchOne(operatorId, id, true)).toList();
    }

    @Transactional
    public OpsExceptionDto resolve(Long operatorId, String exceptionId, String resolution) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            // 此前无状态守卫：重复解决会覆盖原处理结果/处理人/解决时间，CLOSED/未知状态
            // 也被直接洗成 RESOLVED。已解决幂等回现有结果（不覆盖、不重复审计），其余拒绝。
            if (STATUS_RESOLVED.equals(item.getStatus())) return toDto(item);
            if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该异常已关闭或状态未知，不可解决（当前 " + item.getStatus() + "）");
            }
            item.setAssigneeUserId(operatorId); item.setStatus(STATUS_RESOLVED); item.setResolution(trim(resolution));
            item.setResolvedAt(Instant.now()); repository.save(item);
            syncFaultReports(item, true, trim(resolution), operatorId);
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_RESOLVE", OPS_EXCEPTION, exceptionId, trim(resolution));
            return toDto(item);
        });
    }

    @Transactional
    public OpsExceptionDto archive(Long operatorId, String exceptionId) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            if (!STATUS_RESOLVED.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅已解决的异常可归档");
            }
            if (Boolean.TRUE.equals(item.getArchived())) {
                return toDto(item);
            }
            item.setArchived(true);
            item.setArchivedAt(Instant.now());
            repository.save(item);
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_ARCHIVE", OPS_EXCEPTION, exceptionId,
                    "异常已归档：" + item.getExceptionId());
            return toDto(item);
        });
    }

    @Transactional
    public OpsExceptionDto unarchive(Long operatorId, String exceptionId) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            if (!Boolean.TRUE.equals(item.getArchived())) {
                return toDto(item);
            }
            item.setArchived(false);
            item.setArchivedAt(null);
            repository.save(item);
            // M01：updateById 忽略 null 列，archived_at 清列须 wrapper 显式 set(null)
            repository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<OpsException>lambdaUpdate()
                    .eq(OpsException::getExceptionId, item.getExceptionId())
                    .set(OpsException::getArchivedAt, null));
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_UNARCHIVE", OPS_EXCEPTION, exceptionId,
                    "异常取消归档：" + item.getExceptionId());
            return toDto(item);
        });
    }

    /**
     * 设备故障异常：创建维修工单并结案，避免逾期报修只关异常不落工单。
     */
    @Transactional
    public OpsExceptionDto resolveWithRepair(Long operatorId, String exceptionId, String resolution) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            if (STATUS_RESOLVED.equals(item.getStatus())) {
                return toDto(item);
            }
            if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该异常已关闭或状态未知，不可建维修工单结案（当前 " + item.getStatus() + "）");
            }
            if (!"DEVICE_FAULT".equalsIgnoreCase(item.getExceptionType())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "仅设备故障异常可一键建维修工单");
            }
            if (item.getDeviceId() == null || item.getDeviceId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "异常未关联设备，无法建维修工单");
            }
            String title = item.getTitle() == null || item.getTitle().isBlank()
                    ? "消费者设备报修" : item.getTitle().trim();
            String remark = (item.getDetail() == null ? "" : item.getDetail().trim() + "; ")
                    + "来自异常 " + exceptionId;
            // MA-110：列宽链 detail(1000)→remark(512)→event.remark(255)，末端最窄；
            // 256~512 字关单时 event 落库必炸，统一截到 255（detail 全文仍在 ops_exception.detail）
            if (remark.length() > 255) {
                remark = remark.substring(0, 255);
            }
            var ticket = support.repairTicketService().create(
                    operatorId,
                    item.getDeviceId(),
                    title,
                    "OTHER",
                    String.valueOf(operatorId),
                    "HIGH",
                    remark);
            String text = trim(resolution) + "; repairTicketId=" + ticket.ticketId();
            item.setAssigneeUserId(operatorId);
            item.setStatus(STATUS_RESOLVED);
            item.setResolution(text);
            item.setResolvedAt(Instant.now());
            repository.save(item);
            // 报修人看到的结果说明不带 repairTicketId 内部编号，只给运营填写的结案说明
            syncFaultReports(item, true,
                    trim(resolution) == null || trim(resolution).isBlank()
                            ? "已安排维修人员跟进处理" : trim(resolution), operatorId);
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_RESOLVE_WITH_REPAIR", OPS_EXCEPTION, exceptionId, text);
            return toDto(item);
        });
    }

    /**
     * Closes all open/processing ops exceptions for a session when a dispute is resolved in admin.
     * Idempotent when no matching exceptions exist.
     */
    @Transactional
    public void resolveOpenForSession(Long operatorId, String sessionId, String resolution) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        runWithSessionLock(sessionId, () -> {
            String text = trim(resolution);
            for (OpsException item : repository.findBySessionIdAndStatusIn(sessionId, OPEN)) {
                OpsException locked = requireForUpdate(item.getExceptionId());
                locked.setAssigneeUserId(operatorId);
                locked.setStatus(STATUS_RESOLVED);
                locked.setResolution(text);
                locked.setResolvedAt(Instant.now());
                repository.save(locked);
                // 高危5：争议同步结案同样回流消费者报修（此前漏调，报修行永久挂待处理）；
                // resolution 是争议内部结论，不外泄给报修人，用默认消费者文案。
                syncFaultReports(locked, true, null, operatorId);
                support.auditService().appendLog(operatorId, "OPS_EXCEPTION_SYNC_FROM_DISPUTE", OPS_EXCEPTION,
                        locked.getExceptionId(), text);
            }
            return null;
        });
    }

    @Transactional
    public void resolveSystem(String type, String businessKey, String resolution) {
        String dedup = type + ":" + businessKey;
        runWithDedupLock(dedup, () -> {
            repository.findFirstByDedupKeyAndStatusIn(dedup, OPEN).ifPresent(item -> {
                OpsException locked = requireForUpdate(item.getExceptionId());
                locked.setStatus(STATUS_RESOLVED);
                locked.setResolution(trim(resolution));
                locked.setResolvedAt(Instant.now());
                repository.save(locked);
                // 高危5：系统自动结案回流消费者报修（此前漏调）；resolution 为系统
                // 内部说明不外泄，operator 传 null 不落无意义的 0 号审计。
                syncFaultReports(locked, true, null, null);
                support.auditService().appendLog(0L, "OPS_EXCEPTION_AUTO_RESOLVE", OPS_EXCEPTION,
                        locked.getExceptionId(), trim(resolution));
            });
            return null;
        });
    }

    /**
     * 关闭「离线超时自动停售」类 DEVICE_FAULT；不误关其它设备故障。
     * 用于心跳恢复且未锁机、或营业解锁后，避免商户待办滞后（BUG-009）。
     */
    @Transactional
    public void resolveOfflineAutoLockFault(String deviceId, String resolution) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        String dedup = "DEVICE_FAULT:" + deviceId;
        runWithDedupLock(dedup, () -> {
            repository.findFirstByDedupKeyAndStatusIn(dedup, OPEN).ifPresent(item -> {
                if (!isOfflineAutoLockTitle(item.getTitle())) {
                    return;
                }
                OpsException locked = requireForUpdate(item.getExceptionId());
                if (!isOfflineAutoLockTitle(locked.getTitle())
                        || STATUS_RESOLVED.equals(locked.getStatus())) {
                    return;
                }
                locked.setStatus(STATUS_RESOLVED);
                locked.setResolution(trim(resolution));
                locked.setResolvedAt(Instant.now());
                repository.save(locked);
                // 高危5：离线自动销卡回流消费者报修（此前漏调，柜机恢复后报修仍挂待处理）。
                syncFaultReports(locked, true, null, null);
                support.auditService().appendLog(0L, "OPS_EXCEPTION_AUTO_RESOLVE", OPS_EXCEPTION,
                        locked.getExceptionId(), trim(resolution));
            });
            return null;
        });
    }

    static boolean isOfflineAutoLockTitle(String title) {
        return title != null && title.trim().startsWith(OFFLINE_AUTO_LOCK_TITLE);
    }

    @Transactional
    public OpsExceptionDto resolveForMerchant(Long merchantUserId, String exceptionId,
                                               Set<String> allowedDeviceIds, String resolution) {
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireOpenForUpdate(exceptionId);
            if (item.getDeviceId() == null || allowedDeviceIds == null
                    || !allowedDeviceIds.contains(item.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.ACCESS_DENIED);
            }
            if (!Set.of("INVENTORY_MISMATCH", "LOW_STOCK", "REPLENISHMENT_REQUIRED")
                    .contains(item.getExceptionType())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "商家只能处理所属设备的库存类异常");
            }
            item.setAssigneeUserId(merchantUserId);
            item.setStatus(STATUS_RESOLVED);
            item.setResolution(trim(resolution));
            item.setResolvedAt(Instant.now());
            repository.save(item);
            // 结案回流统一收口（商户仅库存类可结案，非 DEVICE_FAULT 时为 no-op）。
            syncFaultReports(item, true, null, merchantUserId);
            support.auditService().appendLog(merchantUserId, "MERCHANT_OPS_EXCEPTION_RESOLVE", OPS_EXCEPTION,
                    exceptionId, trim(resolution));
            return toDto(item);
        });
    }

    @Transactional
    public OpsExceptionDto transfer(Long operatorId, String exceptionId, Long assigneeUserId, String reason) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireOpenForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            item.setAssigneeUserId(assigneeUserId);
            item.setStatus(PROCESSING);
            repository.save(item);
            syncFaultReports(item, false, null, operatorId);
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_TRANSFER", OPS_EXCEPTION, exceptionId,
                    "接收人：用户 " + assigneeUserId + "；原因：" + trim(reason));
            return toDto(item);
        });
    }

    @Transactional
    public OpsExceptionDto addNote(Long operatorId, String exceptionId, String note) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException open = requireOpenForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, open.getDeviceId());
            support.auditService().appendLog(operatorId, "OPS_EXCEPTION_NOTE", OPS_EXCEPTION, exceptionId, trim(note));
            return toDto(require(exceptionId));
        });
    }

    @Transactional
    public OpsExceptionDto recordAction(Long operatorId, String exceptionId, String action,
                                        String idempotencyKey, String detail) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireOpenForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            item.setAssigneeUserId(operatorId);
            item.setStatus(PROCESSING);
            repository.save(item);
            syncFaultReports(item, false, null, operatorId);
            support.auditService().appendLog(operatorId, action, OPS_EXCEPTION, exceptionId,
                    IDEMPOTENCY_ATTEMPT_MARKER + idempotencyKey + "；" + trim(detail));
            return toDto(item);
        });
    }

    @Transactional
    public OpsExceptionDto resolveByAction(Long operatorId, String exceptionId, String action,
                                           String idempotencyKey, String result) {
        requireExceptionHandle(operatorId);
        return runWithExceptionLock(exceptionId, () -> {
            OpsException item = requireForUpdate(exceptionId);
            requireScopedDeviceAccess(operatorId, item.getDeviceId());
            if (STATUS_RESOLVED.equals(item.getStatus())) return toDto(item);
            if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该异常已关闭或状态未知，不可结案（当前 " + item.getStatus() + "）");
            }
            item.setAssigneeUserId(operatorId);
            item.setStatus(STATUS_RESOLVED);
            item.setResolution(trim(result));
            item.setResolvedAt(Instant.now());
            repository.save(item);
            syncFaultReports(item, true, trim(result), operatorId);
            support.auditService().appendLog(operatorId, action, OPS_EXCEPTION, exceptionId,
                    IDEMPOTENCY_MARKER + idempotencyKey + "；结果：" + trim(result));
            return toDto(item);
        });
    }

    public OpsExceptionDto manualResolve(Long operatorId, String exceptionId, String resolutionType,
                                         List<ResolveDisputeRequest.ManualLineItem> lines,
                                         String idempotencyKey, String reason,
                                         Boolean videoReviewed, Boolean noVideoAck) {
        requireExceptionHandle(operatorId);
        permissionService.requirePermission(operatorId, "ops:dispute:resolve");
        return runWithExceptionLock(exceptionId, () -> {
            ManualResolvePlan plan = self.prepareManualResolve(operatorId, exceptionId, resolutionType,
                    lines, idempotencyKey, reason);
            if (plan.replay()) {
                return self.getManualResolveReplay(plan.exceptionId());
            }
            ShoppingSession session = support.sessionRepository().findById(plan.sessionId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
            // 与争议审单同一录像核验闸：异常中心人工处置也不得绕过。
            // 2026-12-23：将邑柜机 video_uri 为空，但录像台账有可播分片也算“有录像”。
            boolean hasVideo = DisputeService.hasSessionVideo(session.getVideoUri())
                    || support.jiangyiOrderVideoService().hasPlayableVideo(session.getSessionId());
            DisputeService.validateVideoReviewGate(hasVideo, videoReviewed, noVideoAck);
            String result = applyManualResolution(session, plan.resolutionType(), plan.lines(), plan.reason());
            return self.finalizeManualResolve(plan, result);
        });
    }

    @Transactional(readOnly = true)
    public OpsExceptionDto getManualResolveReplay(String exceptionId) {
        return toDto(require(exceptionId));
    }

    @Transactional
    public ManualResolvePlan prepareManualResolve(Long operatorId, String exceptionId, String resolutionType,
                                                  List<ResolveDisputeRequest.ManualLineItem> lines,
                                                  String idempotencyKey, String reason) {
        OpsException item = requireForUpdate(exceptionId);
        requireScopedDeviceAccess(operatorId, item.getDeviceId());
        if (!Set.of("BALANCE_INSUFFICIENT", "RECOGNITION_UNAVAILABLE", "RECOGNITION_FAILED",
                "SETTLEMENT_FAILED").contains(item.getExceptionType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该异常类型不支持人工商品或资金处置");
        }
        String marker = IDEMPOTENCY_MARKER + idempotencyKey;
        boolean replay = support.auditRepository().findByTargetTypeAndTargetIdOrderByCreatedAtAsc(
                        OPS_EXCEPTION, exceptionId).stream()
                .anyMatch(log -> log.getDetail() != null && log.getDetail().contains(marker));
        if (replay || STATUS_RESOLVED.equals(item.getStatus())) {
            return new ManualResolvePlan(operatorId, exceptionId, item.getSessionId(), item.getDeviceId(),
                    resolutionType, lines, marker, reason, true);
        }
        // 动钱入口状态守卫：CLOSED/未知状态不得进入人工落账（此前只认类型与会话）。
        if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该异常已关闭或状态未知，不可人工处置（当前 " + item.getStatus() + "）");
        }
        if (item.getSessionId() == null || item.getSessionId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该异常未关联购物会话");
        }
        String type = resolutionType == null ? "" : resolutionType.trim().toUpperCase();
        return new ManualResolvePlan(operatorId, exceptionId, item.getSessionId(), item.getDeviceId(),
                type, lines, marker, reason, false);
    }

    private String applyManualResolution(ShoppingSession session, String resolutionType,
                                         List<ResolveDisputeRequest.ManualLineItem> lines, String reason) {
        String type = resolutionType == null ? "" : resolutionType.trim().toUpperCase();
        // V605：本入口无责任方输入，默认 MERCHANT 并清上一轮戳记，防串轮。
        support.disputeService().stampMerchantResponsibilityForSession(session.getSessionId());
        if ("WAIVE".equals(type)) {
            int refunded = support.settlementService().waiveAndRefund(session);
            return "人工免单，退回余额 " + refunded + " 分；原因=" + reason;
        }
        if ("CONFIRM".equals(type) || "ADJUST".equals(type)) {
            var recognized = (lines == null ? List.<ResolveDisputeRequest.ManualLineItem>of() : lines).stream()
                    .filter(line -> line.quantity() > 0)
                    .map(line -> new RecognizedItem(line.skuId(), line.quantity(), 1.0f))
                    .toList();
            var settled = support.settlementService().confirmDisputedItems(session, recognized);
            session.setOrderId(settled.order().orderId());
            return "人工确认商品，原金额=" + settled.originalAmountCents()
                    + " 分，最终金额=" + settled.finalAmountCents()
                    + " 分，差额=" + settled.adjustmentCents() + " 分；原因=" + reason;
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "resolutionType 仅支持 CONFIRM、ADJUST、WAIVE");
    }

    record ManualResolvePlan(
            Long operatorId, String exceptionId, String sessionId, String deviceId,
            String resolutionType, List<ResolveDisputeRequest.ManualLineItem> lines,
            String marker, String reason, boolean replay) {}

    @Transactional
    public OpsExceptionDto finalizeManualResolve(ManualResolvePlan plan, String result) {
        OpsException item = requireForUpdate(plan.exceptionId());
        requireScopedDeviceAccess(plan.operatorId(), item.getDeviceId());
        ShoppingSession session = support.sessionRepository().findById(plan.sessionId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.SESSION_NOT_FOUND));
        session.setFailReason(null);
        support.sessionService().transition(session, SessionState.COMPLETED);
        // R2-D3：updateById 跳 null ⇒ 必须显式清列，否则人工结案后的会话仍挂着旧的失败原因。
        support.sessionService().clearFailReason(session.getSessionId());
        support.disputeService().closeOpenTicketForSession(
                plan.operatorId(), session.getSessionId(), plan.resolutionType(), plan.lines());
        if ((item.getOrderId() == null || item.getOrderId().isBlank())
                && session.getOrderId() != null && !session.getOrderId().isBlank()) {
            item.setOrderId(session.getOrderId());
        }
        item.setAssigneeUserId(plan.operatorId());
        item.setStatus(STATUS_RESOLVED);
        item.setResolution(trim(result));
        item.setResolvedAt(Instant.now());
        repository.save(item);
        // 结案回流统一收口（当前人工结案类型非 DEVICE_FAULT 时为 no-op，防将来扩类型漏调）。
        syncFaultReports(item, true, null, plan.operatorId());
        support.auditService().appendLog(plan.operatorId(), "OPS_EXCEPTION_MANUAL_RESOLVE", OPS_EXCEPTION, plan.exceptionId(),
                plan.marker() + "; " + result);
        return toDto(item);
    }

    private OpsException require(String id) { return repository.findById(id).orElseThrow(() ->
            new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST)); }
    private OpsException requireForUpdate(String id) {
        return repository.findByIdForUpdate(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.INVALID_REQUEST));
    }
    private OpsException requireOpenForUpdate(String id) {
        OpsException item = requireForUpdate(id);
        // 只认 OPEN/PROCESSING：此前只拒 RESOLVED，CLOSED/未知状态仍可转派/备注/重试/取消会话。
        if (!"OPEN".equals(item.getStatus()) && !PROCESSING.equals(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    STATUS_RESOLVED.equals(item.getStatus())
                            ? "异常已解决，不能继续操作"
                            : "异常已关闭或状态未知，不能继续操作（当前 " + item.getStatus() + "）");
        }
        return item;
    }

    static String exceptionLockKey(String exceptionId) {
        return "ops:exception:" + exceptionId;
    }

    static String exceptionDedupLockKey(String dedupKey) {
        return "ops:exception:dedup:" + dedupKey;
    }

    static String exceptionSessionLockKey(String sessionId) {
        return "ops:exception:session:" + sessionId;
    }

    private <T> T runWithExceptionLock(String exceptionId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(exceptionLockKey(exceptionId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "异常处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(exceptionLockKey(exceptionId));
        }
    }

    private <T> T runWithDedupLock(String dedupKey, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(exceptionDedupLockKey(dedupKey), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "异常上报处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(exceptionDedupLockKey(dedupKey));
        }
    }

    private <T> T runWithSessionLock(String sessionId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(exceptionSessionLockKey(sessionId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会话异常同步处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(exceptionSessionLockKey(sessionId));
        }
    }
    private OpsExceptionDto toDto(OpsException i) {
        return toDto(i, true, null, null);
    }

    /**
     * 列表路径一次批量取会话（orderId/userId 回填仍需会话，但不该逐行查库），
     * 且不签发录像地址——点播时前端再取详情现签，与争议列表同口径。
     */
    private List<OpsExceptionDto> toListDtos(List<OpsException> rows) {
        Map<String, ShoppingSession> sessionCache = prefetchSessions(rows);
        java.util.Set<String> jiangyiVideoSessions = prefetchJiangyiVideoSessions(sessionCache.keySet());
        return rows.stream().map(row -> toDto(row, false, sessionCache, jiangyiVideoSessions)).toList();
    }

    /** 2026-12-23：批量预取将邑视频台账（有可播分片的订单号集合），避免列表逐行查库。 */
    private java.util.Set<String> prefetchJiangyiVideoSessions(java.util.Collection<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> found = support.jiangyiOrderVideoService().orderNosWithPlayableVideo(sessionIds);
        return found == null ? java.util.Set.of() : found;
    }

    private Map<String, ShoppingSession> prefetchSessions(List<OpsException> rows) {
        Set<String> sessionIds = new LinkedHashSet<>();
        for (OpsException row : rows) {
            String sessionId = row.getSessionId();
            if (sessionId != null && !sessionId.isBlank()) {
                sessionIds.add(sessionId);
            }
        }
        if (sessionIds.isEmpty()) {
            return new java.util.HashMap<>();
        }
        Map<String, ShoppingSession> cache = new HashMap<>();
        for (ShoppingSession session : support.sessionRepository().findAllById(sessionIds)) {
            cache.put(session.getSessionId(), session);
        }
        return cache;
    }

    /**
     * @param includeVideoPreview 录像地址是否现场签发。签发=MinIO statObject 真实网络调用 +
     *        将邑台账查询，列表逐行签发即 N+1（2026-10-11 收尾D）；详情/单行操作才签发。
     * @param sessionCache 列表路径用 selectBatchIds 预取的会话；null=按行查库。
     */
    private OpsExceptionDto toDto(OpsException i, boolean includeVideoPreview,
                                  Map<String, ShoppingSession> sessionCache,
                                  java.util.Set<String> jiangyiVideoSessions) {
        Instant sla = i.getSlaDueAt();
        boolean open = "OPEN".equals(i.getStatus()) || PROCESSING.equals(i.getStatus());
        boolean overdue = open && sla != null && Instant.now().isAfter(sla);
        String orderId = i.getOrderId();
        Long userId = i.getUserId();
        String videoPreviewUrl = null;
        java.util.List<String> previewUrls = java.util.List.of();
        Boolean videoReviewRequired = null;
        // 审单落账后会话已有 orderId/userId，但历史异常行可能未回写；列表展示时从会话补齐。
        // 录像：旧边缘 MinIO 预签名优先，将邑柜机台账兜底（将邑柜机不写
        // shopping_session.video_uri，CB-030）—— 与争议工作台 DisputeService.toDto 同口径，
        // 授权沿用本工作台既有的会话录像口径（ops:session:*），不改用 ops:device:video 独立授权。
        String sessionId = i.getSessionId();
        if (sessionId != null && !sessionId.isBlank()) {
            ShoppingSession session = sessionCache != null
                    ? sessionCache.get(sessionId)
                    : support.sessionRepository().findById(sessionId).orElse(null);
            if (orderId == null || orderId.isBlank()) {
                String fromSession = session == null ? null : session.getOrderId();
                orderId = fromSession == null || fromSession.isBlank() ? null : fromSession;
            }
            if (userId == null) {
                userId = session == null ? null : session.getUserId();
            }
            if (session != null) {
                videoReviewRequired = DisputeService.hasSessionVideo(session.getVideoUri())
                        || (jiangyiVideoSessions != null
                        ? jiangyiVideoSessions.contains(sessionId)
                        : support.jiangyiOrderVideoService().hasPlayableVideo(sessionId));
            }
            if (includeVideoPreview) {
                String videoUri = session == null ? null : session.getVideoUri();
                var minio = support.minioVideoService().presignPlaybackUrl(videoUri);
                previewUrls = minio.isPresent()
                        ? java.util.List.of(minio.get())
                        : jiangyiVideoFallbackUrls(sessionId);
            }
        }
        videoPreviewUrl = previewUrls.isEmpty() ? null : previewUrls.get(0);
        return new OpsExceptionDto(i.getExceptionId(), i.getExceptionType(),
            i.getSeverity(), i.getStatus(), i.getDeviceId(), i.getSessionId(), orderId, userId,
            i.getTitle(), i.getDetail(), i.getAssigneeUserId(), i.getResolution(), i.getCreatedAt(), i.getUpdatedAt(),
            i.getResolvedAt(), sla, overdue, Boolean.TRUE.equals(i.getArchived()), i.getArchivedAt(),
            videoPreviewUrl, previewUrls, videoReviewRequired);
    }

    /**
     * 会话录像回退：按 sessionId（= 将邑上报 orderNo，免映射，CB-029）查柜机台账，取首个可播分片地址。
     * 与 {@code DisputeService#jiangyiVideoFallbackUrl} 同形（暂未抽公共组件，避免改动既有构造契约）。
     */
    private java.util.List<String> jiangyiVideoFallbackUrls(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return java.util.List.of();
        }
        java.util.List<String> urls = new java.util.ArrayList<>();
        try {
            for (JiangyiOrderVideoService.PlayUrlView view : support.jiangyiOrderVideoService().playByOrderNo(sessionId)) {
                for (JiangyiOrderVideoService.PlayUrlItem item : view.items()) {
                    if (item.playable() && item.url() != null && !item.url().isBlank()) {
                        urls.add(item.url());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("异常复核录像回退将邑台账失败 sessionId={} reason={}", sessionId, e.toString());
        }
        return urls;
    }
    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank() && !"null".equals(v)) {
                return v;
            }
        }
        return "GLOBAL";
    }

    private static String trim(String v) {
        if (v == null) {
            return null;
        }
        v = v.trim();
        return v.length() > 1000 ? v.substring(0, 1000) : v;
    }

    private void requireExceptionRead(Long operatorId) {
        permissionService.requireAnyPermission(operatorId, "ops:exception:list", "ops:exception:handle");
    }

    private void requireExceptionHandle(Long operatorId) {
        permissionService.requirePermission(operatorId, "ops:exception:handle");
    }

    /** 有设备 ID 时按商户/货柜范围校验；无设备的异常仅全局运营可看。 */
    private void requireScopedDeviceAccess(Long operatorId, String deviceId) {
        if (deviceId != null && !deviceId.isBlank()) {
            merchantScopeService.requireDeviceAccess(operatorId, deviceId);
            return;
        }
        if (!merchantScopeService.isGlobalScope(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, ApiMessages.PERMISSION_DENIED);
        }
    }
}
