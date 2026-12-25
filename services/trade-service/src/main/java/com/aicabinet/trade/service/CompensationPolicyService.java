package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CompensationPolicyDto;
import org.springframework.stereotype.Service;

/**
 * 客服赔付标准表读取与试算（第二轮审查 #10）。
 *
 * <p>标准全部落 system_config 的 compensation.* 键（V606 种子、运营台可调），
 * 本类只做「读配置 + 纯试算」，不散落硬编码、不直接发券/退款——执行仍走既有
 * 退款/发券链，客服按试算结果与审批分级走流程。金额一律整数分。
 *
 * <ul>
 *   <li>误扣：全额退（mischargeFullRefund）+ 补偿券 mischargeCouponCents；</li>
 *   <li>过期品：退一赔 N（expiredItemMultiplier，默认 3），赔付部分上限
 *       expiredItemCompensationCapCents；</li>
 *   <li>争议超 disputeOverdueHours（默认 72h）未结：补偿券 disputeOverdueCouponCents；</li>
 *   <li>审批分级（V637 三级压两级，与客服动钱单笔额度对齐）：
 *       ≤approvalAutoMaxCents（默认 ¥100）客服自批，超出主管/经理批（SUPERVISOR）。
 *       approvalSupervisorMaxCents 键保留作 DTO/存量配置兼容，不再切分第三级。</li>
 * </ul>
 * 配置值非法（≤0 的上限型键）回落默认值，fail-safe 不放大赔付。
 */
@Service
public class CompensationPolicyService {

    // 键常量单源在 SystemConfigService（注册表/危险族判据所在处，V606 九键删行可重建）；
    // 本处仅保留别名供既有调用方引用，禁止再写字面量造成双源分叉。
    public static final String KEY_MISCHARGE_FULL_REFUND =
            SystemConfigService.COMPENSATION_MISCHARGE_FULL_REFUND;
    public static final String KEY_MISCHARGE_COUPON_CENTS =
            SystemConfigService.COMPENSATION_MISCHARGE_COUPON_CENTS;
    public static final String KEY_EXPIRED_MULTIPLIER =
            SystemConfigService.COMPENSATION_EXPIRED_ITEM_MULTIPLIER;
    public static final String KEY_EXPIRED_CAP_CENTS =
            SystemConfigService.COMPENSATION_EXPIRED_ITEM_CAP_CENTS;
    public static final String KEY_DISPUTE_OVERDUE_HOURS =
            SystemConfigService.COMPENSATION_DISPUTE_OVERDUE_HOURS;
    public static final String KEY_DISPUTE_OVERDUE_COUPON_CENTS =
            SystemConfigService.COMPENSATION_DISPUTE_OVERDUE_COUPON_CENTS;
    public static final String KEY_APPROVAL_AUTO_MAX_CENTS =
            SystemConfigService.COMPENSATION_APPROVAL_AUTO_MAX_CENTS;
    public static final String KEY_APPROVAL_SUPERVISOR_MAX_CENTS =
            SystemConfigService.COMPENSATION_APPROVAL_SUPERVISOR_MAX_CENTS;

    public static final int DEFAULT_MISCHARGE_COUPON_CENTS = 500;
    public static final int DEFAULT_EXPIRED_MULTIPLIER = 3;
    public static final int DEFAULT_EXPIRED_CAP_CENTS = 100_000;
    public static final int DEFAULT_DISPUTE_OVERDUE_HOURS = 72;
    public static final int DEFAULT_DISPUTE_OVERDUE_COUPON_CENTS = 500;
    /** 客服自批上限默认 10000 分 = ¥100，与 cs.money 单笔免审批额度对齐（V637 由 ¥20 放宽）。 */
    public static final int DEFAULT_APPROVAL_AUTO_MAX_CENTS = 10_000;
    /** 存量兼容默认值；两级分级后不再据此切出 MANAGER 级。 */
    public static final int DEFAULT_APPROVAL_SUPERVISOR_MAX_CENTS = 20_000;

    /** 两级：AUTO 客服自批 / SUPERVISOR 主管（经理/财务同级）。MANAGER 仅保留枚举兼容存量调用方，试算不再返回。 */
    public enum ApprovalTier { AUTO, SUPERVISOR, MANAGER }

    /** 试算结果：退款分 + 赔付/补偿券分 + 合计 + 审批分级（按合计判定）。 */
    public record Quote(long refundCents, long compensationCents, long totalCents, ApprovalTier approvalTier) {}

    private final SystemConfigService systemConfigService;

    public CompensationPolicyService(SystemConfigService systemConfigService) {
        this.systemConfigService = systemConfigService;
    }

    public CompensationPolicyDto snapshot() {
        return new CompensationPolicyDto(
                systemConfigService.getBoolean(KEY_MISCHARGE_FULL_REFUND, true),
                positive(KEY_MISCHARGE_COUPON_CENTS, DEFAULT_MISCHARGE_COUPON_CENTS),
                positive(KEY_EXPIRED_MULTIPLIER, DEFAULT_EXPIRED_MULTIPLIER),
                positive(KEY_EXPIRED_CAP_CENTS, DEFAULT_EXPIRED_CAP_CENTS),
                positive(KEY_DISPUTE_OVERDUE_HOURS, DEFAULT_DISPUTE_OVERDUE_HOURS),
                positive(KEY_DISPUTE_OVERDUE_COUPON_CENTS, DEFAULT_DISPUTE_OVERDUE_COUPON_CENTS),
                positive(KEY_APPROVAL_AUTO_MAX_CENTS, DEFAULT_APPROVAL_AUTO_MAX_CENTS),
                positive(KEY_APPROVAL_SUPERVISOR_MAX_CENTS, DEFAULT_APPROVAL_SUPERVISOR_MAX_CENTS));
    }

    /** 误扣：全额退误扣金额 + 补偿券。full_refund 关闭时只发补偿券、退款走人工判定。 */
    public Quote quoteMischarge(long mischargedCents) {
        CompensationPolicyDto p = snapshot();
        long refund = p.mischargeFullRefund() ? Math.max(0, mischargedCents) : 0;
        return quote(refund, p.mischargeCouponCents(), p);
    }

    /** 过期品：退商品价 + 赔 multiplier 倍（赔付部分封顶 cap）。 */
    public Quote quoteExpiredItem(long priceCents) {
        CompensationPolicyDto p = snapshot();
        long price = Math.max(0, priceCents);
        long compensation = Math.min(price * p.expiredItemMultiplier(), p.expiredItemCompensationCapCents());
        return quote(price, compensation, p);
    }

    /** 争议超阈值未结：补偿券（无退款部分）。 */
    public Quote quoteDisputeOverdue() {
        CompensationPolicyDto p = snapshot();
        return quote(0, p.disputeOverdueCouponCents(), p);
    }

    public ApprovalTier approvalTier(long totalCents) {
        return approvalTier(totalCents, snapshot());
    }

    private Quote quote(long refundCents, long compensationCents, CompensationPolicyDto p) {
        long total = refundCents + compensationCents;
        return new Quote(refundCents, compensationCents, total, approvalTier(total, p));
    }

    private static ApprovalTier approvalTier(long totalCents, CompensationPolicyDto p) {
        // 两级：自批上限内 AUTO，超出统一 SUPERVISOR（主管/经理/财务同级审批）
        return totalCents <= p.approvalAutoMaxCents()
                ? ApprovalTier.AUTO : ApprovalTier.SUPERVISOR;
    }

    private int positive(String key, int fallback) {
        int value = systemConfigService.getInt(key, fallback);
        return value > 0 ? value : fallback;
    }
}
