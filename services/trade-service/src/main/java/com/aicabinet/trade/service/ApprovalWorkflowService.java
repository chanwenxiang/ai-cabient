package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ApprovalDefinitionDto;
import com.aicabinet.common.dto.ApprovalHistoryItemDto;
import com.aicabinet.common.dto.ApprovalInboxDto;
import com.aicabinet.common.dto.ApprovalNodeDto;
import com.aicabinet.common.dto.ApprovalTaskDto;
import com.aicabinet.common.dto.CreateApprovalDefinitionRequest;
import com.aicabinet.common.dto.NotificationDto;
import com.aicabinet.common.dto.UpsertApprovalDefinitionRequest;
import com.aicabinet.trade.domain.ApprovalDefinition;
import com.aicabinet.trade.domain.ApprovalInstance;
import com.aicabinet.trade.domain.ApprovalNode;
import com.aicabinet.trade.domain.ApprovalTask;
import com.aicabinet.trade.mapper.ApprovalDefinitionMapper;
import com.aicabinet.trade.mapper.ApprovalInstanceMapper;
import com.aicabinet.trade.mapper.ApprovalNodeMapper;
import com.aicabinet.trade.mapper.ApprovalTaskMapper;
import com.aicabinet.trade.mapper.OpsPermissionMapper;
import com.aicabinet.trade.mapper.OpsUserDepartmentMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.DisplayIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ApprovalWorkflowService {
    private static final String PERM_OPS_APPROVAL_CONFIG = "ops:approval:config";
    private static final String APPROVAL_DEF = "APPROVAL_DEF";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_SKIPPED = "SKIPPED";
    private static final String STATUS_REJECTED = "REJECTED";


    private static final Logger log = LoggerFactory.getLogger(ApprovalWorkflowService.class);
    private static final Set<String> ASSIGNEE_TYPES = Set.of("PERM", "ROLE", "DEPT", "USER");
    private static final Set<String> PASS_RULES = Set.of("ANY", "ALL");

    /**
     * N2（2026-12-18 审查）：资金 / 承诺类审批的 bizType 集合。
     * 这些流程提交人绝不能成为自己单据的审批人（maker-checker），且空审批人节点一律
     * fail-closed 抛错、绝不回退提交人。新增任何动钱 / 承诺义务的审批类型必须登记到此集合
     * ——这是「按 bizType 特判」的已知易漏模式，集中成显式集合而非散落 if。
     * 值须与各 Service 里 start/startManual 传入的 bizType 完全一致。
     * 2026-12-23：INVENTORY_ADJUSTMENT（盘盈调整单）、WAREHOUSE_INBOUND（仓库手工入库审批）
     * 同属商品资产入账类 maker-checker 保护范围。
     */
    private static final Set<String> MONEY_BIZ_TYPES = Set.of(
            "BALANCE_REFUND",
            "MERCHANT_WITHDRAW",
            "LINE_WITHDRAW",
            "MERCHANT_WALLET_ADJUST",
            "SETTLEMENT_BILL_ADJUSTMENT",
            "PURCHASE_ORDER",
            "INVENTORY_ADJUSTMENT",
            // V600：盘亏超阈值报损审批同属资产核销类 maker-checker，禁止自审
            "INVENTORY_LOSS_ADJUSTMENT",
            "WAREHOUSE_INBOUND",
            // V625 第六轮：客服动钱（免单/退款/改单/发券）超额度审批，禁止自审
            "CS_MONEY_ACTION");

    private final ApprovalDefinitionMapper definitionRepository;
    private final ApprovalNodeMapper nodeRepository;
    private final ApprovalInstanceMapper instanceRepository;
    private final ApprovalTaskMapper taskRepository;
    private final OpsPermissionMapper permissionRepository;
    private final OpsUserDepartmentMapper userDepartmentRepository;
    private final UserInfoMapper userInfoRepository;
    private final NotificationService notificationService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final ApprovalWorkflowService self;

    public ApprovalWorkflowService(ApprovalDefinitionMapper definitionRepository,
                                     ApprovalNodeMapper nodeRepository,
                                     ApprovalInstanceMapper instanceRepository,
                                     ApprovalTaskMapper taskRepository,
                                     OpsPermissionMapper permissionRepository,
                                     OpsUserDepartmentMapper userDepartmentRepository,
                                     UserInfoMapper userInfoRepository,
                                     NotificationService notificationService,
                                     PermissionService permissionService,
                                     AdminAuditService auditService,
                                     @Lazy ApprovalWorkflowService self) {
        this.definitionRepository = definitionRepository;
        this.nodeRepository = nodeRepository;
        this.instanceRepository = instanceRepository;
        this.taskRepository = taskRepository;
        this.permissionRepository = permissionRepository;
        this.userDepartmentRepository = userDepartmentRepository;
        this.userInfoRepository = userInfoRepository;
        this.notificationService = notificationService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.self = self;
    }

    @Transactional
    public void start(String bizType, String bizId, Long submitterId, String title) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            return;
        }
        String type = bizType.trim();
        String id = bizId.trim();
        ApprovalDefinition def = definitionRepository.findByBizType(type).orElse(null);
        if (def == null || Boolean.FALSE.equals(def.getEnabled())) {
            log.debug("approval definition missing/disabled bizType={}", bizType);
            return;
        }
        List<ApprovalNode> nodes = nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId());
        if (nodes.isEmpty()) {
            log.warn("approval definition has no nodes bizType={}", bizType);
            return;
        }
        ApprovalNode first = nodes.get(0);
        String resolvedTitle = title != null && !title.isBlank() ? title.trim() : type + " " + id;

        ApprovalInstance existing = instanceRepository.findByBizTypeAndBizId(type, id).orElse(null);
        if (existing != null) {
            if (STATUS_PENDING.equals(existing.getStatus()) || STATUS_APPROVED.equals(existing.getStatus())) {
                return;
            }
            // REJECTED / CANCELLED → restart for resubmit
            ApprovalInstance locked = instanceRepository.findByIdForUpdate(existing.getInstanceId()).orElseThrow();
            skipOpenTasks(locked.getInstanceId());
            locked.setDefId(def.getDefId());
            locked.setTitle(resolvedTitle);
            locked.setStatus(STATUS_PENDING);
            locked.setSubmitterId(submitterId);
            locked.setCurrentNodeSeq(first.getSeq());
            locked.setRemark(null);
            locked.setFinishedAt(null);
            instanceRepository.save(locked);
            // updateById 忽略 null 字段，remark/finishedAt 清不掉：显式 set null（M01）
            instanceRepository.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<ApprovalInstance>lambdaUpdate()
                            .eq(ApprovalInstance::getInstanceId, locked.getInstanceId())
                            .set(ApprovalInstance::getRemark, null)
                            .set(ApprovalInstance::getFinishedAt, null));
            createTasksForNode(locked, first);
            return;
        }

        ApprovalInstance instance = new ApprovalInstance();
        instance.setDefId(def.getDefId());
        instance.setBizType(type);
        instance.setBizId(id);
        instance.setTitle(resolvedTitle);
        instance.setStatus(STATUS_PENDING);
        instance.setSubmitterId(submitterId);
        instance.setCurrentNodeSeq(first.getSeq());
        instance = instanceRepository.save(instance);

        createTasksForNode(instance, first);
    }

    /**
     * 必须走审批的提交入口（2026-12-23）：定义缺失/停用/无节点时 fail-closed 409，
     * 不允许 {@link #start} 的静默返回把「待审批」变成永远没人批的孤儿单。
     */
    @Transactional
    public void startRequired(String bizType, String bizId, Long submitterId, String title) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizType 与 bizId 均必填");
        }
        String type = bizType.trim();
        ApprovalDefinition def = definitionRepository.findByBizType(type).orElse(null);
        if (def == null || Boolean.FALSE.equals(def.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未配置或已停用：" + type + "，请联系管理员配置后再提交");
        }
        if (nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未配置审批节点：" + type + "，请联系管理员配置后再提交");
        }
        start(type, bizId.trim(), submitterId, title);
    }

    /**
     * R9 拍板：后台手动发起审批——让「新建审批流定义」零代码即可用（选定义+填业务单号直接建实例）。
     * 与业务自动触发的 {@link #start} 不同：定义缺失/禁用/无节点必须 fail-loud（400），
     * 而非静默不建；同 bizType+bizId 已有 PENDING/APPROVED 实例时拒绝重复发起。
     */
    @Transactional
    public ApprovalInstance startManual(Long operatorId, String bizType, String bizId, String title) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizType 与 bizId 均必填");
        }
        String type = bizType.trim();
        String id = bizId.trim();
        ApprovalDefinition def = definitionRepository.findByBizType(type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义不存在：" + type));
        if (Boolean.FALSE.equals(def.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义已停用：" + type);
        }
        if (nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义未配置节点：" + type);
        }
        var existing = instanceRepository.findByBizTypeAndBizId(type, id);
        if (existing.isPresent() && !"REJECTED".equalsIgnoreCase(existing.get().getStatus())
                && !"CANCELLED".equalsIgnoreCase(existing.get().getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该业务单已有审批实例（" + existing.get().getStatus() + "），不可重复发起");
        }
        start(type, id, operatorId, title);
        ApprovalInstance instance = instanceRepository.findByBizTypeAndBizId(type, id).orElseThrow();
        // ADMIN_DEBT 销账：后台手动发起此前零留痕（业务自动 start 的归因在各业务单据侧，
        // 手动发起没有上游单据动作可依，必须在此记发起人）
        auditService.appendLog(operatorId, "APPROVAL_INSTANCE_START_MANUAL", "APPROVAL_INSTANCE",
                String.valueOf(instance.getInstanceId()),
                "bizType=" + type + ",bizId=" + id + ",status=" + instance.getStatus());
        return instance;
    }

    @Transactional
    public void completeApproved(Long actorUserId, String bizType, String bizId, String remark) {
        ApprovalInstance pending = instanceRepository.findPendingByBizTypeAndBizId(bizType, bizId)
                .orElse(null);
        if (pending == null) {
            return;
        }
        ApprovalInstance instance = instanceRepository.findByIdForUpdate(pending.getInstanceId()).orElseThrow();
        if (!STATUS_PENDING.equals(instance.getStatus())) {
            return;
        }
        List<ApprovalNode> nodes = nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId());
        int currentSeq = instance.getCurrentNodeSeq();
        ApprovalNode current = nodes.stream()
                .filter(n -> n.getSeq().equals(currentSeq))
                .findFirst()
                .orElse(nodes.get(nodes.size() - 1));

        List<ApprovalTask> currentTasks = taskRepository.findByInstanceIdAndNodeSeq(
                instance.getInstanceId(), current.getSeq());
        boolean actorHasPending = currentTasks.stream()
                .anyMatch(t -> STATUS_PENDING.equals(t.getStatus())
                        && actorUserId != null
                        && actorUserId.equals(t.getAssigneeUserId()));
        if (!actorHasPending) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是当前审批节点的处理人");
        }

        Instant now = Instant.now();
        String passRule = normalizePassRule(current.getPassRule());
        // 先落本人通过（H34：passRule=ALL 时同节点需全部通过才推进）
        for (ApprovalTask task : currentTasks) {
            if (STATUS_PENDING.equals(task.getStatus()) && actorUserId.equals(task.getAssigneeUserId())) {
                task.setStatus(STATUS_APPROVED);
                task.setActedAt(now);
                task.setRemark(trim(remark));
                taskRepository.save(task);
            }
        }

        boolean allApproved = currentTasks.stream().allMatch(t -> STATUS_APPROVED.equals(t.getStatus()));
        if ("ALL".equals(passRule) && !allApproved) {
            // 会签节点：还有其他处理人未通过，保留其待办、不推进流程
            log.info("approval node waits for remaining assignees bizType={} bizId={} node={} rule=ALL",
                    instance.getBizType(), instance.getBizId(), current.getNodeName());
            return;
        }

        // ANY（或 ALL 全部通过后）跳过同节点余量待办并推进
        for (ApprovalTask task : currentTasks) {
            if (STATUS_PENDING.equals(task.getStatus())) {
                task.setStatus(STATUS_SKIPPED);
                task.setActedAt(now);
                taskRepository.save(task);
            }
        }

        int nextSeq = instance.getCurrentNodeSeq() + 1;
        ApprovalNode next = nodes.stream().filter(n -> n.getSeq() == nextSeq).findFirst().orElse(null);
        if (next != null) {
            instance.setCurrentNodeSeq(nextSeq);
            instanceRepository.save(instance);
            createTasksForNode(instance, next);
            return;
        }

        instance.setStatus(STATUS_APPROVED);
        instance.setRemark(trim(remark));
        instance.setFinishedAt(now);
        instanceRepository.save(instance);
    }

    @Transactional
    public void completeRejected(Long actorUserId, String bizType, String bizId, String remark) {
        ApprovalInstance pending = instanceRepository.findPendingByBizTypeAndBizId(bizType, bizId)
                .orElse(null);
        if (pending == null) {
            return;
        }
        ApprovalInstance instance = instanceRepository.findByIdForUpdate(pending.getInstanceId()).orElseThrow();
        if (!STATUS_PENDING.equals(instance.getStatus())) {
            return;
        }
        List<ApprovalTask> currentTasks = taskRepository.findByInstanceIdAndNodeSeq(
                instance.getInstanceId(), instance.getCurrentNodeSeq());
        boolean actorHasPending = currentTasks.stream()
                .anyMatch(t -> STATUS_PENDING.equals(t.getStatus())
                        && actorUserId != null
                        && actorUserId.equals(t.getAssigneeUserId()));
        if (!actorHasPending) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是当前审批节点的处理人");
        }
        Instant now = Instant.now();
        for (ApprovalTask task : currentTasks) {
            if (STATUS_PENDING.equals(task.getStatus())) {
                if (actorUserId.equals(task.getAssigneeUserId())) {
                    task.setStatus(STATUS_REJECTED);
                    task.setActedAt(now);
                    task.setRemark(trim(remark));
                } else {
                    task.setStatus(STATUS_SKIPPED);
                    task.setActedAt(now);
                }
                taskRepository.save(task);
            }
        }
        instance.setStatus(STATUS_REJECTED);
        instance.setRemark(trim(remark));
        instance.setFinishedAt(now);
        instanceRepository.save(instance);
    }

    /**
     * 顶栏收件箱：待审批为真实 PENDING 任务；站内消息剔除重复/过期提醒；历史含本人已办与流程进度。
     */
    @Transactional(readOnly = true)
    public ApprovalInboxDto inbox(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ApprovalTaskDto> tasks = self.listPendingTasks(userId, safeLimit);
        long pendingCount = taskRepository.countPendingByAssigneeUserId(userId);
        Set<String> pendingBizKeys = pendingBizKeys(userId);
        int fetchCap = Math.min(100, Math.max(safeLimit * 3, safeLimit));
        List<NotificationDto> messages = notificationService.opsNotifications(userId, fetchCap).stream()
                .filter(m -> shouldShowOpsMessage(m, pendingBizKeys))
                .map(this::withDisplayTitle)
                .limit(safeLimit)
                .toList();
        long unreadMessages = notificationService.opsUnread(userId, 500).stream()
                .filter(m -> shouldShowOpsMessage(m, pendingBizKeys))
                .count();
        List<ApprovalHistoryItemDto> history = self.listHistoryItems(userId, safeLimit);
        return new ApprovalInboxDto(pendingCount, unreadMessages, tasks, messages, history);
    }

    @Transactional(readOnly = true)
    public List<ApprovalHistoryItemDto> listHistoryItems(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return taskRepository.findRecentActedByAssigneeUserId(userId, safeLimit).stream()
                .map(this::toHistoryItemDto)
                .toList();
    }

    /**
     * 站内信是否展示：与当前待办同业务的不展示；标题为审批提醒且流程已结束的也不展示。
     */
    boolean shouldShowOpsMessage(NotificationDto message, Set<String> pendingBizKeys) {
        if (message == null) {
            return false;
        }
        String key = bizKey(message.bizType(), message.bizId());
        if (key != null && pendingBizKeys != null && pendingBizKeys.contains(key)) {
            return false;
        }
        if (!isApprovalReminderTitle(message.title()) || key == null) {
            return true;
        }
        return instanceRepository.findByBizTypeAndBizId(message.bizType().trim(), message.bizId().trim())
                .map(inst -> STATUS_PENDING.equals(inst.getStatus()))
                .orElse(true);
    }

    static boolean isApprovalReminderTitle(String title) {
        if (title == null || title.isBlank()) {
            return false;
        }
        return title.startsWith("审批提醒：") || title.startsWith("待审批：");
    }

    @Transactional(readOnly = true)
    public List<ApprovalTaskDto> listPendingTasks(Long userId, int limit) {
        return taskRepository.findPendingByAssigneeUserId(userId, limit).stream()
                .map(this::toTaskDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public long countPendingTasks(Long userId) {
        return taskRepository.countPendingByAssigneeUserId(userId);
    }

    @Transactional(readOnly = true)
    public Long findAnyPendingAssignee(String bizType, String bizId) {
        ApprovalInstance instance = instanceRepository.findPendingByBizTypeAndBizId(bizType, bizId)
                .orElse(null);
        if (instance == null) {
            return null;
        }
        return taskRepository.findByInstanceIdAndNodeSeq(instance.getInstanceId(), instance.getCurrentNodeSeq())
                .stream()
                .filter(t -> STATUS_PENDING.equals(t.getStatus()))
                .map(ApprovalTask::getAssigneeUserId)
                .findFirst()
                .orElse(null);
    }

    /** 批量查询待审批实例的当前节点与是否待指定用户处理（列表页用）。 */
    public record ApprovalPendingView(String currentNodeName, boolean pendingForUser) {}

    @Transactional(readOnly = true)
    public java.util.Map<String, ApprovalPendingView> pendingViewsForBiz(
            String bizType, java.util.Collection<String> bizIds, Long viewerUserId) {
        if (bizType == null || bizType.isBlank() || bizIds == null || bizIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<String, ApprovalPendingView> out = new java.util.HashMap<>();
        for (ApprovalInstance instance : instanceRepository.findPendingByBizTypeAndBizIds(bizType, bizIds)) {
            String nodeName = resolveNodeName(instance.getDefId(), instance.getCurrentNodeSeq());
            boolean forMe = false;
            if (viewerUserId != null) {
                forMe = taskRepository.findByInstanceIdAndNodeSeq(
                                instance.getInstanceId(), instance.getCurrentNodeSeq())
                        .stream()
                        .anyMatch(t -> STATUS_PENDING.equals(t.getStatus())
                                && viewerUserId.equals(t.getAssigneeUserId()));
            }
            out.put(instance.getBizId(), new ApprovalPendingView(nodeName, forMe));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<String> instanceStatus(String bizType, String bizId) {
        return instanceRepository.findByBizTypeAndBizId(bizType, bizId)
                .map(ApprovalInstance::getStatus);
    }

    @Transactional(readOnly = true)
    public boolean isInstanceApproved(String bizType, String bizId) {
        return self.instanceStatus(bizType, bizId).map(STATUS_APPROVED::equals).orElse(false);
    }

    @Transactional(readOnly = true)
    public boolean isDefinitionEnabled(String bizType) {
        if (bizType == null || bizType.isBlank()) {
            return false;
        }
        return definitionRepository.findByBizType(bizType.trim())
                .map(d -> !Boolean.FALSE.equals(d.getEnabled()))
                .orElse(false);
    }

    @Transactional
    public void markTaskRead(Long userId, Long taskId) {
        ApprovalTask task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "待办不存在"));
        if (!userId.equals(task.getAssigneeUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该待办");
        }
        if (task.getReadAt() == null) {
            task.setReadAt(Instant.now());
            taskRepository.save(task);
        }
    }

    /**
     * 批量标已读（批次B 收件箱 N+1 闭合）：单事务逐条处理，只标本人待办；
     * 不存在/非本人/已读的条目跳过不报错（面板批量场景 best-effort，同旧前端逐条忽略失败口径）。
     * 返回本次实际新标已读条数。
     */
    @Transactional
    public int markTasksRead(Long userId, List<Long> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return 0;
        }
        int marked = 0;
        Instant now = Instant.now();
        for (Long taskId : new LinkedHashSet<>(taskIds)) {
            if (taskId == null) {
                continue;
            }
            var found = taskRepository.findByIdForUpdate(taskId);
            if (found.isEmpty()) {
                continue;
            }
            ApprovalTask task = found.get();
            if (!userId.equals(task.getAssigneeUserId()) || task.getReadAt() != null) {
                continue;
            }
            task.setReadAt(now);
            taskRepository.save(task);
            marked++;
        }
        return marked;
    }

    @Transactional(readOnly = true)
    public List<ApprovalDefinitionDto> listDefinitions(Long operatorId) {
        permissionService.requirePermission(operatorId, PERM_OPS_APPROVAL_CONFIG);
        return definitionRepository.findAllOrderByBizType().stream()
                .map(this::toDefinitionDto)
                .toList();
    }

    @Transactional
    public ApprovalDefinitionDto createDefinition(Long operatorId, CreateApprovalDefinitionRequest req) {
        permissionService.requirePermission(operatorId, PERM_OPS_APPROVAL_CONFIG);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String bizType = req.bizType() == null ? "" : req.bizType().trim().toUpperCase(Locale.ROOT);
        if (bizType.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "业务类型不能为空");
        }
        if (definitionRepository.findByBizType(bizType).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "业务类型已存在审批流: " + bizType);
        }
        ApprovalDefinition def = new ApprovalDefinition();
        def.setBizType(bizType);
        def.setDefName(req.defName().trim());
        def.setEnabled(req.enabled() == null || Boolean.TRUE.equals(req.enabled()));
        // 资金/承诺类审批从定义入口即强制勾选禁自审，避免管理台漏勾造成 maker-checker 缺口。
        def.setNoSelfApproval(MONEY_BIZ_TYPES.contains(bizType) || Boolean.TRUE.equals(req.noSelfApproval()));
        def.setRemark(trim(req.remark()));
        def.setCreatedAt(Instant.now());
        definitionRepository.insert(def);

        List<ApprovalNodeDto> nodes = req.nodes();
        if (nodes == null || nodes.isEmpty()) {
            nodes = List.of(new ApprovalNodeDto(null, 1, "运营审核", "PERM", "ops:approval:list", "ANY"));
        }
        replaceNodes(def.getDefId(), nodes);
        auditService.appendLog(operatorId, "APPROVAL_DEF_CREATE", APPROVAL_DEF,
                String.valueOf(def.getDefId()), bizType);
        return toDefinitionDto(definitionRepository.selectById(def.getDefId()));
    }

    @Transactional
    public ApprovalDefinitionDto updateDefinition(Long operatorId, Long defId,
                                                    UpsertApprovalDefinitionRequest req) {
        permissionService.requirePermission(operatorId, PERM_OPS_APPROVAL_CONFIG);
        if (req == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        ApprovalDefinition def = definitionRepository.selectById(defId);
        if (def == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审批定义不存在");
        }
        if (req.defName() != null && !req.defName().isBlank()) {
            def.setDefName(req.defName().trim());
        }
        if (req.enabled() != null) {
            def.setEnabled(req.enabled());
        }
        if (MONEY_BIZ_TYPES.contains(def.getBizType())) {
            // 资金/承诺类审批禁止在定义编辑时关闭禁自审。
            def.setNoSelfApproval(true);
        } else if (req.noSelfApproval() != null) {
            def.setNoSelfApproval(req.noSelfApproval());
        }
        if (req.remark() != null) {
            def.setRemark(trim(req.remark()));
        }
        definitionRepository.updateById(def);
        // R13-MA-174：显式清列——updateById 跳 null，remark 清空后无法落库（M01 家族）。
        if (def.getRemark() == null) {
            definitionRepository.update(null, Wrappers.<ApprovalDefinition>lambdaUpdate()
                    .eq(ApprovalDefinition::getDefId, defId)
                    .set(ApprovalDefinition::getRemark, null));
        }

        if (req.nodes() != null) {
            replaceNodes(defId, req.nodes());
        }
        auditService.appendLog(operatorId, "APPROVAL_DEF_UPDATE", APPROVAL_DEF,
                String.valueOf(defId), def.getBizType());
        return toDefinitionDto(definitionRepository.selectById(defId));
    }

    @Transactional
    public void deleteDefinition(Long operatorId, Long defId) {
        permissionService.requirePermission(operatorId, PERM_OPS_APPROVAL_CONFIG);
        ApprovalDefinition def = definitionRepository.selectById(defId);
        if (def == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审批定义不存在");
        }
        if (instanceRepository.countByDefId(defId) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已有审批实例，不可删除");
        }
        nodeRepository.deleteByDefId(defId);
        definitionRepository.deleteById(defId);
        auditService.appendLog(operatorId, "APPROVAL_DEF_DELETE", APPROVAL_DEF,
                String.valueOf(defId), def.getBizType());
    }

    private void replaceNodes(Long defId, List<ApprovalNodeDto> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "至少配置一个审批节点");
        }
        List<ApprovalNodeDto> sorted = new ArrayList<>(nodes);
        sorted.sort(Comparator.comparing(n -> n.seq() == null ? Integer.MAX_VALUE : n.seq()));

        Map<Long, ApprovalNode> existingById = nodeRepository.findByDefIdOrderBySeqAsc(defId).stream()
                .filter(n -> n.getNodeId() != null)
                .collect(Collectors.toMap(ApprovalNode::getNodeId, n -> n, (a, b) -> a, java.util.LinkedHashMap::new));

        List<NodePlan> plans = new ArrayList<>();
        Set<Long> keepIds = new HashSet<>();
        // 落库序号一律归一为 1..n（顺序沿用入参 seq 升序；API 契约不变，客户端仍可传任意 seq）。
        // completeApproved 用「currentNodeSeq + 1」找下一节点：序号有洞（如 [1,3]）时首节点通过即
        // 找不到下一节点 ⇒ 整单直接 APPROVED，后续复核节点永不建任务（双签资金流被跳过）。
        int normalizedSeq = 0;
        for (ApprovalNodeDto dto : sorted) {
            validateNodeDto(dto);
            normalizedSeq += 1;

            ApprovalNode existing = dto.nodeId() == null ? null : existingById.get(dto.nodeId());
            if (existing != null) {
                keepIds.add(existing.getNodeId());
                plans.add(NodePlan.update(existing, dto, normalizedSeq));
            } else {
                plans.add(NodePlan.insert(dto, normalizedSeq));
            }
        }

        for (ApprovalNode old : existingById.values()) {
            if (!keepIds.contains(old.getNodeId())) {
                nodeRepository.deleteById(old.getNodeId());
            }
        }

        // UNIQUE(def_id, seq)：先把保留节点挪到负序，避免互换 seq 时冲突
        int parkSeq = -1;
        for (NodePlan plan : plans) {
            if (plan.existing() == null) {
                continue;
            }
            plan.existing().setSeq(parkSeq--);
            nodeRepository.updateById(plan.existing());
        }

        for (NodePlan plan : plans) {
            if (plan.existing() != null) {
                applyNodeFields(plan.existing(), plan.dto(), plan.seq());
                nodeRepository.updateById(plan.existing());
            } else {
                ApprovalNode created = buildApprovalNode(defId, plan.dto(), plan.seq());
                nodeRepository.insert(created);
            }
        }
    }

    private record NodePlan(ApprovalNode existing, ApprovalNodeDto dto, int seq) {
        static NodePlan update(ApprovalNode existing, ApprovalNodeDto dto, int seq) {
            return new NodePlan(existing, dto, seq);
        }

        static NodePlan insert(ApprovalNodeDto dto, int seq) {
            return new NodePlan(null, dto, seq);
        }
    }

    private static void applyNodeFields(ApprovalNode node, ApprovalNodeDto n, int seq) {
        String assigneeType = n.assigneeType().trim().toUpperCase(Locale.ROOT);
        String assigneeValue = n.assigneeValue().trim();
        String passRule = n.passRule() == null || n.passRule().isBlank()
                ? "ANY" : n.passRule().trim().toUpperCase(Locale.ROOT);
        node.setSeq(seq);
        node.setNodeName(n.nodeName().trim());
        node.setAssigneeType(assigneeType);
        node.setAssigneeValue("DEPT".equals(assigneeType) || "ROLE".equals(assigneeType) || "PERM".equals(assigneeType)
                ? assigneeValue.toUpperCase(Locale.ROOT)
                : assigneeValue);
        node.setPassRule(passRule);
    }

    private static ApprovalNode buildApprovalNode(Long defId, ApprovalNodeDto n, int seq) {
        ApprovalNode node = new ApprovalNode();
        node.setDefId(defId);
        applyNodeFields(node, n, seq);
        return node;
    }

    private static void validateNodeDto(ApprovalNodeDto n) {
        if (n == null || n.nodeName() == null || n.nodeName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点名称不能为空");
        }
        String assigneeType = n.assigneeType() == null ? "" : n.assigneeType().trim().toUpperCase(Locale.ROOT);
        if (!ASSIGNEE_TYPES.contains(assigneeType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "assigneeType 仅支持 PERM/ROLE/DEPT/USER");
        }
        String assigneeValue = n.assigneeValue() == null ? "" : n.assigneeValue().trim();
        if (assigneeValue.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批人取值不能为空");
        }
        String passRule = n.passRule() == null || n.passRule().isBlank()
                ? "ANY" : n.passRule().trim().toUpperCase(Locale.ROOT);
        if (!PASS_RULES.contains(passRule)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "passRule 仅支持 ANY/ALL");
        }
    }

    private ApprovalDefinitionDto toDefinitionDto(ApprovalDefinition def) {
        List<ApprovalNodeDto> nodes = nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId()).stream()
                .map(n -> new ApprovalNodeDto(
                        n.getNodeId(),
                        n.getSeq(),
                        n.getNodeName(),
                        n.getAssigneeType(),
                        n.getAssigneeValue(),
                        n.getPassRule()))
                .toList();
        return new ApprovalDefinitionDto(
                def.getDefId(),
                def.getBizType(),
                def.getDefName(),
                !Boolean.FALSE.equals(def.getEnabled()),
                Boolean.TRUE.equals(def.getNoSelfApproval()),
                def.getRemark(),
                nodes);
    }

    /** 读定义列 no_self_approval；缺定义/未设一律按 false（不阻断），由 MONEY_BIZ_TYPES 兜资金类。 */
    private boolean isNoSelfApprovalEnabled(ApprovalInstance instance) {
        if (instance == null || instance.getDefId() == null) {
            return false;
        }
        ApprovalDefinition def = definitionRepository.selectById(instance.getDefId());
        return def != null && Boolean.TRUE.equals(def.getNoSelfApproval());
    }

    private void createTasksForNode(ApprovalInstance instance, ApprovalNode node) {
        // CONCURRENCY: 调用方持审批实例 FOR UPDATE；新建实例与任务同事务，节点推进不会并发重复建任务。
        String bizType = instance.getBizType();
        // N2：资金/承诺类禁止自审——以定义列 no_self_approval 为准，MONEY_BIZ_TYPES 作过渡兜底
        // （存量定义即便还没打标记也受保护；新流程只要把定义勾上该列即可，不再依赖改代码）。
        boolean money = MONEY_BIZ_TYPES.contains(bizType) || isNoSelfApprovalEnabled(instance);
        Set<Long> assignees = new LinkedHashSet<>(resolveAssignees(node));
        // 余额退款专属硬化：消费者提交人绝不能混进运营审批人集合（角色/部门误配消费者账号也剔除）。
        if ("BALANCE_REFUND".equals(bizType)) {
            assignees.removeIf(id -> id == null
                    || id < com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START);
        }
        // N2 补洞（2026-12-23 自审）：禁止自审不能只挡「空审批人回退」——提交人若本来就命中
        // PERM/ROLE 审批人（如持有 ops:replenishment:edit 的运营自己提交盘盈调整单），
        // 同样必须从审批人集合剔除；剔除后为空则走下方 money fail-closed，绝不降级为自审。
        if (money && instance.getSubmitterId() != null) {
            assignees.remove(instance.getSubmitterId());
        }
        if (assignees.isEmpty() && instance.getSubmitterId() != null && !money) {
            // N2：仅非资金存量流程才允许回退给提交人。资金/承诺类（提现/月结调整/钱包核销/采购承诺等）
            // 绝不回退——否则空审批人节点会变成「申请人自己批自己」，绕过 maker-checker。
            log.warn("approval node has no assignees, fallback to submitter bizType={} node={} submitter={}",
                    bizType, node.getNodeName(), instance.getSubmitterId());
            assignees.add(instance.getSubmitterId());
        }
        if (assignees.isEmpty()) {
            String diagnostic = "审批节点「" + node.getNodeName() + "」无有效运营审批人（类型="
                    + node.getAssigneeType() + "，取值=" + node.getAssigneeValue()
                    + "），已拒绝提交；请先在审批流/部门管理中配置运营审批人";
            if (money) {
                // 资金类空审批人节点是高严重度配置错误：宁可拒绝提交，也禁止自审放行。
                log.error("money approval fail-closed bizType={} bizId={} node={} assigneeType={} assigneeValue={} submitter={}",
                        bizType, instance.getBizId(), node.getNodeName(),
                        node.getAssigneeType(), node.getAssigneeValue(), instance.getSubmitterId());
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, diagnostic);
        }
        String body = "节点「" + node.getNodeName() + "」待您处理";
        for (Long assigneeId : assignees) {
            ApprovalTask task = new ApprovalTask();
            task.setInstanceId(instance.getInstanceId());
            task.setNodeSeq(node.getSeq());
            task.setNodeName(node.getNodeName());
            task.setAssigneeUserId(assigneeId);
            task.setStatus(STATUS_PENDING);
            taskRepository.save(task);
            notificationService.notifyOpsInApp(
                    assigneeId,
                    "审批提醒：" + instance.getTitle(),
                    body,
                    instance.getBizType(),
                    instance.getBizId());
        }
    }

    /** 当前用户全部待办的 bizType|bizId，用于站内信去重。 */
    private Set<String> pendingBizKeys(Long userId) {
        return taskRepository.findPendingByAssigneeUserId(userId, 100).stream()
                .map(this::toTaskDto)
                .map(t -> bizKey(t.bizType(), t.bizId()))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
    }

    /** @return {@code bizType|bizId}；缺字段时返回 null（不去重） */
    static String bizKey(String bizType, String bizId) {
        if (bizType == null || bizId == null) {
            return null;
        }
        String type = bizType.trim();
        String id = bizId.trim();
        if (type.isEmpty() || id.isEmpty()) {
            return null;
        }
        return type + "|" + id;
    }

    private Set<Long> resolveAssignees(ApprovalNode node) {
        Set<Long> ids = new LinkedHashSet<>();
        String type = node.getAssigneeType() != null ? node.getAssigneeType().trim().toUpperCase(Locale.ROOT) : "";
        String value = node.getAssigneeValue() != null ? node.getAssigneeValue().trim() : "";
        if (value.isBlank()) {
            return ids;
        }
        if ("PERM".equals(type)) {
            ids.addAll(permissionRepository.findUserIdsByPermCode(value));
        } else if ("ROLE".equals(type)) {
            ids.addAll(permissionRepository.findUserIdsByRoleKey(value));
        } else if ("DEPT".equals(type)) {
            ids.addAll(userDepartmentRepository.findUserIdsByDeptKey(value.toUpperCase(Locale.ROOT)));
        } else if ("USER".equals(type)) {
            try {
                long userId = Long.parseLong(value);
                // A5：注解/XML SQL 不受 @TableLogic 管，指定用户审批人同样要校验未软删且 ACTIVE；
                // 同时与 PERM/ROLE/DEPT 三查的运营号段一致，消费者 ID 不得成为审批处理人。
                var user = userInfoRepository.selectById(userId);
                if (user != null && "ACTIVE".equals(user.getStatus())
                        && userId >= com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START) {
                    ids.add(userId);
                }
            } catch (NumberFormatException ignored) {
                // ignore invalid user id
            }
        }
        return ids;
    }

    private void skipOpenTasks(Long instanceId) {
        List<ApprovalTask> tasks = taskRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<ApprovalTask>lambdaQuery()
                        .eq(ApprovalTask::getInstanceId, instanceId)
                        .eq(ApprovalTask::getStatus, STATUS_PENDING));
        Instant now = Instant.now();
        for (ApprovalTask task : tasks) {
            task.setStatus(STATUS_SKIPPED);
            task.setActedAt(now);
            taskRepository.save(task);
        }
    }

    private ApprovalTaskDto toTaskDto(ApprovalTask task) {
        ApprovalInstance instance = instanceRepository.findById(task.getInstanceId()).orElse(null);
        String bizType = instance != null ? instance.getBizType() : "";
        String bizId = instance != null ? instance.getBizId() : "";
        String title = displayApprovalTitle(
                instance != null ? instance.getBizType() : "",
                instance != null ? instance.getBizId() : "",
                instance != null ? instance.getTitle() : "");
        return new ApprovalTaskDto(
                task.getTaskId(),
                task.getInstanceId(),
                bizType,
                bizId,
                title,
                task.getNodeName(),
                task.getNodeSeq(),
                task.getStatus(),
                actionPath(bizType, bizId),
                task.getCreatedAt(),
                task.getReadAt());
    }

    private ApprovalHistoryItemDto toHistoryItemDto(ApprovalTask task) {
        ApprovalInstance instance = instanceRepository.findById(task.getInstanceId()).orElse(null);
        String bizType = instance != null ? instance.getBizType() : "";
        String bizId = instance != null ? instance.getBizId() : "";
        String title = displayApprovalTitle(
                instance != null ? instance.getBizType() : "",
                instance != null ? instance.getBizId() : "",
                instance != null ? instance.getTitle() : "");
        String instanceStatus = instance != null ? instance.getStatus() : "";
        String currentNodeName = null;
        if (instance != null && STATUS_PENDING.equals(instance.getStatus())) {
            currentNodeName = resolveNodeName(instance.getDefId(), instance.getCurrentNodeSeq());
        }
        String myStatus = task.getStatus() != null ? task.getStatus() : "";
        String myNode = task.getNodeName() != null ? task.getNodeName() : "";
        Instant actedAt = task.getActedAt() != null ? task.getActedAt() : task.getCreatedAt();
        return new ApprovalHistoryItemDto(
                task.getTaskId(),
                task.getInstanceId(),
                bizType,
                bizId,
                title,
                myNode,
                myStatus,
                instanceStatus,
                currentNodeName,
                buildProgressText(myStatus, myNode, instanceStatus, currentNodeName),
                actionPath(bizType, bizId),
                actedAt);
    }

    private String resolveNodeName(Long defId, Integer nodeSeq) {
        if (defId == null || nodeSeq == null) {
            return null;
        }
        return nodeRepository.findByDefIdAndSeq(defId, nodeSeq).stream()
                .findFirst()
                .map(ApprovalNode::getNodeName)
                .orElse(null);
    }

    /**
     * 组装历史进度文案。
     */
    static String buildProgressText(String myStatus, String myNodeName, String instanceStatus,
                                    String currentNodeName) {
        String node = (myNodeName == null || myNodeName.isBlank()) ? "节点" : myNodeName;
        if (STATUS_REJECTED.equals(myStatus)) {
            return "已驳回「" + node + "」· 流程已结束";
        }
        String action = STATUS_APPROVED.equals(myStatus) ? "已通过「" + node + "」" : "已处理「" + node + "」";
        if (STATUS_APPROVED.equals(instanceStatus)) {
            return action + "· 流程已结束";
        }
        if (STATUS_REJECTED.equals(instanceStatus)) {
            return action + "· 流程已驳回";
        }
        if (STATUS_PENDING.equals(instanceStatus)) {
            if (currentNodeName != null && !currentNodeName.isBlank()) {
                return action + "· 当前：" + currentNodeName;
            }
            return action + "· 流程进行中";
        }
        return action;
    }

    static String actionPath(String bizType) {
        return actionPath(bizType, null);
    }

    static String actionPath(String bizType, String bizId) {
        if (bizType == null) {
            return "/approvals";
        }
        String id = bizId == null ? "" : bizId.trim();
        return switch (bizType) {
            // 2026-10-13 要货下线：MERCHANT_REPLEN_REQUEST 审批不再产生；存量实例跳转落 default /approvals
            // 🔴 采购单必须给拆分后的子页 `/warehouse/procurement`：前端 canAccessPath() 会砍掉 query
            //   再按 config/menu.ts 精确匹配，旧入口 `/warehouse` 没有菜单登记项 ⇒ 待办点击被判「无权限」。
            case "PURCHASE_ORDER" -> id.isEmpty()
                    ? "/warehouse/procurement?tab=purchase"
                    : "/warehouse/procurement?tab=purchase&orderId=" + id;
            case "MERCHANT_WITHDRAW" -> "/merchant-withdraw";
            case "LINE_WITHDRAW" -> "/line-managers?tab=withdraws";
            case "BALANCE_REFUND" -> "/balance-refunds";
            case "MERCHANT_WALLET_ADJUST" -> "/merchant-withdraw";
            case "MERCHANT_ONBOARD" -> id.isEmpty()
                    ? "/merchant-onboarding"
                    : "/merchant-onboarding?onboardingId=" + id;
            // 2026-12-23：仓库手工入库审批（其他入库/入库到货位）待办跳「库存与盘点」子页
            case "WAREHOUSE_INBOUND" -> "/warehouse/stock";
            // 盘盈调整单暂无独立前端页，跳审批中心；明细在待办内联确认中展示
            case "INVENTORY_ADJUSTMENT", "INVENTORY_LOSS_ADJUSTMENT" -> "/approvals";
            default -> "/approvals";
        };
    }

    /** passRule 归一化：空默认 ANY，仅 ALL 生效会签语义（与节点配置校验口径一致）。 */
    static String normalizePassRule(String passRule) {
        return passRule == null || passRule.isBlank()
                ? "ANY" : passRule.trim().toUpperCase(Locale.ROOT);
    }

    private NotificationDto withDisplayTitle(NotificationDto message) {
        if (message == null) {
            return null;
        }
        String title = displayApprovalTitle(message.bizType(), message.bizId(), message.title());
        if (title.equals(message.title() == null ? "" : message.title())) {
            return message;
        }
        return new NotificationDto(
                message.id(),
                title,
                message.body(),
                message.templateCode(),
                message.channel(),
                message.audience(),
                message.bizType(),
                message.bizId(),
                message.read(),
                message.readAt(),
                message.createdAt());
    }

    private String displayApprovalTitle(String bizType, String bizId, String rawTitle) {
        return DisplayIds.stripHashIdMarkers(rawTitle);
    }

    private static String trim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
