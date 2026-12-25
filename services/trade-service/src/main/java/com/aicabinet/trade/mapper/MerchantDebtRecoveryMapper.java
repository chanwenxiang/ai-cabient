package com.aicabinet.trade.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** V604 欠款追偿记录写入：唯一键 (merchant_id, source) + ON CONFLICT DO NOTHING，重复结算不重复挂账。 */
@Mapper
public interface MerchantDebtRecoveryMapper extends BaseTradeMapper<com.aicabinet.trade.domain.MerchantDebtRecovery> {

    @Insert("INSERT INTO merchant_debt_recovery "
            + "(merchant_id, source, amount_cents, status, net_cents, wallet_balance_cents, "
            + "deposit_balance_cents, created_by, created_at, updated_at) "
            + "VALUES (#{merchantId}, 'EXIT_SETTLEMENT', #{amountCents}, 'OPEN', #{netCents}, "
            + "#{walletBalanceCents}, #{depositBalanceCents}, #{createdBy}, now(), now()) "
            + "ON CONFLICT (merchant_id, source) DO NOTHING")
    int insertExitDebtIfAbsent(@Param("merchantId") String merchantId,
                               @Param("amountCents") long amountCents,
                               @Param("netCents") long netCents,
                               @Param("walletBalanceCents") long walletBalanceCents,
                               @Param("depositBalanceCents") long depositBalanceCents,
                               @Param("createdBy") Long createdBy);
}
