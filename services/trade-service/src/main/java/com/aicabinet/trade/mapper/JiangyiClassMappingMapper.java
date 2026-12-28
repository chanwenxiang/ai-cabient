package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Mapper
public interface JiangyiClassMappingMapper extends BaseTradeMapper<JiangyiClassMapping> {

    /** ACTIVE 映射点查（gateway 识别上报解析链路用；未命中 = fail-closed 转 DISPUTED）。 */
    default Optional<JiangyiClassMapping> findActive(String deviceId, Integer classId) {
        return Optional.ofNullable(selectOne(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .eq(JiangyiClassMapping::getClassId, classId)
                .eq(JiangyiClassMapping::getStatus, "ACTIVE")));
    }

    /** 不限状态点查（upsert 判存 / 回读）。 */
    default Optional<JiangyiClassMapping> findOne(String deviceId, Integer classId) {
        return Optional.ofNullable(selectOne(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .eq(JiangyiClassMapping::getClassId, classId)));
    }

    default List<JiangyiClassMapping> listByDevice(String deviceId) {
        return selectList(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .orderByAsc(JiangyiClassMapping::getClassId));
    }

    /** 多设备批量映射（将邑商品搜索标「是否在模型里」用，避免逐设备 N+1 查询）。 */
    default List<JiangyiClassMapping> listByDevices(java.util.Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .in(JiangyiClassMapping::getDeviceId, deviceIds)
                .orderByAsc(JiangyiClassMapping::getClassId));
    }

    /**
     * 全租户 ACTIVE 映射（商品学习库：「这个识别类别被哪几台柜子上架了」）。
     * <p>class_id ≥ 0 排除复核重算腾位用的负哨兵行——那些是已失效的挂接，不是覆盖。</p>
     */
    default List<JiangyiClassMapping> listActiveAll() {
        return selectList(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .eq(JiangyiClassMapping::getStatus, "ACTIVE")
                .ge(JiangyiClassMapping::getClassId, 0)
                .orderByAsc(JiangyiClassMapping::getDeviceId)
                .orderByAsc(JiangyiClassMapping::getClassId));
    }

    /** 幂等 upsert：UNIQUE(device_id, class_id) 判存，存在则更新映射内容，否则插入。 */
    default void upsert(JiangyiClassMapping row) {
        row.setUpdatedAt(Instant.now());
        JiangyiClassMapping existing = selectOne(Wrappers.<JiangyiClassMapping>lambdaQuery()
                .eq(JiangyiClassMapping::getDeviceId, row.getDeviceId())
                .eq(JiangyiClassMapping::getClassId, row.getClassId()));
        if (existing == null) {
            row.setCreatedAt(Instant.now());
            insert(row);
        } else {
            row.setId(existing.getId());
            row.setCreatedAt(existing.getCreatedAt());
            // 来源是溯源信息而非可编辑字段：人工给 MODEL_SYNC 行挂 SKU 后仍须能被
            // 「批量激活预生成行」命中，不能因为一次编辑就变成 MANUAL。
            row.setSource(existing.getSource());
            update(row, Wrappers.<JiangyiClassMapping>lambdaQuery()
                    .eq(JiangyiClassMapping::getDeviceId, row.getDeviceId())
                    .eq(JiangyiClassMapping::getClassId, row.getClassId()));
            // R12-MA-171：显式清列——update 跳 null，textName 清空后无法落库（M01 家族）。
            // 前端已改 `?? undefined` 确保键恒发，后端 blankToNull(`''`)=null，
            // 但 update NOT_NULL 策略跳 null ⇒ 必须 lambdaUpdate().set(null) 真清列。
            if (row.getTextName() == null) {
                update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                        .eq(JiangyiClassMapping::getDeviceId, row.getDeviceId())
                        .eq(JiangyiClassMapping::getClassId, row.getClassId())
                        .set(JiangyiClassMapping::getTextName, null));
            }
            // 注意：skuId/modelName 的 null 在此不真清列——MODEL_SYNC 预生成靠
            // NOT_NULL 策略保留既有行已挂 SKU。人工解除挂接走 clearSkuAndModel。
        }
    }

    /** 人工解除挂接真清列（仅服务层人工/internal upsert 显式传空时调用）。 */
    default int clearSkuAndModel(String deviceId, Integer classId,
                                 boolean clearSku, boolean clearModel) {
        var clear = Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .eq(JiangyiClassMapping::getClassId, classId)
                .set(JiangyiClassMapping::getUpdatedAt, Instant.now());
        if (clearSku) {
            clear.set(JiangyiClassMapping::getSkuId, null);
        }
        if (clearModel) {
            clear.set(JiangyiClassMapping::getModelName, null);
        }
        return update(null, clear);
    }

    /** 激活/停用（MODEL_SYNC 预生成行人工确认后激活）。 */
    default int setStatus(String deviceId, Integer classId, boolean active) {
        return update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .set(JiangyiClassMapping::getStatus, active ? "ACTIVE" : "DISABLED")
                .set(JiangyiClassMapping::getUpdatedAt, Instant.now())
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .eq(JiangyiClassMapping::getClassId, classId));
    }

    /**
     * 批量激活某设备某模型的全部预生成行（CB-023：人工确认后一次性生效）。
     *
     * <p>只激活已挂 SKU 的行：未挂 SKU 的预生成行激活后识别仍会 fail-closed 转
     * DISPUTED（映射不可用却显示「已生效」），必须留给人工逐条补 SKU。</p>
     *
     * <p>class_id ≥ 0 排除复核重算腾位用的负哨兵行（V400）——失效行同样带 SKU 和
     * MODEL_SYNC 来源，不过滤就会被一次「批量激活」重新点亮成旧编号的错映射。</p>
     */
    default int activatePregenerated(String deviceId, String modelName) {
        return update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .set(JiangyiClassMapping::getStatus, "ACTIVE")
                .set(JiangyiClassMapping::getUpdatedAt, Instant.now())
                .eq(JiangyiClassMapping::getDeviceId, deviceId)
                .eq(JiangyiClassMapping::getModelName, modelName)
                .eq(JiangyiClassMapping::getSource, "MODEL_SYNC")
                .eq(JiangyiClassMapping::getStatus, "DISABLED")
                .ge(JiangyiClassMapping::getClassId, 0)
                .isNotNull(JiangyiClassMapping::getSkuId)
                .ne(JiangyiClassMapping::getSkuId, ""));
    }

    // ---------- 重算重排（V400：重训后编号平移） ----------

    /** 阶段一：挪到负哨兵编号腾位（UNIQUE(device_id, class_id) 限制下交换/连环平移必须两阶段）。 */
    default int parkForRelocation(long id, int parkedClassId, Instant at) {
        return update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .set(JiangyiClassMapping::getClassId, parkedClassId)
                .set(JiangyiClassMapping::getUpdatedAt, at)
                .eq(JiangyiClassMapping::getId, id));
    }

    /** 模型里已无该识别名：停用 + 腾出编号，sku_id 原样留档（不删行，便于回溯旧挂接）。 */
    default int parkAsOrphan(long id, int parkedClassId, Instant at) {
        return update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .set(JiangyiClassMapping::getClassId, parkedClassId)
                .set(JiangyiClassMapping::getStatus, "DISABLED")
                .set(JiangyiClassMapping::getUpdatedAt, at)
                .eq(JiangyiClassMapping::getId, id));
    }

    /** 阶段二：落位到新编号（识别名不变，SKU/状态/来源跟随）。 */
    default int relocateClassId(long id, int classId, Instant at) {
        return update(null, Wrappers.<JiangyiClassMapping>lambdaUpdate()
                .set(JiangyiClassMapping::getClassId, classId)
                .set(JiangyiClassMapping::getUpdatedAt, at)
                .eq(JiangyiClassMapping::getId, id));
    }
}
