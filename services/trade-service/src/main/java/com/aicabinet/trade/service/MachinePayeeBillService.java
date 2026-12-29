package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.MachinePayeeBill;
import com.aicabinet.trade.domain.MachinePositionConfig;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MachinePayeeBillMapper;
import com.aicabinet.trade.mapper.MachinePositionConfigMapper;
import com.aicabinet.trade.support.CommissionParamBounds;
import com.aicabinet.trade.support.ScheduleZones;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

/**
 * 机器账单（付场地方，V356）：对齐老系统 MachinePositionBaseInfo 点位台账并补齐出账闭环。
 * 每月出上月账：电费（点位配置固定额）+ 销售分成（share_bps × 上月该柜已支付 GMV）。
 * 线下结算：生成 PENDING，线下付款后运营标记 SETTLED；费用项（电费额/分成比例/收款人）
 * 随时可改（machine_position_config），改动只影响后续账期。
 *
 * <p>CB-043（2026-10-15 拍板方案 A）：<b>点位收款人刻意维持单组，不扩多收款人子表</b>——
 * 老系统 5 组收款人存量实盘 1027 点位：93% ≤1 组、99.6% ≤2 组，合作2（1%）/租金收款人（1.6%）
 * 为死字段；线长佣金走独立链路（LineCommissionJob，退款冲正 CB-040）。若未来签多方分成合同，
 * machine_payee_bill 天然多行（device×month×fee_type），届时按需加 fee_type 变体或再评估，
 * 不要「好心」预扩表。
 */
@Service
public class MachinePayeeBillService {
    private static final Logger log = LoggerFactory.getLogger(MachinePayeeBillService.class);
    /** 电费类型只认这两个值（V356 列注释 + V429 表注释同源；按量档因无计量暂缓）。 */
    private static final Set<String> ELECTRIC_TYPES = Set.of("NONE", "FIXED");
    /** 月电费上限（分）= ¥10,000：数量级防线，口径同 {@link CommissionParamBounds#FIXED_CENTS_MAX}。 */
    private static final long ELECTRIC_AMOUNT_MAX_CENTS = 1_000_000L;
    private static final int PAYEE_NAME_MAX = 64;
    private static final int PAYEE_PHONE_MAX = 20;
    private static final int WELFARE_INFO_MAX = 200;

    private final MachinePositionConfigMapper configMapper;
    private final MachinePayeeBillMapper billMapper;
    private final CabinetOrderMapper orderMapper;
    private final AdminAuditService auditService;
    private final MerchantScopeService merchantScopeService;
    private final SettlementPayeeService settlementPayeeService;

    public MachinePayeeBillService(MachinePositionConfigMapper configMapper,
                                   MachinePayeeBillMapper billMapper,
                                   CabinetOrderMapper orderMapper,
                                   AdminAuditService auditService,
                                   MerchantScopeService merchantScopeService,
                                   SettlementPayeeService settlementPayeeService) {
        this.configMapper = configMapper;
        this.billMapper = billMapper;
        this.orderMapper = orderMapper;
        this.auditService = auditService;
        this.merchantScopeService = merchantScopeService;
        this.settlementPayeeService = settlementPayeeService;
    }

    /** 出某账期（上月）机器账单，返回生成笔数。唯一键幂等，重复执行只补缺失项。 */
    public int generateMonthly(YearMonth month) {
        return generateMonthlyForScope(month, null);
    }

    /** 运营手动出账：按操作者设备范围生成，并留 admin 审计（S9 P2）。 */
    public int generateMonthly(Long operatorId, YearMonth month) {
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        int created = generateMonthlyForScope(month, allowed);
        auditService.appendLog(operatorId, "MACHINE_PAYEE_BILL_GENERATE", "MACHINE_PAYEE_BILL",
                month.toString(), "created=" + created);
        return created;
    }

