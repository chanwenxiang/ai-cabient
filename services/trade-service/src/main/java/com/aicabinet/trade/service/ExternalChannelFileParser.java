package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.ExternalImportTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外部渠道对账文件解析器（CB-036，2026-10-13 六渠道结构实证定稿）。
 *
 * <p>模板驱动：文件类型（CSV_GBK / XLSX / XLS-OLE2）、sheet 策略（FIRST / ALL）、
 * 数量语义（DIRECT / BY_DIFF / SALES）、聚合键（PRODUCT_ID / NAME）、人员归属
 * （SHEET_NAME / COLUMN / FILE_NAME / MANUAL）。
 *
 * <p>🔴 容忍格式漂移（实证：大黄鹅 202606=CSV/GBK 无补货数量列 → 202609=xlsx 多 sheet 有直接列）：
 * 列按表头名定位（非列序）；语义列缺失时按数量语义降级（DIRECT 缺列 → BY_DIFF；
 * BY_DIFF 缺任一列 → 报错行）；脏行不中断整体解析，进 {@code errors} 预览展示。
 */
@Component
public class ExternalChannelFileParser {

    // 第11轮文件上传加固：multipart 上限只约束压缩后体积，xlsx 解压后行列数无界
    // 可致内存膨胀（zip bomb 形态）；解析层设硬上限，超限整文件拒绝。
    static final int MAX_SHEETS = 64;
    static final int MAX_ROWS = 100_000;
    static final int MAX_COLS = 256;
    /** 第19轮C面：单单元格封顶 + 错误清单封顶，防超长文本撑爆 parsed_rows JSONB 与预览响应。 */
    static final int MAX_CELL_CHARS = 10_000;
    static final int MAX_ERRORS = 200;

