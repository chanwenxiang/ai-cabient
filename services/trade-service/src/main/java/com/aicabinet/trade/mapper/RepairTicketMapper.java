package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.RepairTicket;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface RepairTicketMapper extends BaseTradeMapper<RepairTicket> {

    RepairTicket findByIdForUpdateRaw(@Param("ticketId") Long ticketId);

    default Optional<RepairTicket> findByIdForUpdate(Long ticketId) {
        return Optional.ofNullable(findByIdForUpdateRaw(ticketId));
    }

    /** V672 商户维修创建幂等回查：同创建人同键（不同创建人同键互不冲突）。 */
    default Optional<RepairTicket> findByCreatedByAndIdempotencyKey(
            Long createdBy, String idempotencyKey) {
        if (createdBy == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(selectOne(Wrappers.<RepairTicket>lambdaQuery()
                .eq(RepairTicket::getCreatedBy, createdBy)
                .eq(RepairTicket::getIdempotencyKey, idempotencyKey.trim())));
    }

    /**
     * V672 带键建维修单幂等 INSERT：命中部分唯一索引
     * {@code uk_repair_ticket_creator_idempotency_key} 时 DO NOTHING 返回 0，
     * 调用方回查原单核对指纹后回放/409。禁 catch DuplicateKey 后同事务回查
     * （PG 事务已 aborted）。跨柜同键并发（柜机锁互不覆盖）由此收口；
     * 无键单不走本方法（idempotency_key 恒 NULL 不碰撞）。
     * ON CONFLICT 谓词须与 V674 部分唯一索引完全一致，否则 PG 找不到匹配索引报错。
     *
     * @return 1=新插入（ticketId 回填）；0=同键已建单
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO repair_ticket
                (device_id, device_name, merchant_id, merchant_name, title,
                 fault_type, status, assignee, priority, remark, created_by,
                 created_at, updated_at, source, idempotency_key, payload_fingerprint)
            VALUES
                (#{deviceId}, #{deviceName}, #{merchantId}, #{merchantName}, #{title},
                 #{faultType}, #{status}, #{assignee}, #{priority}, #{remark}, #{createdBy},
                 #{createdAt}, #{updatedAt}, #{source}, #{idempotencyKey}, #{payloadFingerprint})
            ON CONFLICT (created_by, idempotency_key)
                WHERE created_by IS NOT NULL AND idempotency_key IS NOT NULL DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "ticketId", keyColumn = "ticket_id")
    int insertIfAbsent(RepairTicket ticket);
}
