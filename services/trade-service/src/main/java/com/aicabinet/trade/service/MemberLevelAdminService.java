package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.MemberLevelRuleDto;
import com.aicabinet.trade.domain.MemberLevelRule;
import com.aicabinet.trade.mapper.MemberLevelRuleMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** 会员等级规则后台管理：门槛 / 积分倍率 / 排序 / 启停。 */
@Service
public class MemberLevelAdminService {

    private final MemberLevelRuleMapper levelRuleRepository;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    private com.aicabinet.trade.mapper.MemberMapper memberMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMemberMapper(com.aicabinet.trade.mapper.MemberMapper memberMapper) {
        this.memberMapper = memberMapper;
    }

    public MemberLevelAdminService(MemberLevelRuleMapper levelRuleRepository,
                                   DistributedLockService distributedLockService,
                                   AdminAuditService auditService) {
        this.levelRuleRepository = levelRuleRepository;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<MemberLevelRuleDto> list() {
        return levelRuleRepository.findAll().stream()
                .sorted(Comparator.comparingInt((MemberLevelRule r) -> r.getSortorder() != null ? r.getSortorder() : 0))
                .map(this::toDto)
                .toList();
    }

    @Transactional
    public MemberLevelRuleDto create(Long operatorId, MemberLevelRuleDto dto) {
        if (dto != null && dto.id() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "新建等级请勿传 id，请使用 POST");
        }
        return upsert(operatorId, dto);
    }

