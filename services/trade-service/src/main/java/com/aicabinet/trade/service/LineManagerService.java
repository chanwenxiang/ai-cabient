package com.aicabinet.trade.service;

import com.aicabinet.common.dto.LineManagerDto;
import com.aicabinet.common.dto.LineWalletLedgerDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.LineDevice;
import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.domain.LineWalletAccount;
import com.aicabinet.trade.domain.LineWalletLedger;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.identity.IdentityVerifyClient;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.LineDeviceMapper;
import com.aicabinet.trade.mapper.LineManagerMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.CommissionParamBounds;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@Service
public class LineManagerService {
    private static final String PERM_OPS_LINE_MANAGER_EDIT = "ops:line-manager:edit";
    private static final String PERM_OPS_LINE_MANAGER_LIST = "ops:line-manager:list";
    private static final String COMMISSIONFIXEDCENTS = "commissionFixedCents";
    private static final String COMMISSIONRATEBPS = "commissionRateBps";
    private static final String PERM_OPS_FINANCE_VIEW = "ops:finance:view";
    /** 调账流水的 refType（与提现生命周期 WITHDRAW 区分；uk_wallet_ledger_ref 对本类型生效）。 */
    private static final String ADJUST_REF_TYPE = "OPS_ADJUST";
    private static final String MANAGERNAME = "managerName";
    private static final String WXOPENID = "wxOpenid";
    private static final String ORGNAME = "orgName";
    private static final String USERID = "userId";
    private static final String PHONE = "phone";


    public static final String STATUS_ACTIVE = "ACTIVE";

    private final LineManagerMapper managerMapper;
    private final LineDeviceMapper deviceMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final LineWalletService lineWalletService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final UserInfoMapper userInfoMapper;
    private final IdentityVerifyClient identityVerifyClient;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final LineManagerService self;

