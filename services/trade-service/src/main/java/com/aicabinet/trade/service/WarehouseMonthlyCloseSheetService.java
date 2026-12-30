package com.aicabinet.trade.service;

import com.aicabinet.common.dto.WarehouseCloseSheetDto;
import com.aicabinet.common.dto.WarehouseCloseSheetLineDto;
import com.aicabinet.common.dto.WarehouseMonthlyCloseDto;
import com.aicabinet.common.dto.WarehouseMonthlyCloseLineDto;
import com.aicabinet.trade.domain.InventoryWriteOff;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.domain.Warehouse;
import com.aicabinet.trade.domain.WarehouseMonthlyCloseLine;
import com.aicabinet.trade.domain.WarehouseMonthlyCloseSheet;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.WarehouseMapper;
import com.aicabinet.trade.mapper.WarehouseMonthlyCloseLineMapper;
import com.aicabinet.trade.mapper.WarehouseMonthlyCloseSheetMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 仓库月结单服务（V327，E7 缺口 #9；竞品口径 {@code docs/COMPETITOR_BENCHMARK.md} CB-017）。
 *
 * <p><b>两步法（行业口径，思迅差异单 + 管家婆报损单）</b>：
 * ① 生成草稿落库（差异金额化：|gap| × 目录采购成本）→ ② 审批锁单 → ③ 逐行处置
 * （{@code CLAIM} 写 {@code inventory_write_off} 进 E4a 索赔台账 / {@code NORMAL_LOSS} 正常损耗 /
 * {@code SURPLUS} 盘盈待查）。
 *
 * <p>🔴 <b>盘亏不生成应付</b>（CB-017 修正 E7 原始假设）：行业口径盘亏走管理费用/其他应收款，
 * 应付是采购欠款方向。有责任方差异经索赔台账，追偿实际发生再走支付流程（与 E4 判定同源）。
 *
 * <p>🔴 <b>状态机</b>：DRAFT（可删可重生成）→ APPROVED（锁单，处置才可进行）。
 * 处置单向不可逆：CLAIM 已挂账绝不回退；NORMAL_LOSS/SURPLUS 判错走人工（安全优先，一期不做改判）。
 * DRAFT 阶段不允许处置——草稿随时重生成，提前挂索赔会成孤儿记录。
 */
@Service
public class WarehouseMonthlyCloseSheetService {

    private final WarehouseMonthlyCloseSheetMapper sheetMapper;
    private final WarehouseMonthlyCloseLineMapper lineMapper;
    private final WarehouseMonthlyCloseService closeCalculator;
    private final SkuCatalogMapper skuCatalogMapper;
    private final InventoryWriteOffMapper writeOffMapper;
    private final com.aicabinet.trade.mapper.UserInfoMapper userInfoMapper;
    private final WarehouseMapper warehouseMapper;

    public WarehouseMonthlyCloseSheetService(WarehouseMonthlyCloseSheetMapper sheetMapper,
                                             WarehouseMonthlyCloseLineMapper lineMapper,
                                             WarehouseMonthlyCloseService closeCalculator,
                                             SkuCatalogMapper skuCatalogMapper,
                                             InventoryWriteOffMapper writeOffMapper,
                                             com.aicabinet.trade.mapper.UserInfoMapper userInfoMapper,
                                             WarehouseMapper warehouseMapper) {
        this.sheetMapper = sheetMapper;
        this.lineMapper = lineMapper;
        this.closeCalculator = closeCalculator;
        this.skuCatalogMapper = skuCatalogMapper;
        this.writeOffMapper = writeOffMapper;
        this.userInfoMapper = userInfoMapper;
        this.warehouseMapper = warehouseMapper;
    }

    /** 生成（或重新生成 DRAFT）月结单。APPROVED 已存在 → 409 拒绝（锁单不可重生成）。 */
    @Transactional
    public WarehouseCloseSheetDto generateSheet(Long operatorId, String warehouseId, String yearMonth) {
        String normalized = WarehouseMonthlyCloseService.parseYearMonth(yearMonth).toString();
        String wh = requireWarehouseId(warehouseId);
        sheetMapper.lockWarehouseMonth(closeLockKey(wh, normalized));
        return doGenerateSheet(operatorId, wh, normalized);
    }

