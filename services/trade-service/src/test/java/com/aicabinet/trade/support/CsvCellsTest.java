package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** S3：CSV 导出统一转义——公式注入中和 + 分隔符/引号/换行包裹。 */
class CsvCellsTest {

    @Test
    void formulaPrefixes_getNeutralized() {
        assertEquals("'=SUM(A1)", CsvCells.escape("=SUM(A1)"));
        assertEquals("'+8613800000000", CsvCells.escape("+8613800000000"));
        assertEquals("'-1;DROP TABLE users", CsvCells.escape("-1;DROP TABLE users"));
        assertEquals("'@cmd", CsvCells.escape("@cmd"));
    }

    @Test
    void leadingBlankBeforeFormula_getNeutralized() {
        // 第19轮C面：Excel 忽略前导空白/控制符再判公式，只看首字符可绕过
        assertEquals("' =cmd", CsvCells.escape(" =cmd"));
        assertEquals("'\t=cmd", CsvCells.escape("\t=cmd"));
        assertEquals("'\u00A0+cmd", CsvCells.escape("\u00A0+cmd"));
        // 公式内含换行：原 matches(".*") 不跨行而漏检；中和后因含 \n 再包裹
        assertEquals("\"'=\ncmd\"", CsvCells.escape("=\ncmd"));
        // 前导空白后是普通文本不是公式，不中和（\r 仍触发包裹）
        assertEquals("\ttabbed", CsvCells.escape("\ttabbed"));
        assertEquals("\"\rcarriage\"", CsvCells.escape("\rcarriage"));
    }

    @Test
    void plainNegativeDecimal_notNeutralized() {
        // 与前端 csv.ts 同口径：负数金额是数值不是公式，前缀 ' 会让 Excel 当文本无法求和
        assertEquals("-500.00", CsvCells.escape("-500.00"));
        assertEquals("-3", CsvCells.escape("-3"));
        assertEquals("'-1+2", CsvCells.escape("-1+2"));
        // 带正号金额同理是数值；+86 手机号形态与 +公式仍中和
        assertEquals("+500.00", CsvCells.escape("+500.00"));
        assertEquals("'+1+2", CsvCells.escape("+1+2"));
        assertEquals("'+8613800000000", CsvCells.escape("+8613800000000"));
    }

    @Test
    void separatorsAndQuotes_getWrapped() {
        assertEquals("\"a,b\"", CsvCells.escape("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", CsvCells.escape("say \"hi\""));
        assertEquals("\"line1\nline2\"", CsvCells.escape("line1\nline2"));
    }

    @Test
    void freeText_embeddedPii_maskedThenEscaped() {
        // 自由文本嵌入 PII：手机/邮箱/身份证/税号（统一社会信用代码）逐个脱敏，
        // 名称本身保留；公式前缀与逗号破列仍中和/包裹
        assertEquals("联系人 139****0001 备用", CsvCells.escapeFreeText("联系人 13900000001 备用"));
        assertEquals("邮箱 z***@example.com", CsvCells.escapeFreeText("邮箱 zhangsan@example.com"));
        assertEquals("证件 110***********1234", CsvCells.escapeFreeText("证件 110101199001011234"));
        assertEquals("税号 9131****5678", CsvCells.escapeFreeText("税号 91310115MA1K3X5678"));
        assertEquals("'=cmd 139****0001", CsvCells.escapeFreeText("=cmd 13900000001"));
        assertEquals("\"备注,139****0001\"", CsvCells.escapeFreeText("备注,13900000001"));
        // 无 PII 的名称原样；更长编码串中的数字段不误伤
        assertEquals("前海易购", CsvCells.escapeFreeText("前海易购"));
        assertEquals("单号1790508321710280131581", CsvCells.escapeFreeText("单号1790508321710280131581"));
        assertEquals("", CsvCells.escapeFreeText(null));
    }

    @Test
    void freeText_piiVariants_masked() {
        // 变体形态此前整段漏检：+86/分组手机号、座机、分组银行卡、小写税号、URL、密钥 KV
        assertEquals("电话 139****0001", CsvCells.escapeFreeText("电话 +86 13900000001"));
        assertEquals("电话 139****0001", CsvCells.escapeFreeText("电话 139 0000 0001"));
        assertEquals("电话 139****0001", CsvCells.escapeFreeText("电话 139-0000-0001"));
        assertEquals("座机 010-****5678", CsvCells.escapeFreeText("座机 010-12345678"));
        assertEquals("卡 ****7890", CsvCells.escapeFreeText("卡 6222 0212 3456 7890"));
        assertEquals("税号 9131****5678", CsvCells.escapeFreeText("税号 91310115ma1k3x5678"));
        assertEquals("附件 ***", CsvCells.escapeFreeText("附件 https://example.com/license/1.png?sign=abc"));
        assertEquals("token=***", CsvCells.escapeFreeText("token=sk-live-123456"));
        // 日期/长单号不误伤
        assertEquals("日期 2026-12-27", CsvCells.escapeFreeText("日期 2026-12-27"));
        assertEquals("单号1790508321710280131581", CsvCells.escapeFreeText("单号1790508321710280131581"));
        // XLSX 复用口径：只脱敏不转义
        assertEquals("仓 139****0001", CsvCells.maskFreeText("仓 13900000001"));
        assertEquals("", CsvCells.maskFreeText(null));
    }

    @Test
    void plainText_andNulls_unchanged() {
        assertEquals("前海易购", CsvCells.escape("前海易购"));
        assertEquals("1790508321710280131581", CsvCells.escape("1790508321710280131581"));
        assertEquals("", CsvCells.escape(null));
        assertEquals("", CsvCells.escape("null"));
        assertEquals("", CsvCells.escape(""));
    }
}
