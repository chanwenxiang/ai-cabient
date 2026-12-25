package com.aicabinet.trade.mapper;

import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 漂移报表空参 500 回归钉（离线、不连库）：
 * GET /drift-monitor-report 全局账号不带 deviceId（及调度扫描恒传 null）时，
 * deviceId=null 进 SQL。MyBatis 把两处 #{deviceId} 展开成两个独立的 ? 占位符，
 * 裸 "? IS NULL" 在 PostgreSQL 无类型上下文，null 绑定报
 * 「could not determine data type of parameter」→ 500（带 deviceId 时不触发，
 * 故此前只在空参路径暴露；非全局空参已在控制器层 403，不进 SQL）。
 * IS NULL 侧必须 CAST AS VARCHAR 定型，两条聚合 SQL 都要钉。
 */
class DriftMonitorMapperNullDeviceSqlTest {

    private static String sqlOf(String method, Class<?>... params) {
        try {
            Method m = DriftMonitorMapper.class.getMethod(method, params);
            Select select = m.getAnnotation(Select.class);
            if (select == null) {
                throw new AssertionError(method + " 必须带 @Select（SQL 在注解里）");
            }
            return String.join("\n", Arrays.asList(select.value()));
        } catch (NoSuchMethodException e) {
            throw new AssertionError(method + " 不存在", e);
        }
    }

    private static void assertNullDeviceTyped(String sql, String method) {
        assertTrue(sql.contains("CAST(#{deviceId,jdbcType=VARCHAR} AS VARCHAR) IS NULL"),
                method + " 空参 deviceId 必须 CAST 定型，否则 PG 无法推断 ? 类型 → 500");
        assertFalse(sql.contains("(#{deviceId} IS NULL"),
                method + " 不得退回裸 #{deviceId} IS NULL（null 时 PG 类型推断失败）");
        assertTrue(sql.contains("o.device_id = #{deviceId,jdbcType=VARCHAR}"),
                method + " 指名柜机过滤必须保留且带 jdbcType");
    }

    @Test
    void selectDeviceDrift_nullDeviceId_castTypedForPostgres() {
        assertNullDeviceTyped(
                sqlOf("selectDeviceDrift", Instant.class, Instant.class, String.class),
                "selectDeviceDrift");
    }

    @Test
    void selectSkuDrift_nullDeviceId_castTypedForPostgres() {
        assertNullDeviceTyped(
                sqlOf("selectSkuDrift", Instant.class, Instant.class, String.class, int.class),
                "selectSkuDrift");
    }
}
