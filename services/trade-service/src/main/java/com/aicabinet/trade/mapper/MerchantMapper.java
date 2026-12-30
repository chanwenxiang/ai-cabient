package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.Merchant;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.Collection;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

@Mapper
public interface MerchantMapper extends BaseTradeMapper<Merchant> {

    Merchant findByIdForUpdateRaw(@Param("merchantId") String merchantId);

    default Optional<Merchant> findByIdForUpdate(String merchantId) {
        return Optional.ofNullable(findByIdForUpdateRaw(merchantId));
    }

    /** page 为 0-based；merchantIds 为 null 表示不限范围。 */
    default Page<Merchant> searchPage(Collection<String> merchantIds, String keyword, int page, int size) {
        var q = Wrappers.<Merchant>lambdaQuery().orderByAsc(Merchant::getMerchantId);
        if (merchantIds != null) {
            if (merchantIds.isEmpty()) {
                return new Page<>(page + 1L, size, 0);
            }
            q.in(Merchant::getMerchantId, merchantIds);
        }
        if (keyword != null && !keyword.isBlank()) {
            // %/_ 转义后 ILIKE：keyword=% 不得匹配全部商户。
            String like = "%" + keyword.trim()
                    .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            q.and(w -> w.apply("merchant_id ILIKE {0} ESCAPE '\\'", like)
                    .or().apply("merchant_name ILIKE {0} ESCAPE '\\'", like));
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }

    // ── V604 商户治理 CAS（影响行数 0 = 状态已被并发推进，调用方重读后按幂等/冲突处理）──

    /**
     * 资质审核 CAS：仅当当前状态 = fromStatus 时推进到 toStatus。
     * 低危：存量 qualification_status 为 NULL 时服务层 normalizeQual 归一 PENDING，
     * CAS 须同口径把 NULL 视为 PENDING，否则恒 0 行冲突、资质永远审不了。
     */
    @Update("UPDATE merchant SET qualification_status = #{toStatus}, "
            + "qualification_reviewer_id = #{reviewerId}, qualification_reviewed_at = #{now}, "
            + "qualification_reject_reason = #{rejectReason}, updated_at = #{now} "
            + "WHERE merchant_id = #{merchantId} "
            + "AND (qualification_status = #{fromStatus} "
            + "OR (#{fromStatus} = 'PENDING' AND qualification_status IS NULL)) "
            + "AND is_deleted = false")
    int casQualificationStatus(@Param("merchantId") String merchantId,
                               @Param("fromStatus") String fromStatus,
                               @Param("toStatus") String toStatus,
                               @Param("reviewerId") Long reviewerId,
                               @Param("rejectReason") String rejectReason,
                               @Param("now") Instant now);

    /** 商户自助提交/重提资质：仅 PENDING/REJECTED 可提交，落 PENDING 并清驳回原因；APPROVED 不可自改。 */
    @Update("UPDATE merchant SET legal_person = #{legalPerson}, "
            + "business_license_url = #{businessLicenseUrl}, qualification_status = 'PENDING', "
            + "qualification_reject_reason = NULL, updated_at = #{now} "
            + "WHERE merchant_id = #{merchantId} "
            + "AND (qualification_status IS NULL "
            + "OR qualification_status IN ('PENDING', 'REJECTED')) "
            + "AND (exit_status IS NULL OR exit_status = 'NONE') AND is_deleted = false")
    int casQualificationSubmit(@Param("merchantId") String merchantId,
                               @Param("legalPerson") String legalPerson,
                               @Param("businessLicenseUrl") String businessLicenseUrl,
                               @Param("now") Instant now);

    /** 退出步1 冻结：NONE → EXIT_FROZEN，同时 status=INACTIVE 冻结消费者新开门。 */
    @Update("UPDATE merchant SET status = 'INACTIVE', exit_status = 'EXIT_FROZEN', "
            + "exit_operator_id = #{operatorId}, exit_frozen_at = #{now}, "
            + "exit_observation_ends_at = #{observationEndsAt}, updated_at = #{now} "
            + "WHERE merchant_id = #{merchantId} "
            + "AND (exit_status IS NULL OR exit_status = 'NONE') AND is_deleted = false")
    int casExitFreeze(@Param("merchantId") String merchantId,
                      @Param("operatorId") Long operatorId,
                      @Param("now") Instant now,
                      @Param("observationEndsAt") Instant observationEndsAt);

    /** 退出步2 观察期：EXIT_FROZEN → EXIT_OBSERVING（截止点已在冻结时定死，不顺延）。 */
    @Update("UPDATE merchant SET exit_status = 'EXIT_OBSERVING', exit_operator_id = #{operatorId}, "
            + "updated_at = #{now} WHERE merchant_id = #{merchantId} "
            + "AND exit_status = 'EXIT_FROZEN' AND is_deleted = false")
    int casExitObserve(@Param("merchantId") String merchantId,
                       @Param("operatorId") Long operatorId,
                       @Param("now") Instant now);

    /** 退出步3 净额结算：EXIT_OBSERVING → EXIT_SETTLED，落钱包/押金/净额/欠款快照。 */
    @Update("UPDATE merchant SET exit_status = 'EXIT_SETTLED', exit_operator_id = #{operatorId}, "
            + "exit_settled_at = #{now}, exit_wallet_balance_cents = #{walletBalanceCents}, "
            + "exit_wallet_frozen_cents = #{walletFrozenCents}, "
            + "exit_deposit_balance_cents = #{depositBalanceCents}, exit_net_cents = #{netCents}, "
            + "exit_debt_cents = #{debtCents}, updated_at = #{now} "
            + "WHERE merchant_id = #{merchantId} AND exit_status = 'EXIT_OBSERVING' "
            + "AND is_deleted = false")
    int casExitSettle(@Param("merchantId") String merchantId,
                      @Param("operatorId") Long operatorId,
                      @Param("now") Instant now,
                      @Param("walletBalanceCents") long walletBalanceCents,
                      @Param("walletFrozenCents") long walletFrozenCents,
                      @Param("depositBalanceCents") long depositBalanceCents,
                      @Param("netCents") long netCents,
                      @Param("debtCents") long debtCents);

    /** 退出步4 团队停用完成：EXIT_SETTLED → EXIT_COMPLETED。 */
    @Update("UPDATE merchant SET exit_status = 'EXIT_COMPLETED', exit_operator_id = #{operatorId}, "
            + "exit_completed_at = #{now}, updated_at = #{now} "
            + "WHERE merchant_id = #{merchantId} AND exit_status = 'EXIT_SETTLED' "
            + "AND is_deleted = false")
    int casExitComplete(@Param("merchantId") String merchantId,
                        @Param("operatorId") Long operatorId,
                        @Param("now") Instant now);
}
