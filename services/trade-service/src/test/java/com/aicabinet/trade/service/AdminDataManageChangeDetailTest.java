package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CB-021：DATA_UPDATE 审计 detail 的 col=old→new 形态（纯逻辑，不连库）。
 */
class AdminDataManageChangeDetailTest {

    @Test
    void multipleColumns_joinedWithComma() {
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("status", "CLOSED");
        safe.put("remark", "ok");
        Map<String, Object> oldRow = new LinkedHashMap<>();
        oldRow.put("status", "OPEN");
        oldRow.put("remark", null);

        assertEquals("status=OPEN->CLOSED, remark=null->ok",
                AdminDataManageService.changeDetail(safe, oldRow));
    }

    @Test
    void longValue_truncatedAt120() {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longText.append('x');
        }
        String v = longText.toString();
        Map<String, Object> safe = Map.of("col", v);
        Map<String, Object> oldRow = Map.of("col", v);

        String detail = AdminDataManageService.changeDetail(safe, oldRow);
        // 单值形态：120 字符 + 截断标注；old→new 各一份，加 col= 与 ->
        assertEquals("col=" + "x".repeat(120) + "...(截断)->" + "x".repeat(120) + "...(截断)", detail);
    }

    /** 安全修复路1：审计 detail 不存明文电话/证件/账号（列名判据 + 值形态兜底）。 */
    @Test
    void piiValues_maskedInChangeDetail() {
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("contact_phone", "13900001111");
        safe.put("remark", "客户电话13812345678");
        Map<String, Object> oldRow = new LinkedHashMap<>();
        oldRow.put("contact_phone", "13812345678");
        oldRow.put("remark", "旧备注");

        String detail = AdminDataManageService.changeDetail(safe, oldRow);
        assertFalse(detail.contains("13812345678"), detail);
        assertFalse(detail.contains("13900001111"), detail);
        assertTrue(detail.contains("contact_phone=138****5678->139****1111"), detail);
    }

    /** 删除 before 快照同样脱敏（凭据列已在取数侧排除，这里钉住 PII 列形态）。 */
    @Test
    void piiValues_maskedInDeleteBeforeDetail() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("merchant_id", "M-1");
        row.put("legal_person", "张三");
        row.put("contact_phone", "13812345678");

        String detail = AdminDataManageService.maskedRowDetail(row);
        assertFalse(detail.contains("13812345678"), detail);
        assertFalse(detail.contains("张三"), detail);
        assertTrue(detail.contains("merchant_id=M-1"), detail);
    }
}
