package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantSettlementBillAdjustment;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MerchantSettlementBillAdjustmentMapper extends BaseTradeMapper<MerchantSettlementBillAdjustment> {
    default Optional<MerchantSettlementBillAdjustment> findByIdForUpdate(Long id) {
        return Optional.ofNullable(selectOne(Wrappers.<MerchantSettlementBillAdjustment>lambdaQuery()
                .eq(MerchantSettlementBillAdjustment::getAdjustmentId, id).last("FOR UPDATE")));
    }

    default Optional<MerchantSettlementBillAdjustment> findByMerchantAndKey(String merchantId, String key) {
        return Optional.ofNullable(selectOne(Wrappers.<MerchantSettlementBillAdjustment>lambdaQuery()
                .eq(MerchantSettlementBillAdjustment::getMerchantId, merchantId)
                .eq(MerchantSettlementBillAdjustment::getIdempotencyKey, key)));
    }

    default List<MerchantSettlementBillAdjustment> listByBill(String billNo) {
        return selectList(Wrappers.<MerchantSettlementBillAdjustment>lambdaQuery()
                .eq(MerchantSettlementBillAdjustment::getBillNo, billNo)
                .orderByAsc(MerchantSettlementBillAdjustment::getAdjustmentId));
    }

    default List<MerchantSettlementBillAdjustment> listApproved(String merchantId, LocalDate periodMonth) {
        return selectList(Wrappers.<MerchantSettlementBillAdjustment>lambdaQuery()
                .eq(MerchantSettlementBillAdjustment::getMerchantId, merchantId)
                .eq(MerchantSettlementBillAdjustment::getPeriodMonth, periodMonth)
                .eq(MerchantSettlementBillAdjustment::getStatus, "APPROVED"));
    }
}
