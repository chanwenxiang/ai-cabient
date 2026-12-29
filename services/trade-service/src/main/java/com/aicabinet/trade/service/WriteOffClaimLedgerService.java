package com.aicabinet.trade.service;

import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.WriteOffDto;
import com.aicabinet.trade.support.ScheduleZones;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * V311 配套：**待索赔台账**（缺口 #4 方案 C）。
 *
 * <p>🔴 <b>为什么是台账而不是「自动冲减供应商应付」</b>：
 * 盘亏**不等于**供应商赔 —— 过期报损、搬运破损、用户拿走，责任方各不相同。
 * 在责任归属没认定完之前自动冲供应商应付，**本身就是错的**。
 *
 * <p>而「精确冲减」在业务上也不成立：用户已确认**同一 SKU 来自多个供应商**
 * ⇒ 一个批次可能横跨多张采购单 ⇒无法确定该冲减哪一家。
 * （老系统 `ego-automat` 更是压根没有采购模块 —— 它的供货商是
 * **按手机号**记的 `user_contect_mobile`，没有「SKU→供应商」概念。）
 *
 * <p>⇒ 本台账是**方案 C**：先把「谁该赔、赔多少」记清楚，
 * **等追偿实际发生再走支付流程**，不预先动应付账。
 */
@Service
public class WriteOffClaimLedgerService {

    private final InventoryWriteOffMapper writeOffMapper;
    private final MerchantScopeService merchantScopeService;

    public WriteOffClaimLedgerService(InventoryWriteOffMapper writeOffMapper,
                                      MerchantScopeService merchantScopeService) {
        this.writeOffMapper = writeOffMapper;
        this.merchantScopeService = merchantScopeService;
    }

    /** 设备范围下推集合：null=不限（全局），空=无可见柜机（直接空结果，仓库侧行亦不外露）。 */
    private java.util.Collection<String> scopedDeviceIds(Long operatorId) {
        return merchantScopeService.pushdownDeviceIds(operatorId, null);
    }

    /**
     * 待索赔台账：有责任方且索赔额 > 0 的报损记录。
     *
     * <p>🔴 筛选条件为什么是「责任方非空 **且** 索赔额 > 0」：
     * 只有这两项都填了，才构成一笔**可追偿的**主张。
     * 缺任一项的记录仍留在 {@code inventory_write_off} 里（可查、可补），
     * 但不该出现在「要向人追钱」的清单里 ——
     * 混进来会让清单虚高、真正要追的钱被淹没。
     *
     * @param party 责任方过滤（null = 全部）
     * @param from/to 日期区间（含端点），null =不限
     */
    @Transactional(readOnly = true)
    public PageResult<WriteOffDto> listClaims(String party, LocalDate from, LocalDate to, int page, int size) {
        return listClaims(null, party, from, to, null, page, size);
    }

    /**
     * @param writeOffId 单笔定位（月结单 CLAIM 行跳转）：仍走同一台账口径过滤，
     *                   金额未定/NONE 等不可追偿记录定位不到是预期，不绕过口径直查。
     */
    @Transactional(readOnly = true)
    public PageResult<WriteOffDto> listClaims(String party, LocalDate from, LocalDate to,
                                              Long writeOffId, int page, int size) {
        return listClaims(null, party, from, to, writeOffId, page, size);
    }