    /** 乐摇摇补货人员列=「姓名+手机掩码」（如 李进学138****1234）——剥离数字/掩码取姓名。 */
    private static final String PHONE_MASK_CHARS = "[0-9*＊\\-—\\s]";

    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("yyyy-M-d"),
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy-M-d H:m"),
            DateTimeFormatter.ofPattern("yyyy/M/d H:m"),
            DateTimeFormatter.ofPattern("yyyy年M月d日"));

    private final ObjectMapper objectMapper;

    public ExternalChannelFileParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 解析行（内部形态：比 API DTO 多 brand/spec，供外部商品建档）。 */
    public record ParsedRow(String person, String extKey, String extName, String brand, String spec,
                            Long unitPriceCents, int qty, LocalDate happenedAt, int srcLine) {
    }

    public record ParseResult(List<ParsedRow> rows, List<String> errors) {
    }

    public ParseResult parse(byte[] content, String fileName, ExternalImportTemplate template,
                             String personOverride) {
        Map<String, String> colMap = readColumnMap(template);
        List<String> errors = new ArrayList<>();
        ParseResult result = switch (template.getFileType()) {
            case ExternalImportTemplate.FILE_CSV_GBK -> parseCsv(content, template, personOverride, colMap, errors);
            case ExternalImportTemplate.FILE_XLSX, ExternalImportTemplate.FILE_XLS ->
                    parseExcel(content, template, personOverride, colMap, errors);
            default -> throw new IllegalArgumentException("不支持的文件类型：" + template.getFileType());
        };
        if (errors.size() > MAX_ERRORS) {
            int omitted = errors.size() - MAX_ERRORS;
            errors = new ArrayList<>(errors.subList(0, MAX_ERRORS));
            errors.add("……其余 " + omitted + " 条解析问题已省略，请修正文件后重新上传");
            result = new ParseResult(result.rows(), errors);
        }
        if (result.rows().isEmpty() && errors.isEmpty()) {
            throw new IllegalArgumentException(
                    "未解析到任何数据行：请确认文件类型（当前模板 " + template.getFileType() + "）与表头是否匹配渠道「"
                            + template.getChannelName() + "」的结构");
        }
        return result;
    }

    // ── CSV（GB18030 超集兼容 GBK；大黄鹅 202606 实证格式）───────────────────────────────

    private ParseResult parseCsv(byte[] content, ExternalImportTemplate template, String personOverride,
                                 Map<String, String> colMap, List<String> errors) {
        String text = decodeCsv(content, colMap);
        List<List<String>> table = parseCsvTable(text, detectDelimiter(text));
        if (table.size() > MAX_ROWS) {
            throw new IllegalArgumentException("文件行数超过上限 " + MAX_ROWS + "，拒绝解析");
        }
        return parseTable(table, template, personOverride, colMap, errors);
    }

    /**
     * 编码探测（第19轮C面）：模板名义 CSV_GBK，但渠道改用 Excel 另存 UTF-8
     * （带/不带 BOM）时原实现按 GB18030 硬解 → 表头乱码整文件拒收。
     * BOM 直接 UTF-8；否则严格 UTF-8 解码成功且命中表头数不少于 GB18030 时取 UTF-8，
     * 否则回落 GB18030（兼容 GBK 实证格式）。
     */
    private static String decodeCsv(byte[] content, Map<String, String> colMap) {
        if (content.length >= 3
                && (content[0] & 0xFF) == 0xEF && (content[1] & 0xFF) == 0xBB && (content[2] & 0xFF) == 0xBF) {
            return new String(content, 3, content.length - 3, StandardCharsets.UTF_8);
        }
        String gb = new String(content, Charset.forName("GB18030"));
        try {
            String utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content)).toString();
            return headerHits(utf8, colMap) >= headerHits(gb, colMap) ? utf8 : gb;
        } catch (CharacterCodingException e) {
            return gb;
        }
    }

    private static int headerHits(String text, Map<String, String> colMap) {
        int hits = 0;
        for (String header : colMap.values()) {
            if (header != null && text.contains(header)) {
                hits++;
            }
        }
        return hits;
    }

    /**
     * 分隔符探测：Excel 区域设置另存可能用分号/制表符。
     * L-05：此前只看首个非空行——首行是标题行（无分隔符或含逗号）时分号/制表符
     * 文件被判成逗号，整表并成一列识别不到表头。改为前 20 行多行统计引号外计数：
     * 跳过空行与 {@code sep=} 声明行（其分隔符字符不计入统计），标题行至多贡献
     * 个别计数，表头+数据行的真实分隔符占优。首部出现合法 {@code sep=X} 声明时
     * 以声明为准（Excel 语义），X 仅认 {@code , ; \t}。
     */
    private static char detectDelimiter(String text) {
        int comma = 0, semi = 0, tab = 0;
        int sampled = 0;
        for (String line : text.split("\\r?\\n", 200)) {
            if (sampled >= 20) {
                break;
            }
            if (line.isBlank()) {
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.length() >= 5
                    && trimmed.regionMatches(true, 0, "sep=", 0, 4)) {
                char declared = trimmed.charAt(4);
                if (declared == ',' || declared == ';' || declared == '\t') {
                    return declared;
                }
                continue;
            }
            sampled++;
            boolean quoted = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '"') {
                    quoted = !quoted;
                } else if (!quoted && c == ',') {
                    comma++;
                } else if (!quoted && c == ';') {
                    semi++;
                } else if (!quoted && c == '\t') {
                    tab++;
                }
            }
        }
        if (semi > comma && semi >= tab) {
            return ';';
        }
        if (tab > comma && tab > semi) {
            return '\t';
        }
        return ',';
    }

    /**
     * RFC4180 子集：双引号包裹可含分隔符/换行，"" 转义。
     * 第19轮C面：引号只在单元格首（可带前导空格）才开启包裹，单元格中间的
     * 引号（如商品名 12"寸）按字面处理——原实现任意位置引号都切换状态，
     * 会吞掉后续分隔符/换行把多行并成一行且静默落库；未闭合引号整文件报错，
     * 不再把文件尾部静默并入最后一格。列数/单元格长度与 Excel 路径同封顶。
     */
    private List<List<String>> parseCsvTable(String text, char delimiter) {
        List<List<String>> table = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        boolean cellStarted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (cell.length() > MAX_CELL_CHARS) {
                throw new IllegalArgumentException("文件单元格超过上限 " + MAX_CELL_CHARS + " 字，拒绝解析");
            }
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"' && cell.toString().isBlank()) {
                cell.setLength(0);
                inQuotes = true;
                cellStarted = true;
            } else if (c == delimiter) {
                row.add(cell.toString());
                if (row.size() > MAX_COLS) {
                    throw new IllegalArgumentException("文件列数超过上限 " + MAX_COLS + "，拒绝解析");
                }
                cell.setLength(0);
                cellStarted = false;
            } else if (c == '\r') {
                // 忽略，\n 处理换行
            } else if (c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
                table.add(row);
                row = new ArrayList<>();
                if (table.size() > MAX_ROWS) {
                    throw new IllegalArgumentException("文件行数超过上限 " + MAX_ROWS + "，拒绝解析");
                }
            } else {
                cell.append(c);
                cellStarted = true;
            }
        }
        if (inQuotes) {
            throw new IllegalArgumentException("CSV 引号未闭合，文件可能损坏或截断，拒绝解析");
        }
        if (cellStarted || cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            table.add(row);
        }
        return table;
    }

    // ── Excel（POI WorkbookFactory 同时吃 XSSF 与 HSSF/OLE2——乐摇摇 .xls）──────────────────

    private ParseResult parseExcel(byte[] content, ExternalImportTemplate template, String personOverride,
                                   Map<String, String> colMap, List<String> errors) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            List<List<String>> table = new ArrayList<>();
            List<Integer> sheetFirstDataRow = new ArrayList<>();
            List<String> sheetNames = new ArrayList<>();
            boolean all = ExternalImportTemplate.SHEET_ALL.equals(template.getSheetStrategy());
            if (wb.getNumberOfSheets() > MAX_SHEETS) {
                throw new IllegalArgumentException("文件 sheet 数超过上限 " + MAX_SHEETS + "，拒绝解析");
            }
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                if (!all && !sheetFirstDataRow.isEmpty()) {
                    break; // FIRST = 首个可见 sheet
                }
                if (wb.isSheetHidden(s) || wb.isSheetVeryHidden(s)) {
                    // 第19轮C面：隐藏 sheet 是草稿/底稿面，ALL 策略此前静默并入导入
                    errors.add("sheet「" + wb.getSheetName(s) + "」为隐藏 sheet，已跳过");
                    continue;
                }
                Sheet sheet = wb.getSheetAt(s);
                int start = appendSheetTable(sheet, table);
                sheetFirstDataRow.add(start);
                sheetNames.add(sheet.getSheetName());
            }
            return parseExcelTable(table, sheetFirstDataRow, sheetNames, template, personOverride, colMap, errors);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("文件解析失败：请确认是有效的 "
                    + template.getFileType() + " 文件（" + e.getClass().getSimpleName() + "）");
        }
    }

    /** 把一个 sheet 追加进 table，返回该 sheet 首个数据行在 table 中的下标（表头行定位用）。 */
    private int appendSheetTable(Sheet sheet, List<List<String>> table) {
        int start = table.size();
        for (Row row : sheet) {
            if (table.size() >= MAX_ROWS) {
                throw new IllegalArgumentException("文件行数超过上限 " + MAX_ROWS + "，拒绝解析");
            }
            List<String> cells = new ArrayList<>();
            short last = row.getLastCellNum();
            if (last > MAX_COLS) {
                throw new IllegalArgumentException("文件列数超过上限 " + MAX_COLS + "，拒绝解析");
            }
            for (int c = 0; c < last; c++) {
                String text = cellText(row.getCell(c));
                if (text.length() > MAX_CELL_CHARS) {
                    throw new IllegalArgumentException("文件单元格超过上限 " + MAX_CELL_CHARS + " 字，拒绝解析");
                }
                cells.add(text);
            }
            table.add(cells);
        }
        return start;
    }

    // ── 表格 → 语义行（CSV 与 Excel 共用；sheet 名人员归属只在 Excel 传入）─────────────────

    private ParseResult parseTable(List<List<String>> table, ExternalImportTemplate template,
                                   String personOverride, Map<String, String> colMap, List<String> errors) {
        return parseExcelTable(table, List.of(0), List.of("CSV"), template, personOverride, colMap, errors);
    }

    private ParseResult parseExcelTable(List<List<String>> table, List<Integer> sheetStarts,
                                        List<String> sheetNames, ExternalImportTemplate template,
                                        String personOverride, Map<String, String> colMap,
                                        List<String> errors) {
        List<ParsedRow> rows = new ArrayList<>();
        // 每 sheet 独立定位表头（ALL 策略下每线长 sheet 结构相同但列序可能不同）
        for (int s = 0; s < sheetStarts.size(); s++) {
            int start = sheetStarts.get(s);
            int end = s + 1 < sheetStarts.size() ? sheetStarts.get(s + 1) : table.size();
            String sheetPerson = ExternalImportTemplate.PERSON_SHEET_NAME.equals(template.getPersonSource())
                    ? sheetNames.get(s) : null;
            parseSheetSegment(table, start, end, sheetPerson, template, personOverride, colMap, errors, rows);
        }
        return new ParseResult(rows, errors);
    }

    private void parseSheetSegment(List<List<String>> table, int start, int end, String sheetPerson,
                                   ExternalImportTemplate template, String personOverride,
                                   Map<String, String> colMap, List<String> errors, List<ParsedRow> out) {
        Set<String> wantedHeaders = colMap.keySet();
        int headerIdx = -1;
        Map<String, Integer> headerCols = Map.of();
        for (int r = start; r < Math.min(end, start + 30); r++) {
            Map<String, Integer> found = matchHeaders(table.get(r), colMap);
            if (found.size() >= Math.min(2, wantedHeaders.size())) {
                headerIdx = r;
                headerCols = found;
                break;
            }
        }
        if (headerIdx >= 0) {
            // 第19轮C面：同名表头重复出现时此前首列静默胜出，运营无从知道读了哪列
            java.util.Set<String> seenHeaders = new java.util.HashSet<>();
            for (String cell : table.get(headerIdx)) {
                String h = cell == null ? "" : cell.trim();
                if (!h.isEmpty() && colMap.containsValue(h) && !seenHeaders.add(h)) {
                    errors.add("表头「" + h + "」重复出现，仅取首列，请核对文件列结构");
                }
            }
        }
        if (headerIdx < 0) {
            if (segmentHasData(table, start, end)) {
                errors.add("sheet「" + (sheetPerson == null ? "数据" : sheetPerson) + "」未识别到表头行（需含列头："
                        + String.join("、", colMap.values()) + "），已跳过");
            }
            return;
        }
        for (int r = headerIdx + 1; r < end; r++) {
            List<String> cells = table.get(r);
            if (cells.stream().allMatch(v -> v == null || v.isBlank())) {
                continue;
            }
            String extName = value(cells, headerCols, "extName");
            String extId = value(cells, headerCols, "extId");
            if ((extName == null || extName.isBlank()) && (extId == null || extId.isBlank())) {
                continue; // 无商品信息行（合计行/空行）
            }
            try {
                out.add(toRow(cells, headerCols, extName, extId, r + 1, sheetPerson, template, personOverride));
            } catch (IllegalArgumentException e) {
                errors.add("第 " + (r + 1) + " 行：" + e.getMessage());
            }
        }
    }

    private ParsedRow toRow(List<String> cells, Map<String, Integer> headerCols, String extName, String extId,
                            int srcLine, String sheetPerson, ExternalImportTemplate template,
                            String personOverride) {
        String name = extName == null ? "" : extName.trim();
        String key;
        if (ExternalImportTemplate.KEY_SKU_ID.equals(template.getKeyField())) {
            // V348 盘点导入：extId 列=本系统 skuId，直用；商品名列可有无所谓
            key = extId == null || extId.isBlank() ? "" : extId.trim();
            if (key.isBlank()) {
                throw new IllegalArgumentException("SKU 列为空（盘点导入按本系统 SKU 定位）");
            }
        } else if (ExternalImportTemplate.KEY_PRODUCT_ID.equals(template.getKeyField())) {
            key = extId == null || extId.isBlank() ? name : extId.trim();
            if (key.isBlank()) {
                throw new IllegalArgumentException("商品ID与商品名称均为空");
            }
        } else {
            key = name;
            if (key.isBlank()) {
                throw new IllegalArgumentException("商品名称为空");
            }
        }
        int qty = resolveQty(cells, headerCols, template, srcLine);
        String person = resolvePerson(cells, headerCols, sheetPerson, template, personOverride);
        // 第19轮C面：字段长度封顶——超长键/名此前直达外部商品建档与 parsed_rows，
        // 列宽溢出变 500 且整批预览失败；改为报错行，预览可见可修正。
        assertFieldLength("商品键", key, 255);
        assertFieldLength("商品名称", name, 255);
        assertFieldLength("人员", person, 100);
        String brand = trimToNull(value(cells, headerCols, "brand"));
        String spec = trimToNull(value(cells, headerCols, "spec"));
        assertFieldLength("品牌", brand, 255);
        assertFieldLength("规格", spec, 255);
        return new ParsedRow(person, key, name, brand, spec,
                parsePriceCents(value(cells, headerCols, "unitPrice")),
                qty,
                parseDate(value(cells, headerCols, "happenedAt")),
                srcLine);
    }

    private int resolveQty(List<String> cells, Map<String, Integer> headerCols,
                           ExternalImportTemplate template, int srcLine) {
        switch (template.getQtySemantics()) {
            case ExternalImportTemplate.QTY_BY_DIFF -> {
                Long after = parseLong(value(cells, headerCols, "qtyAfter"));
                Long before = parseLong(value(cells, headerCols, "qtyBefore"));
                if (after == null || before == null) {
                    throw new IllegalArgumentException("补货后/补货前库存缺失，无法按「后-前」折算数量");
                }
                long diff = after - before;
                if (diff < 0) {
                    throw new IllegalArgumentException("补货后(" + after + ")小于补货前(" + before + ")，数量为负");
                }
                return toIntQty(diff);
            }
            case ExternalImportTemplate.QTY_SALES -> {
                Long qty = parseLong(value(cells, headerCols, "qty"));
                if (qty == null) {
                    throw new IllegalArgumentException("销量列为空");
                }
                if (qty == Long.MIN_VALUE) {
                    throw new IllegalArgumentException("销量超出可解析范围");
                }
                return toIntQty(Math.abs(qty));
            }
            case ExternalImportTemplate.QTY_STOCKTAKE_COUNT -> {
                // V348 盘点导入：qty 列 = 实盘数（非差量）；负数为脏行
                Long qty = parseLong(value(cells, headerCols, "qty"));
                if (qty == null) {
                    throw new IllegalArgumentException("实盘数列为空");
                }
                if (qty < 0) {
                    throw new IllegalArgumentException("实盘数为负（" + qty + "）");
                }
                return toIntQty(qty);
            }
            default -> {
                String raw = value(cells, headerCols, "qty");
                if (raw == null || raw.isBlank()) {
                    // 直接列缺失 → BY_DIFF 降级（大黄鹅 202606 漂移实证）
                    Long after = parseLong(value(cells, headerCols, "qtyAfter"));
                    Long before = parseLong(value(cells, headerCols, "qtyBefore"));
                    if (after != null && before != null) {
                        long diff = after - before;
                        if (diff < 0) {
                            throw new IllegalArgumentException("补货后(" + after + ")小于补货前(" + before + ")，数量为负");
                        }
                        return toIntQty(diff);
                    }
                    throw new IllegalArgumentException("数量列为空");
                }
                Long qty = parseLong(raw);
                if (qty == null) {
                    throw new IllegalArgumentException("数量「" + raw + "」不是有效整数");
                }
                if (qty < 0) {
                    throw new IllegalArgumentException("数量为负（" + qty + "）");
                }
                return toIntQty(qty);
            }
        }
    }

    /** 数量落 int 前范围校验（第19轮C面）：此前 intValue/(int) 强转，超 2^31 静默回绕成负数/小数量入流水。 */
    private static int toIntQty(long qty) {
        if (qty > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("数量超出可解析范围（" + qty + "）");
        }
        return (int) qty;
    }

    private String resolvePerson(List<String> cells, Map<String, Integer> headerCols, String sheetPerson,
                                 ExternalImportTemplate template, String personOverride) {
        return switch (template.getPersonSource()) {
            case ExternalImportTemplate.PERSON_SHEET_NAME -> normalizePerson(sheetPerson);
            case ExternalImportTemplate.PERSON_COLUMN -> normalizePerson(value(cells, headerCols, "person"));
            case ExternalImportTemplate.PERSON_FILE_NAME -> null; // 预留：文件名归属暂无实证渠道
            default -> normalizePerson(personOverride); // MANUAL
        };
    }

    /** 姓名 + 手机掩码 → 姓名前缀；纯姓名原样。 */
    static String normalizePerson(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.replaceAll(PHONE_MASK_CHARS, "").trim();
        return name.isBlank() ? null : name;
    }

    // ── 单元格取值与类型转换 ────────────────────────────────────────────────────────────────

    private String cellText(Cell cell) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(cell)) {
                return cell.getLocalDateTimeCellValue().toString();
            }
            double v = cell.getNumericCellValue();
            if (v == Math.floor(v)) {
                return String.valueOf((long) v);
            }
            return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
        }
        if (cell.getCellType() == CellType.FORMULA) {
            try {
                return switch (cell.getCachedFormulaResultType()) {
                    // 与 NUMERIC 格同口径保留小数（此前 (long) 截断，公式算出的 1.9 变 1）
                    case NUMERIC -> {
                        double v = cell.getNumericCellValue();
                        yield v == Math.floor(v)
                                ? String.valueOf((long) v)
                                : BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
                    }
                    case STRING -> cell.getStringCellValue();
                    default -> "";
                };
            } catch (Exception e) {
                return "";
            }
        }
        return cell.getCellType() == CellType.STRING ? cell.getStringCellValue() : "";
    }

    private Map<String, Integer> matchHeaders(List<String> headerRow, Map<String, String> colMap) {
        Map<String, Integer> found = new LinkedHashMap<>();
        for (int c = 0; c < headerRow.size(); c++) {
            String header = headerRow.get(c);
            if (header == null) {
                continue;
            }
            String normalized = header.trim();
            for (Map.Entry<String, String> e : colMap.entrySet()) {
                if (normalized.equals(e.getValue()) && !found.containsKey(e.getKey())) {
                    found.put(e.getKey(), c);
                }
            }
        }
        return found;
    }

    private String value(List<String> cells, Map<String, Integer> headerCols, String field) {
        Integer idx = headerCols.get(field);
        if (idx == null || idx >= cells.size()) {
            return null;
        }
        String v = cells.get(idx);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /**
     * 数量整数解析（第19轮C面）：原实现 HALF_UP 四舍五入，1.5 件静默变 2 件；
     * 改严格整数（允许 Excel 数值格的 12.0 形态），小数/科学计数一律无效走报错行。
     */
    private Long parseLong(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        if (!text.matches("[+-]?\\d+(\\.0+)?")) {
            return null;
        }
        try {
            return new BigDecimal(text).longValueExact();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 单价元→分（整数分）。第19轮C面：原实现剥掉所有非数字字符，负价 -5.00
     * 被翻成 +500 分、脏值静默变 null 丢钱信息；改保留符号校验，负价/脏值
     * 抛错进报错行（预览可见），仅容忍货币符号/千分位逗号/空格。
     */
    private Long parsePriceCents(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String numeric = raw.trim()
                .replace("¥", "").replace("￥", "")
                .replace(",", "").replace(" ", "").replace("\u00A0", "");
        if (!numeric.matches("[+-]?\\d+(\\.\\d+)?")) {
            throw new IllegalArgumentException("单价「" + raw.trim() + "」不是有效金额");
        }
        long cents;
        try {
            cents = new BigDecimal(numeric).multiply(BigDecimal.valueOf(100))
                    .setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
        } catch (Exception e) {
            throw new IllegalArgumentException("单价「" + raw.trim() + "」超出可解析范围");
        }
        if (cents < 0) {
            throw new IllegalArgumentException("单价为负（" + raw.trim() + "）");
        }
        return cents;
    }

    private LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        try {
            if (v.length() >= 10 && v.charAt(4) == '-' && v.charAt(7) == '-') {
                return LocalDate.parse(v.substring(0, 10));
            }
            if (v.contains("T")) {
                return LocalDateTime.parse(v).toLocalDate();
            }
            for (DateTimeFormatter f : DATE_FORMATS) {
                try {
                    return LocalDate.parse(v, f);
                } catch (Exception ignored) {
                    // 尝试下一格式
                }
            }
        } catch (Exception ignored) {
            // 日期列脏值不致命
        }
        return null;
    }

    private static void assertFieldLength(String label, String value, int max) {
        if (value != null && value.length() > max) {
            throw new IllegalArgumentException(label + "超过 " + max + " 字（" + value.length() + " 字）");
        }
    }

    private String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private boolean segmentHasData(List<List<String>> table, int start, int end) {
        for (int r = start; r < Math.min(end, table.size()); r++) {
            for (String cell : table.get(r)) {
                if (cell != null && !cell.isBlank()) {
                    return true;
                }
            }
        }
        return false;
    }

    private Map<String, String> readColumnMap(ExternalImportTemplate template) {
        try {
            Map<String, String> map = objectMapper.readValue(template.getColumnMap(),
                    objectMapper.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, String.class));
            if (map == null || map.isEmpty()) {
                throw new IllegalStateException("空 columnMap");
            }
            return map;
        } catch (Exception e) {
            throw new IllegalStateException("渠道模板列映射解析失败：" + template.getChannelCode());
        }
    }

    /** Excel 日期序列兜底（纯数字日期列）：给 parseDate 之外的路径留扩展点，当前未启用。 */
    static LocalDate fromExcelSerial(double serial) {
        return Instant.ofEpochMilli(Math.round((serial - 25569) * 86400d * 1000d))
                .atZone(ZoneId.of("Asia/Shanghai")).toLocalDate();
    }
}
