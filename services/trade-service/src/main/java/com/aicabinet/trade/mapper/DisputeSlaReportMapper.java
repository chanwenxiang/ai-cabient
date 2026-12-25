package com.aicabinet.trade.mapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 争议 SLA 报表只读查询（独立 mapper，不改 DisputeService/DisputeTicketMapper）。
 * 首响近似 = 首条 OPERATOR/MERCHANT dispute_message 时间（工单表无首响/认领字段）。
 * 返回列名保持下划线（MyBatis Map 结果不做驼峰转换）。
 */
@Mapper
public interface DisputeSlaReportMapper {

    @Select("""
            SELECT t.ticket_id, t.status, t.created_at, t.resolved_at, t.closed_at,
                   (SELECT MIN(m.created_at) FROM dispute_message m
                     WHERE m.ticket_id = t.ticket_id
                       AND m.author_type IN ('OPERATOR', 'MERCHANT')) AS first_response_at
              FROM dispute_ticket t
             WHERE t.created_at >= #{since}
             ORDER BY t.created_at ASC
             LIMIT #{limit}
            """)
    List<Map<String, Object>> findTicketsSince(@Param("since") Instant since,
                                               @Param("limit") int limit);

    /** 当前仍 OPEN 且已超过补偿阈值的工单（不受报表窗口限制，最久未结在前）。 */
    @Select("""
            SELECT t.ticket_id, t.status, t.created_at
              FROM dispute_ticket t
             WHERE t.status = 'OPEN' AND t.created_at < #{cutoff}
             ORDER BY t.created_at ASC
             LIMIT #{limit}
            """)
    List<Map<String, Object>> findOpenOlderThan(@Param("cutoff") Instant cutoff,
                                                @Param("limit") int limit);
}