    private int generateMonthlyForScope(YearMonth month, Set<String> allowedDeviceIds) {
        if (allowedDeviceIds != null && allowedDeviceIds.isEmpty()) {
            return 0;
        }
        var query = Wrappers.<MachinePositionConfig>lambdaQuery()
                .eq(MachinePositionConfig::getEnabled, 1);
        if (allowedDeviceIds != null) {
            query.in(MachinePositionConfig::getDeviceId, allowedDeviceIds);
        }
        List<MachinePositionConfig> configs = configMapper.selectList(query);
        String billMonth = month.toString();
        int created = 0;
        int failed = 0;
        for (MachinePositionConfig cfg : configs) {
            if (allowedDeviceIds != null && !allowedDeviceIds.contains(cfg.getDeviceId())) {
                continue;
            }
            // 审计 §10#71：原实现整批无隔离——任一柜机配置异常（如 GMV 查询失败、撞唯一键的
            // 竞态窗口）就中断循环，前面已出账、后面全无账，运营台只看到「出账笔数比柜机少」。
            // 逐柜 try/catch：单柜失败记日志并继续，其余柜机照常出账（口径同日结批「单商户失败
            // 不阻断全量」）。全批失败与否由日志与返回笔数体现，不再整批消失。
            try {
                created += upsertElectricBill(cfg, billMonth);
                created += upsertShareBill(cfg, month, billMonth);
            } catch (RuntimeException e) {
                failed++;
                log.error("machine payee bill generate failed deviceId={} month={}: {}",
                        cfg.getDeviceId(), billMonth, e.toString());
            }
        }
        log.info("machine payee bills generated month={} count={} failed={}", billMonth, created, failed);
        return created;
    }

    private int upsertElectricBill(MachinePositionConfig cfg, String billMonth) {
        if (!"FIXED".equalsIgnoreCase(cfg.getElectricType()) || nvl(cfg.getElectricAmountCents()) <= 0) {
            return 0;
        }
        if (existsActive(cfg.getDeviceId(), billMonth, "ELECTRIC")) {
            return 0;
        }
        return upsert(cfg.getDeviceId(), billMonth, "ELECTRIC", cfg.getElectricAmountCents(), null, cfg);
    }

