package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RepairTicketDetailDto;
import com.aicabinet.common.dto.RepairTicketDto;
import com.aicabinet.common.dto.RepairTicketEventDto;
import com.aicabinet.trade.domain.RepairTicket;
import com.aicabinet.trade.domain.RepairTicketEvent;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.RepairTicketEventMapper;
import com.aicabinet.trade.mapper.RepairTicketMapper;
import com.aicabinet.trade.support.IdempotencyKeys;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class RepairTicketService {
    private static final Logger log = LoggerFactory.getLogger(RepairTicketService.class);

    private static final String PERM_OPS_DEVICE_LIST = "ops:device:list";
    private static final String PERM_OPS_REPAIR_EDIT = "ops:repair:edit";
    private static final String PERM_OPS_REPAIR_LIST = "ops:repair:list";
    private static final String PERM_MERCHANT_REPAIR_VIEW = "merchant:repair:view";
    private static final String PERM_MERCHANT_REPAIR_REQUEST = "merchant:repair:request";
    /** 工单来源词表（repair_ticket.source，V665；字典 repair_ticket_source）。 */
    public static final String SOURCE_OPS = "OPS";
    public static final String SOURCE_MERCHANT = "MERCHANT";
    /** 商户申请故障类型白名单（与字典 repair_fault_type 同值域；平台创建不收紧存量口径）。 */
    private static final Set<String> MERCHANT_FAULT_TYPES = Set.of(
            "DOOR", "COOLING", "NETWORK", "PAYMENT", "VISION", "POWER", "OTHER");
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_NORMAL = "NORMAL";

    /** 完成并解锁的结果词表（进 RepairTicketDto.unlockResult，前端按此提示）。 */
    public static final String UNLOCK_UNLOCKED = "UNLOCKED";
    public static final String UNLOCK_ALREADY_UNLOCKED = "ALREADY_UNLOCKED";
    public static final String UNLOCK_SKIPPED_OTHER_OPEN = "SKIPPED_OTHER_OPEN_TICKETS";
    public static final String UNLOCK_SKIPPED_DEVICE_NOT_FOUND = "SKIPPED_DEVICE_NOT_FOUND";
    public static final String UNLOCK_NOT_REQUESTED = "NOT_REQUESTED";


    private static final Set<String> STATUSES = Set.of("OPEN", STATUS_IN_PROGRESS, "DONE", STATUS_CANCELLED);
    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            "OPEN", Set.of(STATUS_IN_PROGRESS, STATUS_CANCELLED),
            STATUS_IN_PROGRESS, Set.of("DONE", STATUS_CANCELLED, "OPEN"),
            "DONE", Set.of(),
            STATUS_CANCELLED, Set.of()
    );

    private final RepairTicketMapper ticketMapper;
    private final RepairTicketEventMapper eventMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final DeviceSalesLockService salesLockService;
    private final OpsExceptionService opsExceptionService;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final RepairTicketService self;
    private final DisplaySnapshotHelper displaySnapshotHelper;

    /** 取消工单审计；可选注入（测试直接 new 本类时为空，工单事件表仍留痕）。 */
    private AdminAuditService auditService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditService(AdminAuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * 商户管理员判定（roleKey=merchant/merchant_admin，与 owner 转让同口径）；
     * 可选注入不改构造器签名（既有单测直构本类）。为空时管理员代取消一律不放行
     * （fail-closed，只剩创建人本人可取消），生产 Spring 必然注入。
     */
    private MerchantTeamAdminService merchantTeamAdminService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantTeamAdminService(MerchantTeamAdminService merchantTeamAdminService) {
        this.merchantTeamAdminService = merchantTeamAdminService;
    }

    private boolean isMerchantAdmin(Long operatorId) {
        return merchantTeamAdminService != null
                && merchantTeamAdminService.isMerchantAdmin(operatorId);
    }

    /** 商户取消资格：商户自报 OPEN 且（创建人本人或商户管理员代取消）。 */
    private boolean canCancelForMerchant(RepairTicket ticket, Long operatorId,
                                         boolean operatorIsMerchantAdmin) {
        return SOURCE_MERCHANT.equals(ticket.getSource())
                && "OPEN".equals(ticket.getStatus())
                && (operatorIsMerchantAdmin
                        || (operatorId != null && operatorId.equals(ticket.getCreatedBy())));
    }

    public RepairTicketService(RepairTicketMapper ticketMapper,
                               RepairTicketEventMapper eventMapper,
                               DeviceInfoMapper deviceInfoMapper,
                               PermissionService permissionService,
                               MerchantScopeService merchantScopeService,
                               DeviceSalesLockService salesLockService,
                               @Lazy OpsExceptionService opsExceptionService,
                               DistributedLockService distributedLockService,
                               @Lazy RepairTicketService self,
                               DisplaySnapshotHelper displaySnapshotHelper) {
        this.ticketMapper = ticketMapper;
        this.eventMapper = eventMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.salesLockService = salesLockService;
        this.opsExceptionService = opsExceptionService;
        this.distributedLockService = distributedLockService;
        this.self = self;
        this.displaySnapshotHelper = displaySnapshotHelper;
    }

    @Transactional(readOnly = true)
    public PageResult<RepairTicketDto> list(Long operatorId, String status, String deviceId,
                                            String priority, int page, int size) {
        return list(operatorId, status, deviceId, priority, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<RepairTicketDto> list(Long operatorId, String status, String deviceId,
                                            String priority, String faultType, int page, int size) {
        return list(operatorId, status, deviceId, priority, faultType, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<RepairTicketDto> list(Long operatorId, String status, String deviceId,
                                            String priority, String faultType, String keyword,
                                            int page, int size) {
        return list(operatorId, status, deviceId, priority, faultType, keyword, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<RepairTicketDto> list(Long operatorId, String status, String deviceId,
                                            String priority, String faultType, String keyword,
                                            String source, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_REPAIR_LIST, PERM_OPS_DEVICE_LIST);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        LambdaQueryWrapper<RepairTicket> q = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            q.eq(RepairTicket::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (deviceId != null && !deviceId.isBlank()) {
            String trimmed = deviceId.trim();
            merchantScopeService.requireDeviceAccess(operatorId, trimmed);
            q.eq(RepairTicket::getDeviceId, trimmed);
        } else if (allowedDevices != null) {
            if (allowedDevices.isEmpty()) {
                return new PageResult<>(List.of(), p, s, 0);
            }
            q.in(RepairTicket::getDeviceId, allowedDevices);
        }
        if (priority != null && !priority.isBlank()) {
            q.eq(RepairTicket::getPriority, priority.trim().toUpperCase(Locale.ROOT));
        }
        if (faultType != null && !faultType.isBlank() && !"ALL".equalsIgnoreCase(faultType)) {
            q.eq(RepairTicket::getFaultType, faultType.trim());
        }
        if (source != null && !source.isBlank() && !"ALL".equalsIgnoreCase(source)) {
            // 来源筛选（工作台下钻 source=MERCHANT&status=OPEN 与本口径一致）；
            // 非法值不放宽为全部，eq 无命中即空页。
            q.eq(RepairTicket::getSource, source.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            // LIKE 通配符转义：%/_ 按字面匹配；关键词组与上方状态/设备范围同为 AND，
            // 只在已收敛的数据范围内命中，不借关键词越权看范围外工单。
            String kw = keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            q.and(w -> w.like(RepairTicket::getTitle, kw)
                    .or().like(RepairTicket::getDeviceId, kw)
                    .or().like(RepairTicket::getDeviceName, kw)
                    .or().like(RepairTicket::getMerchantId, kw)
                    .or().like(RepairTicket::getMerchantName, kw)
                    .or().like(RepairTicket::getAssignee, kw)
                    .or().like(RepairTicket::getRemark, kw)
                    .or().apply("CAST(ticket_id AS TEXT) LIKE {0}", "%" + kw + "%"));
        }
        q.orderByDesc(RepairTicket::getCreatedAt);
        Page<RepairTicket> result = ticketMapper.selectPage(new Page<>(p + 1L, s), q);
        List<RepairTicketDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public List<RepairTicketDto> listByDevice(Long operatorId, String deviceId, int limit) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_REPAIR_LIST, PERM_OPS_DEVICE_LIST, "ops:device:edit");
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        int lim = Math.min(Math.max(limit, 1), 50);
        return ticketMapper.selectList(new LambdaQueryWrapper<RepairTicket>()
                        .eq(RepairTicket::getDeviceId, deviceId)
                        .orderByDesc(RepairTicket::getCreatedAt)
                        .last("LIMIT " + lim))
                .stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public RepairTicketDetailDto detail(Long operatorId, long ticketId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_REPAIR_LIST, PERM_OPS_DEVICE_LIST);
        RepairTicket ticket = requireTicket(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        List<RepairTicketEventDto> events = eventMapper.selectList(new LambdaQueryWrapper<RepairTicketEvent>()
                        .eq(RepairTicketEvent::getTicketId, ticketId)
                        .orderByDesc(RepairTicketEvent::getCreatedAt))
                .stream().map(this::toEventDto).toList();
        return new RepairTicketDetailDto(toDto(ticket), events);
    }

    @Transactional
    public RepairTicketDto create(Long operatorId, String deviceId, String title, String faultType,
                                  String assignee, String priority, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPAIR_EDIT);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备编号必填");
        }
        if (title == null || title.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题必填");
        }
        String trimmedDeviceId = deviceId.trim();
        merchantScopeService.requireDeviceAccess(operatorId, trimmedDeviceId);
        if (deviceInfoMapper.selectById(trimmedDeviceId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在");
        }
        return runWithRepairDeviceLock(trimmedDeviceId,
                () -> doCreate(operatorId, trimmedDeviceId, title, faultType, assignee, priority,
                        remark, SOURCE_OPS, false, null, null));
    }

    private RepairTicketDto doCreate(Long operatorId, String deviceId, String title, String faultType,
                                     String assignee, String priority, String remark,
                                     String source, boolean rejectDuplicate,
                                     String idempotencyKey, String payloadFingerprint) {
        Instant now = Instant.now();
        if (title.trim().length() > 128) {
            // MA-114：title VARCHAR(128)，超长 22001→500
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单标题最长 128 字");
        }
        if (remark != null && remark.length() > 512) {
            // MA-114：remark VARCHAR(512)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单备注最长 512 字");
        }
        requireFaultTypeAndAssigneeLength(faultType, assignee);
        if (idempotencyKey != null) {
            // V672 回放在未完结重复拒绝之前：原单仍 OPEN/IN_PROGRESS 时原样重试
            // 应回放原单而不是 409 假失败；已完结/已取消同样回放原单真相。
            var replay = ticketMapper.findByCreatedByAndIdempotencyKey(
                    operatorId, idempotencyKey);
            if (replay.isPresent()) {
                return replayMerchantRepair(replay.get(), operatorId, payloadFingerprint);
            }
        }
        if (rejectDuplicate) {
            // 商户防重复提交：已在 per-device 锁内判定，并发双提串行化后第二单在此命中。
            // 同柜机 + 同标题（trim 后）+ 同故障类型 + 未完结（OPEN/IN_PROGRESS，含平台建单）。
            RepairTicket duplicate = ticketMapper.selectOne(new LambdaQueryWrapper<RepairTicket>()
                    .eq(RepairTicket::getDeviceId, deviceId)
                    .eq(RepairTicket::getTitle, title.trim())
                    .eq(RepairTicket::getFaultType, trimToNull(faultType))
                    .in(RepairTicket::getStatus, List.of("OPEN", STATUS_IN_PROGRESS))
                    .orderByAsc(RepairTicket::getTicketId)
                    .last("LIMIT 1"));
            if (duplicate != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该柜机已有相同故障的未完结维修工单（工单号 " + duplicate.getTicketId()
                                + "），请勿重复提交");
            }
        }
        RepairTicket ticket = new RepairTicket();
        ticket.setSource(source);
        ticket.setDeviceId(deviceId);
        displaySnapshotHelper.applyRepairSnapshot(ticket);
        ticket.setTitle(title.trim());
        ticket.setFaultType(trimToNull(faultType));
        ticket.setStatus("OPEN");
        ticket.setAssignee(trimToNull(assignee));
        ticket.setPriority(normalizePriority(priority));
        ticket.setRemark(trimToNull(remark));
        ticket.setCreatedBy(operatorId);
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);
        ticket.setIdempotencyKey(idempotencyKey);
        ticket.setPayloadFingerprint(payloadFingerprint);
        if (idempotencyKey != null) {
            // 工单行即幂等凭证：跨柜同键并发由部分唯一索引兜底，ON CONFLICT
            // DO NOTHING 返回 0 后回查核对指纹（禁 DuplicateKey 同事务回查）。
            if (ticketMapper.insertIfAbsent(ticket) == 0) {
                RepairTicket concurrentExisting = ticketMapper
                        .findByCreatedByAndIdempotencyKey(operatorId, idempotencyKey)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                                "维修申请幂等键并发冲突，请重试"));
                return replayMerchantRepair(concurrentExisting, operatorId, payloadFingerprint);
            }
        } else {
            ticketMapper.insert(ticket);
        }
        appendEvent(ticket.getTicketId(), null, "OPEN", "CREATE", operatorId, remark);
        // 商户建单返回带 canCancel：创建人本人刚提交的 OPEN 单可取消。
        return SOURCE_MERCHANT.equals(source)
                ? toMerchantDto(ticket, operatorId, false) : toDto(ticket);
    }

    /** V672 回放核对：同键异载荷 409；同载荷回放原单（不重复写 CREATE 事件）。 */
    private RepairTicketDto replayMerchantRepair(RepairTicket existing, Long operatorId,
                                                 String payloadFingerprint) {
        if (payloadFingerprint == null
                || !payloadFingerprint.equals(existing.getPayloadFingerprint())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "idempotencyKey 已用于不同维修申请内容（工单号 " + existing.getTicketId()
                            + "），请更换后重新提交");
        }
        return toMerchantDto(existing, operatorId, false);
    }

    // ------------------------------------------------------------------
    // 商户端维修申请（V665）：权限码 merchant:repair:*，不复用 ops 校验；
    // 数据范围一律按商户 allowed device scope 收窄，空/全局 scope fail-closed。
    // ------------------------------------------------------------------

    @Transactional
    public RepairTicketDto createForMerchant(Long operatorId, String deviceId, String title,
                                             String faultType, String priority, String remark) {
        return createForMerchant(operatorId, deviceId, title, faultType, priority, remark, null);
    }

    /**
     * V672 带幂等键创建：同创建人同键同载荷回放原单（含已完结/已取消），
     * 同键异载荷 409，超长键 400；无键保持未完结重复拒绝旧行为。
     */
    @Transactional
    public RepairTicketDto createForMerchant(Long operatorId, String deviceId, String title,
                                             String faultType, String priority, String remark,
                                             String idempotencyKey) {
        String key = IdempotencyKeys.normalize(idempotencyKey);
        permissionService.requirePermission(operatorId, PERM_MERCHANT_REPAIR_REQUEST);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备编号必填");
        }
        String trimmedTitle = title == null ? "" : title.trim();
        if (trimmedTitle.length() < 2 || trimmedTitle.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "维修标题需为 2 到 100 字");
        }
        String normalizedFaultType = faultType == null ? ""
                : faultType.trim().toUpperCase(Locale.ROOT);
        if (!MERCHANT_FAULT_TYPES.contains(normalizedFaultType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "故障类型不合法，请重新选择");
        }
        if (remark != null && remark.trim().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注最长 500 字");
        }
        String trimmedDeviceId = deviceId.trim();
        merchantScopeService.requireDeviceAccess(operatorId, trimmedDeviceId);
        if (deviceInfoMapper.selectById(trimmedDeviceId) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在");
        }
        // priority 空/非法归一 NORMAL，与平台建单 normalizePriority 同口径（不拒绝）；
        // 指纹按归一后意图字段计算，重试时 priority 写 NORMAL/空不误判异载荷。
        String fingerprint = key == null ? null : IdempotencyKeys.fingerprint(
                trimmedDeviceId, trimmedTitle, normalizedFaultType,
                normalizePriority(priority), trimToNull(remark));
        return runWithRepairDeviceLock(trimmedDeviceId,
                () -> doCreate(operatorId, trimmedDeviceId, trimmedTitle, normalizedFaultType,
                        null, priority, remark, SOURCE_MERCHANT, true, key, fingerprint));
    }

    @Transactional(readOnly = true)
    public PageResult<RepairTicketDto> listForMerchant(Long operatorId, String status,
                                                       String merchantId, int page, int size) {
        permissionService.requirePermission(operatorId, PERM_MERCHANT_REPAIR_VIEW);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        if (merchantId != null && !merchantId.isBlank()) {
            // 传了 merchantId 必须在 allowedMerchantIds 内，越权直接拒绝（不静默改查全部）。
            merchantScopeService.requireMerchantAccess(operatorId, merchantId.trim());
        }
        Set<String> allowedDevices = merchantScopeService.allowedDeviceIds(operatorId);
        if (allowedDevices == null || allowedDevices.isEmpty()) {
            // null 在 ops 口径=全局不限；商户入口绝不返回全量，空 scope 同样 fail-closed 空页。
            return new PageResult<>(List.of(), p, s, 0);
        }
        LambdaQueryWrapper<RepairTicket> q = new LambdaQueryWrapper<>();
        q.in(RepairTicket::getDeviceId, allowedDevices);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            q.eq(RepairTicket::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (merchantId != null && !merchantId.isBlank()) {
            q.eq(RepairTicket::getMerchantId, merchantId.trim());
        }
        q.orderByDesc(RepairTicket::getCreatedAt);
        Page<RepairTicket> result = ticketMapper.selectPage(new Page<>(p + 1L, s), q);
        // 管理员判定整页只查一次（逐行查角色是 N+1）；canCancel 逐行按创建人比对。
        boolean viewerIsAdmin = isMerchantAdmin(operatorId);
        List<RepairTicketDto> items = result.getRecords().stream()
                .map(t -> toMerchantDto(t, operatorId, viewerIsAdmin)).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public RepairTicketDetailDto detailForMerchant(Long operatorId, long ticketId) {
        permissionService.requirePermission(operatorId, PERM_MERCHANT_REPAIR_VIEW);
        RepairTicket ticket = requireTicket(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        List<RepairTicketEventDto> events = eventMapper.selectList(new LambdaQueryWrapper<RepairTicketEvent>()
                        .eq(RepairTicketEvent::getTicketId, ticketId)
                        .orderByDesc(RepairTicketEvent::getCreatedAt))
                .stream().map(e -> toMerchantEventDto(e, operatorId)).toList();
        return new RepairTicketDetailDto(
                toMerchantDto(ticket, operatorId, isMerchantAdmin(operatorId)), events);
    }

    @Transactional
    public RepairTicketDto cancelForMerchant(Long operatorId, long ticketId, String reason) {
        permissionService.requirePermission(operatorId, PERM_MERCHANT_REPAIR_REQUEST);
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取消理由不能为空");
        }
        if (reason.trim().length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取消理由最长 500 字");
        }
        return runWithTicketLock(ticketId,
                () -> doCancelForMerchant(operatorId, ticketId, reason.trim()));
    }

    private RepairTicketDto doCancelForMerchant(Long operatorId, long ticketId, String reason) {
        RepairTicket ticket = requireTicketForUpdate(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        if (!SOURCE_MERCHANT.equals(ticket.getSource())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "平台创建的维修工单不能由商户取消，请联系运营处理");
        }
        // 取消限创建人：同 scope 队友此前可取消他人申请，现仅创建人本人可取消，
        // 商户管理员可代取消（事件+审计注明代取消人与创建人）。判定在幂等返回
        // 之前：已取消单被队友重复取消同样 403，不借幂等口径放行无权操作。
        boolean creator = operatorId != null && operatorId.equals(ticket.getCreatedBy());
        boolean adminProxy = !creator && isMerchantAdmin(operatorId);
        if (!creator && !adminProxy) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "仅创建人或商户管理员可取消该维修申请");
        }
        if (STATUS_CANCELLED.equals(ticket.getStatus())) {
            // 重复取消幂等返回（与平台 transition 取消口径一致）：超时重试/双击
            // 第二下不再 409 假失败，也不重复写事件。
            return toMerchantDto(ticket, operatorId, adminProxy);
        }
        if (!"OPEN".equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仅待处理的维修申请可取消，当前状态不可取消");
        }
        String from = ticket.getStatus();
        ticket.setStatus(STATUS_CANCELLED);
        ticket.setClosedAt(Instant.now());
        ticket.setUpdatedAt(Instant.now());
        ticketMapper.updateById(ticket);
        // 取消理由落事件（不覆盖工单 remark 的故障描述）；审计日志由商户 controller 追加。
        // 管理员代取消事件备注带「管理员代取消」前缀：创建人在商户详情可见该理由
        // （toMerchantEventDto 对此前缀放行），代取消人/创建人 id 只进审计不下发商户。
        appendEvent(ticketId, from, STATUS_CANCELLED, "CANCEL", operatorId,
                adminProxy ? "管理员代取消：" + reason : reason);
        if (adminProxy && auditService != null) {
            auditService.appendLog(operatorId, "MERCHANT_REPAIR_TICKET_CANCEL_BY_ADMIN",
                    "REPAIR_TICKET", String.valueOf(ticketId),
                    "deviceId=" + ticket.getDeviceId()
                            + ",creatorId=" + ticket.getCreatedBy()
                            + ",adminId=" + operatorId + ",reason=" + reason);
        }
        return toMerchantDto(ticket, operatorId, adminProxy);
    }

    @Transactional
    public RepairTicketDto update(Long operatorId, long ticketId, String title, String faultType,
                                  String assignee, String priority, String remark) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPAIR_EDIT);
        return runWithTicketLock(ticketId, () -> doUpdate(operatorId, ticketId, title, faultType, assignee, priority, remark));
    }

    private RepairTicketDto doUpdate(Long operatorId, long ticketId, String title, String faultType,
                                     String assignee, String priority, String remark) {
        RepairTicket ticket = requireTicketForUpdate(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        if ("DONE".equals(ticket.getStatus()) || STATUS_CANCELLED.equals(ticket.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已关闭工单不可编辑");
        }
        if (title != null && !title.isBlank()) {
            if (title.trim().length() > 128) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单标题最长 128 字");
            }
            ticket.setTitle(title.trim());
        }
        requireFaultTypeAndAssigneeLength(faultType, assignee);
        if (faultType != null) ticket.setFaultType(trimToNull(faultType));
        if (assignee != null) ticket.setAssignee(trimToNull(assignee));
        if (priority != null && !priority.isBlank()) ticket.setPriority(normalizePriority(priority));
        if (remark != null) {
            if (remark.length() > 512) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单备注最长 512 字");
            }
            ticket.setRemark(trimToNull(remark));
        }
        ticket.setUpdatedAt(Instant.now());
        ticketMapper.updateById(ticket);
        // R16-MA-175 家族：可空列清空后 updateById 跳 null ⇒ 旧值残留、假成功。
        // faultType/assignee/remark 一律显式 set 实体现值（含 null）：入参 null 表示
        // 未提供时实体仍是库中旧值，set 同值无副作用；入参空串清空则真正落 null。
        ticketMapper.update(null, Wrappers.<RepairTicket>lambdaUpdate()
                .eq(RepairTicket::getTicketId, ticketId)
                .set(RepairTicket::getFaultType, ticket.getFaultType())
                .set(RepairTicket::getAssignee, ticket.getAssignee())
                .set(RepairTicket::getRemark, ticket.getRemark()));
        appendEvent(ticketId, ticket.getStatus(), ticket.getStatus(), "UPDATE", operatorId, remark);
        return toDto(ticket);
    }

    /** 批量指派：只更新未关闭（OPEN / IN_PROGRESS）的工单。 */
    @Transactional
    public int batchAssign(Long operatorId, List<Long> ticketIds, String assignee) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPAIR_EDIT);
        requireFaultTypeAndAssigneeLength(null, assignee);
        String name = trimToNull(assignee);
        if (name == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请填写指派人");
        }
        if (ticketIds == null || ticketIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择工单");
        }
        // 重复 ID 此前重复指派/重复写事件且计数虚高；去重保序并限量（列表页最大 100）
        List<Long> distinctIds = ticketIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinctIds.isEmpty() || distinctIds.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "一次最多指派 100 张工单");
        }
        int count = 0;
        for (Long ticketId : distinctIds) {
            count += runWithTicketLock(ticketId, () -> doAssignOne(operatorId, ticketId, name) ? 1 : 0);
        }
        return count;
    }

    private boolean doAssignOne(Long operatorId, Long ticketId, String name) {
        RepairTicket ticket = requireTicketForUpdate(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        if ("DONE".equals(ticket.getStatus()) || STATUS_CANCELLED.equals(ticket.getStatus())) {
            return false;
        }
        ticket.setAssignee(name);
        ticket.setUpdatedAt(Instant.now());
        ticketMapper.updateById(ticket);
        appendEvent(ticketId, ticket.getStatus(), ticket.getStatus(), "ASSIGN", operatorId, "批量指派给 " + name);
        return true;
    }

    @Transactional
    public RepairTicketDto transition(Long operatorId, long ticketId, String toStatus, String remark) {
        return self.transition(operatorId, ticketId, toStatus, remark, false);
    }

    @Transactional
    public RepairTicketDto transition(Long operatorId, long ticketId, String toStatus, String remark,
                                      boolean unlockDevice) {
        permissionService.requirePermission(operatorId, PERM_OPS_REPAIR_EDIT);
        return runWithTicketLock(ticketId, () -> doTransition(operatorId, ticketId, toStatus, remark, unlockDevice));
    }

    private RepairTicketDto doTransition(Long operatorId, long ticketId, String toStatus, String remark,
                                       boolean unlockDevice) {
        RepairTicket ticket = requireTicketForUpdate(ticketId);
        merchantScopeService.requireDeviceAccess(operatorId, ticket.getDeviceId());
        // remark 落工单 VARCHAR(512) 与事件表：超长此前到 DB 才 22001→500，流转前先 400
        if (remark != null && remark.length() > 512) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工单备注最长 512 字");
        }
        String target = toStatus == null ? "" : toStatus.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(target)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "无效状态");
        }
        String from = ticket.getStatus();
        // 取消=作废：理由必填（进工单事件 + admin 审计）；已取消重复取消幂等返回。
        if (STATUS_CANCELLED.equals(target)) {
            if (remark == null || remark.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "取消理由不能为空");
            }
            if (STATUS_CANCELLED.equals(from)) {
                return toDto(ticket);
            }
        }
        // 同状态重复流转幂等（超时重试/双击）：不重复写事件；DONE 重试带解锁时补做解锁，
        // 否则首次完成未解锁后无任何入口再解锁。
        if (target.equals(from)) {
            if ("DONE".equals(target)) {
                return toDto(ticket, unlockDevice ? unlockAfterRepair(operatorId, ticket)
                        : UNLOCK_NOT_REQUESTED);
            }
            return toDto(ticket);
        }
        Set<String> allowed = TRANSITIONS.getOrDefault(from, Set.of());
        if (!allowed.contains(target)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "不允许从 " + from + " 转到 " + target);
        }
        ticket.setStatus(target);
        ticket.setUpdatedAt(Instant.now());
        if ("DONE".equals(target) || STATUS_CANCELLED.equals(target)) {
            ticket.setClosedAt(Instant.now());
        }
        if (remark != null && !remark.isBlank()) {
            ticket.setRemark(remark.trim());
        }
        ticketMapper.updateById(ticket);
        appendEvent(ticketId, from, target, "TRANSITION", operatorId, remark);
        if (STATUS_CANCELLED.equals(target) && auditService != null) {
            auditService.appendLog(operatorId, "REPAIR_TICKET_CANCEL", "REPAIR_TICKET",
                    String.valueOf(ticketId),
                    "deviceId=" + ticket.getDeviceId() + ",from=" + from + ",reason=" + remark.trim());
        }

        // 解锁结果必须回给前端：跳过解锁（他单未完/设备不存在）此前静默，
        // 前端无条件提示「已完成并解锁」= 假成功，柜机实际还锁着没人知道。
        String unlockResult = null;
        if ("DONE".equals(target)) {
            unlockResult = unlockDevice ? unlockAfterRepair(operatorId, ticket)
                    : UNLOCK_NOT_REQUESTED;
        }
        return toDto(ticket, unlockResult);
    }

    /** 返回解锁结果词表（见 UNLOCK_* 常量），供前端按实提示。 */
    private String unlockAfterRepair(Long operatorId, RepairTicket ticket) {
        var device = deviceInfoMapper.selectById(ticket.getDeviceId());
        if (device == null) {
            log.info("skip unlock after repair device={} ticket={} reason=device-not-found",
                    ticket.getDeviceId(), ticket.getTicketId());
            return UNLOCK_SKIPPED_DEVICE_NOT_FOUND;
        }
        if (hasOtherOpenTickets(ticket.getDeviceId(), ticket.getTicketId())) {
            log.info("skip unlock after repair device={} ticket={} reason=other-open-repair-ticket",
                    ticket.getDeviceId(), ticket.getTicketId());
            return UNLOCK_SKIPPED_OTHER_OPEN;
        }
        boolean wasLocked = device.salesLockedEnabled();
        if (wasLocked) {
            salesLockService.applySalesLock(operatorId, device, false,
                    "repair-done#" + ticket.getTicketId(), true);
        }
        opsExceptionService.resolveSystem("DEVICE_FAULT", ticket.getDeviceId(),
                "维修工单 " + ticket.getTicketId() + " 完成并解锁");
        // DEVICE_OFFLINE 只在设备确已恢复在线时销案：工单完成 ≠ 设备上线，
        // 仍离线就销案会把离线告警吞掉、巡检侧再也看不到这台柜机。
        if (com.aicabinet.common.constants.CabinetConstants.DEVICE_ONLINE
                .equalsIgnoreCase(device.getOnlineStatus())) {
            opsExceptionService.resolveSystem("DEVICE_OFFLINE", ticket.getDeviceId(),
                    "维修工单 " + ticket.getTicketId() + " 完成且设备已恢复在线");
        }
        return wasLocked ? UNLOCK_UNLOCKED : UNLOCK_ALREADY_UNLOCKED;
    }

    /** 同设备是否还存在本工单之外的未完结维修工单。 */
    private boolean hasOtherOpenTickets(String deviceId, long excludeTicketId) {
        Long count = ticketMapper.selectCount(Wrappers.<RepairTicket>lambdaQuery()
                .eq(RepairTicket::getDeviceId, deviceId)
                .ne(RepairTicket::getTicketId, excludeTicketId)
                .in(RepairTicket::getStatus, List.of("OPEN", STATUS_IN_PROGRESS)));
        return count != null && count > 0;
    }

    private RepairTicket requireTicket(long ticketId) {
        RepairTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "工单不存在");
        }
        return ticket;
    }

    private RepairTicket requireTicketForUpdate(long ticketId) {
        return ticketMapper.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "工单不存在"));
    }

    static String ticketLockKey(long ticketId) {
        return "repair:ticket:" + ticketId;
    }

    static String repairDeviceLockKey(String deviceId) {
        return "repair:device:" + deviceId;
    }

    private <T> T runWithRepairDeviceLock(String deviceId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(repairDeviceLockKey(deviceId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该设备维修工单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(repairDeviceLockKey(deviceId));
        }
    }

    private <T> T runWithTicketLock(long ticketId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(ticketLockKey(ticketId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "维修工单处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(ticketLockKey(ticketId));
        }
    }

    /** fault_type/assignee 均 VARCHAR(64)：超长到 DB 才 22001→500，写入前先 400。 */
    private static void requireFaultTypeAndAssigneeLength(String faultType, String assignee) {
        if (faultType != null && faultType.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "故障类型最长 64 字");
        }
        if (assignee != null && assignee.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "指派人最长 64 字");
        }
    }

    private void appendEvent(Long ticketId, String from, String to, String action, Long operatorId, String remark) {
        RepairTicketEvent event = new RepairTicketEvent();
        event.setTicketId(ticketId);
        event.setFromStatus(from);
        event.setToStatus(to);
        event.setAction(action);
        event.setOperatorId(operatorId);
        // 事件表 remark VARCHAR(255) 窄于工单表 512：事件只留摘要截断，
        // 全文在工单 remark（取消理由另有 admin 审计），防 256-512 字备注整单 500。
        String eventRemark = trimToNull(remark);
        if (eventRemark != null && eventRemark.length() > 255) {
            eventRemark = eventRemark.substring(0, 252) + "...";
        }
        event.setRemark(eventRemark);
        event.setCreatedAt(Instant.now());
        eventMapper.insert(event);
    }

    private RepairTicketDto toDto(RepairTicket t) {
        return toDto(t, null);
    }

    private RepairTicketDto toDto(RepairTicket t, String unlockResult) {
        Boolean deviceUnlocked = unlockResult == null ? null
                : UNLOCK_UNLOCKED.equals(unlockResult)
                        || UNLOCK_ALREADY_UNLOCKED.equals(unlockResult);
        return new RepairTicketDto(
                t.getTicketId(), t.getDeviceId(), t.getDeviceName(), t.getMerchantId(), t.getMerchantName(),
                t.getTitle(), t.getFaultType(), t.getStatus(),
                t.getAssignee(), t.getPriority(), t.getRemark(), t.getCreatedBy(),
                t.getCreatedAt(), t.getUpdatedAt(), t.getClosedAt(),
                t.getSource() == null || t.getSource().isBlank() ? SOURCE_OPS : t.getSource(),
                unlockResult, deviceUnlocked);
    }

    private RepairTicketEventDto toEventDto(RepairTicketEvent e) {
        return new RepairTicketEventDto(
                e.getEventId(), e.getTicketId(), e.getFromStatus(), e.getToStatus(),
                e.getAction(), e.getOperatorId(), e.getRemark(), e.getCreatedAt());
    }

    /**
     * 中危23 商户脱敏视图：此前商户列表/详情与运营共用 toDto/toEventDto，平台
     * 工单内部备注、指派、创建人及事件操作人/备注全量下发商户。口径：
     * remark 仅商户自建且仍 OPEN（运营未接手、备注仍是商户自填故障描述）时
     * 可见，平台工单/已接手工单一律隐藏（运营流转会覆盖 remark 为内部备注）；
     * assignee/createdBy 隐藏（内部人员信息）；事件只保留状态流转，operatorId
     * 隐藏，事件备注仅本人操作（自建/自取消理由）可见。
     */
    private RepairTicketDto toMerchantDto(RepairTicket t, Long viewerId,
                                          boolean viewerIsMerchantAdmin) {
        boolean ownOpenRemark = SOURCE_MERCHANT.equals(t.getSource())
                && "OPEN".equals(t.getStatus());
        return new RepairTicketDto(
                t.getTicketId(), t.getDeviceId(), t.getDeviceName(), t.getMerchantId(),
                t.getMerchantName(), t.getTitle(), t.getFaultType(), t.getStatus(),
                null, t.getPriority(), ownOpenRemark ? t.getRemark() : null, null,
                t.getCreatedAt(), t.getUpdatedAt(), t.getClosedAt(),
                t.getSource() == null || t.getSource().isBlank() ? SOURCE_OPS : t.getSource(),
                null, null, canCancelForMerchant(t, viewerId, viewerIsMerchantAdmin));
    }

    private RepairTicketEventDto toMerchantEventDto(RepairTicketEvent e, Long viewerId) {
        boolean ownEvent = viewerId != null && viewerId.equals(e.getOperatorId());
        // 管理员代取消理由对同 scope 商户可见（创建人须知道单被谁以何理由取消；
        // 备注只含「管理员代取消：理由」，不含代取消人 id，id 只在审计日志）。
        boolean adminProxyCancel = "CANCEL".equals(e.getAction())
                && e.getRemark() != null && e.getRemark().startsWith("管理员代取消");
        return new RepairTicketEventDto(
                e.getEventId(), e.getTicketId(), e.getFromStatus(), e.getToStatus(),
                e.getAction(), null,
                ownEvent || adminProxyCancel ? e.getRemark() : null, e.getCreatedAt());
    }

    private static String normalizePriority(String priority) {
        if (priority == null || priority.isBlank()) return STATUS_NORMAL;
        String p = priority.trim().toUpperCase(Locale.ROOT);
        return Set.of("LOW", STATUS_NORMAL, "HIGH", "URGENT").contains(p) ? p : STATUS_NORMAL;
    }

    private static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
