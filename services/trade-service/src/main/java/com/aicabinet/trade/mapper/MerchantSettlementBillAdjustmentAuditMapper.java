package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantSettlementBillAdjustmentAudit;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MerchantSettlementBillAdjustmentAuditMapper extends BaseTradeMapper<MerchantSettlementBillAdjustmentAudit> {
    default List<MerchantSettlementBillAdjustmentAudit> listByAdjustment(Long adjustmentId) {
        return selectList(Wrappers.<MerchantSettlementBillAdjustmentAudit>lambdaQuery()
                .eq(MerchantSettlementBillAdjustmentAudit::getAdjustmentId, adjustmentId)
                .orderByAsc(MerchantSettlementBillAdjustmentAudit::getAuditId));
    }
}
