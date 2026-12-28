package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SiteContract;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SiteContractMapper extends BaseTradeMapper<SiteContract> {

    SiteContract findByDeviceIdForUpdateRaw(@Param("deviceId") String deviceId);

    default Optional<SiteContract> findByDeviceIdForUpdate(String deviceId) {
        return Optional.ofNullable(findByDeviceIdForUpdateRaw(deviceId));
    }

    SiteContract findByIdForUpdateRaw(@Param("contractId") Long contractId);

    default Optional<SiteContract> findByIdForUpdate(Long contractId) {
        return Optional.ofNullable(findByIdForUpdateRaw(contractId));
    }

    default List<SiteContract> findAllOrderByUpdatedDesc() {
        return selectList(Wrappers.<SiteContract>lambdaQuery()
                .orderByDesc(SiteContract::getUpdatedAt));
    }

    /** page 为 0-based。 */
    default Page<SiteContract> searchPage(int page, int size) {
        return searchPageScoped(page, size, null);
    }

    /**
     * 带设备范围下推的分页：{@code deviceIds} null=全局不限，空集=一台都看不见
     * （直接空页，绝不退化成查全部），非空=限定设备。page 为 0-based。
     */
    default Page<SiteContract> searchPageScoped(int page, int size,
                                                java.util.Collection<String> deviceIds) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new Page<>(page + 1L, size);
        }
        var q = Wrappers.<SiteContract>lambdaQuery().orderByDesc(SiteContract::getUpdatedAt);
        if (deviceIds != null) {
            q.in(SiteContract::getDeviceId, deviceIds);
        }
        return selectPage(new Page<>(page + 1L, size), q);
    }

    default Optional<SiteContract> findByDeviceId(String deviceId) {
        return Optional.ofNullable(selectOne(Wrappers.<SiteContract>lambdaQuery()
                .eq(SiteContract::getDeviceId, deviceId)));
    }
}
