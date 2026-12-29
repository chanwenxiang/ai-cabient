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
import com.aicabinet.trade.domain.UserInfo;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
    /** 超级管理员权限码：可见全部待办、可转派、可经二次确认自审。 */
    private static final String PERM_OPS_ADMIN = "ops:admin";
    private static final String APPROVAL_DEF = "APPROVAL_DEF";
    private static final String STATUS_APPROVED = "APPROVED";
    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_SKIPPED = "SKIPPED";
    private static final String STATUS_REJECTED = "REJECTED";


    private static final Logger log = LoggerFactory.getLogger(ApprovalWorkflowService.class);
    private static final Set<String> ASSIGNEE_TYPES = Set.of("PERM", "ROLE", "DEPT", "USER");
    private static final Set<String> PASS_RULES = Set.of("ANY", "ALL");

    /**
     * 外部82条 8-3 全量快照：发起（start/重提/重开）时把定义字段与全部节点
     * 序列化进 approval_instance.definition_snapshot_json，在途推进/驳回/
     * 补发/节点名展示只读快照——定义热改（增删/重排节点、改指派/会签/金额
     * 门槛、开关禁自审）只影响此后新发起的单，不再改变在途单的流程。
     * 存量实例快照为 null（迁移回填前的在途单、滚动期旧副本新建单）时
     * 回退现行定义兼容，且有此类在途单时改定义仍 fail-closed 拦截
     * （见 updateDefinition）；快照非空但损坏一律 409 fail-loud，
     * 绝不静默回退现行定义把热改影响重新引入在途单。
     */
    static final int DEFINITION_SNAPSHOT_VERSION = 1;
    private static final ObjectMapper SNAPSHOT_MAPPER = new ObjectMapper();

    /** 定义快照解码结果：定义字段 + 按 seq 升序的节点计划。 */
    record DefinitionSnapshot(Long defId, String bizType, String defName, Boolean enabled,
                              Boolean noSelfApproval, String remark,
                              List<ApprovalNode> nodes) {
    }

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
            // MERCHANT_WALLET_ADJUST 不在此列：调账已执行后的纯知会（V230 定义备注），
            // 知会单不得阻断已落账调账，提交人可确认知会（见 createTasksForNode 知会兜底）。
            "SETTLEMENT_BILL_ADJUSTMENT",
            // 太松收口：商户进件同属承诺类（进件生效即开商户/支付通道），禁自审+超管转派。
            "MERCHANT_ONBOARD",
            "PURCHASE_ORDER",
            "INVENTORY_ADJUSTMENT",
            // V600：盘亏超阈值报损审批同属资产核销类 maker-checker，禁止自审
            "INVENTORY_LOSS_ADJUSTMENT",
            "WAREHOUSE_INBOUND",
            // V636：仓库盘点差异大额经理审批同属资产核销类 maker-checker，禁止自审
            "WAREHOUSE_STOCKTAKE_DIFF",
            // V625 第六轮：客服动钱（免单/退款/改单/发券）超额度审批，禁止自审
            "CS_MONEY_ACTION",
            // 接缝审查：柜机下架（资产核销/退仓）与批量退款（整批动钱）同属
            // maker-checker——此前只靠定义列 no_self_approval，定义重建漏勾即自审。
            "PULL_OFF",
            "BATCH_ORDER_REFUND");

    /**
     * 系统业务审批类型（资金/承诺类 + 调账知会 + 已下线要货）：实例只能由对应业务
     * 服务在校验单据、归属与金额（整数分）后自动发起。后台手动发起若放行这类
     * bizType，持 ops:approval:config 者可对任意 bizId 预造 PENDING/APPROVED
     * 实例，业务 start() 遇已有实例直接返回，等于绕过业务校验预置批准。
     * 手动发起仅限非资金自定义类型；定义勾了 noSelfApproval 的自定义类型同属
     * 承诺类，一并拒绝（见 startManual）。新增系统 bizType 必须同步登记此处
     * 与前端 ApprovalConfigView 的 MANUAL_START_FORBIDDEN_BIZ_TYPES。
     */
    private static final Set<String> SYSTEM_BIZ_TYPES = Set.of(
            "BALANCE_REFUND", "MERCHANT_WITHDRAW", "LINE_WITHDRAW",
            "MERCHANT_WALLET_ADJUST", "SETTLEMENT_BILL_ADJUSTMENT",
            "MERCHANT_ONBOARD", "PURCHASE_ORDER", "INVENTORY_ADJUSTMENT",
            "INVENTORY_LOSS_ADJUSTMENT", "WAREHOUSE_INBOUND",
            "WAREHOUSE_STOCKTAKE_DIFF", "CS_MONEY_ACTION", "PULL_OFF",
            "BATCH_ORDER_REFUND", "MERCHANT_REPLEN_REQUEST");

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

    /** 单人模式自批上限配置键（分）；提现/余额退款类自批金额不得超过此值。 */
    public static final String CONFIG_SELF_APPROVE_MAX_CENTS = "approval.self_approve.max_cents";
    /** 提现类单人自批上限默认值：500_000 分 = ¥5000（配置键可调，上限型键 0/负数回落默认）。 */
    static final int DEFAULT_SELF_APPROVE_MAX_CENTS = 500_000;
    /** 金额分级小额阈值（分）：≤500_00=¥500 单节点（财务），大额双节点（节点 min_amount_cents=50001）。 */
    static final long TIER_SMALL_MAX_CENTS = 50_000L;
    /** 提现/余额退款：单人自批上限适用类型（金额未知禁自批、自批金额封顶）。 */
    private static final Set<String> TIERED_MONEY_BIZ_TYPES = Set.of(
            "MERCHANT_WITHDRAW", "LINE_WITHDRAW", "BALANCE_REFUND", "BATCH_ORDER_REFUND");
    /**
     * 日累计防拆单适用类型：分级判定金额 = 当日（上海业务日）同提交人同类型
     * 已提交累计 + 本单，拆多行/多单每笔压在节点门槛下也按累计走严档节点。
     * PULL_OFF（柜机下架，V644 节点 min=20001 分）在此列：单行 ≤¥200 小额自过，
     * 当日累计 >¥200 即经理审批；按提交人累计而非按柜机，跨柜拆行同样计入。
     * 🔴 PULL_OFF 刻意不进 {@link #TIERED_MONEY_BIZ_TYPES}：那组还绑单人自批
     * 上限/金额未知禁自批，下架成本未知走严档经理审批但单人模式（无人可批+
     * 超管+二次确认+理由+审计）口径不变，不因防拆行被卡死。
     */
    private static final Set<String> DAILY_CUMULATIVE_BIZ_TYPES = Set.of(
            "MERCHANT_WITHDRAW", "LINE_WITHDRAW", "BALANCE_REFUND", "PULL_OFF",
            "BATCH_ORDER_REFUND",
            // 仓库盘点差异 ≤¥500 小额自过：不纳日累计则拆多张盘点单逐张自过绕经理审批
            "WAREHOUSE_STOCKTAKE_DIFF");
    /** 业务日时区（日累计防拆单按上海自然日，与项目业务日口径一致）。 */
    private static final ZoneId BIZ_ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * 明确拍板的小额自过白名单（分级判定金额上限，整数分）：柜机下架当日累计
     * ≤¥200（V644 节点 min=20001）、仓库盘点差异当日累计 ≤¥500（V636 节点
     * min=50001）无适用节点时自过。除此之外，资金/系统/禁自审类型无适用节点
     * 一律 fail-closed（见 assertNoApplicableNodeMayAutoApprove）——节点门槛可经
     * 定义 API 调高，若无此收口，把提现/退款等节点 min 调到天价即可让任意金额
     * 静默 APPROVED，绕过 maker-checker 与单人自批上限。白名单上限按种子口径
     * 写死封顶：节点 min 被调高也不能放大自过额度。新增小额自过类型须在此登记
     * 并写明拍板依据，禁止靠「只配大额节点」隐式获得自过。
     */
    private static final Map<String, Long> SMALL_AMOUNT_AUTO_APPROVE_MAX_CENTS = Map.of(
            "PULL_OFF", 20_000L,
            "WAREHOUSE_STOCKTAKE_DIFF", 50_000L);
    /** 带方向的调账类型：start 入参 amountCents 传带符号值（负数=扣减），
     *  分级/日累计按绝对值判定，方向显式落 signed_amount_cents 供展示，
     *  不再靠解析标题反推符号（标题文案一改，负向调账会静默显成正向）。 */
    private static final Set<String> SIGNED_ADJUST_BIZ_TYPES = Set.of(
            "MERCHANT_WALLET_ADJUST", "SETTLEMENT_BILL_ADJUSTMENT");

    /**
     * 系统配置（可选注入）：只读自批上限键。构造器不加参，避免打断既有手工构造点；
     * 未注入（单测）时回落默认上限。SystemConfigService 不依赖本类，无循环依赖。
     */
    private SystemConfigService systemConfigService;

    @Autowired(required = false)
    public void setSystemConfigService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    long selfApproveMaxCents() {
        if (systemConfigService == null) {
            return DEFAULT_SELF_APPROVE_MAX_CENTS;
        }
        return systemConfigService.getPositiveLimit(
                CONFIG_SELF_APPROVE_MAX_CENTS, DEFAULT_SELF_APPROVE_MAX_CENTS);
    }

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
        start(bizType, bizId, submitterId, title, null);
    }

    /**
     * 带金额（整数分）发起：金额驱动节点分级（approval_node.min/max_amount_cents）、
     * 日累计防拆单/拆行（提现/退款/柜机下架，见 DAILY_CUMULATIVE_BIZ_TYPES）与
     * 提现/退款单人自批上限校验。amountCents 为 null 时全部节点适用
     * （fail-safe 走最严节点），存量调用方不传金额行为不变；新调用方（提现/退款/
     * 盘点差异/下架）应传真实金额分。调账类（SIGNED_ADJUST_BIZ_TYPES）传带符号
     * 金额（负数=扣减）：分级按绝对值，方向落 signed_amount_cents 供展示。
     *
     * <p>全部节点均因金额低于其 min 而不适用时，仅白名单小额类型（下架 ≤¥200、
     * 盘点差异 ≤¥500，见 SMALL_AMOUNT_AUTO_APPROVE_MAX_CENTS）与非资金/非系统/
     * 非禁自审的自定义类型可直接 APPROVED 自过并记审计，不建待办——调用方以
     * isInstanceApproved 放行落账。资金/系统/禁自审类型无适用节点（门槛被调高、
     * 金额超全部节点 max 或落在门槛空档）一律 409 fail-closed，绝不静默自过。</p>
     */
    @Transactional
    public void start(String bizType, String bizId, Long submitterId, String title, Long amountCents) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            return;
        }
        String type = bizType.trim();
        String id = bizId.trim();
        boolean signedAdjust = SIGNED_ADJUST_BIZ_TYPES.contains(type);
        if (amountCents != null && amountCents < 0 && !signedAdjust) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批金额（分）不得为负");
        }
        if (amountCents != null && amountCents == Long.MIN_VALUE) {
            // Math.abs(Long.MIN_VALUE) 仍为负，分级金额会登记成负数，必须拒。
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批金额（分）超出有效范围");
        }
        // 调账类入参带符号：amount_cents/effective 恒存绝对值（分级口径不变），
        // 方向单落 signed_amount_cents；其余类型 signed 列恒 null。
        Long gradingAmountCents = amountCents == null ? null : Math.abs(amountCents);
        Long signedAmountCents = signedAdjust ? amountCents : null;
        ApprovalDefinition def = definitionRepository.findByBizType(type).orElse(null);
        if (def == null || Boolean.FALSE.equals(def.getEnabled())) {
            log.debug("approval definition missing/disabled bizType={}", bizType);
            return;
        }
        // 外部82条 8-3：锁定义行再读节点，与 updateDefinition 串行化——改定义要么在
        // 本实例落库前完成（本单按新定义发起），要么等本事务提交后被在途判定拦下。
        def = lockDefinition(def);
        if (Boolean.FALSE.equals(def.getEnabled())) {
            log.debug("approval definition disabled after lock bizType={}", bizType);
            return;
        }
        List<ApprovalNode> nodes = nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId());
        if (nodes.isEmpty()) {
            log.warn("approval definition has no nodes bizType={}", bizType);
            return;
        }
        Long effectiveAmountCents = effectiveAmountCents(type, id, submitterId, gradingAmountCents);
        ApprovalNode first = firstApplicableNode(nodes, effectiveAmountCents);
        // 8-3：本轮提交的定义全量快照（新单/重提落库，在途幂等重入不覆盖）。
        String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);
        String resolvedTitle = title != null && !title.isBlank() ? title.trim() : type + " " + id;

        ApprovalInstance existing = instanceRepository.findByBizTypeAndBizId(type, id).orElse(null);
        if (existing != null) {
            // 锁行后复检状态：approve/reject 不取定义锁，无锁读到的 REJECTED 可能已并发
            // 转 APPROVED，按旧状态重启会覆盖已批准实例并重建待办。
            ApprovalInstance locked = instanceRepository.findByIdForUpdate(existing.getInstanceId()).orElseThrow();
            if (STATUS_PENDING.equals(locked.getStatus()) || STATUS_APPROVED.equals(locked.getStatus())) {
                // 在途/已批准幂等重入只认同参：金额变化被静默忽略会让新金额借旧批准落账。
                if (gradingAmountCents != null
                        && !gradingAmountCents.equals(locked.getAmountCents())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "审批实例已按金额（分）" + locked.getAmountCents()
                                    + " 发起，金额变化须先作废原实例再重新提交");
                }
                if (signedAmountCents != null
                        && !signedAmountCents.equals(locked.getSignedAmountCents())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "审批实例已按带符号金额（分）" + locked.getSignedAmountCents()
                                    + " 发起，金额变化须先作废原实例再重新提交");
                }
                return;
            }
            if (!STATUS_REJECTED.equals(locked.getStatus())
                    && !"CANCELLED".equals(locked.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例状态 " + locked.getStatus() + " 不可重启提交");
            }
            if (first == null) {
                // 锁内复检后确为驳回/作废重提：小额自过先过 fail-closed 收口。
                assertNoApplicableNodeMayAutoApprove(type, def, nodes, effectiveAmountCents);
            }
            // REJECTED / CANCELLED → restart for resubmit
            skipOpenTasks(locked.getInstanceId());
            locked.setDefId(def.getDefId());
            locked.setTitle(resolvedTitle);
            locked.setStatus(STATUS_PENDING);
            locked.setSubmitterId(submitterId);
            // 重提即新一次提交：发起时刻刷新到重提日，日累计按重提日计入
            // （否则昨日驳回今日重提的金额不占今日额度，可借重提拆行绕累计），
            // 待批超时计时亦自重提重新起算。
            locked.setCreatedAt(Instant.now());
            locked.setAmountCents(gradingAmountCents);
            locked.setSignedAmountCents(signedAmountCents);
            locked.setEffectiveAmountCents(effectiveAmountCents);
            locked.setSelfApprovedSingleMode(false);
            // 重提即新一轮提交：按重提时现行定义重新快照，此后推进只读新快照。
            locked.setDefinitionSnapshotJson(definitionSnapshotJson);
            if (first == null) {
                // 金额低于全部节点门槛：小额自过（见 start 金额重载注释）
                locked.setStatus(STATUS_APPROVED);
                locked.setRemark("小额自过：金额低于审批节点门槛");
                locked.setFinishedAt(Instant.now());
                instanceRepository.save(locked);
                auditAutoApprovedSmallAmount(locked);
                return;
            }
            locked.setCurrentNodeSeq(first.getSeq());
            locked.setRemark(null);
            locked.setFinishedAt(null);
            instanceRepository.save(locked);
            // updateById 忽略 null 字段，remark/finishedAt 清不掉：显式 set null（M01）
            instanceRepository.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<ApprovalInstance>lambdaUpdate()
                            .eq(ApprovalInstance::getInstanceId, locked.getInstanceId())
                            .set(ApprovalInstance::getRemark, null)
                            .set(ApprovalInstance::getFinishedAt, null)
                            .set(ApprovalInstance::getAmountCents, gradingAmountCents)
                            .set(ApprovalInstance::getSignedAmountCents, signedAmountCents)
                            .set(ApprovalInstance::getEffectiveAmountCents, effectiveAmountCents)
                            .set(ApprovalInstance::getDefinitionSnapshotJson, definitionSnapshotJson));
            createTasksForNode(locked, first);
            return;
        }

        if (first == null) {
            // 新建小额自过先过 fail-closed 收口再落实例。
            assertNoApplicableNodeMayAutoApprove(type, def, nodes, effectiveAmountCents);
        }
        ApprovalInstance instance = new ApprovalInstance();
        instance.setDefId(def.getDefId());
        instance.setBizType(type);
        instance.setBizId(id);
        instance.setTitle(resolvedTitle);
        instance.setSubmitterId(submitterId);
        instance.setAmountCents(gradingAmountCents);
        instance.setSignedAmountCents(signedAmountCents);
        instance.setEffectiveAmountCents(effectiveAmountCents);
        instance.setSelfApprovedSingleMode(false);
        instance.setDefinitionSnapshotJson(definitionSnapshotJson);
        if (first == null) {
            instance.setStatus(STATUS_APPROVED);
            instance.setCurrentNodeSeq(nodes.get(0).getSeq());
            instance.setRemark("小额自过：金额低于审批节点门槛");
            instance.setFinishedAt(Instant.now());
            instance = instanceRepository.save(instance);
            auditAutoApprovedSmallAmount(instance);
            return;
        }
        instance.setStatus(STATUS_PENDING);
        instance.setCurrentNodeSeq(first.getSeq());
        instance = instanceRepository.save(instance);

        createTasksForNode(instance, first);
    }

    /** 节点金额条件：金额未知（null）全部适用（最严）；min/max 为空表示该侧不限。 */
    static boolean nodeAppliesToAmount(ApprovalNode node, Long effectiveAmountCents) {
        if (effectiveAmountCents == null) {
            return true;
        }
        if (node.getMinAmountCents() != null && effectiveAmountCents < node.getMinAmountCents()) {
            return false;
        }
        return node.getMaxAmountCents() == null || effectiveAmountCents <= node.getMaxAmountCents();
    }

    private static ApprovalNode firstApplicableNode(List<ApprovalNode> nodes, Long effectiveAmountCents) {
        return nodes.stream()
                .filter(n -> nodeAppliesToAmount(n, effectiveAmountCents))
                .findFirst()
                .orElse(null);
    }

    /**
     * 无适用节点时的小额自过收口（fail-closed）：此前 first==null 无条件 APPROVED，
     * 持 ops:approval:config 者经定义 API 把资金类节点 min 调高（validateNodeDto
     * 只校验非负与 min≤max），或把 max 调低/留门槛空档，即可让提现、余额退款、
     * 批量退款等任意金额静默自过，绕过 maker-checker 与单人自批上限。
     *
     * <p>放行条件（同时满足）：判定金额已知、全部节点都是「金额低于其 min」才
     * 不适用（超 max/空档不是小额，一律不自过），且类型在白名单内并在种子上限
     * 内（下架/盘点差异，门槛调高不放大额度），或类型不属资金/系统/禁自审
     * （自定义非资金流程保留原小额自过语义）。其余一律 409，提示管理员恢复
     * 节点门槛覆盖后再提交，绝不静默 APPROVED。</p>
     */
    private static void assertNoApplicableNodeMayAutoApprove(String bizType,
                                                             ApprovalDefinition def,
                                                             List<ApprovalNode> nodes,
                                                             Long effectiveAmountCents) {
        boolean belowEveryNodeMin = effectiveAmountCents != null && nodes.stream().allMatch(
                n -> n.getMinAmountCents() != null && effectiveAmountCents < n.getMinAmountCents());
        Long whitelistMaxCents = SMALL_AMOUNT_AUTO_APPROVE_MAX_CENTS.get(bizType);
        if (belowEveryNodeMin && whitelistMaxCents != null
                && effectiveAmountCents <= whitelistMaxCents) {
            return;
        }
        boolean protectedBizType = MONEY_BIZ_TYPES.contains(bizType)
                || SYSTEM_BIZ_TYPES.contains(bizType)
                || Boolean.TRUE.equals(def.getNoSelfApproval());
        if (belowEveryNodeMin && !protectedBizType) {
            return;
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "审批流节点金额门槛未覆盖本单金额（分级判定金额 " + effectiveAmountCents
                        + " 分无适用节点）: " + bizType
                        + "，已拒绝自动通过，请联系管理员检查审批节点金额门槛配置后再提交");
    }

    /**
     * 分级判定金额：{@link #DAILY_CUMULATIVE_BIZ_TYPES} 按「当日同提交人同类型
     * 累计 + 本单」计，防拆单/拆行绕节点门槛（提现单笔 ≤¥500 但当日累计 >¥500
     * 走大额双节点；下架单行 ≤¥200 但当日累计 >¥200 走经理审批）。累计只算
     * 当日发起、未驳回/未取消（PENDING 待批与 APPROVED 已批/小额自过均计入，
     * 驳回/作废不计）且已登记金额的实例，排除本单自身（重提不重复计）；
     * 金额未知（null）不进累计、判定金额亦为 null 走最严节点（严档不变）。
     * 提交人为空时无法归户，按本单金额计（调用方应传申请人 userId 才能防拆）。
     * 其余类型按本单金额计。
     *
     * <p>并发：先取同类型+同提交人 advisory xact 锁再读累计，锁随调用方事务
     * 提交释放（PULL_OFF 走 startRequiredNewTx 独立事务，实例提交后下一行/
     * 下一任务才读累计）；两笔并发完成不同任务也不能双双读到旧累计自过。
     * 残留：同一事务内以相反顺序发起两种日累计类型理论可死锁（现无此调用方）；
     * 跨日待批/已批未落账实例按发起日计，次日落账不占次日额度。
     */
    private Long effectiveAmountCents(String bizType, String bizId, Long submitterId, Long amountCents) {
        if (amountCents == null) {
            return null;
        }
        if (!DAILY_CUMULATIVE_BIZ_TYPES.contains(bizType) || submitterId == null) {
            return amountCents;
        }
        instanceRepository.lockDailyCumulative(bizType, submitterId);
        Instant dayStart = LocalDate.now(BIZ_ZONE).atStartOfDay(BIZ_ZONE).toInstant();
        long todaySum = instanceRepository.sumAmountCentsBySubmitterSince(
                bizType, submitterId, dayStart, bizId);
        return todaySum + amountCents;
    }

    private void auditAutoApprovedSmallAmount(ApprovalInstance instance) {
        auditService.appendLog(instance.getSubmitterId(), "APPROVAL_AUTO_APPROVED_SMALL_AMOUNT",
                "APPROVAL_INSTANCE", String.valueOf(instance.getInstanceId()),
                "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                        + ",amountCents=" + instance.getAmountCents()
                        + ",effectiveAmountCents=" + instance.getEffectiveAmountCents());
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

    /** 带金额的必须走审批入口，口径同 {@link #startRequired(String, String, Long, String)}。 */
    @Transactional
    public void startRequired(String bizType, String bizId, Long submitterId, String title,
                              Long amountCents) {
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
        start(type, bizId.trim(), submitterId, title, amountCents);
    }

    /**
     * 独立事务发起审批并返回是否已批准（2026-12-25 审查修复）：调用方在自身事务内
     * 未获批准即抛错回滚时（如仓库盘点大额差异过账），同事务发起的审批实例/待办/
     * 审计会被回滚一并抹掉——报「已发起审批」却无单可批、永远过不了账。REQUIRES_NEW
     * 先独立提交审批实例，调用方回滚只回滚自身业务写。内层事务不得触碰调用方已
     * FOR UPDATE 的业务行（本方法只写审批表），避免锁等待。
     *
     * @return true=实例已 APPROVED（含小额自过），调用方可继续落账；false=待审批
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startRequiredNewTx(String bizType, String bizId, Long submitterId,
                                      String title, Long amountCents) {
        startRequired(bizType, bizId, submitterId, title, amountCents);
        return isInstanceApproved(bizType, bizId);
    }

    /**
     * 业务单据提交触发的必达审批发起（如月结调整单）：由业务服务校验单据/金额后内部调用，
     * 不属于后台手动发起，故不受 {@link #startManual} 的 {@link #SYSTEM_BIZ_TYPES} 限制；
     * 但定义缺失/停用/无节点仍 fail-loud（400），不静默留下无审批入口的 PENDING 单据。
     * 已有 PENDING/APPROVED 实例时幂等返回（同 {@link #start}）。
     */
    @Transactional
    public void startBusinessRequired(String bizType, String bizId, Long submitterId, String title,
                                      Long amountCents) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizType 与 bizId 均必填");
        }
        // 与 startManual 同护栏：定义 bizType 建时已归一大写，入参同样归一，
        // 否则小写类型查不到定义误报「定义不存在」；bizId/title 列宽先校验
        // （biz_id VARCHAR(64)、title VARCHAR(160)），超长此前直达 DB 报错 500，
        // 且会连带回滚调用方已落的业务单据。
        String type = bizType.trim().toUpperCase(Locale.ROOT);
        String id = bizId.trim();
        if (id.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "业务单号上限 64 字");
        }
        if (title != null && title.trim().length() > 160) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批标题上限 160 字");
        }
        ApprovalDefinition def = definitionRepository.findByBizType(type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义不存在：" + type));
        if (Boolean.FALSE.equals(def.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义已停用：" + type);
        }
        if (nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义未配置节点：" + type);
        }
        start(type, id, submitterId, title, amountCents);
    }

    /**
     * R9 拍板：后台手动发起审批——让「新建审批流定义」零代码即可用（选定义+填业务单号直接建实例）。
     * 与业务自动触发的 {@link #start} 不同：定义缺失/禁用/无节点必须 fail-loud（400），
     * 而非静默不建；同 bizType+bizId 已有 PENDING/APPROVED 实例时拒绝重复发起。
     * 🔴 仅限非资金自定义类型：{@link #SYSTEM_BIZ_TYPES}（资金/承诺/资产类）与
     * noSelfApproval 定义一律 400——这类实例必须由业务服务校验单据/归属/金额后
     * 自动发起，手动预造会让业务 start() 把预置实例当真批准直接放行。
     */
    @Transactional
    public ApprovalInstance startManual(Long operatorId, String bizType, String bizId, String title) {
        return startManual(operatorId, bizType, bizId, title, null);
    }

    /** 带金额（整数分，绝对值口径同 {@link #start}）的手动发起：待办金额列据此展示，不再只藏在标题里。 */
    @Transactional
    public ApprovalInstance startManual(Long operatorId, String bizType, String bizId, String title,
                                        Long amountCents) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizType 与 bizId 均必填");
        }
        // 定义 bizType 建时已归一大写；手动入参同样归一，防小写资金类型绕过下行名单
        String type = bizType.trim().toUpperCase(Locale.ROOT);
        String id = bizId.trim();
        // 列宽先校验（biz_id VARCHAR(64)、title VARCHAR(160)）：超长此前直达 DB 报错 500。
        if (id.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "业务单号上限 64 字");
        }
        if (title != null && title.trim().length() > 160) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批标题上限 160 字");
        }
        if (SYSTEM_BIZ_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "资金/系统业务审批不可手动发起，请从对应业务页面提交：" + type);
        }
        ApprovalDefinition def = definitionRepository.findByBizType(type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批定义不存在：" + type));
        if (Boolean.TRUE.equals(def.getNoSelfApproval())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "禁自审（资金/承诺类）审批不可手动发起，请从对应业务页面提交：" + type);
        }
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
        start(type, id, operatorId, title, amountCents);
        ApprovalInstance instance = instanceRepository.findByBizTypeAndBizId(type, id).orElseThrow();
        // ADMIN_DEBT 销账：后台手动发起此前零留痕（业务自动 start 的归因在各业务单据侧，
        // 手动发起没有上游单据动作可依，必须在此记发起人）
        auditService.appendLog(operatorId, "APPROVAL_INSTANCE_START_MANUAL", "APPROVAL_INSTANCE",
                String.valueOf(instance.getInstanceId()),
                "bizType=" + type + ",bizId=" + id + ",status=" + instance.getStatus());
        return instance;
    }

    /**
     * 已生效单据的关键字段变更后重开一轮审批（如商户进件换外部商户号）：
     * {@link #start} 对 APPROVED 实例是幂等 no-op（防重试重复发起），不能拿来
     * 给「改号后重新提交」建新一轮——旧 APPROVED 会被误当新号的批准。本方法
     * 是显式 opt-in：仅当现存实例为 APPROVED 时，锁行复核后重置为 PENDING、
     * 跳过残留待办、按首节点重新建任务并记审计；历史已办任务保留。
     * 定义缺失/停用/无节点时 fail-loud 抛 409，绝不让业务单落到「已提交但
     * 无审批实例」的假状态。无金额口径（金额列清空、走最严节点）。
     *
     * @return true=已重开一轮；false=现存实例不是 APPROVED（调用方走 start）
     */
    @Transactional
    public boolean restartAfterApproved(String bizType, String bizId, Long submitterId, String title) {
        if (bizType == null || bizType.isBlank() || bizId == null || bizId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "bizType 与 bizId 均必填");
        }
        String type = bizType.trim();
        String id = bizId.trim();
        ApprovalInstance existing = instanceRepository.findByBizTypeAndBizId(type, id).orElse(null);
        if (existing == null || !STATUS_APPROVED.equals(existing.getStatus())) {
            return false;
        }
        ApprovalDefinition def = definitionRepository.findByBizType(type)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批定义不存在：" + type + "，请联系管理员配置后再提交"));
        if (Boolean.FALSE.equals(def.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批定义已停用：" + type + "，请联系管理员配置后再提交");
        }
        // 外部82条 8-3：同 start，锁定义行后读节点，与改定义串行化。
        def = lockDefinition(def);
        if (Boolean.FALSE.equals(def.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批定义已停用：" + type + "，请联系管理员配置后再提交");
        }
        List<ApprovalNode> nodes = nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId());
        if (nodes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批流未配置审批节点：" + type + "，请联系管理员配置后再提交");
        }
        ApprovalInstance locked = instanceRepository.findByIdForUpdate(existing.getInstanceId())
                .orElseThrow();
        if (!STATUS_APPROVED.equals(locked.getStatus())) {
            return false;
        }
        ApprovalNode first = firstApplicableNode(nodes, null);
        // 重开即新一轮：按现行定义重新快照，覆盖已批准轮次的旧快照。
        String definitionSnapshotJson = encodeDefinitionSnapshot(def, nodes);
        skipOpenTasks(locked.getInstanceId());
        locked.setDefId(def.getDefId());
        locked.setTitle(title != null && !title.isBlank() ? title.trim() : type + " " + id);
        locked.setStatus(STATUS_PENDING);
        locked.setSubmitterId(submitterId);
        locked.setCreatedAt(Instant.now());
        locked.setAmountCents(null);
        locked.setSignedAmountCents(null);
        locked.setEffectiveAmountCents(null);
        locked.setSelfApprovedSingleMode(false);
        locked.setDefinitionSnapshotJson(definitionSnapshotJson);
        locked.setCurrentNodeSeq(first.getSeq());
        locked.setRemark(null);
        locked.setFinishedAt(null);
        instanceRepository.save(locked);
        // updateById 忽略 null 字段，remark/finishedAt/金额清不掉：显式 set null（同 start 重提分支）
        instanceRepository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<ApprovalInstance>lambdaUpdate()
                        .eq(ApprovalInstance::getInstanceId, locked.getInstanceId())
                        .set(ApprovalInstance::getRemark, null)
                        .set(ApprovalInstance::getFinishedAt, null)
                        .set(ApprovalInstance::getAmountCents, null)
                        .set(ApprovalInstance::getSignedAmountCents, null)
                        .set(ApprovalInstance::getEffectiveAmountCents, null)
                        .set(ApprovalInstance::getDefinitionSnapshotJson, definitionSnapshotJson));
        createTasksForNode(locked, first);
        auditService.appendLog(submitterId, "APPROVAL_INSTANCE_RESTART_AFTER_APPROVED",
                "APPROVAL_INSTANCE", String.valueOf(locked.getInstanceId()),
                "bizType=" + type + ",bizId=" + id);
        return true;
    }

    @Transactional
    public void completeApproved(Long actorUserId, String bizType, String bizId, String remark) {
        completeApproved(actorUserId, bizType, bizId, remark, false);
    }

    /**
     * 单人模式自审通道（太严放宽收口）：仅当当前节点可审批人数（排除申请人、且为
     * 有效在职运营）=0、actor==提交人且为超管（ops:admin）、已二次确认并填写理由时，
     * 才允许自批推进；有人可批时维持禁自审（403，不因二次确认放行）。提现/余额退款
     * 自批金额受上限约束（配置 approval.self_approve.max_cents，默认 ¥5000）。
     * 自批记 SELF_APPROVED_SINGLE_MODE 审计并置实例报表标记 self_approved_single_mode。
     * remark 兼作自审理由（存量调用方口径）；新调用方可用六参重载传独立理由。
     */
    @Transactional
    public void completeApproved(Long actorUserId, String bizType, String bizId, String remark,
                                 boolean selfReviewConfirmed) {
        completeApproved(actorUserId, bizType, bizId, remark, selfReviewConfirmed, remark);
    }

    @Transactional
    public void completeApproved(Long actorUserId, String bizType, String bizId, String remark,
                                 boolean selfReviewConfirmed, String selfReviewReason) {
        ApprovalInstance pending = instanceRepository.findPendingByBizTypeAndBizId(bizType, bizId)
                .orElse(null);
        if (pending == null) {
            return;
        }
        ApprovalInstance instance = instanceRepository.findByIdForUpdate(pending.getInstanceId()).orElseThrow();
        if (!STATUS_PENDING.equals(instance.getStatus())) {
            return;
        }
        // 8-3：推进只读发起时快照节点（passRule/下一节点/金额门槛/指派），
        // 定义热改不影响在途单；无快照存量单回退现行定义（见 nodesForInstance）。
        List<ApprovalNode> nodes = nodesForInstance(instance);
        Integer currentSeq = instance.getCurrentNodeSeq();
        // 当前序号无对应节点（存量单定义被改删节点、或快照损坏）：此前 orElse(末节点)
        // 会按错误节点的 passRule 推进、节点全删时更直接越界 500。fail-loud 409，
        // 绝不按错节点放行资金单。
        ApprovalNode current = nodes.stream()
                .filter(n -> currentSeq != null && currentSeq.equals(n.getSeq()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例节点计划异常，当前节点（序号 " + currentSeq
                                + "）不存在，请联系管理员核查审批流配置后重试"));

        List<ApprovalTask> currentTasks = taskRepository.findByInstanceIdAndNodeSeq(
                instance.getInstanceId(), current.getSeq());
        boolean actorHasPending = currentTasks.stream()
                .anyMatch(t -> STATUS_PENDING.equals(t.getStatus())
                        && actorUserId != null
                        && actorUserId.equals(t.getAssigneeUserId()));
        boolean selfReview = resolveSelfReview(actorUserId, instance, currentTasks,
                actorHasPending, selfReviewConfirmed, selfReviewReason, true);
        if (!actorHasPending && !selfReview) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是当前审批节点的处理人");
        }

        Instant now = Instant.now();
        if (selfReview) {
            // 超管自审推进：本人待办（若有）落 APPROVED，他人待办 SKIPPED，不等 ALL 会签。
            for (ApprovalTask task : currentTasks) {
                if (STATUS_PENDING.equals(task.getStatus())) {
                    if (actorUserId.equals(task.getAssigneeUserId())) {
                        task.setStatus(STATUS_APPROVED);
                        task.setRemark(trim(remark));
                    } else {
                        task.setStatus(STATUS_SKIPPED);
                    }
                    task.setActedAt(now);
                    taskRepository.save(task);
                }
            }
            instance.setSelfApprovedSingleMode(true);
            auditSelfReview(actorUserId, instance, current.getSeq(), "APPROVE", selfReviewReason);
            auditIfSameActorConsecutiveNodes(actorUserId, instance, current.getSeq());
            advanceAfterApproval(instance, nodes, remark, now);
            return;
        }
        auditIfSameActorConsecutiveNodes(actorUserId, instance, current.getSeq());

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

        // 接缝审查：同节点任务含历史轮次 SKIPPED/REJECTED（驳回重提、失效补发去重）
        // 时 allMatch(APPROVED) 永假，ALL 会签整单卡死。会签完成判据是本轮无
        // PENDING 待办（历史终态行不阻断，口径同历史 FAILED 不挡闭合）。
        boolean allApproved = currentTasks.stream()
                .noneMatch(t -> STATUS_PENDING.equals(t.getStatus()));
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
        advanceAfterApproval(instance, nodes, remark, now);
    }

    /** 当前节点通过后推进：跳过金额不适用节点找下一节点建任务，否则整单 APPROVED。 */
    private void advanceAfterApproval(ApprovalInstance instance, List<ApprovalNode> nodes,
                                      String remark, Instant now) {
        ApprovalNode next = nodes.stream()
                .filter(n -> n.getSeq() > instance.getCurrentNodeSeq())
                .filter(n -> nodeAppliesToAmount(n, instance.getEffectiveAmountCents()))
                .findFirst()
                .orElse(null);
        if (next != null) {
            instance.setCurrentNodeSeq(next.getSeq());
            instanceRepository.save(instance);
            createTasksForNode(instance, next);
            return;
        }
        instance.setStatus(STATUS_APPROVED);
        instance.setRemark(trim(remark));
        instance.setFinishedAt(now);
        instanceRepository.save(instance);
    }

    boolean isSuperAdmin(Long userId) {
        return userId != null && permissionService.hasPermission(userId, PERM_OPS_ADMIN);
    }

    /**
     * 判定是否走单人模式自审通道。触发条件：actor==提交人，且（该类型禁自审
     * 或 actor 本人无待办——无待办时本就不是处理人，自批必须走本通道）。
     * 非禁自审且本人有待办（如纯知会/非资金回退）走正常审批，不触发。
     *
     * <p>触发后逐项收口：非超管 403；当前节点另有有效可审批人（排除申请人）403
     * 维持禁自审；未二次确认或理由为空 409 提示补确认+理由；提现/退款类金额
     * 未知或超自批上限 409（须补第二审批人或由调用方登记金额）。全部满足才放行。</p>
     */
    private boolean resolveSelfReview(Long actorUserId, ApprovalInstance instance,
                                      List<ApprovalTask> currentTasks, boolean actorHasPending,
                                      boolean selfReviewConfirmed, String selfReviewReason,
                                      boolean approve) {
        if (actorUserId == null || !actorUserId.equals(instance.getSubmitterId())) {
            return false;
        }
        boolean noSelf = MONEY_BIZ_TYPES.contains(instance.getBizType())
                || isNoSelfApprovalEnabled(instance);
        if (!noSelf && actorHasPending) {
            return false;
        }
        if (!isSuperAdmin(actorUserId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "您是该单提交人，禁止自审");
        }
        long otherApprovers = currentTasks.stream()
                .filter(t -> STATUS_PENDING.equals(t.getStatus()))
                .map(ApprovalTask::getAssigneeUserId)
                .filter(id -> id != null && !id.equals(actorUserId))
                .distinct()
                .filter(this::isValidOperator)
                .count();
        if (otherApprovers > 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "您是该单提交人，禁止自审；当前节点另有 " + otherApprovers
                            + " 名可审批人，请由其审批（单人模式自批仅限无人可批时）");
        }
        if (!selfReviewConfirmed || trim(selfReviewReason) == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "单人模式自审须二次确认并填写理由（selfReviewConfirmed=true 且理由必填），"
                            + "自审将记 SELF_APPROVED_SINGLE_MODE 审计并在报表标记");
        }
        if (approve && TIERED_MONEY_BIZ_TYPES.contains(instance.getBizType())) {
            Long amountCents = instance.getAmountCents();
            if (amountCents == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "提现/退款单未登记金额（分），无法校验单人自批上限，禁止自批；"
                                + "请补第二审批人，或由业务侧带金额发起审批后重试");
            }
            long capCents = selfApproveMaxCents();
            // 上限按分级判定金额（当日累计）校验，防拆单多笔自批绕上限
            long judgedCents = instance.getEffectiveAmountCents() == null
                    ? amountCents : Math.max(amountCents, instance.getEffectiveAmountCents());
            if (judgedCents > capCents) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "单人自批金额（当日累计判定）" + judgedCents + " 分超过上限 " + capCents
                                + " 分（配置 " + CONFIG_SELF_APPROVE_MAX_CENTS
                                + "），大额须补第二审批人后由其审批");
            }
        }
        return true;
    }

    /** 有效运营审批人：在职（ACTIVE）且运营号段（消费者/商户账号不算可审批人）。 */
    boolean isValidOperator(Long userId) {
        if (userId == null
                || userId < com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START) {
            return false;
        }
        UserInfo user = userInfoRepository.selectById(userId);
        return user != null && "ACTIVE".equals(user.getStatus());
    }

    private void auditSelfReview(Long actorUserId, ApprovalInstance instance, Integer nodeSeq,
                                 String action, String reason) {
        auditService.appendLog(actorUserId,
                "APPROVE".equals(action) ? "SELF_APPROVED_SINGLE_MODE" : "SELF_REJECTED_SINGLE_MODE",
                "APPROVAL_INSTANCE",
                String.valueOf(instance.getInstanceId()),
                "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                        + ",nodeSeq=" + nodeSeq + ",action=" + action
                        + ",submitterId=" + instance.getSubmitterId()
                        + ",amountCents=" + instance.getAmountCents()
                        + ",reason=" + trim(reason));
    }

    /**
     * 同一人连批双节点留痕标注：actor 已通过本实例任一在先节点、又批当前节点时，
     * 记 APPROVAL_SAME_ACTOR_CONSECUTIVE_NODES 审计（不阻断——小团队双节点同人
     * 是常态，但报表/抽查须能识别双签实际为一人）。
     */
    private void auditIfSameActorConsecutiveNodes(Long actorUserId, ApprovalInstance instance,
                                                  Integer currentSeq) {
        if (actorUserId == null || currentSeq == null || currentSeq <= 1) {
            return;
        }
        for (int seq = currentSeq - 1; seq >= 1; seq--) {
            List<ApprovalTask> prior = taskRepository.findByInstanceIdAndNodeSeq(
                    instance.getInstanceId(), seq);
            if (prior == null || prior.isEmpty()) {
                continue;
            }
            boolean sameActorApprovedPrior = prior.stream()
                    .anyMatch(t -> STATUS_APPROVED.equals(t.getStatus())
                            && actorUserId.equals(t.getAssigneeUserId()));
            if (sameActorApprovedPrior) {
                auditService.appendLog(actorUserId, "APPROVAL_SAME_ACTOR_CONSECUTIVE_NODES",
                        "APPROVAL_INSTANCE", String.valueOf(instance.getInstanceId()),
                        "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                                + ",priorNodeSeq=" + seq + ",currentNodeSeq=" + currentSeq
                                + ",marker=SAME_ACTOR_CONSECUTIVE_NODES");
            }
            return;
        }
    }

    @Transactional
    public void completeRejected(Long actorUserId, String bizType, String bizId, String remark) {
        completeRejected(actorUserId, bizType, bizId, remark, false);
    }

    /** 自审驳回通道，口径同单人模式自批（有人可批维持禁自审）。 */
    @Transactional
    public void completeRejected(Long actorUserId, String bizType, String bizId, String remark,
                                 boolean selfReviewConfirmed) {
        completeRejected(actorUserId, bizType, bizId, remark, selfReviewConfirmed, remark);
    }

    @Transactional
    public void completeRejected(Long actorUserId, String bizType, String bizId, String remark,
                                 boolean selfReviewConfirmed, String selfReviewReason) {
        // 批次2：审批人驳回必须填原因——提交人要能看到为什么被驳回并改单重提；
        // 空原因驳回此前落库 remark=null，单据只剩 REJECTED 状态无从追溯。
        // 先校验原因再查实例：实例已办结时空原因驳回也不能静默返回成功误导调用方。
        if (trim(remark) == null && trim(selfReviewReason) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "驳回原因不能为空");
        }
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
        boolean selfReview = resolveSelfReview(actorUserId, instance, currentTasks,
                actorHasPending, selfReviewConfirmed, selfReviewReason, false);
        if (!actorHasPending && !selfReview) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "您不是当前审批节点的处理人");
        }
        if (selfReview) {
            auditSelfReview(actorUserId, instance, instance.getCurrentNodeSeq(), "REJECT",
                    selfReviewReason);
        }
        // 本人待办（若有）落 REJECTED、他人 SKIPPED；自审无本人待办时全部 SKIPPED + 上方审计。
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
     * 业务单作废时取消其待审批实例（与调用方同事务）：无 PENDING 实例为 no-op
     * （无审批流配置、或实例已 APPROVED/REJECTED/CANCELLED 均不触碰）；有则锁行复核
     * 仍为 PENDING 后跳过全部未办任务，实例落 CANCELLED + finishedAt + 作废理由。
     * 不做处理人校验：作废权限由业务入口（如采购单 ops:procurement:edit）把关，
     * 本方法只收口审批待办，避免作废单在收件箱留僵尸任务。
     */
    /**
     * @return true=已取消待审批或本无待审批实例；false=实例已 APPROVED（撤回不得
     *         误报成功，调用方须拒绝撤回，防解冻与打款分叉）。旧调用方忽略返回值兼容。
     */
    @Transactional
    public boolean cancelPending(Long operatorId, String bizType, String bizId, String reason) {
        ApprovalInstance pending = instanceRepository.findPendingByBizTypeAndBizId(bizType, bizId)
                .orElse(null);
        if (pending == null) {
            return instanceRepository.findByBizTypeAndBizId(bizType, bizId)
                    .map(i -> !"APPROVED".equalsIgnoreCase(i.getStatus()))
                    .orElse(true);
        }
        ApprovalInstance instance = instanceRepository.findByIdForUpdate(pending.getInstanceId())
                .orElse(null);
        if (instance == null) {
            return true;
        }
        if (!STATUS_PENDING.equals(instance.getStatus())) {
            return !"APPROVED".equalsIgnoreCase(instance.getStatus());
        }
        skipOpenTasks(instance.getInstanceId());
        instance.setStatus("CANCELLED");
        instance.setRemark(trim(reason));
        instance.setFinishedAt(Instant.now());
        instanceRepository.save(instance);
        return true;
    }

    /**
     * 顶栏收件箱：待审批为真实 PENDING 任务（超管可见全部待办，普通人仅本人）；
     * 站内消息剔除重复/过期提醒；历史含本人已办与流程进度。
     */
    @Transactional(readOnly = true)
    public ApprovalInboxDto inbox(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<ApprovalTaskDto> tasks = self.listPendingTasks(userId, safeLimit);
        boolean superAdmin = isSuperAdmin(userId);
        long pendingCount = superAdmin
                ? taskRepository.countAllPending()
                : taskRepository.countPendingByAssigneeUserId(userId);
        Set<String> pendingBizKeys = pendingBizKeys(userId, superAdmin);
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

    /** 待办列表：超管（ops:admin）可见全部 PENDING 待办，普通人仅本人待办。 */
    @Transactional(readOnly = true)
    public List<ApprovalTaskDto> listPendingTasks(Long userId, int limit) {
        List<ApprovalTask> tasks = isSuperAdmin(userId)
                ? taskRepository.findAllPending(limit)
                : taskRepository.findPendingByAssigneeUserId(userId, limit);
        return toTaskDtos(tasks == null ? List.of() : tasks, userId);
    }

    @Transactional(readOnly = true)
    public long countPendingTasks(Long userId) {
        return isSuperAdmin(userId)
                ? taskRepository.countAllPending()
                : taskRepository.countPendingByAssigneeUserId(userId);
    }

    /**
     * 超管转派待办：仅 ops:admin；目标须为 ACTIVE 运营用户且非提交人（转派给提交人
     * 等于绕过禁自审，超管自审走二次确认通道）；已办结/非当前节点待办拒绝。
     * 改 assignee 后清 readAt 并通知新处理人，审计 APPROVAL_TASK_REASSIGN 留痕
     * （原/新处理人与原因）。锁序与 complete* 一致：先实例 FOR UPDATE 再任务。
     */
    @Transactional
    public ApprovalTaskDto reassignTask(Long operatorId, Long taskId, Long toUserId, String reason) {
        if (!isSuperAdmin(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅超级管理员可转派审批待办");
        }
        if (taskId == null || toUserId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "taskId 与 toUserId 均必填");
        }
        String trimmedReason = trim(reason);
        if (trimmedReason == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派原因必填");
        }
        if (trimmedReason.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派原因过长（上限 200 字）");
        }
        ApprovalTask probe = taskRepository.selectById(taskId);
        if (probe == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "待办不存在");
        }
        ApprovalInstance instance = instanceRepository.findByIdForUpdate(probe.getInstanceId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "审批实例不存在"));
        ApprovalTask task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "待办不存在"));
        if (!STATUS_PENDING.equals(task.getStatus()) || !STATUS_PENDING.equals(instance.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已办结待办不可转派");
        }
        if (task.getNodeSeq() == null || !task.getNodeSeq().equals(instance.getCurrentNodeSeq())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "非当前节点待办不可转派");
        }
        UserInfo target = userInfoRepository.selectById(toUserId);
        if (target == null || !"ACTIVE".equals(target.getStatus())
                || toUserId < com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "转派目标须为在职（ACTIVE）运营用户");
        }
        if (toUserId.equals(instance.getSubmitterId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "不可转派给提交人（禁自审）；超级管理员自审请走二次确认通道");
        }
        Long fromUserId = task.getAssigneeUserId();
        if (toUserId.equals(fromUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标用户已是该待办处理人");
        }
        boolean alreadyAssignee = taskRepository.findByInstanceIdAndNodeSeq(
                        instance.getInstanceId(), instance.getCurrentNodeSeq()).stream()
                .anyMatch(t -> STATUS_PENDING.equals(t.getStatus())
                        && toUserId.equals(t.getAssigneeUserId()));
        if (alreadyAssignee) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标用户已是当前节点处理人");
        }
        task.setAssigneeUserId(toUserId);
        task.setReadAt(null);
        taskRepository.save(task);
        // updateById 忽略 null 字段，readAt 清不掉：显式 set null（新处理人应为未读）
        taskRepository.update(null, Wrappers.<ApprovalTask>lambdaUpdate()
                .eq(ApprovalTask::getTaskId, taskId)
                .set(ApprovalTask::getReadAt, null));
        auditService.appendLog(operatorId, "APPROVAL_TASK_REASSIGN", "APPROVAL_TASK",
                String.valueOf(taskId),
                "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                        + ",instanceId=" + instance.getInstanceId()
                        + ",nodeSeq=" + task.getNodeSeq()
                        + ",fromUserId=" + fromUserId + ",toUserId=" + toUserId
                        + ",reason=" + trimmedReason);
        notificationService.notifyOpsInApp(
                toUserId,
                "审批提醒：" + instance.getTitle(),
                "节点「" + task.getNodeName() + "」待您处理（已转派）",
                instance.getBizType(),
                instance.getBizId());
        return toTaskDtos(List.of(task), operatorId).get(0);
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

    /**
     * 批量查询待审批实例的当前节点、是否待指定用户处理与指派人姓名（列表页用）。
     * 姓名仅供可见归属（超管/提交人知道待谁处理），不改变禁自审：pendingForUser
     * 仍只认指派给查看者本人的待办，提交人不会因看到姓名获得审批资格。
     */
    public record ApprovalPendingView(String currentNodeName, boolean pendingForUser,
                                      List<String> pendingAssigneeNames,
                                      Long submitterId, boolean selfSubmitted) {
        public ApprovalPendingView(String currentNodeName, boolean pendingForUser,
                                   List<String> pendingAssigneeNames) {
            this(currentNodeName, pendingForUser, pendingAssigneeNames, null, false);
        }

        public ApprovalPendingView(String currentNodeName, boolean pendingForUser) {
            this(currentNodeName, pendingForUser, List.of(), null, false);
        }
    }

    @Transactional(readOnly = true)
    public java.util.Map<String, ApprovalPendingView> pendingViewsForBiz(
            String bizType, java.util.Collection<String> bizIds, Long viewerUserId) {
        if (bizType == null || bizType.isBlank() || bizIds == null || bizIds.isEmpty()) {
            return java.util.Map.of();
        }
        List<ApprovalInstance> instances =
                instanceRepository.findPendingByBizTypeAndBizIds(bizType, bizIds);
        // 先收集各实例当前节点待办指派人，再批量查姓名，避免逐单 N+1 查 user_info。
        Map<String, List<Long>> assigneesByBiz = new java.util.HashMap<>();
        Set<Long> allAssigneeIds = new LinkedHashSet<>();
        for (ApprovalInstance instance : instances) {
            List<Long> assigneeIds = taskRepository.findByInstanceIdAndNodeSeq(
                            instance.getInstanceId(), instance.getCurrentNodeSeq())
                    .stream()
                    .filter(t -> STATUS_PENDING.equals(t.getStatus()))
                    .map(ApprovalTask::getAssigneeUserId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList();
            assigneesByBiz.put(instance.getBizId(), assigneeIds);
            allAssigneeIds.addAll(assigneeIds);
        }
        Map<Long, String> nameById = new java.util.HashMap<>();
        if (!allAssigneeIds.isEmpty()) {
            for (UserInfo user : userInfoRepository.findByUserIdIn(List.copyOf(allAssigneeIds))) {
                nameById.put(user.getUserId(), displayName(user));
            }
        }
        java.util.Map<String, ApprovalPendingView> out = new java.util.HashMap<>();
        for (ApprovalInstance instance : instances) {
            String nodeName = resolveNodeName(instance, instance.getCurrentNodeSeq());
            List<Long> assigneeIds = assigneesByBiz.getOrDefault(instance.getBizId(), List.of());
            boolean forMe = viewerUserId != null && assigneeIds.contains(viewerUserId);
            List<String> names = assigneeIds.stream()
                    .map(id -> nameById.getOrDefault(id, "用户" + id))
                    .toList();
            // 自审判定源头是审批实例 submitter（非单据 operator）：查看者==提交人时前端须二次确认，
            // 服务端仍在 complete* 内复核超管+已确认，这里只透出事实不放行。
            boolean selfSubmitted = viewerUserId != null
                    && viewerUserId.equals(instance.getSubmitterId());
            out.put(instance.getBizId(), new ApprovalPendingView(
                    nodeName, forMe, names, instance.getSubmitterId(), selfSubmitted));
        }
        return out;
    }

    private static String displayName(UserInfo user) {
        if (user.getName() != null && !user.getName().isBlank()) {
            return user.getName().trim();
        }
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname().trim();
        }
        return "用户" + user.getUserId();
    }

    @Transactional(readOnly = true)
    public java.util.Optional<String> instanceStatus(String bizType, String bizId) {
        return instanceRepository.findByBizTypeAndBizId(bizType, bizId)
                .map(ApprovalInstance::getStatus);
    }

    /** 批次2：审批驳回原因回填（实例 REJECTED 时的 remark；其余状态为空）。 */
    @Transactional(readOnly = true)
    public java.util.Optional<String> approvalRejectReason(String bizType, String bizId) {
        return instanceRepository.findByBizTypeAndBizId(bizType, bizId)
                .filter(i -> STATUS_REJECTED.equals(i.getStatus()))
                .map(ApprovalInstance::getRemark)
                .filter(r -> r != null && !r.isBlank());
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
        if (userId == null || taskId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userId 与 taskId 均必填");
        }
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
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userId 必填");
        }
        // 逐条 FOR UPDATE：无上限入参可把单事务拖成千行锁等待，面板场景 15 条足够。
        if (taskIds.size() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "单次批量标已读上限 200 条");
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
        if (bizType.isBlank() || bizType.length() > 32
                || !bizType.matches("[A-Z0-9_]+") ) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "业务类型须为 1-32 位大写字母/数字/下划线");
        }
        if (req.defName() == null || req.defName().isBlank() || req.defName().trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批流名称须为 1-64 字");
        }
        if (req.remark() != null && req.remark().trim().length() > 256) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注上限 256 字");
        }
        if (req.nodes() != null && !req.nodes().isEmpty()) {
            validateNodeDtos(req.nodes());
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
        // 外部82条 8-3：锁定义行与发起实例串行化，在途判定在锁内做，
        // 并发发起要么先落库被计数看到、要么等改定义提交后按新定义发起。
        ApprovalDefinition def = definitionRepository.findByIdForUpdate(defId)
                .orElseGet(() -> definitionRepository.selectById(defId));
        if (def == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审批定义不存在");
        }
        // 节点先全量校验（含空命中拦截）再改定义，避免校验失败时靠事务回滚兜底。
        if (req.nodes() != null) {
            validateNodeDtos(req.nodes());
        }
        long inFlight = instanceRepository.countPendingByDefId(defId);
        // 8-3 全量快照后：带快照的在途单推进只读快照，热改定义只影响新单，
        // 不再拦截；仅无快照存量在途单（迁移回填漏网/滚动期旧副本新建单）
        // 推进仍回退现行定义，对其保留 fail-closed 拦截直至处理完毕。
        long legacyInFlight = inFlight == 0 ? 0
                : instanceRepository.countPendingWithoutSnapshotByDefId(defId);
        if (legacyInFlight > 0) {
            // 无快照在途实例推进会重读当前节点：热改节点（增删/重排/改指派/
            // 改会签规则/改金额门槛）会让在途单按新流程走、甚至跳过复核节点。
            // fail-closed：拒绝结构性变更与放宽禁自审；名称/备注/启停、
            // 收紧禁自审、与现行完全一致的节点保存（前端整表回传）仍可改。
            if (req.nodes() != null && nodePlanDiffers(defId, req.nodes())) {
                // 8-3 审计：拒绝也留痕（独立事务，409 回滚不吞审计），记影响在途单数。
                auditService.appendLogIndependent(operatorId,
                        "APPROVAL_DEF_UPDATE_REJECTED_IN_FLIGHT", APPROVAL_DEF,
                        String.valueOf(defId),
                        "bizType=" + def.getBizType() + ",pendingInstances=" + inFlight
                                + ",legacyPendingWithoutSnapshot=" + legacyInFlight
                                + ",change=nodes");
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该审批流有 " + legacyInFlight + " 笔无快照存量在途审批，暂不可修改审批节点"
                                + "（在途单按发起时流程推进）；请待在途单处理完毕或取消后重试，"
                                + "名称/备注/启停仍可修改");
            }
            if (Boolean.TRUE.equals(def.getNoSelfApproval())
                    && Boolean.FALSE.equals(req.noSelfApproval())
                    && !MONEY_BIZ_TYPES.contains(def.getBizType())) {
                auditService.appendLogIndependent(operatorId,
                        "APPROVAL_DEF_UPDATE_REJECTED_IN_FLIGHT", APPROVAL_DEF,
                        String.valueOf(defId),
                        "bizType=" + def.getBizType() + ",pendingInstances=" + inFlight
                                + ",legacyPendingWithoutSnapshot=" + legacyInFlight
                                + ",change=noSelfApprovalOff");
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该审批流有 " + legacyInFlight + " 笔无快照存量在途审批，暂不可关闭禁自审"
                                + "（会放宽在途单自审口径）；请待在途单处理完毕后重试");
            }
        }
        if (req.defName() != null) {
            // 此前传空名静默保留旧名，前端却报「已保存」；空名明确拒绝。
            if (req.defName().isBlank() || req.defName().trim().length() > 64) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批流名称须为 1-64 字");
            }
            def.setDefName(req.defName().trim());
        }
        if (req.remark() != null && req.remark().trim().length() > 256) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "备注上限 256 字");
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
        // 外部82条 8-3：带快照在途单按发起时快照推进，本次修改只影响新发起单；
        // 无快照存量在途单的结构性变更已在上方 fail-closed 拦截。仍留痕知晓影响面。
        if (inFlight > 0) {
            log.warn("approval definition updated with in-flight instances defId={} bizType={} pending={} legacyWithoutSnapshot={}",
                    defId, def.getBizType(), inFlight, legacyInFlight);
            auditService.appendLog(operatorId, "APPROVAL_DEF_UPDATE_IN_FLIGHT_WARNING", APPROVAL_DEF,
                    String.valueOf(defId),
                    "bizType=" + def.getBizType() + ",pendingInstances=" + inFlight
                            + ",legacyPendingWithoutSnapshot=" + legacyInFlight
                            + ",enabled=" + def.getEnabled()
                            + ",noSelfApproval=" + def.getNoSelfApproval()
                            + ",warning=in-flight instances follow start-time definition snapshot; change applies to new instances only");
        }
        auditService.appendLog(operatorId, "APPROVAL_DEF_UPDATE", APPROVAL_DEF,
                String.valueOf(defId), def.getBizType() + ",pendingInstances=" + inFlight);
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

    /**
     * 外部82条 8-3：锁定义行（调用方须在事务内）。行不存在时回退入参定义——
     * 生产路径定义刚查到必然存在，回退仅为单测 mock 未 stub 行锁查询时不误伤。
     */
    private ApprovalDefinition lockDefinition(ApprovalDefinition def) {
        if (def == null || def.getDefId() == null) {
            return def;
        }
        return definitionRepository.findByIdForUpdate(def.getDefId()).orElse(def);
    }

    /**
     * 外部82条 8-3：入参节点计划与现行节点是否结构不同。比对口径与落库归一一致：
     * 顺序按入参 seq 升序归一 1..n、指派值归一、passRule 缺省 ANY、金额门槛两侧
     * 都 null 时保留被更新节点（按 nodeId 匹配）的存量门槛。完全一致返回 false，
     * 前端整表回传保存不被在途拦截误伤。
     */
    private boolean nodePlanDiffers(Long defId, List<ApprovalNodeDto> nodes) {
        List<ApprovalNode> current = nodeRepository.findByDefIdOrderBySeqAsc(defId);
        if (current == null) {
            current = List.of();
        }
        if (current.size() != nodes.size()) {
            return true;
        }
        Map<Long, ApprovalNode> existingById = current.stream()
                .filter(n -> n.getNodeId() != null)
                .collect(Collectors.toMap(ApprovalNode::getNodeId, n -> n, (a, b) -> a));
        List<ApprovalNodeDto> sorted = new ArrayList<>(nodes);
        sorted.sort(Comparator.comparing(n -> n.seq() == null ? Integer.MAX_VALUE : n.seq()));
        for (int i = 0; i < sorted.size(); i++) {
            ApprovalNodeDto dto = sorted.get(i);
            ApprovalNode cur = current.get(i);
            if (cur.getSeq() == null || cur.getSeq() != i + 1) {
                return true;
            }
            String assigneeType = dto.assigneeType().trim().toUpperCase(Locale.ROOT);
            String passRule = dto.passRule() == null || dto.passRule().isBlank()
                    ? "ANY" : dto.passRule().trim().toUpperCase(Locale.ROOT);
            ApprovalNode matched = dto.nodeId() == null ? null : existingById.get(dto.nodeId());
            Long min = dto.minAmountCents();
            Long max = dto.maxAmountCents();
            if (min == null && max == null && matched != null) {
                min = matched.getMinAmountCents();
                max = matched.getMaxAmountCents();
            }
            if (!Objects.equals(cur.getNodeName(), dto.nodeName().trim())
                    || !Objects.equals(cur.getAssigneeType(), assigneeType)
                    || !Objects.equals(cur.getAssigneeValue(),
                            normalizeAssigneeValue(assigneeType, dto.assigneeValue()))
                    || !Objects.equals(normalizePassRule(cur.getPassRule()), passRule)
                    || !Objects.equals(cur.getMinAmountCents(), min)
                    || !Objects.equals(cur.getMaxAmountCents(), max)) {
                return true;
            }
        }
        return false;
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
                // updateById 跳 null：门槛清一侧须显式清列，否则旧门槛残留。
                if (plan.dto().minAmountCents() != null || plan.dto().maxAmountCents() != null) {
                    nodeRepository.update(null, Wrappers.<ApprovalNode>lambdaUpdate()
                            .eq(ApprovalNode::getNodeId, plan.existing().getNodeId())
                            .set(ApprovalNode::getMinAmountCents, plan.dto().minAmountCents())
                            .set(ApprovalNode::getMaxAmountCents, plan.dto().maxAmountCents()));
                }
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
        node.setAssigneeValue(normalizeAssigneeValue(assigneeType, assigneeValue));
        node.setPassRule(passRule);
        // 金额门槛：入参带了任一侧即按入参落（可清一侧）；两侧都 null 保留存量门槛，
        // 旧客户端不传门槛保存流程图不得把分级静默清掉。
        if (n.minAmountCents() != null || n.maxAmountCents() != null) {
            node.setMinAmountCents(n.minAmountCents());
            node.setMaxAmountCents(n.maxAmountCents());
        }
    }

    private static ApprovalNode buildApprovalNode(Long defId, ApprovalNodeDto n, int seq) {
        ApprovalNode node = new ApprovalNode();
        node.setDefId(defId);
        applyNodeFields(node, n, seq);
        return node;
    }

    private static void validateNodeDto(ApprovalNodeDto n) {
        if (n == null || n.nodeName() == null || n.nodeName().isBlank()
                || n.nodeName().trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "节点名称须为 1-64 字");
        }
        String assigneeType = n.assigneeType() == null ? "" : n.assigneeType().trim().toUpperCase(Locale.ROOT);
        if (!ASSIGNEE_TYPES.contains(assigneeType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "assigneeType 仅支持 PERM/ROLE/DEPT/USER");
        }
        String assigneeValue = n.assigneeValue() == null ? "" : n.assigneeValue().trim();
        if (assigneeValue.isBlank() || assigneeValue.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批人取值须为 1-64 字");
        }
        if ("USER".equals(assigneeType) && !assigneeValue.matches("[0-9]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "节点「" + n.nodeName().trim() + "」指定用户须填用户编号（纯数字）");
        }
        String passRule = n.passRule() == null || n.passRule().isBlank()
                ? "ANY" : n.passRule().trim().toUpperCase(Locale.ROOT);
        if (!PASS_RULES.contains(passRule)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "passRule 仅支持 ANY/ALL");
        }
        if ((n.minAmountCents() != null && n.minAmountCents() < 0)
                || (n.maxAmountCents() != null && n.maxAmountCents() < 0)
                || (n.minAmountCents() != null && n.maxAmountCents() != null
                        && n.minAmountCents() > n.maxAmountCents())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "节点「" + n.nodeName().trim() + "」金额门槛（分）不合法：须非负且下限不大于上限");
        }
    }

    /**
     * 指派值归一：部门键大写（dept_key 种子大写），权限码/角色键小写
     * （perm_code/role_key 种子小写，如 ops:approval:list / finance）。
     * 此前三者一律转大写，管理台保存一次流程图就把 PERM/ROLE 节点改成
     * OPS:APPROVAL:LIST，PostgreSQL 等值比较大小写敏感，之后永远命中 0 人。
     */
    static String normalizeAssigneeValue(String assigneeType, String assigneeValue) {
        String value = assigneeValue == null ? "" : assigneeValue.trim();
        if ("DEPT".equals(assigneeType)) {
            return value.toUpperCase(Locale.ROOT);
        }
        if ("PERM".equals(assigneeType) || "ROLE".equals(assigneeType)) {
            return value.toLowerCase(Locale.ROOT);
        }
        return value;
    }

    /**
     * 节点全量校验：结构 + 重复 nodeId + 空命中拦截。空命中（部门无人/权限码或角色键
     * 写错/指定用户不存在或停用）此前能落库，提交时才发现无审批人、整单卡死或补发超管；
     * 保存时直接拒绝并点名节点。ALL 会签同口径：至少命中 1 人才可保存。
     */
    private void validateNodeDtos(List<ApprovalNodeDto> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "至少配置一个审批节点");
        }
        Set<Long> seenNodeIds = new HashSet<>();
        for (ApprovalNodeDto dto : nodes) {
            validateNodeDto(dto);
            if (dto.nodeId() != null && !seenNodeIds.add(dto.nodeId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "审批节点重复（nodeId=" + dto.nodeId() + "），请刷新后重试");
            }
            ApprovalNode probe = new ApprovalNode();
            probe.setAssigneeType(dto.assigneeType().trim().toUpperCase(Locale.ROOT));
            probe.setAssigneeValue(normalizeAssigneeValue(probe.getAssigneeType(), dto.assigneeValue()));
            if (resolveAssignees(probe).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "节点「" + dto.nodeName().trim() + "」当前命中 0 名有效审批人（"
                                + probe.getAssigneeType() + "=" + probe.getAssigneeValue()
                                + "），请先在部门/角色/权限管理中配置，或改指派后再保存");
            }
        }
    }

    /** 命中预览：管理台编辑指派时实时查人数与姓名，不落库。 */
    @Transactional(readOnly = true)
    public Map<String, Object> previewAssignees(Long operatorId, String assigneeType, String assigneeValue) {
        permissionService.requirePermission(operatorId, PERM_OPS_APPROVAL_CONFIG);
        String type = assigneeType == null ? "" : assigneeType.trim().toUpperCase(Locale.ROOT);
        if (!ASSIGNEE_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "assigneeType 仅支持 PERM/ROLE/DEPT/USER");
        }
        // 与保存校验同口径：超长取值保存必被拒，预览不得只报「命中 0 人」误导排查方向。
        if (assigneeValue != null && assigneeValue.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批人取值须为 1-64 字");
        }
        ApprovalNode probe = new ApprovalNode();
        probe.setAssigneeType(type);
        probe.setAssigneeValue(normalizeAssigneeValue(type, assigneeValue));
        Set<Long> ids = resolveAssignees(probe);
        return Map.of("hitCount", ids.size(), "assigneeNames", assigneeNames(ids));
    }

    /** 命中人姓名（至多 10 人，超出只报人数）。 */
    private List<String> assigneeNames(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Long> capped = ids.stream().limit(10).toList();
        List<UserInfo> users = userInfoRepository.findByUserIdIn(capped);
        if (users == null || users.isEmpty()) {
            return List.of();
        }
        Map<Long, String> nameById = new java.util.HashMap<>();
        for (UserInfo user : users) {
            nameById.put(user.getUserId(), displayName(user));
        }
        return capped.stream().map(id -> nameById.getOrDefault(id, "用户" + id)).toList();
    }

    private ApprovalDefinitionDto toDefinitionDto(ApprovalDefinition def) {
        List<ApprovalNodeDto> nodes = nodeRepository.findByDefIdOrderBySeqAsc(def.getDefId()).stream()
                .map(n -> {
                    Set<Long> hits = resolveAssignees(n);
                    return new ApprovalNodeDto(
                            n.getNodeId(),
                            n.getSeq(),
                            n.getNodeName(),
                            n.getAssigneeType(),
                            n.getAssigneeValue(),
                            n.getPassRule(),
                            n.getMinAmountCents(),
                            n.getMaxAmountCents(),
                            hits.size(),
                            assigneeNames(hits));
                })
                .toList();
        return new ApprovalDefinitionDto(
                def.getDefId(),
                def.getBizType(),
                def.getDefName(),
                !Boolean.FALSE.equals(def.getEnabled()),
                Boolean.TRUE.equals(def.getNoSelfApproval()),
                def.getRemark(),
                nodes,
                instanceRepository.countPendingByDefId(def.getDefId()));
    }

    /**
     * 禁自审判定：优先读实例发起时快照的 noSelfApproval（定义事后开关不改变
     * 在途单口径——关掉禁自审不得放宽已在途单、打开也不追溯卡死已在途知会单）；
     * 无快照存量单回退现行定义列；缺定义/未设按 false，由 MONEY_BIZ_TYPES 兜资金类。
     * 快照损坏时 decode 抛 409 fail-loud，不回退现行定义。
     */
    private boolean isNoSelfApprovalEnabled(ApprovalInstance instance) {
        if (instance == null) {
            return false;
        }
        DefinitionSnapshot snapshot = snapshotOf(instance);
        if (snapshot != null) {
            return Boolean.TRUE.equals(snapshot.noSelfApproval());
        }
        if (instance.getDefId() == null) {
            return false;
        }
        ApprovalDefinition def = definitionRepository.selectById(instance.getDefId());
        return def != null && Boolean.TRUE.equals(def.getNoSelfApproval());
    }

    /** 实例快照（无快照返回 null 走存量兼容；损坏抛 409）。 */
    private DefinitionSnapshot snapshotOf(ApprovalInstance instance) {
        if (instance == null || instance.getDefinitionSnapshotJson() == null
                || instance.getDefinitionSnapshotJson().isBlank()) {
            return null;
        }
        DefinitionSnapshot snapshot = decodeDefinitionSnapshot(instance.getDefinitionSnapshotJson());
        if (instance.getBizType() != null && !instance.getBizType().equals(snapshot.bizType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例定义快照 bizType 与实例不一致（instanceId=" + instance.getInstanceId()
                            + "），请联系管理员核查后重试");
        }
        return snapshot;
    }

    /**
     * 在途实例的节点计划：有快照只读快照节点，无快照存量单回退现行定义节点。
     * 快照节点为空视为损坏 409，绝不回退现行定义。
     */
    private List<ApprovalNode> nodesForInstance(ApprovalInstance instance) {
        DefinitionSnapshot snapshot = snapshotOf(instance);
        if (snapshot == null) {
            List<ApprovalNode> live = nodeRepository.findByDefIdOrderBySeqAsc(instance.getDefId());
            return live == null ? List.of() : live;
        }
        if (snapshot.nodes() == null || snapshot.nodes().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例定义快照无节点（instanceId=" + instance.getInstanceId()
                            + "），请联系管理员核查后重试");
        }
        return snapshot.nodes();
    }

    /** 定义全量快照编码：定义字段 + 全部节点（指派/会签/金额门槛），金额整数分。 */
    static String encodeDefinitionSnapshot(ApprovalDefinition def, List<ApprovalNode> nodes) {
        java.util.Map<String, Object> root = new java.util.LinkedHashMap<>();
        root.put("version", DEFINITION_SNAPSHOT_VERSION);
        root.put("defId", def.getDefId());
        root.put("bizType", def.getBizType());
        root.put("defName", def.getDefName());
        root.put("enabled", def.getEnabled());
        root.put("noSelfApproval", def.getNoSelfApproval());
        root.put("remark", def.getRemark());
        List<java.util.Map<String, Object>> nodeMaps = new ArrayList<>();
        for (ApprovalNode node : nodes) {
            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("nodeId", node.getNodeId());
            m.put("seq", node.getSeq());
            m.put("nodeName", node.getNodeName());
            m.put("assigneeType", node.getAssigneeType());
            m.put("assigneeValue", node.getAssigneeValue());
            m.put("passRule", node.getPassRule());
            m.put("minAmountCents", node.getMinAmountCents());
            m.put("maxAmountCents", node.getMaxAmountCents());
            nodeMaps.add(m);
        }
        root.put("nodes", nodeMaps);
        try {
            return SNAPSHOT_MAPPER.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审批定义快照编码失败 bizType=" + def.getBizType(), e);
        }
    }

    /**
     * 定义快照解码：版本不符/结构损坏一律 409 fail-loud（调用方不得回退现行定义）。
     * 节点按 seq 升序返回；seq 缺失视为损坏。
     */
    static DefinitionSnapshot decodeDefinitionSnapshot(String json) {
        JsonNode root;
        try {
            root = SNAPSHOT_MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例定义快照损坏，请联系管理员核查后重试");
        }
        // 解码校验与 validateNodeDto 同口径：快照决定在途实例的审批人/会签/金额门槛，
        // 重复 seq、非法 passRule、min>max 等损坏值放行会让推进逻辑按错误计划走。
        if (root == null || !root.isObject()
                || !root.path("version").isIntegralNumber()
                || root.path("version").asInt(-1) != DEFINITION_SNAPSHOT_VERSION
                || !root.path("nodes").isArray() || root.path("nodes").isEmpty()
                || !root.path("defId").isIntegralNumber() || root.path("defId").asLong() <= 0
                || textOrNull(root, "bizType") == null || textOrNull(root, "bizType").isBlank()
                || !booleanOrNull(root, "enabled") || !booleanOrNull(root, "noSelfApproval")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "审批实例定义快照版本/结构不支持，请联系管理员核查后重试");
        }
        long defId = root.path("defId").asLong();
        List<ApprovalNode> nodes = new ArrayList<>();
        java.util.Set<Integer> seenSeqs = new java.util.HashSet<>();
        java.util.Set<Long> seenNodeIds = new java.util.HashSet<>();
        for (JsonNode n : root.path("nodes")) {
            String nodeName = textOrNull(n, "nodeName");
            String assigneeType = textOrNull(n, "assigneeType");
            String assigneeValue = textOrNull(n, "assigneeValue");
            String passRule = textOrNull(n, "passRule");
            Long minCents = integralOrNull(n, "minAmountCents");
            Long maxCents = integralOrNull(n, "maxAmountCents");
            boolean amountsValid = (n.path("minAmountCents").isNull() || minCents != null)
                    && (n.path("maxAmountCents").isNull() || maxCents != null)
                    && (minCents == null || minCents >= 0)
                    && (maxCents == null || maxCents >= 0)
                    && (minCents == null || maxCents == null || minCents <= maxCents);
            if (!n.isObject()
                    || !n.path("seq").isIntegralNumber() || n.path("seq").asInt() <= 0
                    || !seenSeqs.add(n.path("seq").asInt())
                    || !n.path("nodeId").isIntegralNumber() || n.path("nodeId").asLong() <= 0
                    || !seenNodeIds.add(n.path("nodeId").asLong())
                    || nodeName == null || nodeName.isBlank() || nodeName.trim().length() > 64
                    || assigneeType == null
                    || !ASSIGNEE_TYPES.contains(assigneeType.trim().toUpperCase(Locale.ROOT))
                    || assigneeValue == null || assigneeValue.isBlank()
                    || assigneeValue.trim().length() > 64
                    || (passRule != null && !passRule.isBlank()
                            && !PASS_RULES.contains(passRule.trim().toUpperCase(Locale.ROOT)))
                    || !amountsValid) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "审批实例定义快照节点损坏，请联系管理员核查后重试");
            }
            ApprovalNode node = new ApprovalNode();
            node.setNodeId(n.path("nodeId").asLong());
            node.setDefId(defId);
            node.setSeq(n.path("seq").asInt());
            node.setNodeName(nodeName);
            node.setAssigneeType(assigneeType.trim().toUpperCase(Locale.ROOT));
            node.setAssigneeValue(assigneeValue);
            node.setPassRule(passRule == null || passRule.isBlank()
                    ? "ANY" : passRule.trim().toUpperCase(Locale.ROOT));
            node.setMinAmountCents(minCents);
            node.setMaxAmountCents(maxCents);
            nodes.add(node);
        }
        nodes.sort(Comparator.comparing(ApprovalNode::getSeq));
        return new DefinitionSnapshot(
                defId,
                textOrNull(root, "bizType"),
                textOrNull(root, "defName"),
                root.path("enabled").isBoolean() ? root.path("enabled").asBoolean() : null,
                root.path("noSelfApproval").isBoolean() ? root.path("noSelfApproval").asBoolean() : null,
                textOrNull(root, "remark"),
                nodes);
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isTextual() ? v.asText() : null;
    }

    /** 字段为布尔或 JSON null/缺失才合法；字符串 "true" 等损坏值不降级为 null。 */
    private static boolean booleanOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isBoolean() || v.isNull() || v.isMissingNode();
    }

    private static Long integralOrNull(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isIntegralNumber() ? v.asLong() : null;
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
        if (assignees.isEmpty() && money) {
            // 太严放宽：节点审批人为空/只剩提交人时不再直接卡死提交——先补发给超管
            // （排除提交人，超管可见全部待办且可转派）；无其他超管且提交人本人是超管时
            // 即单人模式，任务派给提交人本人，审批时强制二次确认+理由+上限+审计标记
            // （resolveSelfReview 收口，不是无条件自审）。两者皆无才 fail-closed。
            Set<Long> superAdmins = superAdminIds();
            superAdmins.remove(instance.getSubmitterId());
            if (!superAdmins.isEmpty()) {
                log.warn("approval node assignees empty, reissue to super admins bizType={} bizId={} node={} supers={}",
                        bizType, instance.getBizId(), node.getNodeName(), superAdmins);
                assignees.addAll(superAdmins);
                auditService.appendLog(instance.getSubmitterId(), "APPROVAL_TASK_REISSUE_SUPER_ADMIN",
                        "APPROVAL_INSTANCE", String.valueOf(instance.getInstanceId()),
                        "bizType=" + bizType + ",bizId=" + instance.getBizId()
                                + ",nodeSeq=" + node.getSeq() + ",toUserIds=" + superAdmins
                                + ",reason=node assignees empty or submitter only");
            } else if (instance.getSubmitterId() != null && isSuperAdmin(instance.getSubmitterId())) {
                log.warn("single-mode approval: sole approver is super-admin submitter bizType={} bizId={} node={}",
                        bizType, instance.getBizId(), node.getNodeName());
                assignees.add(instance.getSubmitterId());
                auditService.appendLog(instance.getSubmitterId(), "APPROVAL_SINGLE_MODE_TASK",
                        "APPROVAL_INSTANCE", String.valueOf(instance.getInstanceId()),
                        "bizType=" + bizType + ",bizId=" + instance.getBizId()
                                + ",nodeSeq=" + node.getSeq()
                                + ",reason=no other approver, self-approve requires confirmation");
            }
        }
        if (assignees.isEmpty() && instance.getSubmitterId() != null && !money) {
            // 非资金/纯知会（如商户调账已执行知会）回退提交人确认，绝不阻断已落账业务。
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

    /** 全部超管（ops:admin）有效运营账号 id。 */
    Set<Long> superAdminIds() {
        List<Long> ids = permissionRepository.findUserIdsByPermCode(PERM_OPS_ADMIN);
        Set<Long> out = new LinkedHashSet<>();
        if (ids == null || ids.isEmpty()) {
            return out;
        }
        // 批次1：停用超管不进补发/升级名单，否则单子派给登不进系统的人卡死。
        // 一次 findByUserIdIn 批量取状态，避免逐 id selectById 的 N+1。
        List<Long> candidates = ids.stream()
                .filter(id -> id != null
                        && id >= com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START)
                .distinct()
                .toList();
        if (candidates.isEmpty()) {
            return out;
        }
        List<UserInfo> users = userInfoRepository.findByUserIdIn(candidates);
        if (users == null) {
            return out;
        }
        for (UserInfo u : users) {
            if (u != null && u.getUserId() != null && "ACTIVE".equals(u.getStatus())
                    && candidates.contains(u.getUserId())) {
                out.add(u.getUserId());
            }
        }
        return out;
    }

    /**
     * 指派人失效定时扫描补发（ApprovalTimeoutScheduler 周期调用，覆盖全部 bizType）：
     * PENDING 待办处理人已离职/禁用/删除/消费者号段，或禁自审单误派给提交人且另有
     * 可审批人时，按节点当前配置重解析审批人补发；无配置审批人则补发超管（排除提交人）；
     * 仍无人且提交人是超管则转单人模式派给提交人；目标已在同节点待办中则失效任务
     * 置 SKIPPED 去重。每次补发记 APPROVAL_TASK_REISSUE_INVALID_ASSIGNEE 审计并通知
     * 新处理人。无任何可补发对象时保留原待办（超管收件箱可见、可手动转派，超时卡兜底）。
     *
     * @return 本轮实际补发/去重条数
     */
    @Transactional
    public int repairInvalidPendingAssignees() {
        List<ApprovalTask> pending = taskRepository.findPendingBatch(500);
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        int repaired = 0;
        Map<Long, ApprovalInstance> lockedInstances = new java.util.HashMap<>();
        for (ApprovalTask probe : pending) {
            ApprovalInstance instance = lockedInstances.computeIfAbsent(probe.getInstanceId(),
                    id -> instanceRepository.findByIdForUpdate(id).orElse(null));
            if (instance == null || !STATUS_PENDING.equals(instance.getStatus())
                    || probe.getNodeSeq() == null
                    || !probe.getNodeSeq().equals(instance.getCurrentNodeSeq())) {
                continue;
            }
            ApprovalTask task = taskRepository.findByIdForUpdate(probe.getTaskId()).orElse(null);
            if (task == null || !STATUS_PENDING.equals(task.getStatus())) {
                continue;
            }
            boolean noSelf = MONEY_BIZ_TYPES.contains(instance.getBizType())
                    || isNoSelfApprovalEnabled(instance);
            List<ApprovalTask> nodeTasks = taskRepository.findByInstanceIdAndNodeSeq(
                    instance.getInstanceId(), instance.getCurrentNodeSeq());
            Set<Long> otherValidAssignees = new LinkedHashSet<>();
            for (ApprovalTask t : nodeTasks) {
                if (STATUS_PENDING.equals(t.getStatus())
                        && !t.getTaskId().equals(task.getTaskId())
                        && isValidOperator(t.getAssigneeUserId())
                        && !t.getAssigneeUserId().equals(instance.getSubmitterId())) {
                    otherValidAssignees.add(t.getAssigneeUserId());
                }
            }
            boolean assigneeInvalid = !isValidOperator(task.getAssigneeUserId());
            boolean assigneeIsSubmitter = noSelf
                    && task.getAssigneeUserId() != null
                    && task.getAssigneeUserId().equals(instance.getSubmitterId())
                    && !otherValidAssignees.isEmpty();
            if (!assigneeInvalid && !assigneeIsSubmitter) {
                continue;
            }
            // 补发目标：节点配置重解析 → 超管 → 单人模式提交人（超管）；均排除提交人
            // （单人模式除外）与已在同节点待办中的人。
            Set<Long> alreadyAssignee = new LinkedHashSet<>(otherValidAssignees);
            Long target = null;
            // 8-3：补发按发起时快照节点的指派重解析，定义热改不改在途补发目标；
            // 无快照存量单回退现行定义。快照损坏只跳过本单，不中断整批扫描。
            ApprovalNode node;
            try {
                node = nodesForInstance(instance).stream()
                        .filter(n -> instance.getCurrentNodeSeq().equals(n.getSeq()))
                        .findFirst().orElse(null);
            } catch (ResponseStatusException e) {
                log.warn("repair assignees skipped, snapshot broken instanceId={} reason={}",
                        instance.getInstanceId(), e.getReason());
                continue;
            }
            if (node != null) {
                for (Long candidate : resolveAssignees(node)) {
                    if (isValidOperator(candidate)
                            && !candidate.equals(instance.getSubmitterId())
                            && !alreadyAssignee.contains(candidate)) {
                        target = candidate;
                        break;
                    }
                }
            }
            if (target == null) {
                for (Long candidate : superAdminIds()) {
                    if (!candidate.equals(instance.getSubmitterId())
                            && !alreadyAssignee.contains(candidate)) {
                        target = candidate;
                        break;
                    }
                }
            }
            Long fromUserId = task.getAssigneeUserId();
            if (target == null && !otherValidAssignees.isEmpty()) {
                // 同节点已有有效处理人：失效任务直接去重跳过，不重复派单。
                task.setStatus(STATUS_SKIPPED);
                task.setActedAt(Instant.now());
                taskRepository.save(task);
                auditReissue(instance, task, fromUserId, null, "dedupe: other approver pending");
                repaired++;
                continue;
            }
            if (target == null && instance.getSubmitterId() != null
                    && isSuperAdmin(instance.getSubmitterId())
                    && !instance.getSubmitterId().equals(fromUserId)) {
                target = instance.getSubmitterId();
            }
            if (target == null || target.equals(fromUserId)) {
                continue;
            }
            task.setAssigneeUserId(target);
            task.setReadAt(null);
            taskRepository.save(task);
            taskRepository.update(null, Wrappers.<ApprovalTask>lambdaUpdate()
                    .eq(ApprovalTask::getTaskId, task.getTaskId())
                    .set(ApprovalTask::getReadAt, null));
            auditReissue(instance, task, fromUserId, target,
                    assigneeIsSubmitter ? "assignee is submitter" : "assignee invalid");
            notificationService.notifyOpsInApp(target,
                    "审批提醒：" + instance.getTitle(),
                    "节点「" + task.getNodeName() + "」待您处理（原处理人失效已补发）",
                    instance.getBizType(), instance.getBizId());
            repaired++;
        }
        return repaired;
    }

    private void auditReissue(ApprovalInstance instance, ApprovalTask task, Long fromUserId,
                              Long toUserId, String reason) {
        auditService.appendLog(toUserId, "APPROVAL_TASK_REISSUE_INVALID_ASSIGNEE",
                "APPROVAL_TASK", String.valueOf(task.getTaskId()),
                "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                        + ",instanceId=" + instance.getInstanceId()
                        + ",nodeSeq=" + task.getNodeSeq()
                        + ",fromUserId=" + fromUserId + ",toUserId=" + toUserId
                        + ",reason=" + reason);
    }

    /**
     * 48h 超时升级通知超管（ApprovalTimeoutScheduler 周期调用）：节点等待 ≥48h 的
     * PENDING 待办逐条通知全部超管（可转派/督办），task.escalated_at 落标防周期
     * 扫描重复刷屏；转派不清除标记（超管已介入）。返回本轮新升级待办条数。
     */
    @Transactional
    public int escalateOverdueToSuperAdmins(Instant now) {
        Instant cutoff = now.minus(java.time.Duration.ofHours(48));
        List<ApprovalTask> overdue = taskRepository.findPendingCreatedBefore(cutoff, 500);
        if (overdue == null || overdue.isEmpty()) {
            return 0;
        }
        Set<Long> superAdmins = superAdminIds();
        if (superAdmins.isEmpty()) {
            return 0;
        }
        // 批量预取在途实例（原循环内 instanceRepository.findById 逐条查 = N+1；铁律 88②）
        java.util.Set<Long> instanceIds = new java.util.HashSet<>();
        for (ApprovalTask probe : overdue) {
            if (probe.getInstanceId() != null) {
                instanceIds.add(probe.getInstanceId());
            }
        }
        Map<Long, ApprovalInstance> instanceById = new java.util.HashMap<>();
        if (!instanceIds.isEmpty()) {
            for (ApprovalInstance inst : instanceRepository.selectBatchIds(instanceIds)) {
                instanceById.put(inst.getInstanceId(), inst);
            }
        }
        int escalated = 0;
        for (ApprovalTask probe : overdue) {
            if (probe.getEscalatedAt() != null) {
                continue;
            }
            ApprovalTask task = taskRepository.findByIdForUpdate(probe.getTaskId()).orElse(null);
            if (task == null || !STATUS_PENDING.equals(task.getStatus())
                    || task.getEscalatedAt() != null) {
                continue;
            }
            ApprovalInstance instance = instanceById.get(task.getInstanceId());
            if (instance == null || !STATUS_PENDING.equals(instance.getStatus())) {
                continue;
            }
            task.setEscalatedAt(now);
            taskRepository.save(task);
            for (Long superAdminId : superAdmins) {
                if (superAdminId.equals(task.getAssigneeUserId())) {
                    continue;
                }
                notificationService.notifyOpsInApp(superAdminId,
                        "审批超时升级：" + instance.getTitle(),
                        "节点「" + task.getNodeName() + "」已等待超过 48 小时，处理人="
                                + task.getAssigneeUserId() + "，请督办或转派",
                        instance.getBizType(), instance.getBizId());
            }
            auditService.appendLog(null, "APPROVAL_TIMEOUT_ESCALATED_SUPER_ADMIN",
                    "APPROVAL_TASK", String.valueOf(task.getTaskId()),
                    "bizType=" + instance.getBizType() + ",bizId=" + instance.getBizId()
                            + ",instanceId=" + instance.getInstanceId()
                            + ",nodeSeq=" + task.getNodeSeq()
                            + ",assigneeUserId=" + task.getAssigneeUserId()
                            + ",superAdminIds=" + superAdmins);
            escalated++;
        }
        return escalated;
    }

    /** 可见待办（超管全部/普通人本人）的 bizType|bizId，用于站内信去重。 */
    private Set<String> pendingBizKeys(Long userId, boolean superAdmin) {
        List<ApprovalTask> tasks = superAdmin
                ? taskRepository.findAllPending(100)
                : taskRepository.findPendingByAssigneeUserId(userId, 100);
        if (tasks == null || tasks.isEmpty()) {
            return Set.of();
        }
        Set<String> keys = new HashSet<>();
        // 批量预取实例（原 computeIfAbsent 内逐条 findById = N+1；铁律 88②）
        java.util.Set<Long> instanceIds = new java.util.HashSet<>();
        for (ApprovalTask task : tasks) {
            if (task.getInstanceId() != null) {
                instanceIds.add(task.getInstanceId());
            }
        }
        Map<Long, ApprovalInstance> instanceById = new java.util.HashMap<>();
        if (!instanceIds.isEmpty()) {
            for (ApprovalInstance inst : instanceRepository.selectBatchIds(instanceIds)) {
                instanceById.put(inst.getInstanceId(), inst);
            }
        }
        for (ApprovalTask task : tasks) {
            if (task.getInstanceId() == null) {
                continue;
            }
            ApprovalInstance instance = instanceById.get(task.getInstanceId());
            if (instance != null) {
                String key = bizKey(instance.getBizType(), instance.getBizId());
                if (key != null) {
                    keys.add(key);
                }
            }
        }
        return keys;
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
        // 归一后查询：兼容此前被转成大写落库的 PERM/ROLE 节点，存量行无需迁移即自愈。
        String normalized = normalizeAssigneeValue(type, value);
        if ("PERM".equals(type)) {
            List<Long> found = permissionRepository.findUserIdsByPermCode(normalized);
            if (found != null) {
                ids.addAll(found);
            }
        } else if ("ROLE".equals(type)) {
            List<Long> found = permissionRepository.findUserIdsByRoleKey(normalized);
            if (found != null) {
                ids.addAll(found);
            }
        } else if ("DEPT".equals(type)) {
            List<Long> found = userDepartmentRepository.findUserIdsByDeptKey(normalized);
            if (found != null) {
                ids.addAll(found);
            }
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

    /**
     * 待办展示金额（分）：实例 amount_cents 是分级口径的绝对值；商户调账/月结调整
     * 本身带方向，展示须还原符号（扣减显负数）。方向以发起侧显式登记的
     * signed_amount_cents 为准（V656），标题文案改动不再影响符号。
     * 仅存量实例（signed 列为 null，含发起时未登记金额的老单）才回退标题解析兜底。
     * 非调整类且未登记金额仍为 null（前端显 —，不猜）。
     */
    static Long displayAmountCents(ApprovalInstance instance) {
        if (instance == null) {
            return null;
        }
        String type = instance.getBizType() == null ? "" : instance.getBizType();
        boolean signedAdjust = SIGNED_ADJUST_BIZ_TYPES.contains(type);
        Long amount = instance.getAmountCents();
        if (!signedAdjust) {
            return amount;
        }
        if (instance.getSignedAmountCents() != null) {
            return instance.getSignedAmountCents();
        }
        Long titleCents = parseTitleAmountCents(instance.getTitle());
        if (amount == null) {
            return titleCents;
        }
        return titleCents != null && titleCents < 0 ? -Math.abs(amount) : amount;
    }

    /**
     * 解析调整类标题中的带符号金额（元→分）。标题构造固定为尾部金额段：
     * 调账「商户调账 {商户名} ¥-12.34」、月结「月结调整 {单号} 商户={id} 调整=-12.34元」。
     * 必须锚定标题结尾取最后一段：商户名/单号里可以含「¥-999」「调整=-888」字样，
     * 取首个匹配会把名字里的金额当真金额、符号随之误判（扣减显成增加）。
     * 仅存量实例（signed_amount_cents 为 null）走此兜底：以 amountCents 绝对值为
     * 幅度、只从这里取符号；存量未登记金额时这里的带符号值即展示值。
     * 新单方向已显式落 signed_amount_cents，不依赖标题字符串。
     */
    static Long parseTitleAmountCents(String title) {
        if (title == null || title.isBlank()) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\s(?:¥|调整=)(-?\\d+(?:\\.\\d+)?)(?:元)?\\s*$")
                .matcher(title);
        if (!m.find()) {
            return null;
        }
        try {
            // 元→分统一走 YuanFen（scale>2 拒止，不静默四舍五入；铁律 S3-3b 单源）
            return com.aicabinet.trade.util.YuanFen.toCents(new java.math.BigDecimal(m.group(1)));
        } catch (ArithmeticException | IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 批量组装待办 DTO：assigneeNames 为该任务所在节点全部 PENDING 处理人姓名
     * （姓名批量查 user_info，避免逐条 N+1）；assignedToMe/selfSubmitted 相对 viewer。
     */
    private List<ApprovalTaskDto> toTaskDtos(List<ApprovalTask> tasks, Long viewerUserId) {
        if (tasks == null || tasks.isEmpty()) {
            return List.of();
        }
        // 批量预取实例（原循环内 findById = N+1，待办列表 100 条即 100 次查库；铁律 88②）
        java.util.Set<Long> instanceIds = new java.util.HashSet<>();
        for (ApprovalTask task : tasks) {
            if (task.getInstanceId() != null) {
                instanceIds.add(task.getInstanceId());
            }
        }
        Map<Long, ApprovalInstance> instanceById = new java.util.HashMap<>();
        if (!instanceIds.isEmpty()) {
            for (ApprovalInstance inst : instanceRepository.selectBatchIds(instanceIds)) {
                instanceById.put(inst.getInstanceId(), inst);
            }
        }
        // 当前节点全部处理人：按 (instanceId,nodeSeq) 去重查询同节点待办
        Map<String, List<Long>> assigneeIdsByNode = new java.util.HashMap<>();
        Set<Long> allAssigneeIds = new LinkedHashSet<>();
        for (ApprovalTask task : tasks) {
            String nodeKey = task.getInstanceId() + "|" + task.getNodeSeq();
            if (assigneeIdsByNode.containsKey(nodeKey)) {
                continue;
            }
            List<Long> ids = List.of();
            if (task.getInstanceId() != null && task.getNodeSeq() != null) {
                List<ApprovalTask> nodeTasks = taskRepository.findByInstanceIdAndNodeSeq(
                        task.getInstanceId(), task.getNodeSeq());
                if (nodeTasks != null) {
                    ids = nodeTasks.stream()
                            .filter(t -> STATUS_PENDING.equals(t.getStatus()))
                            .map(ApprovalTask::getAssigneeUserId)
                            .filter(Objects::nonNull)
                            .distinct()
                            .toList();
                }
            }
            if (ids.isEmpty() && task.getAssigneeUserId() != null) {
                ids = List.of(task.getAssigneeUserId());
            }
            assigneeIdsByNode.put(nodeKey, ids);
            allAssigneeIds.addAll(ids);
        }
        // 批次2 纯 ID 回填：提交人姓名与处理人姓名同批 IN 查询，不逐单 N+1。
        for (ApprovalInstance inst : instanceById.values()) {
            if (inst.getSubmitterId() != null) {
                allAssigneeIds.add(inst.getSubmitterId());
            }
        }
        Map<Long, String> nameById = new java.util.HashMap<>();
        if (!allAssigneeIds.isEmpty()) {
            List<UserInfo> users = userInfoRepository.findByUserIdIn(List.copyOf(allAssigneeIds));
            if (users != null) {
                for (UserInfo user : users) {
                    nameById.put(user.getUserId(), displayName(user));
                }
            }
        }
        List<ApprovalTaskDto> out = new ArrayList<>();
        for (ApprovalTask task : tasks) {
            ApprovalInstance instance = instanceById.get(task.getInstanceId());
            String bizType = instance != null ? instance.getBizType() : "";
            String bizId = instance != null ? instance.getBizId() : "";
            String title = displayApprovalTitle(
                    instance != null ? instance.getBizType() : "",
                    instance != null ? instance.getBizId() : "",
                    instance != null ? instance.getTitle() : "");
            Long submitterId = instance != null ? instance.getSubmitterId() : null;
            List<String> assigneeNames = assigneeIdsByNode
                    .getOrDefault(task.getInstanceId() + "|" + task.getNodeSeq(), List.of()).stream()
                    .map(id -> nameById.getOrDefault(id, "用户" + id))
                    .toList();
            out.add(new ApprovalTaskDto(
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
                    task.getReadAt(),
                    assigneeNames,
                    submitterId,
                    submitterId == null ? null
                            : nameById.getOrDefault(submitterId, "用户" + submitterId),
                    viewerUserId != null && viewerUserId.equals(task.getAssigneeUserId()),
                    viewerUserId != null && viewerUserId.equals(submitterId),
                    displayAmountCents(instance),
                    instance != null && Boolean.TRUE.equals(instance.getSelfApprovedSingleMode())));
        }
        return out;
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
            currentNodeName = resolveNodeName(instance, instance.getCurrentNodeSeq());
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
                buildProgressText(myStatus, myNode, instanceStatus, currentNodeName)
                        + (instance != null && Boolean.TRUE.equals(instance.getSelfApprovedSingleMode())
                                ? "· 单人自批" : ""),
                actionPath(bizType, bizId),
                actedAt,
                displayAmountCents(instance),
                instance != null && Boolean.TRUE.equals(instance.getSelfApprovedSingleMode()));
    }

    /** 当前节点名展示：有快照读快照节点名（定义改名不串在途展示），无快照回退现行定义；快照损坏不阻断列表展示。 */
    private String resolveNodeName(ApprovalInstance instance, Integer nodeSeq) {
        if (instance == null || nodeSeq == null) {
            return null;
        }
        try {
            DefinitionSnapshot snapshot = snapshotOf(instance);
            if (snapshot != null) {
                return snapshot.nodes().stream()
                        .filter(n -> nodeSeq.equals(n.getSeq()))
                        .findFirst()
                        .map(ApprovalNode::getNodeName)
                        .orElse(null);
            }
        } catch (ResponseStatusException e) {
            log.warn("resolve node name snapshot broken instanceId={}", instance.getInstanceId());
            return null;
        }
        return resolveNodeName(instance.getDefId(), nodeSeq);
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
        String type = bizType == null ? "" : bizType.trim();
        String id = bizId == null ? "" : bizId.trim();
        String encodedId = java.net.URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
        // 无独立业务页的类型落审批待办页并带 bizType/bizId 定位；注意 /approvals 是
        // 审批流配置页（ops:approval:config），待办页是 /approval-inbox（ops:approval:list），
        // 此前落 /approvals 会把审批人送到配置页或判无权限。
        String inboxPath = id.isEmpty() || type.isEmpty()
                ? "/approval-inbox"
                : "/approval-inbox?bizType="
                        + java.net.URLEncoder.encode(type, java.nio.charset.StandardCharsets.UTF_8)
                        + "&bizId=" + encodedId;
        return switch (type) {
            // 🔴 采购单必须给拆分后的子页 `/warehouse/procurement`（menu.ts 精确匹配）；
            //   定位参数与前端 OpsApprovalInbox 回退口径一致用 keyword（后端 q 纯数字精确匹配单号）。
            case "PURCHASE_ORDER" -> id.isEmpty()
                    ? "/warehouse/procurement?tab=purchase"
                    : "/warehouse/procurement?tab=purchase&keyword=" + encodedId;
            case "MERCHANT_WITHDRAW" -> id.isEmpty()
                    ? "/merchant-withdraw?tab=withdraws"
                    : "/merchant-withdraw?tab=withdraws&requestId=" + encodedId;
            case "LINE_WITHDRAW" -> id.isEmpty()
                    ? "/line-managers?tab=withdraws"
                    : "/line-managers?tab=withdraws&requestId=" + encodedId;
            case "BALANCE_REFUND" -> id.isEmpty()
                    ? "/balance-refunds"
                    : "/balance-refunds?status=ALL&keyword=" + encodedId;
            case "MERCHANT_WALLET_ADJUST" -> id.isEmpty()
                    ? "/merchant-withdraw?tab=adjust"
                    : "/merchant-withdraw?tab=adjust&bizId=" + encodedId;
            case "MERCHANT_ONBOARD" -> id.isEmpty()
                    ? "/merchant-onboarding"
                    : "/merchant-onboarding?onboardingId=" + encodedId;
            // 仓库手工入库审批跳「库存与盘点」子页并带单号（页面未消费时至少不丢定位信息）
            case "WAREHOUSE_INBOUND" -> id.isEmpty()
                    ? "/warehouse/stock"
                    : "/warehouse/stock?bizId=" + encodedId;
            // 盘盈/盘亏/盘点差异及自定义类型无独立业务页：回待办页按 bizId 定位打开详情
            default -> inboxPath;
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
                message.createdAt(),
                message.recipientUserId(),
                message.recipientMerchantId(),
                message.recipientName());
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
