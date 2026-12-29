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
                () -> doCreate(operatorId, trimmedDeviceId, title, faultType, assignee, priority, remark));
    }

    private RepairTicketDto doCreate(Long operatorId, String deviceId, String title, String faultType,
                                     String assignee, String priority, String remark) {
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
        RepairTicket ticket = new RepairTicket();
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
        ticketMapper.insert(ticket);
        appendEvent(ticket.getTicketId(), null, "OPEN", "CREATE", operatorId, remark);
        return toDto(ticket);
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
                unlockResult, deviceUnlocked);
    }

    private RepairTicketEventDto toEventDto(RepairTicketEvent e) {
        return new RepairTicketEventDto(
                e.getEventId(), e.getTicketId(), e.getFromStatus(), e.getToStatus(),
                e.getAction(), e.getOperatorId(), e.getRemark(), e.getCreatedAt());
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