    /** 带操作人设备范围的台账（控制器入口）：范围下推到查询，空参数不能绕过。 */
    @Transactional(readOnly = true)
    public PageResult<WriteOffDto> listClaims(Long operatorId, String party, LocalDate from, LocalDate to,
                                              Long writeOffId, int page, int size) {
        return listClaims(operatorId, party, from, to, writeOffId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<WriteOffDto> listClaims(Long operatorId, String party, LocalDate from, LocalDate to,
                                              Long writeOffId, String keyword, int page, int size) {
        requireDateRange(from, to);
        java.util.Collection<String> deviceIds = scopedDeviceIds(operatorId);
        int safePage0 = Math.max(page, 0);
        int safeSize0 = Math.min(Math.max(size, 1), 100);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new PageResult<>(List.of(), safePage0, safeSize0, 0L);
        }
        String partyFilter = party == null || party.isBlank() ? null : party.trim();
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var q = Wrappers.<InventoryWriteOff>lambdaQuery()
                .isNotNull(InventoryWriteOff::getResponsibleParty)
                .ne(InventoryWriteOff::getResponsibleParty, "")
                // NONE=已认定无责任方、UNDETERMINED=待判定：都不是可追偿主张，
                // 即使历史数据误填了索赔额也不得进「待索赔」清单/汇总。
                .notIn(InventoryWriteOff::getResponsibleParty, "NONE", "UNDETERMINED")
                .isNotNull(InventoryWriteOff::getClaimAmountCents)
                .gt(InventoryWriteOff::getClaimAmountCents, 0L)
                .eq(partyFilter != null, InventoryWriteOff::getResponsibleParty, partyFilter)
                .eq(writeOffId != null, InventoryWriteOff::getWriteOffId, writeOffId)
                .in(deviceIds != null, InventoryWriteOff::getDeviceId, deviceIds)
                .ge(from != null, InventoryWriteOff::getCreatedAt, from == null ? null : from.atStartOfDay(ScheduleZones.ZONE).toInstant())
                // to 含端点 = [to, to+1) 左闭右开；原 le(to+1 00:00) 会把次日零点整的记录误纳。
                .lt(to != null, InventoryWriteOff::getCreatedAt, to == null ? null : to.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant())
                .orderByDesc(InventoryWriteOff::getCreatedAt)
                .orderByDesc(InventoryWriteOff::getWriteOffId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(InventoryWriteOff::getSkuId, kw)
                        .or().like(InventoryWriteOff::getBatchNo, kw)
                        .or().like(InventoryWriteOff::getClaimNo, kw)
                        .or().like(InventoryWriteOff::getDeviceId, kw)
                        .or().like(InventoryWriteOff::getWarehouseId, kw)
                        .or().like(InventoryWriteOff::getReason, kw)
                        .or().like(InventoryWriteOff::getResponsibleParty, kw);
                if (idKw != null) {
                    w.or().eq(InventoryWriteOff::getWriteOffId, idKw);
                }
            });
        }
        // 入参 page 为 0 起（全站 wire 约定），MyBatis-Plus Page 为 1 起：必须 +1，
        // 原直传 page 会让第 2 页重复第 1 页、末页永远看不到。
        Page<InventoryWriteOff> p = writeOffMapper.selectPage(new Page<>(safePage + 1L, safeSize), q);
        List<WriteOffDto> rows = p.getRecords().stream().map(this::toDto).toList();
        return new PageResult<>(rows, safePage, safeSize, p.getTotal());
    }

    private static void requireDateRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
    }

    /**
     * 台账汇总：按责任方聚合索赔额。
     *
     * <p>🔴 <b>金额求和交给 SQL</b>：跨 90 天 × 多责任方行数上千，
     * 在 Java 里求和会引入 long 溢出与「部分行丢失」的静默风险。
     */
    @Transactional(readOnly = true)
    public List<java.util.Map<String, Object>> sumByParty(LocalDate from, LocalDate to) {
        return sumByParty(null, from, to);
    }

    /** 带操作人设备范围的汇总（与台账同一下推口径，汇总不能比台账多看）。 */
    @Transactional(readOnly = true)
    public List<java.util.Map<String, Object>> sumByParty(Long operatorId, LocalDate from, LocalDate to) {
        requireDateRange(from, to);
        java.util.Collection<String> deviceIds = scopedDeviceIds(operatorId);
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        return writeOffMapper.selectMaps(Wrappers.<InventoryWriteOff>query()
                .select("responsible_party",
                        "SUM(claim_amount_cents) AS claim_cents",
                        "COUNT(*) AS claim_count")
                .isNotNull("responsible_party")
                .ne("responsible_party", "")
                .notIn("responsible_party", "NONE", "UNDETERMINED")
                .isNotNull("claim_amount_cents")
                .gt("claim_amount_cents", 0L)
                .in(deviceIds != null, "device_id", deviceIds)
                .ge(from != null, "created_at", from == null ? null : from.atStartOfDay(ScheduleZones.ZONE).toInstant())
                .lt(to != null, "created_at", to == null ? null : to.plusDays(1).atStartOfDay(ScheduleZones.ZONE).toInstant())
                .groupBy("responsible_party")
                .orderByAsc("responsible_party"));
    }

    private WriteOffDto toDto(InventoryWriteOff e) {
        return new WriteOffDto(
                e.getWriteOffId(),
                e.getDeviceId(),
                e.getWarehouseId(),
                e.getBinId(),
                e.getSkuId(),
                e.getBatchNo(),
                e.getQuantity(),
                e.getReason(),
                e.getReasonCategory(),
                e.getResponsibleParty(),
                e.getClaimNo(),
                e.getClaimAmountCents(),
                e.getCostCents(),
                e.getOperatorId(),
                e.getCreatedAt());
    }
}
