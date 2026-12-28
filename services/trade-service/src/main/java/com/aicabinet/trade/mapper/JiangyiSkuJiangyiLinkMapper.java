package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.JiangyiSkuJiangyiLink;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Optional;

@Mapper
public interface JiangyiSkuJiangyiLinkMapper extends BaseTradeMapper<JiangyiSkuJiangyiLink> {

    /**
     * 显式清空驳回原因。{@code updateById} 默认跳过 null 字段：审核通过/状态前进后厂商不再
     * 返回 rejectCause，必须走这条 UPDATE 才会清掉上一轮的旧文本（2026-11-10 数据卫生，
     * 同 DevicePresenceService 的 clearOnlineSince 先例）。
     */
    @Update("UPDATE sku_jiangyi_link SET reject_cause = NULL WHERE id = #{id}")
    int clearRejectCause(@Param("id") Long id);

    /** 同理清 next_action：状态前进后厂商不再返回下一步，旧指引残留会误导运营重复采集。 */
    @Update("UPDATE sku_jiangyi_link SET next_action = NULL WHERE id = #{id}")
    int clearNextAction(@Param("id") Long id);

    /** 复活 RETIRED 行前清旧快照：状态/下一步/驳回/识别名都是上一轮挂接的，残留即假状态。 */
    @Update("UPDATE sku_jiangyi_link SET jiangyi_state = NULL, next_action = NULL, "
            + "reject_cause = NULL, jiangyi_text_name = NULL, state_checked_at = NULL WHERE id = #{id}")
    int clearStateSnapshot(@Param("id") Long id);

    default Optional<JiangyiSkuJiangyiLink> byProduct(String jiangyiProductId) {
        return Optional.ofNullable(selectOne(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .eq(JiangyiSkuJiangyiLink::getJiangyiProductId, jiangyiProductId)));
    }

    /**
     * 按条码取挂接行（第七章对外以 barCode 为键：§7.11 products 支持 productId/barCode 二选一，
     * 且 `jiangyi_product_id` 一列混装 thirdPid/productId 两个命名空间，见台账 12B）。
     */
    default Optional<JiangyiSkuJiangyiLink> byBarCode(String barCode) {
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .eq(JiangyiSkuJiangyiLink::getBarCode, barCode)
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED")
                .orderByDesc(JiangyiSkuJiangyiLink::getUpdatedAt))
                .stream().findFirst();
    }

    /** 需要在 §7.10 轮询的挂接行（审核中的两态），按最久未查优先；limit 上限 100（§7.10 批量上限）。 */
    default List<JiangyiSkuJiangyiLink> listPollable(int limit) {
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .in(JiangyiSkuJiangyiLink::getJiangyiState, "REVIEWING", "CABINET_REVIEWING")
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED")
                .isNotNull(JiangyiSkuJiangyiLink::getBarCode)
                .ne(JiangyiSkuJiangyiLink::getBarCode, "")
                // 从未查过的行优先：PG 默认 ASC 把 NULL 排最后，会让新审核行长期饿死。
                // LambdaQueryWrapper.orderBy 只收 SFunction；含 NULLS FIRST 的原生排序放进唯一一次 last()（多次 last 会互相覆盖）。
                .last("ORDER BY state_checked_at ASC NULLS FIRST LIMIT "
                        + Math.max(1, Math.min(limit, 100))));
    }

    default List<JiangyiSkuJiangyiLink> listBySku(String skuId) {
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .eq(JiangyiSkuJiangyiLink::getSkuId, skuId)
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED")
                .orderByDesc(JiangyiSkuJiangyiLink::getUpdatedAt));
    }

    /** 批量按 SKU 取有效挂接（多柜候选评估用：一次 IN 查询避免 柜数×SKU数 的查询放大）。 */
    default List<JiangyiSkuJiangyiLink> listBySkus(java.util.Collection<String> skuIds) {
        if (skuIds == null || skuIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .in(JiangyiSkuJiangyiLink::getSkuId, skuIds)
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED")
                .orderByDesc(JiangyiSkuJiangyiLink::getUpdatedAt));
    }

    /** 已挂接的将邑商品 id 集合（搜索结果标「已挂接」用）。 */
    default List<String> listBoundProductIds(List<String> jiangyiProductIds) {
        if (jiangyiProductIds == null || jiangyiProductIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                        .in(JiangyiSkuJiangyiLink::getJiangyiProductId, jiangyiProductIds)
                        .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED"))
                .stream().map(JiangyiSkuJiangyiLink::getJiangyiProductId).toList();
    }

    /** 全部有效挂接（商品学习库的「可发起学习的 SKU」清单；RETIRED 已解绑不再可选）。 */
    default List<JiangyiSkuJiangyiLink> listBoundAll() {
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED")
                .orderByDesc(JiangyiSkuJiangyiLink::getUpdatedAt));
    }

    /** 按将邑商品 id 批量取挂接行（待采集列表回标「我方哪个 SKU 建的」用）。 */
    default List<JiangyiSkuJiangyiLink> listByProducts(List<String> jiangyiProductIds) {
        if (jiangyiProductIds == null || jiangyiProductIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<JiangyiSkuJiangyiLink>lambdaQuery()
                .in(JiangyiSkuJiangyiLink::getJiangyiProductId, jiangyiProductIds)
                .ne(JiangyiSkuJiangyiLink::getSyncStatus, "RETIRED"));
    }
}