    @Transactional
    public MemberLevelRuleDto update(Long operatorId, MemberLevelRuleDto dto) {
        if (dto == null || dto.id() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "更新等级须指定 id，请使用 PUT");
        }
        return upsert(operatorId, dto);
    }

    @Transactional
    public MemberLevelRuleDto upsert(Long operatorId, MemberLevelRuleDto dto) {
        if (dto == null || dto.levelCode() == null || dto.levelCode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "等级编码不能为空");
        }
        String code = dto.levelCode().trim().toUpperCase();
        if (dto.id() != null) {
            return runWithLevelIdLock(dto.id(), () -> doUpsert(operatorId, dto, code));
        }
        return runWithLevelCodeLock(code, () -> doUpsert(operatorId, dto, code));
    }

    private MemberLevelRuleDto doUpsert(Long operatorId, MemberLevelRuleDto dto, String code) {
        // MA-095：写侧口径对齐读侧——区间倒挂=静默死档、负倍率=该档返积分恒 0、status 自由串静默失效
        requireLevelParams(dto);
        MemberLevelRule rule;
        if (dto.id() != null) {
            rule = levelRuleRepository.findByIdForUpdate(dto.id())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "等级不存在"));
            // 改编码时禁止撞到其它已有等级
            levelRuleRepository.findByLevelCode(code).ifPresent(existing -> {
                if (!existing.getId().equals(dto.id())) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "等级编码已存在: " + code);
                }
            });
        } else {
            if (levelRuleRepository.findByLevelCode(code).isPresent()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "等级编码已存在: " + code);
            }
            rule = levelRuleRepository.findByLevelCodeForUpdate(code).orElseGet(MemberLevelRule::new);
            if (rule.getId() != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "等级编码已存在: " + code);
            }
        }
        String previousCode = rule.getLevelCode();
        rule.setLevelCode(code);
        // 空白名与 null 同口径回退默认展示名（此前 "" 原样落库，C 端等级名空白）；非空去首尾空格
        rule.setLevelName(dto.levelName() == null || dto.levelName().isBlank()
                ? MemberService.displayLevelName(code, null)
                : dto.levelName().trim());
        rule.setMinSpent(dto.minSpent());
        rule.setMaxSpent(dto.maxSpent());
        rule.setMinPoints(dto.minPoints());
        rule.setPointsRate(dto.pointsRate() == null ? BigDecimal.ONE : dto.pointsRate());
        rule.setPriceDiscountPct(dto.priceDiscountPct() == null ? BigDecimal.ZERO : dto.priceDiscountPct());
        rule.setSortorder(dto.sortOrder());
        // requireLevelParams 只校验 trim+upper 后的值，此前落库却用原串："active"/" Active "
        // 能过校验却以小写落库，读侧按 ACTIVE 精确匹配 ⇒ 静默死档；空白串同样落库失效。
        // 与 setStatus 同口径归一：空→ACTIVE（同 null 默认），其余只落大写白名单值。
        rule.setStatus(normalizeStatus(dto.status()));
        rule.setUpdatedAt(Instant.now());
        MemberLevelRuleDto saved = toDto(levelRuleRepository.save(rule));
        // 6-2：改码必须同事务迁移会员引用（member_level/benefit_level 存的是编码串），
        // 否则存量会员按旧码查不到规则、权益静默失效。迁移器缺失时 fail-closed 回滚。
        if (previousCode != null && !previousCode.equals(code)) {
            if (memberMapper == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "等级编码变更需迁移会员引用，迁移组件未就绪");
            }
            int migrated = memberMapper.renameLevelCode(previousCode, code);
            org.slf4j.LoggerFactory.getLogger(MemberLevelAdminService.class)
                    .info("member level code renamed {}->{} migratedMembers={}",
                            previousCode, code, migrated);
        }
        if (dto.id() != null && (dto.minSpent() == null || dto.maxSpent() == null)) {
            // updateById 默认跳过 null 列：编辑时把 maxSpent 清空改「不设上限」、
            // 或 minSpent 清空改「无消费路径」，save 不会真清列，旧上限/下限残留且
            // 返回 DTO 还显示 null（界面以为已改、判级仍按旧区间）。显式 wrapper 清列。
            var clear = com.baomidou.mybatisplus.core.toolkit.Wrappers
                    .<MemberLevelRule>lambdaUpdate()
                    .eq(MemberLevelRule::getId, dto.id());
            if (dto.minSpent() == null) {
                clear.set(MemberLevelRule::getMinSpent, null);
            }
            if (dto.maxSpent() == null) {
                clear.set(MemberLevelRule::getMaxSpent, null);
            }
            levelRuleRepository.update(null, clear);
        }
        auditService.appendLog(operatorId, "MEMBER_LEVEL_UPSERT", "MEMBER_LEVEL",
                String.valueOf(saved.id()),
                "code=" + previousCode + "->" + saved.levelCode() + ",name=" + saved.levelName()
                        + ",minSpent=" + saved.minSpent() + ",maxSpent=" + saved.maxSpent()
                        + ",minPoints=" + saved.minPoints() + ",pointsRate=" + saved.pointsRate()
                        + ",priceDiscountPct=" + saved.priceDiscountPct() + ",status=" + saved.status());
        return saved;
    }

    /** MA-095：区间/倍率/折扣/状态写侧闸（读侧 priceDiscountPct 有 ≤90 钳制，写侧对齐）。 */
    private static void requireLevelParams(MemberLevelRuleDto dto) {
        if (dto.minSpent() != null && dto.minSpent().signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minSpent 不能为负");
        }
        if (dto.maxSpent() != null && dto.maxSpent().signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "maxSpent 不能为负");
        }
        // 会员域金额列是 DECIMAL(12,2) 元：超 2 位小数落库被静默四舍五入，门槛与运营填的不一致
        if ((dto.minSpent() != null && dto.minSpent().scale() > 2)
                || (dto.maxSpent() != null && dto.maxSpent().scale() > 2)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "minSpent/maxSpent 为元，最多 2 位小数");
        }
        if (dto.minSpent() != null && dto.maxSpent() != null
                && dto.minSpent().compareTo(dto.maxSpent()) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minSpent 必须小于 maxSpent");
        }
        if (dto.minPoints() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "minPoints 不能为负");
        }
        // sortorder 是判级权重（取最后达标档）：负数会让该档排到 NORMAL 之前静默失效
        if (dto.sortOrder() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sortOrder 不能为负");
        }
        // 倍率上限：此前只拦负数，误填 100/1000（如把百分比当倍率）会让该档消费返分
        // 放大百倍、积分负债失控且无任何拦截。封顶 10 倍（现行各档远低于此），超限须改代码评审。
        if (dto.pointsRate() != null
                && (dto.pointsRate().signum() < 0
                    || dto.pointsRate().compareTo(BigDecimal.TEN) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "pointsRate 须在 0-10 之间（负数=该档返积分恒 0 的死档；超 10 多为误填百分比）");
        }
        if (dto.priceDiscountPct() != null
                && (dto.priceDiscountPct().signum() < 0
                    || dto.priceDiscountPct().compareTo(BigDecimal.valueOf(90)) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "priceDiscountPct 须在 0-90 之间");
        }
        if (dto.status() != null && !dto.status().isBlank()) {
            String status = dto.status().trim().toUpperCase();
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status) && !"INACTIVE".equals(status)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
            }
        }
    }

    /** status 归一：null/空白→ACTIVE；大小写不敏感只认 ACTIVE/INACTIVE，其余 400（不静默改 INACTIVE）。 */
    static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        String normalized = status.trim().toUpperCase();
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(normalized)
                && !"INACTIVE".equals(normalized)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
        }
        return normalized;
    }

    @Transactional
    public MemberLevelRuleDto setStatus(Long operatorId, Long id, String status) {
        return runWithLevelIdLock(id, () -> {
            MemberLevelRule rule = levelRuleRepository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "等级不存在"));
            // 未知状态词不得静默落 INACTIVE 并报成功（与 PointsRedeemService 同口径）
            if (status == null || status.isBlank()
                    || (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(status.trim())
                        && !"INACTIVE".equalsIgnoreCase(status.trim()))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/INACTIVE");
            }
            rule.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(status.trim())
                    ? CabinetConstants.PROMOTION_STATUS_ACTIVE : "INACTIVE");
            rule.setUpdatedAt(Instant.now());
            MemberLevelRuleDto saved = toDto(levelRuleRepository.save(rule));
            auditService.appendLog(operatorId, "MEMBER_LEVEL_STATUS", "MEMBER_LEVEL",
                    String.valueOf(saved.id()), "code=" + saved.levelCode() + ",status=" + saved.status());
            return saved;
        });
    }

    static String levelIdLockKey(Long id) {
        return "member:level:id:" + id;
    }

    static String levelCodeLockKey(String levelCode) {
        return "member:level:" + levelCode;
    }

    private <T> T runWithLevelIdLock(Long id, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(levelIdLockKey(id), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会员等级规则处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(levelIdLockKey(id));
        }
    }

    private <T> T runWithLevelCodeLock(String levelCode, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(levelCodeLockKey(levelCode), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会员等级规则处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(levelCodeLockKey(levelCode));
        }
    }

    private MemberLevelRuleDto toDto(MemberLevelRule r) {
        return new MemberLevelRuleDto(
                r.getId(),
                r.getLevelCode(),
                r.getLevelName(),
                r.getMinSpent(),
                r.getMaxSpent(),
                r.getMinPoints() != null ? r.getMinPoints() : 0,
                r.getPointsRate() != null ? r.getPointsRate() : BigDecimal.ONE,
                r.getPriceDiscountPct() != null ? r.getPriceDiscountPct() : BigDecimal.ZERO,
                r.getSortorder() != null ? r.getSortorder() : 0,
                r.getStatus()
        );
    }
}
