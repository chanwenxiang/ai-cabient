package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantPaymentOnboarding;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.util.Collection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface MerchantPaymentOnboardingMapper extends BaseTradeMapper<MerchantPaymentOnboarding> {

    MerchantPaymentOnboarding findByIdForUpdateRaw(@Param("onboardingId") Long onboardingId);

    default Optional<MerchantPaymentOnboarding> findByIdForUpdate(Long onboardingId) {
        return Optional.ofNullable(findByIdForUpdateRaw(onboardingId));
    }

    MerchantPaymentOnboarding findByMerchantAndChannelForUpdateRaw(
            @Param("merchantId") String merchantId, @Param("channel") String channel);

    default Optional<MerchantPaymentOnboarding> findByMerchantAndChannelForUpdate(
            String merchantId, String channel) {
        return Optional.ofNullable(findByMerchantAndChannelForUpdateRaw(merchantId, channel));
    }

    default Optional<MerchantPaymentOnboarding> findByMerchantAndChannel(String merchantId, String channel) {
        return Optional.ofNullable(selectOne(Wrappers.<MerchantPaymentOnboarding>lambdaQuery()
                .eq(MerchantPaymentOnboarding::getMerchantId, merchantId)
                .eq(MerchantPaymentOnboarding::getChannel, channel)));
    }

    default List<MerchantPaymentOnboarding> search(String merchantId, String channel, String status) {
        var q = Wrappers.<MerchantPaymentOnboarding>lambdaQuery()
                .orderByDesc(MerchantPaymentOnboarding::getUpdatedAt);
        if (merchantId != null && !merchantId.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getMerchantId, merchantId.trim());
        }
        if (channel != null && !channel.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getChannel, channel.trim().toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getStatus, status.trim().toUpperCase());
        }
        return selectList(q.last("LIMIT 500"));
    }

    /** page 为 0-based；merchantIds 为 null 表示不限商户范围。 */
    default Page<MerchantPaymentOnboarding> searchPage(String merchantId, String channel, String status,
                                                       Collection<String> merchantIds, int page, int size) {
        return searchPage(merchantId, channel, status, merchantIds, null, page, size);
    }

    /** onboardingId 非空时精确过滤单条（深链定位），仍受 merchantIds 数据范围约束。 */
    default Page<MerchantPaymentOnboarding> searchPage(String merchantId, String channel, String status,
                                                       Collection<String> merchantIds, Long onboardingId,
                                                       int page, int size) {
        return searchPage(merchantId, channel, status, merchantIds, onboardingId, null, null, page, size);
    }

    /** keyword 按商户编号/外部商户号/外部引用包含匹配，商户名称经 nameMatchedMerchantIds 并入；仍与范围取交集。 */
    default Page<MerchantPaymentOnboarding> searchPage(String merchantId, String channel, String status,
                                                       Collection<String> merchantIds, Long onboardingId,
                                                       String keyword,
                                                       Collection<String> nameMatchedMerchantIds,
                                                       int page, int size) {
        var q = scopedQuery(merchantId, channel, status, merchantIds, onboardingId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(MerchantPaymentOnboarding::getMerchantId, kw)
                        .or().like(MerchantPaymentOnboarding::getExternalMchId, kw)
                        .or().like(MerchantPaymentOnboarding::getExternalRef, kw);
                if (nameMatchedMerchantIds != null && !nameMatchedMerchantIds.isEmpty()) {
                    w.or().in(MerchantPaymentOnboarding::getMerchantId, nameMatchedMerchantIds);
                }
                if (idKw != null) {
                    w.or().eq(MerchantPaymentOnboarding::getOnboardingId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }

    /** 无分页兼容查询：数据范围下推 SQL，不再靠固定上限静默截断冒充全量。 */
    default List<MerchantPaymentOnboarding> searchScoped(String merchantId, String channel, String status,
                                                         Collection<String> merchantIds, Long onboardingId) {
        return selectList(scopedQuery(merchantId, channel, status, merchantIds, onboardingId));
    }

    private com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<MerchantPaymentOnboarding> scopedQuery(
            String merchantId, String channel, String status,
            Collection<String> merchantIds, Long onboardingId) {
        var q = Wrappers.<MerchantPaymentOnboarding>lambdaQuery()
                .orderByDesc(MerchantPaymentOnboarding::getUpdatedAt);
        if (onboardingId != null) {
            q.eq(MerchantPaymentOnboarding::getOnboardingId, onboardingId);
        }
        if (merchantId != null && !merchantId.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getMerchantId, merchantId.trim());
        }
        if (channel != null && !channel.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getChannel, channel.trim().toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            q.eq(MerchantPaymentOnboarding::getStatus, status.trim().toUpperCase());
        }
        if (merchantIds != null) {
            if (merchantIds.isEmpty()) {
                q.eq(MerchantPaymentOnboarding::getMerchantId, "__NONE__");
            } else {
                q.in(MerchantPaymentOnboarding::getMerchantId, merchantIds);
            }
        }
        return q;
    }
}
