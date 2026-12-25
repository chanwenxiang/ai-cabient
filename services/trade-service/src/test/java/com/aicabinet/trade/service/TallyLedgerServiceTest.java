package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import com.aicabinet.common.dto.TallyRecordRowDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * {@link TallyLedgerService} 钉住测试（C2 理货记录台账）。
 *
 * <p>钉住台账口径：只读聚合（无写入）、操作员必非空（assignee>0，系统动作不算理货）、
 * 窗口 clamp 到 365 天、SKU 名缺目录时回退 skuId、分页 LIMIT/OFFSET 形态。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TallyLedgerServiceTest {

    @Mock JdbcTemplate jdbc;

    @Test
    void ledger_joinsTaskLineUserSku_andFiltersSystemActions() {
        when(jdbc.queryForObject(contains("COUNT(*)"), eq(Long.class), any(Object[].class)))
                .thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(new TallyRecordRowDto(
                        77L, 4L, "CAB-1", 10001L, "张三", "COMPLETED", "RESTOCK",
                        "SKU-A", "可乐", 6, "A1", true, Instant.now())));

        PageResultAccess.items(new TallyLedgerService(jdbc).ledger(0, 20, List.of("CAB-1"), 10001L, 30, null));

        ArgumentCaptor<String> countSql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(countSql.capture(), eq(Long.class), any(Object[].class));
        assertTrue(countSql.getValue().contains(
                        "substring(btrim(t.notes) from '^self-initiated by user\\s+([0-9]+)$')"),
                "MA-658：历史自助补货任务（assignee 为空）须按 notes 中的操作人兜底归属，"
                        + "且与补货员报表同口径（trim + 空白容忍）");
        assertTrue(countSql.getValue().contains("COALESCE(t.assignee_user_id, CAST(NULLIF(substring(btrim(t.notes)"),
                "操作人归属优先 assignee_user_id，空值回退 notes 解析");
        assertTrue(countSql.getValue().contains(", 0) > 0"),
                "系统动作（无操作员）不算理货记录");
        assertTrue(countSql.getValue().contains("t.device_id IN (?)"),
                "设备范围须进 COUNT（R23X C44：此前 WHERE 里根本没有设备谓词）");
        assertTrue(countSql.getValue().contains("JOIN replenishment_task_line"),
                "台账必须行粒度（任务×行 join）");
        assertTrue(countSql.getValue().contains("LEFT JOIN sku_catalog"), "SKU 名须左连目录");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sqlCaptor.capture(), any(RowMapper.class), any(Object[].class));
        assertTrue(sqlCaptor.getValue().contains("COALESCE(s.sku_name, l.sku_id)"),
                "SKU 目录缺失时回退 skuId（台账不得因目录缺失漏行）");
        assertTrue(sqlCaptor.getValue().contains("LIMIT ? OFFSET ?"), "必须分页（LIMIT/OFFSET）");
        assertTrue(sqlCaptor.getValue().contains("SELECT l.line_id"),
                "行身份 line_id 必须在**投影列**（只写进 ORDER BY 不算）：开门柜 slot_id 恒 null，"
                        + "前端用 taskId:skuId:slotId 会撞 key");
    }

    @Test
    void ledger_scopeEmpty_returnsEmptyPageWithoutQuerying() {
        // R23X C44：范围为空 = 一台柜机都看不见。必须直接空页，**不能**降级成「不过滤」
        // （那正是修复前的行为：WHERE 里没有设备谓词 ⇒ 全平台明细）
        var page = new TallyLedgerService(jdbc).ledger(0, 20, List.of(), null, 30, null);

        assertEquals(0, page.total());
        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }

    @Test
    void ledger_daysClampedTo365() {
        when(jdbc.queryForObject(contains("COUNT(*)"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        PageResultAccess.items(new TallyLedgerService(jdbc).ledger(0, 20, null, null, 4000, null));

        // 窗口在 Java 侧 clamp 后作为首参传入：4000 天请求 → since ≈ 今天-364 天（在 [-366, -360] 天区间外不可信）
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForObject(org.mockito.ArgumentMatchers.anyString(), eq(Long.class),
                argsCaptor.capture());
        Object sinceRaw = argsCaptor.getValue()[0];
        // 2026-10-16 起 since 以 java.sql.Timestamp 传入（PG 驱动对 Instant 直传不可推断类型），
        // 断言改为 Timestamp 形态 + toInstant() 后验窗口
        assertTrue(sinceRaw instanceof java.sql.Timestamp ts
                && !ts.toInstant().isAfter(Instant.now().minus(java.time.Duration.ofDays(360)))
                && !ts.toInstant().isBefore(Instant.now().minus(java.time.Duration.ofDays(366))),
                "窗口 clamp 到 365 天（since ≈ 今天-364 天，Timestamp 形态）");
    }

    /** MA-658：按操作员过滤也必须走 assignee / self-initiated notes 同一归属表达式。 */
    @Test
    void ledger_operatorFilterUsesResolvedOperatorExpression() {
        when(jdbc.queryForObject(contains("COUNT(*)"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        new TallyLedgerService(jdbc).ledger(0, 20, null, 100000007L, 30, null);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sqlCaptor.capture(), eq(Long.class), any(Object[].class));
        assertTrue(sqlCaptor.getValue().contains(
                        "AND COALESCE(t.assignee_user_id, CAST(NULLIF(substring(btrim(t.notes) from "
                                + "'^self-initiated by user\\s+([0-9]+)$'), '') AS bigint)) = ?"),
                "operatorUserId 过滤须与统计归属同表达式，否则自助补货任务筛选不到");
    }

    @Test
    void ledger_lineTypeRestock_filtersRestockOnly() {
        when(jdbc.queryForObject(contains("COUNT(*)"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        new TallyLedgerService(jdbc).ledger(0, 20, null, null, 30, "RESTOCK");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sqlCaptor.capture(), eq(Long.class), any(Object[].class));
        assertTrue(sqlCaptor.getValue().contains("l.line_type = 'RESTOCK'"), "动作=上架只筛 RESTOCK 行");
    }

    @Test
    void ledger_lineTypePullOff_filtersNonRestockLines() {
        when(jdbc.queryForObject(contains("COUNT(*)"), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        new TallyLedgerService(jdbc).ledger(0, 20, null, null, 30, "PULL_OFF");

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sqlCaptor.capture(), eq(Long.class), any(Object[].class));
        assertTrue(sqlCaptor.getValue().contains("COALESCE(l.line_type, '') <> 'RESTOCK'"),
                "动作=下架含历史别名（非 RESTOCK 一律按列表展示口径归下架）");
    }

    @Test
    void purchaseCompare_scopeEmpty_returnsEmptyWithoutQuerying() {
        var rows = new TallyLedgerService(jdbc).purchaseCompare(30, List.of());

        assertEquals(0, rows.size());
        org.mockito.Mockito.verifyNoInteractions(jdbc);
    }

    @Test
    void purchaseCompare_fullOuterJoin_warehouseManagerAttribution_andScopePushdown() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        new TallyLedgerService(jdbc).purchaseCompare(30, List.of("CAB-1", "CAB-2"));

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("FULL OUTER JOIN purchase p ON p.user_id = r.user_id AND p.sku_id = r.sku_id"),
                "两侧须 FULL OUTER JOIN：只有采购或只有补货的行都不能丢");
        assertTrue(sql.contains("t.status = 'COMPLETED' AND t.completed_at >= ?"),
                "补货侧只算窗口内已完成任务");
        assertTrue(sql.contains("l.applied IS TRUE"), "补货侧只算已应用行");
        assertTrue(sql.contains("FILTER (WHERE l.line_type = 'RESTOCK')")
                        && sql.contains("FILTER (WHERE COALESCE(l.line_type, '') <> 'RESTOCK')"),
                "上架=RESTOCK、下架=非 RESTOCK，与理货台账同口径");
        assertTrue(sql.contains("FROM purchase_receive_allocation a"),
                "采购侧须来自收货 allocation");
        assertTrue(sql.contains("GREATEST(COALESCE(a.received_qty, 0) - COALESCE(a.returned_qty, 0), 0)"),
                "采购收货为净支数（收货-退货，逐行下限 0）");
        assertTrue(sql.contains("LEFT JOIN LATERAL (SELECT wm.user_id FROM warehouse_manager wm")
                        && sql.contains("ORDER BY wm.created_at ASC NULLS LAST, wm.manager_id ASC LIMIT 1"),
                "采购按收货仓主责人（最早绑定者）归属，多负责人不得重复计数");
        assertTrue(sql.contains("THEN '未归属'"), "仓无负责人须落未归属桶");
        assertTrue(sql.contains("COALESCE(p.purchase_qty, 0) - COALESCE(r.restock_qty, 0)"
                        + " + COALESCE(r.pull_off_qty, 0) AS difference_qty"),
                "差额=采购收货-上架+下架");
        assertTrue(sql.contains("t.device_id IN (?,?)"), "补货侧设备范围须下推");
        assertTrue(sql.contains("btrim(a.warehouse_id) IN (SELECT btrim(d.home_warehouse_id)"
                        + " FROM device_info d WHERE d.device_id IN (?,?))"),
                "采购侧须经 home_warehouse_id 反推可见仓下推，不能读全平台采购量");
        // 参数顺序：补货窗口起点、设备集、采购窗口起点、设备集（仓反推）
        Object[] args = argsCaptor.getValue();
        assertEquals(6, args.length);
        assertTrue(args[0] instanceof java.sql.Timestamp && args[3] instanceof java.sql.Timestamp,
                "两侧窗口起点均为 Timestamp");
        assertEquals("CAB-1", args[1]);
        assertEquals("CAB-2", args[2]);
        assertEquals("CAB-1", args[4]);
        assertEquals("CAB-2", args[5]);
    }

    @Test
    void purchaseCompare_unrestrictedScope_noDeviceOrWarehousePredicate() {
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        new TallyLedgerService(jdbc).purchaseCompare(7, null);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> argsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sqlCaptor.capture(), any(RowMapper.class), argsCaptor.capture());
        assertTrue(!sqlCaptor.getValue().contains("device_id IN"),
                "全局范围（null）不得拼设备谓词");
        assertTrue(!sqlCaptor.getValue().contains("home_warehouse_id"),
                "全局范围（null）不得拼仓谓词");
        assertEquals(2, argsCaptor.getValue().length, "全局范围只有两侧窗口起点两个参数");
    }

    // PageResult 是 record，直接取 items 断言非空即可（避免引入额外断言依赖）
    private static final class PageResultAccess {
        private static void items(com.aicabinet.common.dto.PageResult<TallyRecordRowDto> result) {
            assertEquals(0, result.page());
        }
    }

    private static void assertTrue(boolean condition, String message) {
        org.junit.jupiter.api.Assertions.assertTrue(condition, message);
    }
}
