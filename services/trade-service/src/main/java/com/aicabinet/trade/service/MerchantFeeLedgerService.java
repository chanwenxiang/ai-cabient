package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MerchantFeeLedger;
import com.aicabinet.trade.mapper.MerchantFeeLedgerMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 商户费用台账查询/结清（V355，架构门禁：Controller 禁直调 Mapper，2026-10-14 下沉）。
 * 结清口径：线下收款后标记 SETTLED；幂等（已结清直接返回）。
 */
@Service
public class MerchantFeeLedgerService {

    private final MerchantFeeLedgerMapper feeLedgerMapper;
    private final MerchantDailyIncomeNotifyScheduler dailyIncomeScheduler;
    private final AdminAuditService auditService;
    private final MerchantScopeService merchantScopeService;

    public MerchantFeeLedgerService(MerchantFeeLedgerMapper feeLedgerMapper,
                                   MerchantDailyIncomeNotifyScheduler dailyIncomeScheduler,
                                   AdminAuditService auditService,
                                   MerchantScopeService merchantScopeService) {
        this.feeLedgerMapper = feeLedgerMapper;
        this.dailyIncomeScheduler = dailyIncomeScheduler;
        this.auditService = auditService;
        this.merchantScopeService = merchantScopeService;
    }

    /**
     * 台账列表（按商户/状态/费用类型过滤）。
     *
     * <p>审计 2026-12 §11（权限缺陷 #3）：此前 list 不收 operatorId、也不做商户范围下推——
     * 任何持 {@code ops:merchant-withdraw:list} 的域受限账号不传 merchantId 就能读到**全平台**
     * 商户的费用台账（金额/状态/备注）。判据与 {@link #settle} 同源：
     * 指名商户走 {@code requireMerchantAccess}（越权即 403，不静默返回空表——空表会让运营
     * 以为该商户没有费用）；不指名则全局账号不过滤、域受限账号按 allowedMerchantIds 下推。
     */
    public List<MerchantFeeLedger> list(Long operatorId, String merchantId, String status, String feeType) {
        String mid = merchantId == null || merchantId.isBlank() ? null : merchantId.trim();
        var wrapper = Wrappers.<MerchantFeeLedger>lambdaQuery()
                .eq(mid != null, MerchantFeeLedger::getMerchantId, mid)
                .eq(status != null && !status.isBlank(), MerchantFeeLedger::getStatus, status)
                .eq(feeType != null && !feeType.isBlank(), MerchantFeeLedger::getFeeType, feeType)
                .orderByDesc(MerchantFeeLedger::getLedgerId);
        if (mid != null) {
            merchantScopeService.requireMerchantAccess(operatorId, mid);
        } else if (!merchantScopeService.isGlobalScope(operatorId)) {
            Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
            if (allowed.isEmpty()) {
                return List.of();
            }
            wrapper.in(MerchantFeeLedger::getMerchantId, allowed);
        }
        return feeLedgerMapper.selectList(wrapper);
    }

    /**
     * 标记结清（线下收款后；幂等：已结清直接返回）。
     *
     * <p>审计 §10#73：原实现「selectById → setStatus → updateById」既无并发保护、也无数据范围校验：
     * ① 两个运营同时点结清会各写一条审计（重复归因），且读到 PENDING 后另一笔可能已改过备注；
     * ② 任意持 {@code ops:merchant-withdraw:adjust} 的受限账号可结清**他人商户**的费用，
     *    等于凭空把别人的欠费销账（催缴/锁柜判据随之失真）。</p>
     *
     * <p>并发改用状态 CAS（WHERE status='PENDING'，原子条件更新）——比单独加行锁更严格：
     * 只有真正把行从 PENDING 推到 SETTLED 的那一次才落审计与解锁联动。</p>
     */
    @Transactional
    public MerchantFeeLedger settle(Long operatorId, Long ledgerId, String remark) {
        MerchantFeeLedger row = feeLedgerMapper.selectById(ledgerId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "台账记录不存在");
        }
        merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
        if ("SETTLED".equals(row.getStatus())) {
            return row;
        }
        MerchantFeeLedger patch = new MerchantFeeLedger();
        patch.setStatus("SETTLED");
        patch.setSettledAt(Instant.now());
        if (remark != null && !remark.isBlank()) {
            patch.setRemark(remark.trim());
        }
        int updated = feeLedgerMapper.update(patch, Wrappers.<MerchantFeeLedger>lambdaQuery()
                .eq(MerchantFeeLedger::getLedgerId, ledgerId)
                .eq(MerchantFeeLedger::getStatus, "PENDING"));
        if (updated <= 0) {
            // CAS 未命中 = 并发方已结清（幂等返回）或状态被改成别的值（人工）——两种情况都不再写审计
            MerchantFeeLedger latest = feeLedgerMapper.selectById(ledgerId);
            if (latest != null && "SETTLED".equals(latest.getStatus())) {
                return latest;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "台账状态已变更，请刷新后重试");
        }
        MerchantFeeLedger settled = feeLedgerMapper.selectById(ledgerId);
        if (settled == null) {
            settled = row;
        }
        // 审计 T4（2026-10-15）：结清与锁柜联动——未结清累计归零即解锁费用欠缴锁
        //（原先只能等次日调度；幂等：无锁可解时无副作用）
        dailyIncomeScheduler.unlockFeeOverdueIfCleared(settled.getMerchantId());
        // MA-091：结清是「线下已收款」的唯一凭证动作，此前只有 settled_at 没有 settled_by，
        // 事后无法回答谁把这笔费用标记成已收（现归因走 admin_audit_log，不加列 ⇒ 无需迁移）。
        auditService.appendLog(operatorId, "MERCHANT_FEE_LEDGER_SETTLE", "MERCHANT_FEE_LEDGER",
                String.valueOf(ledgerId),
                "merchant=" + settled.getMerchantId() + ",feeType=" + settled.getFeeType()
                        + ",amountCents=" + settled.getAmountCents() + ",remark=" + (remark == null ? "" : remark));
        return settled;
    }
}
