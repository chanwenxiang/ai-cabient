package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceSettlementCredential;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;

public interface DeviceSettlementCredentialMapper
        extends BaseTradeMapper<DeviceSettlementCredential> {

    /** 轮换/吊销后复签：显式清撤销标记（updateById 忽略 null 清不掉列，见 check-mybatis-null-clear）。 */
    @Update("""
            UPDATE device_settlement_credential
            SET secret_salt = #{salt},
                secret_hash = #{hash},
                status = 'ACTIVE',
                issued_by = #{operatorId},
                rotated_at = #{rotatedAt},
                revoked_at = NULL,
                revoke_reason = NULL
            WHERE device_id = #{deviceId}
            """)
    int clearRevocationAndRotate(@Param("deviceId") String deviceId,
                                 @Param("salt") String salt,
                                 @Param("hash") String hash,
                                 @Param("operatorId") Long operatorId,
                                 @Param("rotatedAt") Instant rotatedAt);
}