    private int upsertShareBill(MachinePositionConfig cfg, YearMonth month, String billMonth) {
        // CONCURRENCY: 并发出账由唯一索引 uk_machine_bill_month_type (device_id, bill_month, fee_type) 兜底防重。
        int bps = cfg.getShareBps() == null ? 0 : cfg.getShareBps();
        if (bps <= 0) {
            return 0;
        }
        if (existsActive(cfg.getDeviceId(), billMonth, "SHARE")) {
            return 0;
        }
        Instant from = month.atDay(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        Instant to = month.plusMonths(1).atDay(1).atStartOfDay(ScheduleZones.ZONE).toInstant();
        // 2026-12-03：对齐全仓单一真相源 CommissionBaseCalc.netGmv（含 PARTIAL_REFUNDED 且扣减 refundedCents），
        // 修复旧实现踢掉 PARTIAL_REFUNDED 整单、对 PAID 金额退款单未扣退款额的问题。
        long gmv = CommissionBaseCalc.netGmv(
                orderMapper.findByDeviceIdAndCreatedAtBetween(cfg.getDeviceId(), from, to));
        long share = gmv * bps / 10_000L;
        if (share <= 0) {
            return 0;
        }
        return upsert(cfg.getDeviceId(), billMonth, "SHARE", share, gmv, cfg);
    }

    /**
     * 写入一行账单：无行则 insert；有 **VOID** 行则按本次配置重算并复活为 PENDING；
     * 有 PENDING/SETTLED 行则跳过（幂等）。
     *
     * <p>审计 §10#71：唯一索引 (device_id, bill_month, fee_type) 决定了「作废后重出账」只能
     * 复用同一行——原实现只有 insert，作废行会永久挡住该柜该账期（等于没有重算入口）。
     * 复活时金额与 GMV 一律按当前配置重算，并把 remark 置空（旧作废原因不延续）。</p>
     */
    private int upsert(String deviceId, String billMonth, String feeType,
                       long amountCents, Long gmvCents, MachinePositionConfig cfg) {
        MachinePayeeBill existing = find(deviceId, billMonth, feeType);
        if (existing == null) {
            billMapper.insert(bill(deviceId, billMonth, feeType, amountCents, gmvCents, cfg));
            return 1;
        }
        if (!"VOID".equalsIgnoreCase(existing.getStatus())) {
            return 0;
        }
        existing.setAmountCents(amountCents);
        existing.setGmvCents(gmvCents);
        existing.setPayeeName(cfg.getPayeeName());
        existing.setPayeePhone(cfg.getPayeePhone());
        existing.setStatus("PENDING");
        // ⚠️ updateById 跳过 null：remark/settledAt 不能靠 setNull 清空，这里改写成因文案
        existing.setRemark("作废后按当前点位配置重算重新出账");
        // CAS 限定仍 VOID：并发复活后已被结清时，整行 updateById 会把 SETTLED 写回 PENDING
        if (billMapper.update(existing, Wrappers.<MachinePayeeBill>lambdaUpdate()
                .eq(MachinePayeeBill::getBillId, existing.getBillId())
                .eq(MachinePayeeBill::getStatus, "VOID")) == 0) {
            return 0;
        }
        log.info("machine payee bill revived from VOID deviceId={} month={} type={} amountCents={}",
                deviceId, billMonth, feeType, amountCents);
        return 1;
    }

    /** 存在未作废的同键行（PENDING/SETTLED）= 本账期已出过账，跳过。 */
    private boolean existsActive(String deviceId, String billMonth, String feeType) {
        MachinePayeeBill existing = find(deviceId, billMonth, feeType);
        return existing != null && !"VOID".equalsIgnoreCase(existing.getStatus());
    }

    private MachinePayeeBill find(String deviceId, String billMonth, String feeType) {
        return billMapper.selectOne(Wrappers.<MachinePayeeBill>lambdaQuery()
                .eq(MachinePayeeBill::getDeviceId, deviceId)
                .eq(MachinePayeeBill::getBillMonth, billMonth)
                .eq(MachinePayeeBill::getFeeType, feeType)
                .last("LIMIT 1"));
    }

    private MachinePayeeBill bill(String deviceId, String billMonth, String feeType,
                                  long amountCents, Long gmvCents, MachinePositionConfig cfg) {
        MachinePayeeBill b = new MachinePayeeBill();
        b.setDeviceId(deviceId);
        b.setBillMonth(billMonth);
        b.setFeeType(feeType);
        b.setAmountCents(amountCents);
        b.setGmvCents(gmvCents);
        b.setPayeeName(cfg.getPayeeName());
        b.setPayeePhone(cfg.getPayeePhone());
        b.setStatus("PENDING");
        return b;
    }

    // ==== 运营端查询/处置（2026-10-14 自 controller 下沉：架构门禁禁 Controller 直调 Mapper）====

    /** 账单列表（按账期/状态）。
     *
     * <p>R19-3（2026-11-12）：补数据范围。此前只有 {@code ops:device:list} 就能读到**全平台**
     * 场地方账单（含 GMV 与应付金额）；现按操作者的设备范围过滤，全域账号（admin 角色）不过滤。
     * {@link MerchantScopeService#allowedDeviceIds} 的 null = 全部设备、空集 = 无权限。
     */
    public java.util.List<MachinePayeeBill> listBills(Long operatorId, String billMonth, String status) {
        if (status != null && !status.isBlank()
                && !Set.of("PENDING", "SETTLED", "VOID").contains(status.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 不在机器账单状态词表内");
        }
        if (billMonth != null && !billMonth.isBlank()) {
            try {
                YearMonth.parse(billMonth.trim());
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billMonth 须为 YYYY-MM");
            }
        }
        return listBillsPage(operatorId, billMonth, status, 0, 100).items();
    }

    /** 服务端分页（wire page 0 起）：此前全量拉回前端切片，账单随月份无限增长。 */
    public com.aicabinet.common.dto.PageResult<MachinePayeeBill> listBillsPage(
            Long operatorId, String billMonth, String status, int page, int size) {
        return listBillsPage(operatorId, billMonth, status, null, page, size);
    }

    public com.aicabinet.common.dto.PageResult<MachinePayeeBill> listBillsPage(
            Long operatorId, String billMonth, String status, String keyword, int page, int size) {
        if (status != null && !status.isBlank()
                && !Set.of("PENDING", "SETTLED", "VOID").contains(status.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 不在机器账单状态词表内");
        }
        if (billMonth != null && !billMonth.isBlank()) {
            try {
                YearMonth.parse(billMonth.trim());
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billMonth 须为 YYYY-MM");
            }
        }
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        Set<String> allowed = merchantScopeService.allowedDeviceIds(operatorId);
        if (allowed != null && allowed.isEmpty()) {
            return new com.aicabinet.common.dto.PageResult<>(List.of(), safePage, safeSize, 0L);
        }
        var query = Wrappers.<MachinePayeeBill>lambdaQuery()
                .eq(billMonth != null && !billMonth.isBlank(), MachinePayeeBill::getBillMonth, billMonth)
                .eq(status != null && !status.isBlank(), MachinePayeeBill::getStatus, status)
                .orderByDesc(MachinePayeeBill::getBillId);
        if (allowed != null) {
            query.in(MachinePayeeBill::getDeviceId, allowed);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            query.and(w -> {
                w.like(MachinePayeeBill::getDeviceId, kw)
                        .or().like(MachinePayeeBill::getPayeeName, kw)
                        .or().like(MachinePayeeBill::getPayeePhone, kw)
                        .or().like(MachinePayeeBill::getVoucherNo, kw)
                        .or().like(MachinePayeeBill::getFeeType, kw);
                if (idKw != null) {
                    w.or().eq(MachinePayeeBill::getBillId, idKw);
                }
            });
        }
        var p = billMapper.selectPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(safePage + 1L, safeSize),
                query);
        // 列表面电话脱敏（配置编辑面另走 config()）；明文只在出账快照列里供线下联系核对时经配置查看
        p.getRecords().forEach(b ->
                b.setPayeePhone(com.aicabinet.common.util.PhoneMask.mask(b.getPayeePhone())));
        return new com.aicabinet.common.dto.PageResult<>(
                p.getRecords(), safePage, safeSize, p.getTotal());
    }

    /**
     * 标记结清（线下收款后）。MA-091：资金处置动作补操作者归因。
     *
     * <p>R16-MA-175：补 @Transactional + FOR UPDATE 行锁 + 状态幂等闸——原实现
     * 「selectById→setStatus→updateById」读后写无锁，①已 SETTLED 的账单重复点结清会
     * 重复落审计行；②updateById 与 appendLog 各自独立提交，半程失败出现「结清但无审计/
     * 有审计未结清」的不一致。</p>
     */
    @Transactional
    public void settle(Long operatorId, Long billId, com.aicabinet.common.dto.OfflineSettlementRequest request) {
        // CONCURRENCY: 账单行 FOR UPDATE 串行化状态、收款方快照与凭证登记，重放只读不重复写审计。
        MachinePayeeBill bill = billMapper.findByIdForUpdateRaw(billId);
        if (bill == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "账单不存在");
        }
        // R19-3：结清是资金处置动作，必须限定在操作者设备范围内
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if ("SETTLED".equals(bill.getStatus())) {
            if (bill.getPayeeId() != null && (!java.util.Objects.equals(bill.getPayeeId(), request.payeeId())
                    || !java.util.Objects.equals(bill.getPayeeAccountId(), request.payeeAccountId())
                    || !java.util.Objects.equals(bill.getVoucherNo(),
                            request.voucherNo() == null ? null : request.voucherNo().trim())
                    || !java.util.Objects.equals(bill.getPaidAt(), request.paidAt() == null ? null
                            : request.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS)))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "账单已按其他收款方或凭证登记付款");
            }
            return; // 幂等：已结清不重复落审计（R16-MA-175）
        }
        // 只有 PENDING 可结清：VOID/未知状态原实现会直接落 SETTLED（作废账单被付款登记复活）
        if (!"PENDING".equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "账单当前状态不可结清（" + bill.getStatus() + "）");
        }
        if (request.paidAt() == null || request.paidAt().isAfter(Instant.now().plusSeconds(300))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "paidAt 不能为空且不能晚于当前时间");
        }
        if (request.payeeId() == null || request.payeeAccountId() == null
                || request.voucherNo() == null || request.voucherNo().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收款方、收款账户与付款凭证号不能为空");
        }
        SettlementPayeeService.OfflinePayeeSnapshot payee = settlementPayeeService.resolveForOffline(
                request.payeeId(), request.payeeAccountId(), null, null, bill.getDeviceId());
        bill.setStatus("SETTLED");
        bill.setSettledAt(Instant.now());
        bill.setPayeeId(payee.payeeId());
        bill.setPayeeAccountId(payee.payeeAccountId());
        bill.setPayeeNameSnapshot(payee.payeeName());
        bill.setAccountNameSnapshot(payee.accountName());
        bill.setAccountNoMaskSnapshot(payee.accountNoMask());
        bill.setChannelSnapshot(payee.channel());
        bill.setSettledBy(operatorId);
        bill.setVoucherNo(request.voucherNo().trim());
        bill.setPaidAt(request.paidAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        bill.setPaymentRemark(request.remark() == null || request.remark().isBlank()
                ? null : request.remark().trim());
        billMapper.updateById(bill);
        auditService.appendLog(operatorId, "MACHINE_PAYEE_BILL_SETTLE", "MACHINE_PAYEE_BILL",
                String.valueOf(billId), "billMonth=" + bill.getBillMonth()
                        + " voucherNo=" + bill.getVoucherNo()
                        + " payeeId=" + payee.payeeId() + " mask=" + payee.accountNoMask());
    }

    /**
     * 作废账单（PENDING → VOID，已结清的不可作废）。
     *
     * <p>审计 §10#71：全仓原无作废/重算入口——出账规则配错（分成比例、电费额）时，错账只能
     * 靠改库。作废后走 {@code generateMonthly} 同账期重出（见 {@link #upsert}：复用同一行、
     * 按当前配置重算并复活为 PENDING），唯一索引不再把重算堵死。</p>
     */
    @Transactional
    public void voidBill(Long operatorId, Long billId, String reason) {
        MachinePayeeBill bill = billMapper.findByIdForUpdateRaw(billId);
        if (bill == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "账单不存在");
        }
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if ("SETTLED".equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已结清账单不可作废（需先线下收回款项）");
        }
        if ("VOID".equals(bill.getStatus())) {
            return; // 幂等
        }
        if (!"PENDING".equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "账单当前状态不可作废（" + bill.getStatus() + "）");
        }
        String trimmed = reason == null ? null : reason.trim();
        if (trimmed == null || trimmed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "作废必须填写原因");
        }
        bill.setStatus("VOID");
        bill.setRemark(trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed);
        billMapper.updateById(bill);
        auditService.appendLog(operatorId, "MACHINE_PAYEE_BILL_VOID", "MACHINE_PAYEE_BILL",
                String.valueOf(billId), "billMonth=" + bill.getBillMonth() + " feeType=" + bill.getFeeType()
                        + " amountCents=" + bill.getAmountCents() + " reason=" + trimmed);
    }

    /** 点位费用配置（按柜）。R19-3：读配置同样按设备范围鉴权（含收款人姓名/电话）。 */
    public MachinePositionConfig config(Long operatorId, String deviceId) {
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        return configMapper.selectById(deviceId);
    }

    /**
     * 保存点位费用配置（费用项随时可改，只影响后续账期）。
     *
     * <p>MA-090：这份配置按柜<b>长期生效</b>，出账时按 {@code gmv * shareBps / 10000} 直接生成
     * 应付账单——裸实体直落曾允许 shareBps&gt;10000（5 倍 GMV 分成）与 enabled 垃圾值
     * （{@code generateMonthly} 只筛 {@code enabled = 1}，写 2 就等于整柜从出账面消失）。
     * 同仓三处先例都有闸（SiteRentSplitService 400 / SiteRentBillService 钳位 / FundBillService 回落），
     * 本处统一到 {@link CommissionParamBounds}。
     *
     * <p>刻意<b>只校验非 null 字段</b>：MyBatis-Plus 的 {@code updateById} 跳过 null
     * （见 lessons #384），PUT 省略字段语义是「保持原值」，把 null 当 0 会静默清配置。
     */
    @Transactional
    public void saveConfig(Long operatorId, String deviceId, MachinePositionConfig cfg) {
        // R19-3：本接口决定下期出账金额（shareBps × GMV），此前只校验 ops:device:edit、
        // 不收 operatorId、无数据范围 ⇒ 绑定商户 A 的运营可把**他人柜机**的分成改成 0。
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        if (cfg == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        // R16-MA-175：行锁串行化「查无→insert / 有→update」的读后写竞态——双运营并发保存
        // 同一新柜时双 insert 撞 deviceId 主键（一边 500），并发更新则丢失更新。
        // 配置喂 generateMonthly 出账金额（shareBps），丢失更新会改后续账期账单。
        configMapper.findByIdForUpdateRaw(deviceId);
        cfg.setDeviceId(deviceId);
        if (cfg.getShareBps() != null) {
            cfg.setShareBps(CommissionParamBounds.requireBps("shareBps", cfg.getShareBps()));
        }
        if (cfg.getElectricAmountCents() != null) {
            long electric = cfg.getElectricAmountCents();
            if (electric < 0 || electric > ELECTRIC_AMOUNT_MAX_CENTS) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "electricAmountCents 须在 0.." + ELECTRIC_AMOUNT_MAX_CENTS + " 分/月");
            }
        }
        if (cfg.getElectricType() != null && cfg.getElectricType().isBlank()) {
            // 空串会整列覆盖成 ''，出账面从此静默不出电费（与省略字段=保持原值不同）
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "electricType 只能是 NONE/FIXED");
        }
        if (cfg.getElectricType() != null) {
            String type = cfg.getElectricType().trim().toUpperCase(java.util.Locale.ROOT);
            if (!ELECTRIC_TYPES.contains(type)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "electricType 只能是 NONE/FIXED");
            }
            cfg.setElectricType(type);
        }
        if (cfg.getEnabled() != null && cfg.getEnabled() != 0 && cfg.getEnabled() != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled 只能是 0/1");
        }
        if (cfg.getPayeeName() == null || cfg.getPayeeName().isBlank()) {
            // 列本身 NOT NULL（V356），缺它只会撞成笼统 409 —— 提前 400 指名道姓
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "payeeName 必填（场地方收款人）");
        }
        cfg.setPayeeName(requireMaxLength("payeeName", cfg.getPayeeName().trim(), PAYEE_NAME_MAX));
        cfg.setPayeePhone(requireMaxLength("payeePhone", cfg.getPayeePhone(), PAYEE_PHONE_MAX));
        cfg.setWelfareInfo(requireMaxLength("welfareInfo", cfg.getWelfareInfo(), WELFARE_INFO_MAX));
        cfg.setUpdatedAt(Instant.now());
        if (configMapper.selectById(deviceId) == null) {
            configMapper.insert(cfg);
        } else {
            configMapper.updateById(cfg);
        }
        // S9 P3：配置决定后续账期出账金额，保存成功留痕
        auditService.appendLog(operatorId, "MACHINE_PAYEE_CONFIG_SAVE", "MACHINE_POSITION_CONFIG",
                deviceId, "shareBps=" + cfg.getShareBps() + " electricCents=" + cfg.getElectricAmountCents()
                        + " enabled=" + cfg.getEnabled());
    }

    /** 超长值撞列宽只会得到全局兜底的泛化 409（22001），这里按目标列宽给出 400+字段名。 */
    private static String requireMaxLength(String field, String value, int max) {
        if (value != null && value.length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    field + " 超长（最多 " + max + " 字符）");
        }
        return value;
    }

    private long nvl(Long v) {
        return v == null ? 0L : v;
    }
}
