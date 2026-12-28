package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MemberLevelRule;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MemberLevelRuleMapper extends BaseTradeMapper<MemberLevelRule> {

    MemberLevelRule findByIdForUpdateRaw(@Param("id") Long id);

    default Optional<MemberLevelRule> findByIdForUpdate(Long id) {
        return Optional.ofNullable(findByIdForUpdateRaw(id));
    }

    MemberLevelRule findByLevelCodeForUpdateRaw(@Param("levelCode") String levelCode);

    default Optional<MemberLevelRule> findByLevelCodeForUpdate(String levelCode) {
        return Optional.ofNullable(findByLevelCodeForUpdateRaw(levelCode));
    }

    default Optional<MemberLevelRule> findByLevelCode(String levelCode) {
    return Optional.ofNullable(selectOne(Wrappers.<MemberLevelRule>lambdaQuery().eq(MemberLevelRule::getLevelCode, levelCode)));
    }

    default List<MemberLevelRule> findByStatus(String status) {
    // 存量小写 status 不得静默死档（写侧已归一，此处与读侧判定同口径）
    return selectList(Wrappers.<MemberLevelRule>lambdaQuery().apply("UPPER(status) = {0}", status));
    }

    default List<MemberLevelRule> findByStatusOrderBySortorderAsc(String status) {
    return selectList(Wrappers.<MemberLevelRule>lambdaQuery().apply("UPPER(status) = {0}", status).orderByAsc(MemberLevelRule::getSortorder).orderByAsc(MemberLevelRule::getId));
    }

}
