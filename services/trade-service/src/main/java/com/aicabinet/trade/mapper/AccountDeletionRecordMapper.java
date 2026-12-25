package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.AccountDeletionRecord;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AccountDeletionRecordMapper extends BaseTradeMapper<AccountDeletionRecord> {

    /** 该标识最近一次注销时间（无记录返回 null）。 */
    @Select("""
            SELECT MAX(deleted_at) FROM account_deletion_record
             WHERE identity_type = #{identityType} AND identity_hash = #{identityHash}
            """)
    Instant findLatestDeletedAt(@Param("identityType") String identityType,
                                @Param("identityHash") String identityHash);
}