    private WarehouseCloseSheetDto doGenerateSheet(Long operatorId, String warehouseId, String yearMonth) {
        WarehouseMonthlyCloseDto computed = closeCalculator.closeSheet(warehouseId, yearMonth);
        WarehouseMonthlyCloseSheet existing = sheetMapper.findByWarehouseMonthForUpdate(warehouseId, computed.yearMonth())
                .orElse(null);
        if (existing != null) {
            if (WarehouseMonthlyCloseSheet.STATUS_APPROVED.equals(existing.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该仓库该月月结单已审批锁定，不可重新生成");
            }
            // DRAFT/VOIDED 重生成：删单（行级联 ON DELETE CASCADE）重建。
            // 批次2：VOIDED 是人工意图作废，自动 ensureDraft 不重建（已有单即跳过），
            // 但人工 generateSheet 明确重出时允许删旧重建。
            // 🔴 先赋显式类型变量：BaseMapper.delete(Wrapper) 与 BaseTradeMapper.delete(T) 重载，
            //   直接链式 Wrappers.<T>lambdaQuery() 会让两个重载都匹配（泛型推断歧义）编译失败。
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<WarehouseMonthlyCloseLine> draftLines =
                    Wrappers.<WarehouseMonthlyCloseLine>lambdaQuery()
                            .eq(WarehouseMonthlyCloseLine::getCloseId, existing.getCloseId());
            lineMapper.delete(draftLines);
            sheetMapper.deleteById(existing.getCloseId());
        }
        return insertSheet(operatorId, computed);
    }

    /**
     * 自动任务幂等入口（V348 拍板 A）：无单 → 生成；已有 DRAFT/APPROVED → 跳过。
     * 🔴 与 {@link #generateSheet} 的区别：DRAFT <b>不重生成</b>——自动任务每日跑，
     * 重生成会覆盖财务在草稿上的手工补录（摇机损耗/费用抵扣/实盘修正）。
     *
     * @return true = 本次新生成
     */
    @Transactional
    public boolean ensureDraft(Long operatorId, String warehouseId, String yearMonth) {
        String normalized = WarehouseMonthlyCloseService.parseYearMonth(yearMonth).toString();
        String wh = requireWarehouseId(warehouseId);
        sheetMapper.lockWarehouseMonth(closeLockKey(wh, normalized));
        if (sheetMapper.findByWarehouseMonthForUpdate(wh, normalized).isPresent()) {
            return false;
        }
        doGenerateSheet(operatorId, wh, normalized);
        return true;
    }

    /** 审批通过：DRAFT → APPROVED，锁单。审批人显示名服务端解析（照 OpsCatalogAdminService 模式）。 */
    @Transactional
    public WarehouseCloseSheetDto approve(Long operatorId, Long closeId) {
        WarehouseMonthlyCloseSheet sheet = requireSheetForUpdate(closeId);
        if (!WarehouseMonthlyCloseSheet.STATUS_DRAFT.equals(sheet.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该月结单已审批，不可重复审批");
        }
        // 🔴 V564（与盘点 P1-29/V549 同口径）：审批必须换人——否则同一账号可走完
        //   生成→改数→审批→索赔全程，差异金额定案后不可逆，事后没有第二人痕迹可查。
        //   存量单 generated_by 为 NULL（历史未留痕）⇒ 放行：拒绝反而把老单永远卡在 DRAFT。
        if (sheet.getGeneratedBy() != null && sheet.getGeneratedBy().equals(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "月结单审批需第二人复核：本单由你生成，不能由你审批（差异金额定案后不可逆）");
        }
        sheet.setStatus(WarehouseMonthlyCloseSheet.STATUS_APPROVED);
        sheet.setApprovedBy(operatorId);
        sheet.setApprovedByName(operatorDisplayName(operatorId));
        sheet.setApprovedAt(Instant.now());
        sheetMapper.updateById(sheet);
        return toDto(sheet, true);
    }

    /**
     * 批次2 月结作废：仅 DRAFT 可作废，理由必填（审计在控制器层落 CLOSE_SHEET_VOID）。
     * APPROVED 已定案且差异处置不可逆，不可作废；作废后人工可重新生成，自动任务不重建。
     */
    @Transactional
    public WarehouseCloseSheetDto voidSheet(Long operatorId, Long closeId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "作废理由不能为空");
        }
        WarehouseMonthlyCloseSheet sheet = requireSheetForUpdate(closeId);
        if (WarehouseMonthlyCloseSheet.STATUS_VOIDED.equals(sheet.getStatus())) {
            return toDto(sheet, true);
        }
        if (!WarehouseMonthlyCloseSheet.STATUS_DRAFT.equals(sheet.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "仅草稿月结单可作废（当前 " + sheet.getStatus() + "），已审批单差异处置不可逆");
        }
        sheet.setStatus(WarehouseMonthlyCloseSheet.STATUS_VOIDED);
        sheetMapper.updateById(sheet);
        return toDto(sheet, true);
    }

    /** 显示名解析：姓名 → 「账号 ID」兜底。🔴 不回退手机号：approved_by_name 会下发到台账列表/详情，
     *  姓名为空时把完整手机号当显示名等于向所有 ops:warehouse:list 持有者泄露。 */
    private String operatorDisplayName(Long operatorId) {
        if (operatorId == null || operatorId <= 0L) {
            return "系统";
        }
        return userInfoMapper.findById(operatorId)
                .map(u -> u.getName() == null || u.getName().isBlank()
                        ? "账号 " + operatorId
                        : u.getName().trim())
                .map(n -> n.length() > 64 ? n.substring(0, 64) : n)
                .orElse("账号 " + operatorId);
    }

