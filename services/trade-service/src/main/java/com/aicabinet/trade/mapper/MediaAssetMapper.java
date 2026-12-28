package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MediaAsset;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface MediaAssetMapper extends BaseTradeMapper<MediaAsset> {

    MediaAsset findByIdForUpdateRaw(@Param("assetId") Long assetId);

    default Optional<MediaAsset> findByIdForUpdate(Long assetId) {
        return Optional.ofNullable(findByIdForUpdateRaw(assetId));
    }

    default List<MediaAsset> findAllOrderByCreatedDesc() {
        return selectList(Wrappers.<MediaAsset>lambdaQuery()
                .orderByDesc(MediaAsset::getCreatedAt));
    }

    /** page 为 0-based。 */
    default Page<MediaAsset> searchPage(int page, int size) {
        return searchPage(page, size, null, null, null);
    }

    /**
     * 素材库筛选进 SQL：q 匹配标题/类型/状态值，status/assetType 精确匹配。
     * 此前前端拉全量（封顶 50 页）再过滤，超量后静默截断、total 与命中集不一致。
     * LIKE 通配符须转义，否则 q=% 能把筛选变成全表命中。
     */
    default Page<MediaAsset> searchPage(int page, int size, String q, String status,
                                        String assetType) {
        var query = Wrappers.<MediaAsset>lambdaQuery().orderByDesc(MediaAsset::getCreatedAt);
        if (status != null && !status.isBlank()) {
            query.eq(MediaAsset::getStatus, status.trim().toUpperCase());
        }
        if (assetType != null && !assetType.isBlank()) {
            query.eq(MediaAsset::getAssetType, assetType.trim().toUpperCase());
        }
        if (q != null && !q.isBlank()) {
            String kw = "%" + q.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            query.and(w -> w.apply("title LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("asset_type LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("status LIKE {0} ESCAPE '\\'", kw));
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }
}
