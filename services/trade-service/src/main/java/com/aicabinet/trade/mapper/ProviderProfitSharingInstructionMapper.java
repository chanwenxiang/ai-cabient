package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ProviderProfitSharingInstruction;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.util.Optional;

@Mapper
public interface ProviderProfitSharingInstructionMapper
        extends BaseTradeMapper<ProviderProfitSharingInstruction> {

    default Optional<ProviderProfitSharingInstruction> findByOrderId(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<ProviderProfitSharingInstruction>lambdaQuery()
                .eq(ProviderProfitSharingInstruction::getOrderId, orderId.trim())));
    }
}
