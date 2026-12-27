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
    }

    @Test
    void separatorsAndQuotes_getWrapped() {
        assertEquals("\"a,b\"", CsvCells.escape("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", CsvCells.escape("say \"hi\""));
        assertEquals("\"line1\nline2\"", CsvCells.escape("line1\nline2"));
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
