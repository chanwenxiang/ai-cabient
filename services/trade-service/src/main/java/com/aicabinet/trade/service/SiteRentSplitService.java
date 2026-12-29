package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.SiteRentSplitRuleDto;
import com.aicabinet.common.dto.UpsertSiteRentSplitRulesRequest;
import com.aicabinet.trade.domain.SiteContract;
import com.aicabinet.trade.domain.SiteRentSplitRule;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.aicabinet.trade.mapper.SiteRentSplitRuleMapper;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
public class SiteRentSplitService {

    private static final Set<String> PARTIES = Set.of("LANDLORD", "PLATFORM", "MERCHANT", "FRANCHISE", "OTHER");

    private final SiteRentSplitRuleMapper ruleMapper;
    private final SiteContractMapper contractMapper;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final SiteRentSplitService self;
    /** 数据范围（setter 注入，存量构造器不变；Spring 必注入）。 */
    private MerchantScopeService merchantScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantScopeService(MerchantScopeService merchantScopeService) {
        this.merchantScopeService = merchantScopeService;
    }

    private void requireContractScope(Long operatorId, SiteContract contract) {
        if (merchantScopeService != null) {
            merchantScopeService.requireDeviceAccess(operatorId, contract.getDeviceId());
        }
    }

    public SiteRentSplitService(SiteRentSplitRuleMapper ruleMapper,
                                SiteContractMapper contractMapper,
                                PermissionService permissionService,
                                AdminAuditService auditService,
                                DistributedLockService distributedLockService, @Lazy SiteRentSplitService self) {
        this.ruleMapper = ruleMapper;
        this.contractMapper = contractMapper;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public List<SiteRentSplitRuleDto> listByContract(Long operatorId, Long contractId) {
        permissionService.requirePermission(operatorId, "ops:org:list");
        requireContractScope(operatorId, requireContract(contractId));
        return ruleMapper.findByContractId(contractId).stream().map(this::toDto).toList();
    }

    @Transactional
    public List<SiteRentSplitRuleDto> replaceRules(Long operatorId, Long contractId,
                                                   UpsertSiteRentSplitRulesRequest request) {
        return runWithContractRulesLock(contractId, () -> doReplaceRules(operatorId, contractId, request));
    }

    private List<SiteRentSplitRuleDto> doReplaceRules(Long operatorId, Long contractId,
                                                      UpsertSiteRentSplitRulesRequest request) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        SiteContract contract = contractMapper.findByIdForUpdate(contractId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "场地合同不存在"));
        requireContractScope(operatorId, contract);
        List<UpsertSiteRentSplitRulesRequest.Rule> activeRules = new ArrayList<>();
        java.util.Set<String> seenParties = new java.util.HashSet<>();
        List<String> auditParts = new ArrayList<>(request.rules().size());
        for (UpsertSiteRentSplitRulesRequest.Rule r : request.rules()) {
            String party = r.partyType().trim().toUpperCase();
            if (!PARTIES.contains(party)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 partyType");
            }
            if (r.shareBps() < 0 || r.shareBps() > 10000) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "shareBps 非法");
            }
            // H30(c)：仅 ACTIVE 规则计入 10000bps 校验——INACTIVE 规则不参与出账分摊，
            // 保留作历史口径时不应挤占新规则的份额
            String status = r.status() == null || r.status().isBlank()
                    ? "ACTIVE"
                    : r.status().trim().toUpperCase();
            if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
                // 任意状态串旧版直接落库，出账时既不算 ACTIVE 也不报错，份额凭空消失
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status：" + status);
            }
            if (r.effectiveFrom() != null && r.effectiveTo() != null
                    && r.effectiveTo().isBefore(r.effectiveFrom())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "分账规则生效止不能早于生效起");
            }
            String partyKey = party + "|" + (r.partyId() == null ? "" : r.partyId().trim())
                    + "|" + r.effectiveFrom() + "|" + r.effectiveTo() + "|" + status;
            if (!seenParties.add(partyKey)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "分账规则重复（同一方同生效期出现两次）：" + party);
            }
            if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(status)) {
                activeRules.add(r);
            }
            if (r.fixedCents() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fixedCents 非法（须 ≥ 0）");
            }
            auditParts.add(party + ":" + r.shareBps() + "bps+" + r.fixedCents() + "分@" + status);
        }
        // 生效期分段校验：出账按账期取生效子集，保存却按全部 ACTIVE 求和——
        // 两期各 100% 会被误拒（合计 200%），一期 60%+另一期 40% 又能存下但每期出账必失败。
        // 改为按生效边界切段，每段生效子集份额须 100%、固定额合计不超月费。
        validateEffectiveSegments(activeRules, Math.max(0, contract.getMonthlyFeeCents()));
        ruleMapper.deleteByContractId(contractId);
        Instant now = Instant.now();
        for (UpsertSiteRentSplitRulesRequest.Rule r : request.rules()) {
            SiteRentSplitRule row = new SiteRentSplitRule();
            row.setContractId(contractId);
            row.setPartyType(r.partyType().trim().toUpperCase());
            row.setPartyId(blankToNull(r.partyId()));
            row.setShareBps(r.shareBps());
            row.setFixedCents(r.fixedCents());
            row.setStatus(r.status() == null || r.status().isBlank() ? "ACTIVE" : r.status().trim().toUpperCase());
            row.setEffectiveFrom(r.effectiveFrom());
            row.setEffectiveTo(r.effectiveTo());
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            ruleMapper.insert(row);
        }
        // 审计记规则明细（party:shareBps+fixedCents分@status）而非只记数量——
        // 事后要能回答「当时谁分多少」，与 AdminDataManageService 的 before/after 审计同一原则
        auditService.appendLog(operatorId, "SITE_RENT_SPLIT", "CONTRACT", String.valueOf(contractId),
                "rules=" + String.join(";", auditParts));
        // 直接回读落库行：旧版经 listByContract 会再要 ops:org:list，
        // 只授 edit 的角色保存到一半被自己回读拦下并整笔回滚
        return ruleMapper.findByContractId(contractId).stream().map(this::toDto).toList();
    }

    /**
     * 按生效边界切段校验（包可见供单测）：任一日期上生效的 ACTIVE 规则子集，
     * 份额合计须 10000bps、固定额合计不超月费。无规则覆盖的空档段放行
     * （出账时已有显式报错，不静默回落房东 100%）。
     */
    static void validateEffectiveSegments(List<UpsertSiteRentSplitRulesRequest.Rule> activeRules,
                                          long monthlyFeeCents) {
        if (activeRules.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "租金分账份额合计须为 " + CabinetConstants.SHARE_BPS_FULL + "bps（100%）");
        }
        java.util.TreeSet<java.time.LocalDate> boundaries = new java.util.TreeSet<>();
        for (var r : activeRules) {
            if (r.effectiveFrom() != null) {
                boundaries.add(r.effectiveFrom());
            }
            if (r.effectiveTo() != null) {
                boundaries.add(r.effectiveTo().plusDays(1));
            }
        }
        // 无边界（全部长期有效）也要校验一段；有边界时逐段取边界日为样本，
        // 另取最早边界前一天覆盖「生效前」段。
        List<java.time.LocalDate> samples = new ArrayList<>();
        if (boundaries.isEmpty()) {
            samples.add(java.time.LocalDate.of(2000, 1, 1));
        } else {
            samples.add(boundaries.first().minusDays(1));
            samples.addAll(boundaries);
        }
        for (java.time.LocalDate day : samples) {
            int bps = 0;
            long fixed = 0;
            int covering = 0;
            for (var r : activeRules) {
                boolean fromOk = r.effectiveFrom() == null || !day.isBefore(r.effectiveFrom());
                boolean toOk = r.effectiveTo() == null || !day.isAfter(r.effectiveTo());
                if (fromOk && toOk) {
                    covering++;
                    bps += r.shareBps();
                    fixed += Math.max(0, r.fixedCents());
                }
            }
            if (covering == 0) {
                continue;
            }
            if (bps != CabinetConstants.SHARE_BPS_FULL) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "租金分账在 " + day + " 生效的份额合计 " + bps + "bps，须为 "
                                + CabinetConstants.SHARE_BPS_FULL + "bps（100%），请检查各规则生效期");
            }
            if (fixed > monthlyFeeCents) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "固定金额合计 " + fixed + " 分超过场地月费 " + monthlyFeeCents + " 分");
            }
        }
    }

    private SiteContract requireContract(Long contractId) {
        return contractMapper.findById(contractId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "场地合同不存在"));
    }

    private SiteRentSplitRuleDto toDto(SiteRentSplitRule r) {
        return new SiteRentSplitRuleDto(
                r.getRuleId(), r.getContractId(), r.getPartyType(), r.getPartyId(),
                r.getShareBps(), r.getFixedCents(), r.getStatus(),
                r.getEffectiveFrom(), r.getEffectiveTo(), r.getUpdatedAt());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    static String contractRulesLockKey(Long contractId) {
        return "site-rent-split:contract:" + contractId;
    }

    private <T> T runWithContractRulesLock(Long contractId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(contractRulesLockKey(contractId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "场地租金分账规则处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(contractRulesLockKey(contractId));
        }
    }
}
