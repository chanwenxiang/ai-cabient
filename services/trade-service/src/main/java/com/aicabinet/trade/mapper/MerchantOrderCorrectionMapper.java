package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantOrderCorrection;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface MerchantOrderCorrectionMapper extends BaseTradeMapper<MerchantOrderCorrection> {

    default Optional<MerchantOrderCorrection> findByClientRequestNo(String clientRequestNo) {
        if (clientRequestNo == null || clientRequestNo.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<MerchantOrderCorrection>lambdaQuery()
                .eq(MerchantOrderCorrection::getClientRequestNo, clientRequestNo.trim())));
    }

    /** 条件推进终态：只允许 PENDING → SUCCEEDED/FAILED，返回 0 = 已被并发处理。 */
    @Update("""
            UPDATE merchant_order_correction
               SET correction_state = #{state},
                   refund_no = #{refundNo},
                   result_message = #{resultMessage},
                   error_message = #{errorMessage},
                   updated_at = #{now}
             WHERE correction_id = #{correctionId}
               AND correction_state = 'PENDING'
            """)
    int finishIfPending(@Param("correctionId") long correctionId,
                        @Param("state") String state,
                        @Param("refundNo") String refundNo,
                        @Param("resultMessage") String resultMessage,
                        @Param("errorMessage") String errorMessage,
                        @Param("now") Instant now);

    /** 失败重试重开：只允许 FAILED → PENDING（复用同一 correction_no 与渠道退款幂等键，不另起新退款号）。 */
    @Update("""
            UPDATE merchant_order_correction
               SET correction_state = 'PENDING',
                   error_message = NULL,
                   result_message = NULL,
                   updated_at = #{now}
             WHERE correction_id = #{correctionId}
               AND correction_state = 'FAILED'
            """)
    int reopenIfFailed(@Param("correctionId") long correctionId, @Param("now") Instant now);

    default List<MerchantOrderCorrection> search(String orderId, String merchantId, String type,
                                                 String state, java.util.Set<String> deviceIds,
                                                 int page, int size) {
        // 归属 fail-closed：空集合绝不省略 IN 条件查全表
        if (deviceIds != null && deviceIds.isEmpty()) {
            return List.of();
        }
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        long offset = (long) safePage * safeSize;
        var q = Wrappers.<MerchantOrderCorrection>lambdaQuery()
                .eq(orderId != null && !orderId.isBlank(), MerchantOrderCorrection::getOrderId,
                        orderId == null ? null : orderId.trim())
                .eq(merchantId != null && !merchantId.isBlank(), MerchantOrderCorrection::getMerchantId,
                        merchantId == null ? null : merchantId.trim())
                .eq(type != null && !type.isBlank(), MerchantOrderCorrection::getCorrectionType,
                        type == null ? null : type.trim())
                .eq(state != null && !state.isBlank(), MerchantOrderCorrection::getCorrectionState,
                        state == null ? null : state.trim())
                .in(deviceIds != null, MerchantOrderCorrection::getDeviceId, deviceIds)
                .orderByDesc(MerchantOrderCorrection::getCorrectionId)
                .last("LIMIT " + safeSize + " OFFSET " + offset);
        return selectList(q);
    }

    default long count(String orderId, String merchantId, String type, String state,
                       java.util.Set<String> deviceIds) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return 0L;
        }
        return selectCount(Wrappers.<MerchantOrderCorrection>lambdaQuery()
                .eq(orderId != null && !orderId.isBlank(), MerchantOrderCorrection::getOrderId,
                        orderId == null ? null : orderId.trim())
                .eq(merchantId != null && !merchantId.isBlank(), MerchantOrderCorrection::getMerchantId,
                        merchantId == null ? null : merchantId.trim())
                .eq(type != null && !type.isBlank(), MerchantOrderCorrection::getCorrectionType,
                        type == null ? null : type.trim())
                .eq(state != null && !state.isBlank(), MerchantOrderCorrection::getCorrectionState,
                        state == null ? null : state.trim())
                .in(deviceIds != null, MerchantOrderCorrection::getDeviceId, deviceIds));
    }
}