    public LineManagerService(LineManagerMapper managerMapper,
                              LineDeviceMapper deviceMapper,
                              DeviceInfoMapper deviceInfoMapper,
                              LineWalletService lineWalletService,
                              PermissionService permissionService,
                              AdminAuditService auditService,
                              DistributedLockService distributedLockService,
                              UserInfoMapper userInfoMapper,
                              IdentityVerifyClient identityVerifyClient,
                              @Lazy LineManagerService self) {
        this.managerMapper = managerMapper;
        this.deviceMapper = deviceMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.lineWalletService = lineWalletService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.userInfoMapper = userInfoMapper;
        this.identityVerifyClient = identityVerifyClient;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public PageResult<LineManagerDto> list(Long operatorId, String status, String keyword, int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_LINE_MANAGER_LIST, PERM_OPS_FINANCE_VIEW);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        LambdaQueryWrapper<LineManager> q = new LambdaQueryWrapper<>();
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            q.eq(LineManager::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(LineManager::getManagerName, kw)
                        .or().like(LineManager::getPhone, kw)
                        .or().like(LineManager::getOrgName, kw);
                if (idKw != null) {
                    w.or().eq(LineManager::getManagerId, idKw);
                }
            });
        }
        q.orderByDesc(LineManager::getCreatedAt);
        Page<LineManager> result = managerMapper.selectPage(new Page<>(p + 1L, s), q);
        List<LineManagerDto> items = result.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(items, p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public LineManagerDto detail(Long operatorId, long managerId) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_LINE_MANAGER_LIST, PERM_OPS_FINANCE_VIEW);
        return toDto(requireManager(managerId));
    }

    @Transactional
    public LineManagerDto create(Long operatorId, Map<String, Object> body) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String name = stringVal(body.get(MANAGERNAME));
        String phone = stringVal(body.get(PHONE));
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "姓名必填");
        }
        if (phone == null || phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机必填");
        }
        if (managerMapper.findByPhone(phone.trim()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "手机号已存在");
        }
        Instant now = Instant.now();
        LineManager manager = new LineManager();
        manager.setManagerName(name.trim());
        manager.setPhone(phone.trim());
        manager.setStatus(STATUS_ACTIVE);
        manager.setWxOpenid(trim(stringVal(body.get(WXOPENID))));
        manager.setUserId(requireBindableUserId(longVal(body.get(USERID))));
        manager.setOrgName(trim(stringVal(body.get(ORGNAME))));
        manager.setCommissionRateBps(CommissionParamBounds.requireBps(
                "commissionRateBps", intVal(body.get(COMMISSIONRATEBPS), 200)));
        manager.setCommissionFixedCents(CommissionParamBounds.requireFixedCents(
                "commissionFixedCents", intVal(body.get(COMMISSIONFIXEDCENTS), 0)));
        manager.setCreatedAt(now);
        manager.setUpdatedAt(now);
        managerMapper.insert(manager);
        lineWalletService.ensureAccount(manager.getManagerId());
        // G2-13 发现补审计：线长域此前只有 adjust 有台账——建号（含佣金参数）不留痕，无法回答「谁建的线长」
        auditService.appendLog(operatorId, "LINE_MANAGER_CREATE", "LINE_MANAGER",
                String.valueOf(manager.getManagerId()),
                "name=" + manager.getManagerName() + ",phone=" + PhoneMask.mask(manager.getPhone())
                        + ",rateBps=" + manager.getCommissionRateBps()
                        + ",fixedCents=" + manager.getCommissionFixedCents()
                        + ",userId=" + manager.getUserId());
        return toDto(manager);
    }

    @Transactional
    public LineManagerDto update(Long operatorId, long managerId, Map<String, Object> body) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        LineManager manager = requireManager(managerId);
        String before = auditSnapshot(manager);
        applyLineManagerUpdates(manager, managerId, body);
        manager.setUpdatedAt(Instant.now());
        managerMapper.updateById(manager);
        // G2-13 发现补审计：佣金参数是资金分配参数，变更必须留 before/after。
        // MA-075：留痕面从「三字段」收成「整张快照」——换绑 userId/改名/改手机原来静默落库，
        // 而换绑直接决定「佣金打给谁 + CB-066 实名锚指向谁」，比改费率更需要可追责。
        String after = auditSnapshot(manager);
        if (!before.equals(after)) {
            auditService.appendLog(operatorId, "LINE_MANAGER_UPDATE", "LINE_MANAGER",
                    String.valueOf(managerId), before + " -> " + after);
        }
        return toDto(manager);
    }

    /** 本端点可改写字段的前/后快照（手机号按 create 侧同规掩码）。 */
    private static String auditSnapshot(LineManager m) {
        return "name=" + m.getManagerName()
                + ",phone=" + PhoneMask.mask(m.getPhone())
                + ",userId=" + m.getUserId()
                + ",rateBps=" + m.getCommissionRateBps()
                + ",fixedCents=" + m.getCommissionFixedCents()
                + ",status=" + m.getStatus();
    }

    private void applyLineManagerUpdates(LineManager manager, long managerId, Map<String, Object> body) {
        if (body.containsKey(MANAGERNAME)) {
            String name = stringVal(body.get(MANAGERNAME));
            if (name == null || name.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "姓名不能为空");
            }
            manager.setManagerName(name.trim());
        }
        if (body.containsKey(PHONE)) {
            applyLineManagerPhone(manager, managerId, stringVal(body.get(PHONE)));
        }
        if (body.containsKey(WXOPENID)) {
            manager.setWxOpenid(trim(stringVal(body.get(WXOPENID))));
        }
        if (body.containsKey(USERID)) {
            manager.setUserId(requireBindableUserId(longVal(body.get(USERID))));
        }
        if (body.containsKey(ORGNAME)) {
            manager.setOrgName(trim(stringVal(body.get(ORGNAME))));
        }
        if (body.containsKey(COMMISSIONRATEBPS)) {
            if (body.get(COMMISSIONRATEBPS) == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "commissionRateBps 不能为空");
            }
            manager.setCommissionRateBps(CommissionParamBounds.requireBps("commissionRateBps",
                    intVal(body.get(COMMISSIONRATEBPS), manager.getCommissionRateBps())));
        }
        if (body.containsKey(COMMISSIONFIXEDCENTS)) {
            if (body.get(COMMISSIONFIXEDCENTS) == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "commissionFixedCents 不能为空");
            }
            manager.setCommissionFixedCents(CommissionParamBounds.requireFixedCents("commissionFixedCents",
                    intVal(body.get(COMMISSIONFIXEDCENTS), manager.getCommissionFixedCents())));
        }
        if (body.containsKey("status")) {
            String status = stringVal(body.get("status"));
            if (status == null || status.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 不能为空");
            }
            manager.setStatus(requireManagerStatus(status.trim().toUpperCase(Locale.ROOT)));
        }
    }

    /**
     * MA-075：换绑必须绑到真实存在的账号。绑幽灵/他人 userId 会让线长钱包与 CB-066 实名锚
     * 指向不存在的主体（{@code LineCommissionJob} 按 manager.userId 找实名，找不到即静默不返佣）。
     */
    private Long requireBindableUserId(Long userId) {
        if (userId == null) {
            return null;
        }
        if (userInfoMapper.selectById(userId) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userId 不存在，不能换绑");
        }
        return userId;
    }

    /** 状态只认字典 {@code line_manager_status} 的两个值；垃圾值会让线长从计佣面静默消失。 */
    private static String requireManagerStatus(String status) {
        if (!STATUS_ACTIVE.equals(status) && !CabinetConstants.SKU_STATUS_DISABLED.equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 只能是 ACTIVE/DISABLED");
        }
        return status;
    }

    private void applyLineManagerPhone(LineManager manager, long managerId, String phone) {
        if (phone == null || phone.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "手机不能为空");
        }
        managerMapper.findByPhone(phone.trim()).ifPresent(existing -> {
            if (!existing.getManagerId().equals(managerId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "手机号已存在");
            }
        });
        manager.setPhone(phone.trim());
    }

    @Transactional
    public LineManagerDto bindDevice(Long operatorId, long managerId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        requireManager(managerId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备编号必填");
        }
        String dev = deviceId.trim();
        if (deviceInfoMapper.selectById(dev) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在");
        }
        deviceMapper.findByDeviceIdAndStatus(dev, STATUS_ACTIVE).ifPresent(existing -> {
            if (!existing.getManagerId().equals(managerId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "设备已绑定其他线长");
            }
        });
        if (deviceMapper.findByDeviceIdAndStatus(dev, STATUS_ACTIVE).isEmpty()) {
            LineDevice ld = new LineDevice();
            ld.setManagerId(managerId);
            ld.setDeviceId(dev);
            ld.setStatus(STATUS_ACTIVE);
            ld.setAssignedAt(Instant.now());
            deviceMapper.insert(ld);
        }
        auditService.appendLog(operatorId, "LINE_MANAGER_BIND", "LINE_MANAGER",
                String.valueOf(managerId), "bindDevice=" + dev);
        return toDto(requireManager(managerId));
    }

    @Transactional
    public LineManagerDto unbindDevice(Long operatorId, long managerId, String deviceId) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        requireManager(managerId);
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备编号必填");
        }
        LineDevice ld = deviceMapper.findByDeviceIdAndStatus(deviceId.trim(), STATUS_ACTIVE)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备未绑定"));
        if (!ld.getManagerId().equals(managerId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "设备不属于该线长");
        }
        ld.setStatus("INACTIVE");
        ld.setUnassignedAt(Instant.now());
        deviceMapper.updateById(ld);
        auditService.appendLog(operatorId, "LINE_MANAGER_UNBIND", "LINE_MANAGER",
                String.valueOf(managerId), "unbindDevice=" + deviceId.trim());
        return toDto(requireManager(managerId));
    }

    /**
     * 线长身份核验（CB-066 持有人一致性守卫的前置）：运营录入姓名+身份证号走同一二要素 vendor，
     * 通过后把绑定用户 `name` 覆写为实名姓名（与 C 端实名同构）、`verified=true` 并落
     * `identity_verified_at`——此后 LINE_MANAGER 对私收款账户的户名一致性校验以它为基准。
     * 🔴 证件号**不入库**（V321 隐私拍板）：只用于本次 vendor 调用，日志/审计均不落。
     */
    public LineManagerDto identityVerify(Long operatorId, long managerId, String realName, String idCard) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        LineManager manager = requireManager(managerId);
        if (manager.getUserId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该线长未绑定商户小程序用户，请先在「新建/编辑线长」填写用户编号并保存");
        }
        UserInfo user = userInfoMapper.selectById(manager.getUserId());
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "绑定的用户不存在");
        }
        if (realName == null || realName.isBlank() || idCard == null || idCard.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "姓名与身份证号必填");
        }
        // 🔴 vendor 二要素核验必须在事务外（F3 红线：外部事实不可回滚）。原实现整方法
        // @Transactional + 事务内调 vendor：核验成功而本地落库失败会留下「vendor 已核验、
        // 本地 verified 仍为 false」的不可回滚裂缝，且事务期间一直占着数据库连接等外部 HTTP。
        IdentityVerifyClient.VerifyOutcome outcome =
                identityVerifyClient.verify(realName.trim(), idCard.trim());
        if (!outcome.verified()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "身份核验未通过，请核对姓名与身份证号");
        }
        return self.persistIdentityVerified(operatorId, managerId, realName.trim(), outcome);
    }

    /**
     * 核验通过后的本地落库（短事务）：vendor 调用已在 {@link #identityVerify} 事务外完成。
     *
     * <p>🔴 事务内必须**重读**用户与线长：vendor HTTP 期间可能有并发的资料/换绑改动，
     * 拿事务外读到的 `UserInfo` 快照整行 updateById 会把窗口内的新值写回旧值（2026-12-11 审阅）。
     * 重读用 {@code findByIdForUpdate} 加行锁，同时校验线长未被换绑到别的用户。</p>
     */
    @Transactional
    public LineManagerDto persistIdentityVerified(Long operatorId, long managerId, String realName,
                                                  IdentityVerifyClient.VerifyOutcome outcome) {
        LineManager manager = requireManager(managerId);
        if (manager.getUserId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该线长未绑定商户小程序用户，请先在「新建/编辑线长」填写用户编号并保存");
        }
        UserInfo user = userInfoMapper.findByIdForUpdate(manager.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "绑定的用户不存在"));
        user.setName(realName);
        user.setVerified(true);
        userInfoMapper.updateById(user);
        manager.setIdentityVerifiedAt(Instant.now());
        managerMapper.updateById(manager);
        auditService.appendLog(operatorId, "LINE_MANAGER_IDENTITY_VERIFY", "LINE_MANAGER",
                String.valueOf(managerId),
                "realName=" + realName + ",user=" + manager.getUserId()
                        + (outcome.mock() ? "（mock 环境运营核验）" : "（二要素 vendor 核验通过）"));
        return toDto(manager);
    }

    /**
     * 线长钱包调账。
     *
     * <p>2026-12-15 审查 P1-1：新增必填幂等键 {@code requestNo}（CB-089）。原先每次调账都
     * {@code BizIds.nextNumeric()} 生成新流水号，网关 5xx / 浏览器超时后运营原样重试就是第二笔
     * 真实记账。与商户链 {@code MerchantWithdrawService.adjust} 同口径：同键同额回放、异额 409。
     */
    @Transactional
    public LineManagerDto adjust(Long operatorId, long managerId, long amountCents, String remark, String requestNo) {
        permissionService.requirePermission(operatorId, PERM_OPS_LINE_MANAGER_EDIT);
        requireManager(managerId);
        if (amountCents == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调账金额不能为 0");
        }
        // R19-6：人工调账原先对金额零限幅（long 无界，可写 9e18 再提现）
        com.aicabinet.trade.support.MoneyLimits.requireWithin(
                "线长钱包调账", amountCents, com.aicabinet.trade.support.MoneyLimits.MAX_ACCOUNT_ADJUST_CENTS);
        String no = requireAdjustRequestNo(requestNo);
        return runWithLineWalletLock(managerId, () -> {
            // 回放判定先于记账：命中同键即不落第二笔流水。
            var replay = lineWalletService.findLedgerByRef(managerId, ADJUST_REF_TYPE, no);
            if (replay.isPresent()) {
                long hit = replay.get().getAmountCents() == null ? 0L : replay.get().getAmountCents();
                if (hit != amountCents) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该 requestNo 已用于另一笔调账（金额不同），请重新发起并更换 requestNo");
                }
                return toDto(requireManager(managerId));
            }
            boolean applied = amountCents > 0
                    ? lineWalletService.creditIfAbsent(managerId, amountCents, "ADJUST", ADJUST_REF_TYPE, no, remark)
                    : lineWalletService.debitIfAbsent(managerId, -amountCents, "ADJUST", ADJUST_REF_TYPE, no, remark);
            if (!applied) {
                // 并发同键：另一方刚落下流水，金额已在上方查重分支核对过，按回放处理。
                return toDto(requireManager(managerId));
            }
            auditService.appendLog(operatorId, "LINE_MANAGER_ADJUST", "LINE_MANAGER",
                    String.valueOf(managerId),
                    "金额(分)=" + amountCents + "；备注=" + remark + "；requestNo=" + no);
            return toDto(requireManager(managerId));
        });
    }

    /**
     * 调账幂等键校验：必填、不截断（CB-089）。截断会让两个不同意图撞成同一个键 ⇒ 第二笔被
     * 当成重放静默吞掉，比不幂等更坏。
     */
    private static String requireAdjustRequestNo(String requestNo) {
        String no = requestNo == null ? "" : requestNo.trim();
        if (no.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "缺少调账幂等键 requestNo（重试须复用同一键）");
        }
        if (no.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "requestNo 过长（最多 64 字符）");
        }
        return no;
    }

    @Transactional(readOnly = true)
    public List<LineWalletLedgerDto> ledgers(Long operatorId, long managerId, int limit) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_LINE_MANAGER_LIST, PERM_OPS_FINANCE_VIEW);
        return self.ledgersForManager(managerId, limit);
    }

    @Transactional(readOnly = true)
    public List<LineWalletLedgerDto> ledgersForManager(long managerId, int limit) {
        requireManager(managerId);
        int lim = Math.min(Math.max(limit, 1), 200);
        return lineWalletService.listRecentLedger(managerId, lim).stream()
                .map(this::toLedgerDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<LineManager> findByUserId(Long userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return managerMapper.findByUserId(userId);
    }

    public LineManagerDto toDto(LineManager manager) {
        // 列表/详情为 readOnly：勿 ensureAccount（会 INSERT）。缺户按 0 展示，建档/入账路径再 ensure。
        LineWalletAccount account = lineWalletService.findAccount(manager.getManagerId());
        List<String> deviceIds = deviceMapper.findActiveByManagerId(manager.getManagerId()).stream()
                .map(LineDevice::getDeviceId)
                .toList();
        return new LineManagerDto(
                manager.getManagerId(),
                manager.getManagerName(),
                manager.getPhone(),
                manager.getStatus(),
                manager.getWxOpenid(),
                manager.getUserId(),
                manager.getOrgName(),
                manager.getCommissionRateBps(),
                manager.getCommissionFixedCents(),
                value(account == null ? null : account.getBalanceCents()),
                value(account == null ? null : account.getFrozenCents()),
                deviceIds,
                manager.getIdentityVerifiedAt(),
                manager.getCreatedAt(),
                manager.getUpdatedAt()
        );
    }

    LineWalletLedgerDto toLedgerDto(LineWalletLedger ledger) {
        return new LineWalletLedgerDto(
                ledger.getLedgerId(),
                ledger.getManagerId(),
                ledger.getEntryType(),
                ledger.getAmountCents(),
                ledger.getBalanceAfter(),
                ledger.getFrozenAfter(),
                ledger.getRefType(),
                ledger.getRefId(),
                ledger.getRemark(),
                ledger.getCreatedAt()
        );
    }

    LineManager requireManager(long managerId) {
        return managerMapper.findById(managerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "线长不存在"));
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    private static String stringVal(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String trim(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 严格整数解析：小数/溢出/非数字一律 400，禁止 longValue()/intValue() 静默截断佣金参数。 */
    private static Long longVal(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return new java.math.BigDecimal(s).longValueExact();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值字段须为整数");
        }
    }

    private static int intVal(Object value, Integer defaultValue) {
        if (value == null) {
            return defaultValue == null ? 0 : defaultValue;
        }
        String s = String.valueOf(value).trim();
        if (s.isEmpty()) {
            return defaultValue == null ? 0 : defaultValue;
        }
        try {
            return new java.math.BigDecimal(s).intValueExact();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "数值字段须为整数");
        }
    }

    private <T> T runWithLineWalletLock(long managerId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(LineWithdrawService.lineWalletLockKey(managerId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "钱包处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(LineWithdrawService.lineWalletLockKey(managerId));
        }
    }
}
