package com.aicabinet.trade.api;

import com.aicabinet.common.dto.DataScopeDto;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 第9轮残留：演示/mock 数据存在时标签不可关、不可标「生产口径」
 * （ops.demo_data_banner 关值不生效，口径恒以 mock 是否存在为准）。
 */
class AdminDashboardDataScopeTest {

    @Test
    void mockEnabledAlwaysDemoLabel() {
        DataScopeDto scope = AdminDashboardController.dataScopeOf(true);
        assertThat(scope.demoData()).isTrue();
        assertThat(scope.mockEnabled()).isTrue();
        assertThat(scope.label()).isEqualTo("演示数据 · 非生产口径");
    }

    @Test
    void mockDisabledIsProductionLabel() {
        DataScopeDto scope = AdminDashboardController.dataScopeOf(false);
        assertThat(scope.demoData()).isFalse();
        assertThat(scope.mockEnabled()).isFalse();
        assertThat(scope.label()).isEqualTo("生产口径");
    }
}
