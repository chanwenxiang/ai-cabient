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

    /** 批次2 费用柜名/商户名回填（可选注入，不改构造器签名）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.support.DisplayEnrichmentService displayEnrichmentService;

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
        return listPage(operatorId, merchantId, status, feeType, 0, 100).items();
    }

    /** 服务端分页（wire page 0 起，范围下推不变）。 */
    public com.aicabinet.common.dto.PageResult<MerchantFeeLedger> listPage(
            Long operatorId, String merchantId, String status, String feeType, int page, int size) {
        return listPage(operatorId, merchantId, status, feeType, page, size, null);
    }

    /**
     * 服务端分页 + 服务端排序（5-2 修正）：sortDir 只认 asc，其余降序；
     * 排序在 SQL 内完成，跨页顺序一致（此前前端 local 排序只排当前页）。
     */
    public com.aicabinet.common.dto.PageResult<MerchantFeeLedger> listPage(
            Long operatorId, String merchantId, String status, String feeType, int page, int size,
            String sortDir) {
        return listPage(operatorId, merchantId, status, feeType, page, size, sortDir, null);
    }

    /** keyword：台账编号/商户编号或名称/柜机编号/备注包含匹配，与商户范围取交集。 */
    public com.aicabinet.common.dto.PageResult<MerchantFeeLedger> listPage(
            Long operatorId, String merchantId, String status, String feeType, int page, int size,
            String sortDir, String keyword) {
        String mid = merchantId == null || merchantId.isBlank() ? null : merchantId.trim();
        String normalizedStatus = status == null || status.isBlank() ? null
                : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (normalizedStatus != null
                && !Set.of("PENDING", "SETTLED", "VOIDED").contains(normalizedStatus)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 取值非法");
        }
        String normalizedFeeType = feeType == null || feeType.isBlank() ? null
                : feeType.trim().toUpperCase(java.util.Locale.ROOT);
        var wrapper = Wrappers.<MerchantFeeLedger>lambdaQuery()
                .eq(mid != null, MerchantFeeLedger::getMerchantId, mid)
                .eq(normalizedStatus != null, MerchantFeeLedger::getStatus, normalizedStatus)
                .eq(normalizedFeeType != null, MerchantFeeLedger::getFeeType, normalizedFeeType);
        if ("asc".equalsIgnoreCase(sortDir == null ? "" : sortDir.trim())) {
            wrapper.orderByAsc(MerchantFeeLedger::getLedgerId);
        } else {
            wrapper.orderByDesc(MerchantFeeLedger::getLedgerId);
        }
        if (mid != null) {
            merchantScopeService.requireMerchantAccess(operatorId, mid);
        } else if (!merchantScopeService.isGlobalScope(operatorId)) {
            Set<String> allowed = merchantScopeService.allowedMerchantIds(operatorId);
            if (allowed.isEmpty()) {
                int p0 = Math.max(page, 0);
                int s0 = Math.min(Math.max(size, 1), 100);
                return new com.aicabinet.common.dto.PageResult<>(List.of(), p0, s0, 0L);
            }
            wrapper.in(MerchantFeeLedger::getMerchantId, allowed);
        }
        // 关键词在范围条件之后 AND 进来（商户名子查询只扩大 OR 组内部，不绕过范围）；
        // LIKE 通配符转义，%/_ 不得放大为全量。
        if (keyword != null && !keyword.isBlank()) {
            String like = "%" + keyword.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            wrapper.and(w -> w.apply("CAST(ledger_id AS TEXT) LIKE {0} ESCAPE '\\'", like)
                    .or().apply("merchant_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("device_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("remark ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("merchant_id IN (SELECT merchant_id FROM merchant"
                            + " WHERE merchant_name ILIKE {0} ESCAPE '\\')", like));
        }
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var result = feeLedgerMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(safePage + 1L, safeSize),
                wrapper);
        enrichNames(result.getRecords());
        return new com.aicabinet.common.dto.PageResult<>(
                result.getRecords(), safePage, safeSize, result.getTotal());
    }

    /** 批次2 纯 ID 回填：费用台账补柜名/商户名，运营列表不再只见编号。 */
    private void enrichNames(List<MerchantFeeLedger> rows) {
        if (rows == null || rows.isEmpty() || displayEnrichmentService == null) {
            return;
        }
        var devices = displayEnrichmentService.devices(
                rows.stream().map(MerchantFeeLedger::getDeviceId).toList());
        var merchants = displayEnrichmentService.merchantNames(
                rows.stream().map(MerchantFeeLedger::getMerchantId).toList());
        for (MerchantFeeLedger row : rows) {
            if (row.getDeviceId() != null && devices.get(row.getDeviceId()) != null) {
                row.setDeviceName(devices.get(row.getDeviceId()).deviceName());
            }
            row.setMerchantName(merchants.get(row.getMerchantId()));
        }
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
        // CONCURRENCY: 条件 UPDATE WHERE ledger_id=? AND status=PENDING 占位（updated<=0 幂等重读/409）；仅真正翻转行落审计与解锁联动
        MerchantFeeLedger row = feeLedgerMapper.selectById(ledgerId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "台账记录不存在");
        }
        merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
        if ("SETTLED".equals(row.getStatus())) {
            enrichNames(List.of(row));
            return row;
        }
        String settleRemark = remark == null ? "" : remark.trim();
        if (settleRemark.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结清依据不能为空");
        }
        if (settleRemark.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "结清依据不能超过 200 字");
        }
        MerchantFeeLedger patch = new MerchantFeeLedger();
        patch.setStatus("SETTLED");
        patch.setSettledAt(Instant.now());
        patch.setRemark(settleRemark);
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
                        + ",amountCents=" + settled.getAmountCents() + ",remark=" + settleRemark);
        enrichNames(List.of(settled));
        return settled;
    }

    /**
     * 批次2 费用撤销（作废）：仅 PENDING 可撤销，理由必填。
     * SETTLED 是已收款凭证不可撤销（误收走调账）；撤销后未结清累计可能归零，
     * 触发与结清相同的欠费解锁联动。CAS 占位防与 settle 并发双写。
     */
    @Transactional
    public MerchantFeeLedger voidLedger(Long operatorId, Long ledgerId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "撤销理由不能为空");
        }
        if (reason.trim().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "撤销理由不能超过 200 字");
        }
        MerchantFeeLedger row = feeLedgerMapper.selectById(ledgerId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "台账记录不存在");
        }
        merchantScopeService.requireMerchantAccess(operatorId, row.getMerchantId());
        if ("VOIDED".equals(row.getStatus())) {
            return row;
        }
        if ("SETTLED".equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "已结清费用不可撤销（已收款凭证），如需更正请走商户调账");
        }
        MerchantFeeLedger patch = new MerchantFeeLedger();
        patch.setStatus("VOIDED");
        patch.setRemark(reason.trim());
        int updated = feeLedgerMapper.update(patch, Wrappers.<MerchantFeeLedger>lambdaQuery()
                .eq(MerchantFeeLedger::getLedgerId, ledgerId)
                .eq(MerchantFeeLedger::getStatus, "PENDING"));
        if (updated <= 0) {
            MerchantFeeLedger latest = feeLedgerMapper.selectById(ledgerId);
            if (latest != null && "VOIDED".equals(latest.getStatus())) {
                return latest;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "台账状态已变更，请刷新后重试");
        }
        MerchantFeeLedger voided = feeLedgerMapper.selectById(ledgerId);
        if (voided == null) {
            voided = row;
            voided.setStatus("VOIDED");
        }
        dailyIncomeScheduler.unlockFeeOverdueIfCleared(voided.getMerchantId());
        auditService.appendLog(operatorId, "MERCHANT_FEE_LEDGER_VOID", "MERCHANT_FEE_LEDGER",
                String.valueOf(ledgerId),
                "merchant=" + voided.getMerchantId() + ",feeType=" + voided.getFeeType()
                        + ",amountCents=" + voided.getAmountCents() + ",reason=" + reason.trim());
        enrichNames(List.of(voided));
        return voided;
    }
}
