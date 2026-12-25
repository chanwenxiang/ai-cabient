package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantWalletAdjustHold;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

/** 大额调账冻结待审单（V605）。 */
@Mapper
public interface MerchantWalletAdjustHoldMapper extends BaseTradeMapper<MerchantWalletAdjustHold> {

    @Select("SELECT * FROM merchant_wallet_adjust_hold WHERE request_no = #{requestNo} LIMIT 1")
    MerchantWalletAdjustHold selectByRequestNo(@Param("requestNo") String requestNo);

    /** CAS 推进终态：0 行 = 已被并发终审结算，调用方不得再动钱。 */
    @Update("UPDATE merchant_wallet_adjust_hold "
            + "SET status = #{toStatus}, reviewer_id = #{reviewerId}, updated_at = #{now} "
            + "WHERE request_no = #{requestNo} AND status = 'HELD'")
    int casSettle(@Param("requestNo") String requestNo,
                  @Param("toStatus") String toStatus,
                  @Param("reviewerId") Long reviewerId,
                  @Param("now") Instant now);
}
