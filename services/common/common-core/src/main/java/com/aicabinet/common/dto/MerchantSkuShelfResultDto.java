package com.aicabinet.common.dto;

import java.util.List;

/**
 * 商户端商品下架/上架结果（V677）。
 *
 * @param skuId              商品 ID
 * @param scope              本次请求的范围：CABINET / STORE
 * @param targetState        目标状态：OFF_SHELF（下架）/ ON_SHELF（上架）
 * @param changed            本次是否发生实际状态跃迁（false=幂等无操作：重复提交/并发败者）
 * @param alreadyOffShelf    幂等标记：下架请求时该范围已全部处于下架态（无操作）
 * @param alreadyOnShelf     幂等标记：上架请求时该范围已全部处于在售态（无操作）。
 *                           若范围仍含「单柜下架（CABINET）」行而全店上架未恢复它们，本字段为 false。
 * @param affectedDeviceIds  本次实际发生跃迁的柜机清单（changed=true 时非空）
 * @param affectedCount      本次实际发生跃迁的柜机数（= affectedDeviceIds.size()）
 * @param message            可直接展示的中文结果说明
 * @param scopeLimited       STORE 范围是否因操作者可见柜机收窄而未覆盖锚点商户全部柜机
 *                           （CABINET 或未收窄时为 false）
 */
public record MerchantSkuShelfResultDto(
        String skuId,
        String scope,
        String targetState,
        boolean changed,
        boolean alreadyOffShelf,
        boolean alreadyOnShelf,
        List<String> affectedDeviceIds,
        int affectedCount,
        String message,
        boolean scopeLimited
) {
    /** 兼容构造（无 scopeLimited）：默认未收窄。 */
    public MerchantSkuShelfResultDto(
            String skuId, String scope, String targetState, boolean changed,
            boolean alreadyOffShelf, boolean alreadyOnShelf,
            List<String> affectedDeviceIds, int affectedCount, String message) {
        this(skuId, scope, targetState, changed, alreadyOffShelf, alreadyOnShelf,
                affectedDeviceIds, affectedCount, message, false);
    }
}
