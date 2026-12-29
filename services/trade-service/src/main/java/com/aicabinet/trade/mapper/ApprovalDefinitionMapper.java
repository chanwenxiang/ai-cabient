package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ApprovalDefinition;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ApprovalDefinitionMapper extends BaseTradeMapper<ApprovalDefinition> {

    default java.util.List<ApprovalDefinition> findAllOrderByBizType() {
        return selectList(Wrappers.<ApprovalDefinition>lambdaQuery()
                .orderByAsc(ApprovalDefinition::getBizType));
    }

    /** 外部82条 8-3：定义行锁，串行化「改定义」与「发起实例」，在途判定不被并发发起绕过。 */
    default Optional<ApprovalDefinition> findByIdForUpdate(Long defId) {
        return Optional.ofNullable(selectOne(Wrappers.<ApprovalDefinition>lambdaQuery()
                .eq(ApprovalDefinition::getDefId, defId)
                .last("FOR UPDATE")));
    }

    default Optional<ApprovalDefinition> findByBizType(String bizType) {
        return selectList(Wrappers.<ApprovalDefinition>lambdaQuery()
                .eq(ApprovalDefinition::getBizType, bizType)
                .last("LIMIT 1")).stream().findFirst();
    }
}
