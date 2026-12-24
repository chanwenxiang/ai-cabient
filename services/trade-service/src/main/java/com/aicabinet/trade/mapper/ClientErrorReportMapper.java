package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ClientErrorReport;
import java.time.Instant;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 前端异常聚合 Mapper（V597）：upsert 累计 + 保留期清理。 */
@Mapper
public interface ClientErrorReportMapper {

    /**
     * 按 (app, fingerprint) 聚合：首次插入样本行，后续只累加次数、推进 last_seen_at，
     * 样本字段以最新一次为准（route/release 可能随版本变化）。
     */
    @Insert("""
            INSERT INTO client_error_report
                (app, fingerprint, kind, name, message, stack_sample, route, info, release,
                 total_count, first_seen_at, last_seen_at)
            VALUES
                (#{app}, #{fingerprint}, #{kind}, #{name}, #{message}, #{stackSample},
                 #{route}, #{info}, #{release}, #{totalCount}, #{firstSeenAt}, #{lastSeenAt})
            ON CONFLICT (app, fingerprint) DO UPDATE SET
                kind = EXCLUDED.kind,
                name = EXCLUDED.name,
                message = EXCLUDED.message,
                stack_sample = EXCLUDED.stack_sample,
                route = EXCLUDED.route,
                info = EXCLUDED.info,
                release = EXCLUDED.release,
                total_count = client_error_report.total_count + EXCLUDED.total_count,
                last_seen_at = GREATEST(client_error_report.last_seen_at, EXCLUDED.last_seen_at)
            """)
    int upsertAggregate(ClientErrorReport row);

    /** 保留期清理：删 last_seen_at 早于截止时刻的行，返回删除行数。 */
    @Delete("DELETE FROM client_error_report WHERE last_seen_at < #{cutoff}")
    int deleteLastSeenBefore(@Param("cutoff") Instant cutoff);
}
