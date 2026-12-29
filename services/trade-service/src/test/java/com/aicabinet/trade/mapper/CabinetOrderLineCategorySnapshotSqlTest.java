package com.aicabinet.trade.mapper;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V662 品类历史归属 SQL 钉（离线解析 mapper XML，不连库）：
 * 销售报表 CATEGORY 维必须读订单行 category_snapshot 快照、为空才回退
 * sku_catalog.category 当前值，且按 (sku_id, 有效品类) 分组——同一 SKU
 * 历史行品类不同要拆开归属；SKU 维不得被品类拆行。
 */
class CabinetOrderLineCategorySnapshotSqlTest {

    private static Configuration configuration;

    @BeforeAll
    static void parseMapper() throws Exception {
        configuration = new Configuration();
        try (InputStream in = Resources.getResourceAsStream("mapper/CabinetOrderLineMapper.xml")) {
            assertNotNull(in, "mapper/CabinetOrderLineMapper.xml 必须在 classpath 上");
            new XMLMapperBuilder(in, configuration, "mapper/CabinetOrderLineMapper.xml",
                    configuration.getSqlFragments()).parse();
        }
    }

    private static String groupedSql(String dimension) {
        MappedStatement ms = configuration.getMappedStatement(
                "com.aicabinet.trade.mapper.CabinetOrderLineMapper.selectSalesReportGrouped");
        Map<String, Object> params = new HashMap<>();
        params.put("deviceIds", null);
        params.put("start", Instant.parse("2026-12-01T16:00:00Z"));
        params.put("end", Instant.parse("2026-12-08T16:00:00Z"));
        params.put("statuses", List.of("PAID"));
        params.put("cogsStatuses", List.of("PAID"));
        params.put("dimension", dimension);
        params.put("sortKey", null);
        params.put("sortAsc", false);
        params.put("limit", 20);
        params.put("offset", 0L);
        BoundSql bound = ms.getBoundSql(params);
        return bound.getSql().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    @Test
    void categoryDim_readsSnapshotWithCatalogFallback() {
        String sql = groupedSql("CATEGORY");
        assertTrue(sql.contains(
                        "coalesce(nullif(trim(l.category_snapshot), ''), cat.category) as category_raw"),
                "品类维有效品类必须快照优先、COALESCE 回退当前品类：" + sql);
        assertTrue(sql.contains("group by sku_id, category_raw"),
                "同一 SKU 历史行品类不同必须拆开分组再归并：" + sql);
        assertTrue(sql.contains("left join sku_catalog cat on cat.sku_id = l.sku_id"),
                "回退当前品类须左连目录（目录缺失归未分类）：" + sql);
    }

    @Test
    void skuDim_notSplitByCategory() {
        String sql = groupedSql("SKU");
        assertFalse(sql.contains("category_snapshot"),
                "SKU 维不得按品类拆行（dim_key 重复）：" + sql);
    }

    @Test
    void migration_addsColumnAndBackfillsCurrentCategory() throws Exception {
        try (InputStream in = Resources.getResourceAsStream(
                "db/migration/V662__order_line_category_snapshot.sql")) {
            assertNotNull(in, "V662 迁移必须在 classpath 上");
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .toLowerCase(Locale.ROOT);
            assertTrue(sql.contains("add column if not exists category_snapshot"),
                    "迁移必须加可空快照列");
            assertTrue(sql.contains("update cabinet_order_line")
                            && sql.contains("set category_snapshot = cat.category"),
                    "存量行必须回填当前品类（历史不可考）");
            assertTrue(sql.contains("rolling_compat"), "迁移头必须声明 ROLLING_COMPAT");
        }
    }
}