    /**
     * 逐行差异处置（两步法第二步）。仅 APPROVED 单可处置（拍板：审批定案金额，处置是生效后动作）。
     *
     * @param responsibleParty CLAIM 必填（索赔要有对象）
     */
    @Transactional
    public WarehouseCloseSheetDto disposeLine(Long operatorId, Long closeId, Long lineId,
                                              String disposition,
                                              String responsibleParty, String claimNo) {
        WarehouseMonthlyCloseSheet sheet = requireSheetForUpdate(closeId);
        if (!WarehouseMonthlyCloseSheet.STATUS_APPROVED.equals(sheet.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "月结单审批后才可处置差异");
        }
        // MA-103：行锁读。原来是 selectById → 判 PENDING → insert 索赔台账 → updateById，
        // 并发双击同一行会各读到一次 PENDING，于是同一条盘亏挂出两笔 inventory_write_off
        // （索赔=资金动作），而处置在设计上不可逆。锁本行后，后到的事务醒来看到 CLAIM ⇒ 走下面那条 409。
        WarehouseMonthlyCloseLine line = lineMapper.findByIdForUpdate(lineId).orElse(null);
        if (line == null || !closeId.equals(line.getCloseId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "月结行不存在");
        }
        if (line.getGapQty() == null || line.getGapQty() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该行无差异，无需处置");
        }
        if (!WarehouseMonthlyCloseLine.DISP_PENDING.equals(line.getGapDisposition())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该行已处置（" + line.getGapDisposition() + "），处置不可逆");
        }
        switch (disposition == null ? "" : disposition) {
            case WarehouseMonthlyCloseLine.DISP_CLAIM -> doClaim(operatorId, sheet, line, responsibleParty, claimNo);
            case WarehouseMonthlyCloseLine.DISP_NORMAL_LOSS -> {
                if (line.getGapQty() > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "盘盈行不能记正常损耗，请走盘盈待查");
                }
                line.setGapDisposition(disposition);
            }
            case WarehouseMonthlyCloseLine.DISP_SURPLUS -> {
                if (line.getGapQty() < 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "盘亏行不能记盘盈待查，请进索赔台账或记正常损耗");
                }
                line.setGapDisposition(disposition);
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "disposition 须为 CLAIM / NORMAL_LOSS / SURPLUS");
        }
        lineMapper.updateById(line);
        return toDto(sheet, true);
    }

    /**
     * 草稿阶段行编辑（V348）：仅 DRAFT 可改——实盘修正、摇机损耗/费用抵扣手工补录、行备注。
     * 编辑后重算差异与金额、行级 editedFlag=true（漂移核对跳过），单级损耗/盘盈汇总重算。
     * null 字段 = 不修改（部分更新）。
     */
    @Transactional
    public WarehouseCloseSheetDto updateLine(Long operatorId, Long closeId, Long lineId,
                                             Integer countedQty, Integer rockLossQty,
                                             Integer feeDeductQty, String lineRemark) {
        // CONCURRENCY: 月结单行 FOR UPDATE，编辑与审批串行，旧快照不能把 APPROVED 写回 DRAFT。
        WarehouseMonthlyCloseSheet sheet = requireSheetForUpdate(closeId);
        if (!WarehouseMonthlyCloseSheet.STATUS_DRAFT.equals(sheet.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "月结单审批后不可编辑，请重新生成草稿");
        }
        WarehouseMonthlyCloseLine line = lineMapper.selectById(lineId);
        if (line == null || !closeId.equals(line.getCloseId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "月结行不存在");
        }
        if (countedQty != null) {
            if (countedQty < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实盘数不能为负");
            }
            long gap = (long) countedQty - line.getExpectedQty();
            if (gap > Integer.MAX_VALUE || gap < Integer.MIN_VALUE) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "实盘数超出可记录范围");
            }
            line.setCountedQty(countedQty);
            line.setGapQty((int) gap);
        }
        if (rockLossQty != null) {
            if (rockLossQty < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "摇机损耗不能为负");
            }
            line.setRockLossQty(rockLossQty);
        }
        if (feeDeductQty != null) {
            if (feeDeductQty < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "费用抵扣不能为负");
            }
            line.setFeeDeductQty(feeDeductQty);
        }
        if (lineRemark != null) {
            String remark = lineRemark.isBlank() ? null : lineRemark.trim();
            // line_remark 列宽 varchar(255)（V348）：超长给 400，不直达 DB 500。
            if (remark != null && remark.length() > 255) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "行备注不能超过 255 字");
            }
            line.setLineRemark(remark);
        }
        // 草稿行处置状态必须随差异符号走：生成时盘盈行预置 SURPLUS，若编辑实盘后变盘亏仍留 SURPLUS，
        // 审批后该行不是 PENDING ⇒ 永远无法 CLAIM/正常损耗，差异被静默锁死。
        line.setGapDisposition(line.getGapQty() != null && line.getGapQty() > 0
                ? WarehouseMonthlyCloseLine.DISP_SURPLUS
                : WarehouseMonthlyCloseLine.DISP_PENDING);
        line.setEditedFlag(true);
        if (line.getGapQty() != null) {
            // 金额重算优先行单价快照（生成时已落库）；无快照再退目录成本
            Long amount = null;
            if (line.getGapQty() != 0) {
                if (line.getUnitPriceCents() != null) {
                    amount = line.getUnitPriceCents() * Math.abs(line.getGapQty());
                } else {
                    amount = amountFor(line.getSkuId(), Math.abs(line.getGapQty()));
                }
            }
            line.setGapAmountCents(amount);
        }
        lineMapper.updateById(line);
        // R13-MA-174：显式清列——updateById 跳 null，lineRemark 清空后无法落库（M01 家族）。
        if (line.getLineRemark() == null) {
            lineMapper.update(null, Wrappers.<WarehouseMonthlyCloseLine>lambdaUpdate()
                    .eq(WarehouseMonthlyCloseLine::getLineId, line.getLineId())
                    .set(WarehouseMonthlyCloseLine::getLineRemark, null));
        }
        recalcSheetTotals(sheet);
        return toDto(sheet, true);
    }

    /** 单级汇总重算（行编辑/生成后共用；gap 空的行不计）。 */
    private void recalcSheetTotals(WarehouseMonthlyCloseSheet sheet) {
        int lossQty = 0;
        int surplusQty = 0;
        long lossAmount = 0;
        long surplusAmount = 0;
        for (WarehouseMonthlyCloseLine r : lineMapper.selectList(Wrappers
                .<WarehouseMonthlyCloseLine>lambdaQuery()
                .eq(WarehouseMonthlyCloseLine::getCloseId, sheet.getCloseId()))) {
            if (r.getGapQty() == null || r.getGapQty() == 0) {
                continue;
            }
            long amount = r.getGapAmountCents() == null ? 0 : r.getGapAmountCents();
            if (r.getGapQty() < 0) {
                lossQty += -r.getGapQty();
                lossAmount += amount;
            } else {
                surplusQty += r.getGapQty();
                surplusAmount += amount;
            }
        }
        sheet.setLossQty(lossQty);
        sheet.setSurplusQty(surplusQty);
        sheet.setLossAmountCents(lossAmount);
        sheet.setSurplusAmountCents(surplusAmount);
        sheetMapper.updateById(sheet);
    }

    /**
     * 财务 18 列导出（V348，对齐财务现行 Excel）：库存月份/分仓名称/商品sku/商品全称/上期盘点/
     * 采购入库/仓库调入/仓库外调/机器补货/摇机损耗/过期损耗/客情用水/费用抵扣/仓库应有/
     * 实际盘点数/差异/单价/金额。
     */
    @Transactional(readOnly = true)
    public byte[] exportXlsx(Long closeId) {
        WarehouseCloseSheetDto sheet = getSheet(closeId);
        // 导出文件无状态列：作废单导出来与有效单无区别，财务拿去入账即错账。
        if (WarehouseMonthlyCloseSheet.STATUS_VOIDED.equals(sheet.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已作废月结单不可导出，请重新生成后导出");
        }
        String[] headers = {"库存月份", "分仓名称", "商品sku", "商品全称", "上期盘点", "采购入库",
                "仓库调入", "仓库外调", "机器补货", "退货", "摇机损耗", "过期损耗", "客情用水", "费用抵扣",
                "仓库应有", "实际盘点数", "差异", "单价", "金额"};
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet xs = wb.createSheet("月结");
            CellStyle headStyle = wb.createCellStyle();
            headStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            headStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Font bold = wb.createFont();
            bold.setBold(true);
            headStyle.setFont(bold);
            Row head = xs.createRow(0);
            for (int c = 0; c < headers.length; c++) {
                Cell cell = head.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headStyle);
                xs.setColumnWidth(c, 12 * 256);
            }
            int r = 1;
            for (WarehouseCloseSheetLineDto l : sheet.lines()) {
                Row row = xs.createRow(r++);
                int c = 0;
                row.createCell(c++).setCellValue(sheet.yearMonth());
                // 名称列自由文本：嵌联系方式/URL 脱敏后落盘（与 CSV escapeFreeText 同口径）
                row.createCell(c++).setCellValue(
                        com.aicabinet.trade.support.CsvCells.maskFreeText(sheet.warehouseName()));
                row.createCell(c++).setCellValue(l.skuId());
                row.createCell(c++).setCellValue(
                        com.aicabinet.trade.support.CsvCells.maskFreeText(l.skuName()));
                row.createCell(c++).setCellValue(l.openingQty());
                row.createCell(c++).setCellValue(l.purchaseInQty());
                row.createCell(c++).setCellValue(l.transferInQty());
                row.createCell(c++).setCellValue(l.transferOutQty());
                row.createCell(c++).setCellValue(l.restockQty());
                // F4/BR11：退货列此前只存在于 DTO，没有导出 ⇒ 期初+采购+调入−外调−补货−退货
                // 这条恒等式在 Excel 里无法复算（只能回代码里看）。
                row.createCell(c++).setCellValue(l.returnQty());
                row.createCell(c++).setCellValue(l.rockLossQty());
                row.createCell(c++).setCellValue(l.expiredLossQty());
                row.createCell(c++).setCellValue(l.guestWaterQty());
                row.createCell(c++).setCellValue(l.feeDeductQty());
                row.createCell(c++).setCellValue(l.expectedQty());
                if (l.countedQty() != null) {
                    row.createCell(c).setCellValue(l.countedQty());
                }
                c++;
                if (l.gapQty() != null) {
                    row.createCell(c).setCellValue(l.gapQty());
                }
                c++;
                if (l.unitPriceCents() != null) {
                    row.createCell(c).setCellValue(l.unitPriceCents() / 100.0);
                }
                c++;
                if (l.gapAmountCents() != null) {
                    row.createCell(c).setCellValue(l.gapAmountCents() / 100.0);
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("月结导出失败：" + e.getMessage(), e);
        }
    }

    /** CLAIM：写 {@code inventory_write_off}（责任方 + 索赔额）进 E4a 台账，回填关联 ID。 */
    private void doClaim(Long operatorId, WarehouseMonthlyCloseSheet sheet,
                         WarehouseMonthlyCloseLine line, String responsibleParty, String claimNo) {
        if (responsibleParty == null || responsibleParty.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "进索赔台账必须填责任方");
        }
        String party = responsibleParty.trim();
        // responsible_party 列宽 VARCHAR(16)（V311）：超长此前直达 DB 抛 500，处置不可逆动作必须先给可读 400。
        if (party.length() > 16) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "责任方不能超过 16 字（请填简称，详情写索赔单号/备注）");
        }
        if ("NONE".equalsIgnoreCase(party) || "UNDETERMINED".equalsIgnoreCase(party)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "责任方未认定/无责任方不能进索赔台账");
        }
        String claim = claimNo == null || claimNo.isBlank() ? null : claimNo.trim();
        if (claim != null && claim.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "索赔单号不能超过 64 字");
        }
        // 金额未定（成本未配）时索赔记录 claim_amount 为空，台账口径（>0）根本列不出来，
        // 而处置不可逆——等于把一笔追偿静默吞掉。必须先配成本重生成，或改判正常损耗。
        if (line.getGapAmountCents() == null || line.getGapAmountCents() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该行差异金额未定（成本未配置），不能进索赔台账：请先配置 SKU 成本后重新生成月结单，或记正常损耗");
        }
        int qty = Math.abs(line.getGapQty());
        if (line.getGapQty() >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "只有盘亏行可进索赔台账（盘盈走 SURPLUS 待查）");
        }
        InventoryWriteOff wo = new InventoryWriteOff();
        wo.setWarehouseId(sheet.getWarehouseId());
        // 🔴 不设 deviceId：仓库侧留空（ck_write_off_location 保证恰好一边非空，照 InventoryOpsService 先例）
        wo.setSkuId(line.getSkuId());
        wo.setQuantity(qty);
        wo.setReason("OTHER"); // 盘点短缺：白名单兜底桶，细分靠 reasonCategory（SHRINKAGE=盘点缩水）
        wo.setReasonCategory(com.aicabinet.common.constants.WriteOffReasonCategory.SHRINKAGE);
        wo.setResponsibleParty(party);
        wo.setClaimNo(claim);
        if (line.getGapAmountCents() > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "差异金额超出单行上限");
        }
        wo.setCostCents(line.getGapAmountCents().intValue());
        // F4/BR15（2026-11-18 用户拍板「维持全额」）：索赔额 = 差异金额全额，损耗列只做展示。
        // expected 是损耗前应有，gap 已含损耗量；四类损耗不单独出索赔单，避免同一批货两次追责。
        // 盘盈行不会走到 CLAIM——服务层只对 gap<0 开放。
        wo.setClaimAmountCents(line.getGapAmountCents());
        wo.setOperatorId(operatorId);
        writeOffMapper.insert(wo);
        line.setClaimWriteOffId(wo.getWriteOffId());
        line.setGapDisposition(WarehouseMonthlyCloseLine.DISP_CLAIM);
    }

    private static String normalizeSheetStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String st = status.trim().toUpperCase();
        if (!List.of("DRAFT", "APPROVED", "VOIDED").contains(st)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "非法 status：" + st);
        }
        return st;
    }

    /** keyword 按仓库/月份/状态/审批人包含匹配，数字时另精确匹配单号；LIKE 元字符转义，与仓范围取交集。 */
    private static void applySheetKeyword(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<WarehouseMonthlyCloseSheet> query,
            String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        Long numericId = null;
        try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
        Long idKw = numericId;
        query.and(w -> {
            w.like(WarehouseMonthlyCloseSheet::getWarehouseId, kw)
                    .or().like(WarehouseMonthlyCloseSheet::getYearMonth, kw)
                    .or().like(WarehouseMonthlyCloseSheet::getStatus, kw)
                    .or().like(WarehouseMonthlyCloseSheet::getApprovedByName, kw);
            if (idKw != null) {
                w.or().eq(WarehouseMonthlyCloseSheet::getCloseId, idKw);
            }
        });
    }

    /** 分页列表（不含行）。 */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheets(String warehouseId,
                                                                                  int page, int size) {
        return listSheets(warehouseId, null, page, size);
    }

    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheets(String warehouseId,
                                                                                  String keyword,
                                                                                  int page, int size) {
        return listSheets(warehouseId, keyword, null, page, size);
    }

    /** status 筛选（工作台月结草稿计数与下钻同口径）；非法值 400 fail-closed。 */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheets(String warehouseId,
                                                                                  String keyword,
                                                                                  String status,
                                                                                  int page, int size) {
        String st = normalizeSheetStatus(status);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        var query = Wrappers.<WarehouseMonthlyCloseSheet>lambdaQuery()
                .eq(warehouseId != null && !warehouseId.isBlank(),
                        WarehouseMonthlyCloseSheet::getWarehouseId, warehouseId)
                .eq(st != null, WarehouseMonthlyCloseSheet::getStatus, st)
                .orderByDesc(WarehouseMonthlyCloseSheet::getCloseId); 
        applySheetKeyword(query, keyword);
        Page<WarehouseMonthlyCloseSheet> p = sheetMapper.selectPage(
                new Page<>(safePage + 1L, safeSize), query);
        List<WarehouseCloseSheetDto> items = p.getRecords().stream().map(s -> toDto(s, false)).toList();
        return new com.aicabinet.common.dto.PageResult<>(items, safePage, safeSize, p.getTotal());
    }

    /**
     * 分页列表（按仓集合下推）。{@code warehouseIds=null} = 不限；空集 = 零范围，直接空页不查库。
     *
     * <p>2026-12-12：域受限账号的「全部仓库」按范围下推（与 listWarehousesPage 同源），
     * 不再用「空仓号即 403」——财务/补货员本来就要看自己管的全部仓。
     */
    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheetsInScope(
            java.util.Collection<String> warehouseIds, int page, int size) {
        return listSheetsInScope(warehouseIds, null, page, size);
    }

    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheetsInScope(
            java.util.Collection<String> warehouseIds, String keyword, int page, int size) {
        return listSheetsInScope(warehouseIds, keyword, null, page, size);
    }

    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<WarehouseCloseSheetDto> listSheetsInScope(
            java.util.Collection<String> warehouseIds, String keyword, String status,
            int page, int size) {
        String st = normalizeSheetStatus(status);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        if (warehouseIds != null && warehouseIds.isEmpty()) {
            return new com.aicabinet.common.dto.PageResult<>(List.of(), safePage, safeSize, 0L);
        }
        var query = Wrappers.<WarehouseMonthlyCloseSheet>lambdaQuery()
                .in(warehouseIds != null, WarehouseMonthlyCloseSheet::getWarehouseId, warehouseIds)
                .eq(st != null, WarehouseMonthlyCloseSheet::getStatus, st)
                .orderByDesc(WarehouseMonthlyCloseSheet::getCloseId); 
        applySheetKeyword(query, keyword);
        Page<WarehouseMonthlyCloseSheet> p = sheetMapper.selectPage(
                new Page<>(safePage + 1L, safeSize), query);
        List<WarehouseCloseSheetDto> items = p.getRecords().stream().map(s -> toDto(s, false)).toList();
        return new com.aicabinet.common.dto.PageResult<>(items, safePage, safeSize, p.getTotal());
    }

    /** 单据详情（含行）。 */
    @Transactional(readOnly = true)
    public WarehouseCloseSheetDto getSheet(Long closeId) {
        return toDto(requireSheet(closeId), true);
    }

    /** 按单号取归属仓号（Controller 范围闸用；不载行，越权单据 404）。 */
    @Transactional(readOnly = true)
    public String sheetWarehouseId(Long closeId) {
        return requireSheet(closeId).getWarehouseId();
    }

    /**
     * 重算漂移核对：用当前实时数据重跑 closeSheet，与已落库行比对。
     * 不一致 = 审批后底层数据又动了（或生成后发生了新业务）⇒ 前端亮红提示。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> recalcDrift(Long closeId) {
        WarehouseMonthlyCloseSheet sheet = requireSheet(closeId);
        WarehouseMonthlyCloseDto now = closeCalculator.closeSheet(sheet.getWarehouseId(), sheet.getYearMonth());
        List<WarehouseMonthlyCloseLine> rows = lineMapper.selectList(Wrappers
                .<WarehouseMonthlyCloseLine>lambdaQuery()
                .eq(WarehouseMonthlyCloseLine::getCloseId, closeId));
        Map<String, int[]> saved = new HashMap<>(); // skuId → [expected, counted]
        List<String> editedSkuIds = new ArrayList<>();
        for (WarehouseMonthlyCloseLine r : rows) {
            // V348：草稿阶段人工编辑过的行（实盘修正/手工补录）不参与漂移比对——
            // 编辑值是财务的权威录入，与实时重算天然不一致
            if (r.isEditedFlag()) {
                editedSkuIds.add(r.getSkuId());
                continue;
            }
            saved.put(r.getSkuId(), new int[]{r.getExpectedQty(),
                    r.getCountedQty() == null ? Integer.MIN_VALUE : r.getCountedQty()});
        }
        List<String> driftedSkus = new ArrayList<>();
        java.util.Set<String> nowSkuIds = new java.util.HashSet<>();
        for (WarehouseMonthlyCloseLineDto l : now.lines()) {
            nowSkuIds.add(l.skuId());
            if (editedSkuIds.contains(l.skuId())) {
                continue; // 编辑行不参与比对
            }
            int[] old = saved.get(l.skuId());
            int countedNow = l.countedQty() == null ? Integer.MIN_VALUE : l.countedQty();
            if (old == null || old[0] != l.expectedQty() || old[1] != countedNow) {
                driftedSkus.add(l.skuId());
            }
        }
        // 落库行在重算里消失（流水/盘点被删改）同样是漂移：原只遍历重算行，消失的 SKU 永远报一致。
        for (String skuId : saved.keySet()) {
            if (!nowSkuIds.contains(skuId)) {
                driftedSkus.add(skuId);
            }
        }
        boolean consistent = driftedSkus.isEmpty();
        Map<String, Object> out = new HashMap<>();
        out.put("closeId", closeId);
        out.put("consistent", consistent);
        out.put("driftedSkuCount", driftedSkus.size());
        out.put("driftedSkuIds", driftedSkus.stream().limit(50).toList());
        out.put("editedSkuCount", editedSkuIds.size());
        out.put("editedSkuIds", editedSkuIds.stream().limit(50).toList());
        return out;
    }

    // ── 组装 ─────────────────────────────────────────────────────────────────

    private WarehouseCloseSheetDto insertSheet(Long operatorId, WarehouseMonthlyCloseDto computed) {
        // CONCURRENCY: 调用方 generateSheet 已按 (仓库, 月份) 取事务级 advisory lock（lockWarehouseMonth），
        // doGenerateSheet 再 findByWarehouseMonthForUpdate 复核旧单；本方法只在该临界区内 INSERT 新单。
        WarehouseMonthlyCloseSheet sheet = new WarehouseMonthlyCloseSheet();
        sheet.setWarehouseId(computed.warehouseId());
        sheet.setYearMonth(computed.yearMonth());
        sheet.setStatus(WarehouseMonthlyCloseSheet.STATUS_DRAFT);
        sheet.setOpeningSource(computed.openingSource() == null
                ? WarehouseMonthlyCloseSheet.OPENING_BOOK : computed.openingSource());
        // V564：生成人留痕（审批换人校验的判据来源；自动任务 operatorId=0 显示名走「系统」）
        sheet.setGeneratedBy(operatorId);
        sheet.setGeneratedByName(operatorDisplayName(operatorId));
        sheetMapper.insert(sheet);

        int lossQty = 0;
        int surplusQty = 0;
        long lossAmount = 0;
        long surplusAmount = 0;
        List<WarehouseCloseSheetLineDto> lineDtos = new ArrayList<>();
        for (WarehouseMonthlyCloseLineDto l : computed.lines()) {
            WarehouseMonthlyCloseLine row = new WarehouseMonthlyCloseLine();
            row.setCloseId(sheet.getCloseId());
            row.setSkuId(l.skuId());
            row.setSkuName(l.skuName());
            row.setOpeningQty(l.openingQty());
            row.setPurchaseInQty(l.purchaseInQty());
            row.setTransferInQty(l.transferInQty());
            row.setTransferOutQty(l.transferOutQty());
            row.setRestockQty(l.restockQty());
            row.setReturnQty(l.returnQty());
            row.setLossQty(l.lossQty());
            row.setExpectedQty(l.expectedQty());
            row.setCountedQty(l.countedQty());
            row.setGapQty(l.gapQty());
            row.setGapDisposition(WarehouseMonthlyCloseLine.DISP_PENDING);
            row.setRockLossQty(l.rockLossQty());
            row.setExpiredLossQty(l.expiredLossQty());
            row.setGuestWaterQty(l.guestWaterQty());
            row.setFeeDeductQty(l.feeDeductQty());
            row.setUnitPriceCents(l.unitPriceCents());
            if (l.gapQty() != null && l.gapQty() != 0) {
                // 🔴 不能写三元 `unitPrice!=null ? long : amountFor()`：数值提升会把 false 分支的
                //   null Long 自动拆箱 NPE（JLS 条件表达式 numeric promotion）
                Long amount;
                if (l.unitPriceCents() != null) {
                    amount = l.unitPriceCents() * Math.abs(l.gapQty());
                } else {
                    amount = amountFor(l.skuId(), Math.abs(l.gapQty()));
                }
                row.setGapAmountCents(amount);
                if (l.gapQty() < 0) {
                    lossQty += -l.gapQty();
                    if (amount != null) lossAmount += amount;
                } else {
                    surplusQty += l.gapQty();
                    if (amount != null) surplusAmount += amount;
                    row.setGapDisposition(WarehouseMonthlyCloseLine.DISP_SURPLUS);
                }
            }
            lineMapper.insert(row);
            lineDtos.add(toLineDto(row));
        }
        sheet.setLossQty(lossQty);
        sheet.setSurplusQty(surplusQty);
        sheet.setLossAmountCents(lossAmount);
        sheet.setSurplusAmountCents(surplusAmount);
        sheet.setLineCount(lineDtos.size());
        sheetMapper.updateById(sheet);
        return new WarehouseCloseSheetDto(sheet.getCloseId(), sheet.getWarehouseId(), computed.warehouseName(),
                sheet.getYearMonth(), sheet.getStatus(), sheet.getOpeningSource(), lossQty, surplusQty,
                lossAmount, surplusAmount, lineDtos.size(), null, null, null, sheet.getCreatedAt(), lineDtos);
    }

    /** 差异金额 = 数量(支) × 每支成本（目录每件价 ÷ 件装数）；成本未配置 → null（行级留空，合计不计入）。 */
    private Long amountFor(String skuId, int qty) {
        Integer unitCost = skuCatalogMapper.findById(skuId)
                .map(SkuCatalog::unitCostPerPieceCents)
                .orElse(null);
        // 与 unitPriceCents 快照同口径：成本 ≤0 视为未配置。原只判 null 时，
        // 成本=0/负数会算出 0/负差异金额，合计被拉低、CLAIM 金额 ≤0 又进不了台账。
        if (unitCost == null || unitCost <= 0) {
            return null;
        }
        return (long) unitCost * qty;
    }

    private WarehouseCloseSheetDto toDto(WarehouseMonthlyCloseSheet sheet, boolean withLines) {
        List<WarehouseCloseSheetLineDto> lines = withLines
                ? lineMapper.selectList(Wrappers.<WarehouseMonthlyCloseLine>lambdaQuery()
                        .eq(WarehouseMonthlyCloseLine::getCloseId, sheet.getCloseId())
                        .orderByAsc(WarehouseMonthlyCloseLine::getSkuId))
                .stream().map(this::toLineDto).toList()
                : List.of();
        String warehouseName = warehouseMapper.findById(sheet.getWarehouseId())
                .map(Warehouse::getWarehouseName)
                .filter(n -> n != null && !n.isBlank())
                .orElse(sheet.getWarehouseId());
        return new WarehouseCloseSheetDto(sheet.getCloseId(), sheet.getWarehouseId(), warehouseName,
                sheet.getYearMonth(), sheet.getStatus(), sheet.getOpeningSource(),
                sheet.getLossQty(), sheet.getSurplusQty(),
                sheet.getLossAmountCents(), sheet.getSurplusAmountCents(), sheet.getLineCount(),
                sheet.getApprovedByName(), sheet.getApprovedAt(), sheet.getRemark(),
                sheet.getCreatedAt(), lines);
    }

    private WarehouseCloseSheetLineDto toLineDto(WarehouseMonthlyCloseLine r) {
        return new WarehouseCloseSheetLineDto(r.getLineId(), r.getSkuId(), r.getSkuName(),
                r.getOpeningQty(), r.getPurchaseInQty(), r.getTransferInQty(), r.getTransferOutQty(),
                r.getRestockQty(), r.getReturnQty(), r.getLossQty(), r.getExpectedQty(),
                r.getCountedQty(), r.getGapQty(), r.getGapAmountCents(),
                r.getGapDisposition(), r.getClaimWriteOffId(),
                r.getRockLossQty(), r.getExpiredLossQty(), r.getGuestWaterQty(), r.getFeeDeductQty(),
                r.getUnitPriceCents(), r.isEditedFlag(), r.getLineRemark());
    }

    private String requireWarehouseId(String warehouseId) {
        if (warehouseId == null || warehouseId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择仓库");
        }
        return warehouseId.trim();
    }

    static String closeLockKey(String warehouseId, String yearMonth) {
        return "aicabinet:warehouse-monthly-close:" + warehouseId + ":" + yearMonth;
    }

    private WarehouseMonthlyCloseSheet requireSheet(Long closeId) {
        WarehouseMonthlyCloseSheet sheet = sheetMapper.selectById(closeId);
        if (sheet == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "月结单不存在");
        }
        return sheet;
    }

    private WarehouseMonthlyCloseSheet requireSheetForUpdate(Long closeId) {
        return sheetMapper.findByIdForUpdate(closeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "月结单不存在"));
    }
}
