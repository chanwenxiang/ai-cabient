package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.AdCampaign;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface AdCampaignMapper extends BaseTradeMapper<AdCampaign> {

    AdCampaign findByIdForUpdateRaw(@Param("campaignId") Long campaignId);

    default Optional<AdCampaign> findByIdForUpdate(Long campaignId) {
        return Optional.ofNullable(findByIdForUpdateRaw(campaignId));
    }

    default List<AdCampaign> findAllOrderByCreatedDesc() {
        return selectList(Wrappers.<AdCampaign>lambdaQuery()
                .orderByDesc(AdCampaign::getCreatedAt));
    }

    /** page 为 0-based。 */
    default Page<AdCampaign> searchPage(int page, int size) {
        return searchPage(page, size, null, null);
    }

    /**
     * MA-012：关键词与状态进 SQL（原先前端只过滤当前页、total 仍取服务端 ⇒ 行数与总数不符）。
     * q 匹配 活动名称 / 状态值；status 精确匹配（前端把状态中文标签翻成值再传）。
     */
    default Page<AdCampaign> searchPage(int page, int size, String q, String status) {
        return searchPage(page, size, q, status, null);
    }

    /**
     * allowedDeviceIds=null 表示全局域不限；非空表示非全局域——只可见 SPECIFIC 且
     * 全部绑定设备都在域内的计划（与编辑/上线/停止/删除的域闸同口径）。此前列表
     * 不带操作者，非全局域能看到全部商户计划与定向设备清单。空集由调用方短路。
     */
    default Page<AdCampaign> searchPage(int page, int size, String q, String status,
                                        java.util.Collection<String> allowedDeviceIds) {
        var query = Wrappers.<AdCampaign>lambdaQuery().orderByDesc(AdCampaign::getCreatedAt);
        if (status != null && !status.isBlank()) {
            query.eq(AdCampaign::getStatus, status.trim().toUpperCase());
        }
        if (allowedDeviceIds != null) {
            // notInSql 只收 (column, String) 不绑定参数；带 {0} 参数占位必须用 apply
            query.eq(AdCampaign::getDeviceScope, "SPECIFIC")
                    .apply("EXISTS (SELECT 1 FROM ad_campaign_device d "
                            + "WHERE d.campaign_id = ad_campaign.campaign_id)")
                    .apply("ad_campaign.campaign_id NOT IN (SELECT campaign_id FROM ad_campaign_device "
                                    + "WHERE device_id NOT IN (" + placeholders(allowedDeviceIds.size()) + "))",
                            allowedDeviceIds.toArray());
        }
        if (q != null && !q.isBlank()) {
            String kw = "%" + q.trim().replace("\\", "\\\\")
                    .replace("%", "\\%").replace("_", "\\_") + "%";
            query.and(w -> w.apply("name LIKE {0} ESCAPE '\\'", kw)
                    .or().apply("status LIKE {0} ESCAPE '\\'", kw));
        }
        return selectPage(new Page<>(page + 1L, size), query);
    }

    private static String placeholders(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.max(1, n); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('{').append(i).append('}');
        }
        return sb.toString();
    }

    default List<AdCampaign> findRunningInWindow(Instant now) {
        return selectList(Wrappers.<AdCampaign>lambdaQuery()
                .eq(AdCampaign::getStatus, "RUNNING")
                .and(w -> w.isNull(AdCampaign::getStartAt).or().le(AdCampaign::getStartAt, now))
                .and(w -> w.isNull(AdCampaign::getEndAt).or().ge(AdCampaign::getEndAt, now))
                .orderByDesc(AdCampaign::getCreatedAt));
    }
}
