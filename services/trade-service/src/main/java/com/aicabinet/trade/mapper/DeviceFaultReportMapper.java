package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.DeviceFaultReport;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DeviceFaultReportMapper extends BaseTradeMapper<DeviceFaultReport> {

    /** V666 消费者本人报修列表（最近 50 条，与反馈/退余额列表上限同口径）。 */
    default List<DeviceFaultReport> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return selectList(Wrappers.<DeviceFaultReport>lambdaQuery()
                .eq(DeviceFaultReport::getUserId, userId)
                .orderByDesc(DeviceFaultReport::getCreatedAt)
                .orderByDesc(DeviceFaultReport::getId)
                .last("LIMIT 50"));
    }

    /**
     * 中危18 报修防重：同用户同柜同故障类型未终态报修（双击/并发重复提交合并
     * 为既有行，不再双建单；锁内查询，与落库同临界区）。
     */
    default java.util.Optional<DeviceFaultReport> findOpenByUserDeviceIssue(
            Long userId, String deviceId, String issueType) {
        return selectList(Wrappers.<DeviceFaultReport>lambdaQuery()
                .eq(DeviceFaultReport::getUserId, userId)
                .eq(DeviceFaultReport::getDeviceId, deviceId)
                .eq(DeviceFaultReport::getIssueType, issueType)
                .in(DeviceFaultReport::getStatus, "PENDING", "PROCESSING")
                .orderByDesc(DeviceFaultReport::getId)
                .last("LIMIT 1")).stream().findFirst();
    }

    /** V666 异常卡结案/领取回流：取该卡关联的全部未终态报修行。 */
    default List<DeviceFaultReport> findOpenByExceptionId(String exceptionId) {
        return selectList(Wrappers.<DeviceFaultReport>lambdaQuery()
                .eq(DeviceFaultReport::getExceptionId, exceptionId)
                .in(DeviceFaultReport::getStatus, "PENDING", "PROCESSING"));
    }

    /**
     * V666 状态 CAS：仅当当前状态在 fromStatuses 内才推进，0 行=已被并发推进/撤回，
     * 调用方重读后按现状态回包，不覆盖终态。handleNote/handledAt 为 null 时不写
     * （领取推进 PROCESSING 不抹已有说明）。
     */
    default int updateStatusCas(Long id, List<String> fromStatuses, String toStatus,
                                String handleNote, Instant handledAt) {
        var update = Wrappers.<DeviceFaultReport>lambdaUpdate()
                .eq(DeviceFaultReport::getId, id)
                .in(DeviceFaultReport::getStatus, fromStatuses)
                .set(DeviceFaultReport::getStatus, toStatus);
        if (handleNote != null) {
            update.set(DeviceFaultReport::getHandleNote, handleNote);
        }
        if (handledAt != null) {
            update.set(DeviceFaultReport::getHandledAt, handledAt);
        }
        return update(null, update);
    }

    /** V672 消费者报修幂等回查：同用户同键（不同用户同键互不冲突，含终态行）。 */
    default java.util.Optional<DeviceFaultReport> findByUserIdAndIdempotencyKey(
            Long userId, String idempotencyKey) {
        if (userId == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(selectOne(
                Wrappers.<DeviceFaultReport>lambdaQuery()
                        .eq(DeviceFaultReport::getUserId, userId)
                        .eq(DeviceFaultReport::getIdempotencyKey, idempotencyKey.trim())));
    }

    /**
     * V672 带键报修幂等 INSERT：命中部分唯一索引
     * {@code uk_device_fault_report_user_idempotency_key} 时 DO NOTHING 返回 0，
     * 调用方回查原单核对指纹后回放/409。禁 catch DuplicateKey 后同事务回查
     * （PG 事务已 aborted）。跨柜同键并发（(user,device) 锁互不覆盖）由此收口；
     * 无键单不走本方法（idempotency_key 恒 NULL 不碰撞）。
     * ON CONFLICT 谓词须与 V674 部分唯一索引完全一致，否则 PG 找不到匹配索引报错。
     *
     * @return 1=新插入（id 回填）；0=同键已报修
     */
    @org.apache.ibatis.annotations.Insert("""
            INSERT INTO device_fault_report
                (user_id, device_id, issue_type, description, contact_phone,
                 status, exception_id, idempotency_key, payload_fingerprint)
            VALUES
                (#{userId}, #{deviceId}, #{issueType}, #{description}, #{contactPhone},
                 #{status}, #{exceptionId}, #{idempotencyKey}, #{payloadFingerprint})
            ON CONFLICT (user_id, idempotency_key)
                WHERE user_id IS NOT NULL AND idempotency_key IS NOT NULL DO NOTHING
            """)
    @org.apache.ibatis.annotations.Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertIfAbsent(DeviceFaultReport row);
}
