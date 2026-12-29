package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ApprovalInstance;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ApprovalInstanceMapper extends BaseTradeMapper<ApprovalInstance> {

    ApprovalInstance findByIdForUpdateRaw(@Param("instanceId") Long instanceId);

    default Optional<ApprovalInstance> findByIdForUpdate(Long instanceId) {
        return Optional.ofNullable(findByIdForUpdateRaw(instanceId));
    }

    default Optional<ApprovalInstance> findByBizTypeAndBizId(String bizType, String bizId) {
        return selectList(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getBizType, bizType)
                .eq(ApprovalInstance::getBizId, bizId)
                .last("LIMIT 1")).stream().findFirst();
    }

    default Optional<ApprovalInstance> findPendingByBizTypeAndBizId(String bizType, String bizId) {
        return selectList(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getBizType, bizType)
                .eq(ApprovalInstance::getBizId, bizId)
                .eq(ApprovalInstance::getStatus, "PENDING")
                .last("LIMIT 1")).stream().findFirst();
    }

    default List<ApprovalInstance> findPendingByBizTypeAndBizIds(String bizType, Collection<String> bizIds) {
        if (bizType == null || bizType.isBlank() || bizIds == null || bizIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getBizType, bizType.trim())
                .in(ApprovalInstance::getBizId, bizIds)
                .eq(ApprovalInstance::getStatus, "PENDING"));
    }

    default long countByDefId(Long defId) {
        return selectCount(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getDefId, defId));
    }

    /** 改定义在途警告：在途（PENDING）实例数。 */
    default long countPendingByDefId(Long defId) {
        Long c = selectCount(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getDefId, defId)
                .eq(ApprovalInstance::getStatus, "PENDING"));
        return c == null ? 0L : c;
    }

    /**
     * 外部82条 8-3：无定义快照的存量在途（PENDING）实例数。带快照在途单
     * 推进只读快照、改定义不影响；仅此类存量单推进仍回退现行定义，
     * 改定义结构性变更对其保留 fail-closed 拦截（见 updateDefinition）。
     */
    default long countPendingWithoutSnapshotByDefId(Long defId) {
        Long c = selectCount(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getDefId, defId)
                .eq(ApprovalInstance::getStatus, "PENDING")
                .isNull(ApprovalInstance::getDefinitionSnapshotJson));
        return c == null ? 0L : c;
    }

    /**
     * 日累计防拆单/拆行事务锁：同 bizType + 同提交人串行化「读当日累计 → 建实例」，
     * 防两笔并发各自读到旧累计双双小额自过。必须由调用方事务包裹；xact 锁随
     * 提交/回滚自动释放（写法同 PaymentOperationMapper.lockChannelFeeDay）。
     */
    @Select("SELECT pg_advisory_xact_lock(hashtextextended("
            + "concat('approval-daily:', #{bizType}, ':', #{submitterId}), 0))")
    String lockDailyCumulative(@Param("bizType") String bizType,
                               @Param("submitterId") Long submitterId);

    /**
     * 日累计防拆单/拆行：同类型同提交人、since（上海业务日零点）起发起、
     * 未驳回/未取消实例的已登记金额（分）合计——PENDING 待批与 APPROVED
     * 已批/小额自过均计入，REJECTED 驳回/CANCELLED 作废不计，金额未知
     * （null）不计。excludeBizId 排除本单自身（重提重启时旧实例不重复计入）。
     */
    default long sumAmountCentsBySubmitterSince(String bizType, Long submitterId,
                                                java.time.Instant since, String excludeBizId) {
        return selectList(Wrappers.<ApprovalInstance>lambdaQuery()
                .eq(ApprovalInstance::getBizType, bizType)
                .eq(ApprovalInstance::getSubmitterId, submitterId)
                .ge(ApprovalInstance::getCreatedAt, since)
                .notIn(ApprovalInstance::getStatus, List.of("REJECTED", "CANCELLED"))
                .ne(excludeBizId != null, ApprovalInstance::getBizId, excludeBizId)
                .isNotNull(ApprovalInstance::getAmountCents))
                .stream()
                .mapToLong(i -> i.getAmountCents() == null ? 0L : i.getAmountCents())
                .sum();
    }
}
