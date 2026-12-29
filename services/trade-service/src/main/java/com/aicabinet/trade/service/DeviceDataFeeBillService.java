package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.DeviceDataFeeBillDto;
import com.aicabinet.common.dto.GenerateMonthlyFeeBillsRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.DeviceDataFeeBill;
import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.MerchantFeeLedger;
import com.aicabinet.trade.mapper.DeviceDataFeeBillMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantFeeLedgerMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * 柜机流量费月结账单（人工/回退通道）：{@code device.dataFeeCents} 语义=<b>分/天</b>
 *（2026-10-16 F-3 拍板，对齐老系统逐台每日扣），出账金额=日额 × 当月天数。
 * 0 / NULL = 这台柜不收或没配卡，属于合法状态：不出账、不报错。
 * 常规路径是每日从商户钱包直扣（{@code MerchantDailyIncomeNotifyScheduler}），
 * 本账单只做人工留痕——标记已付不触发自动扣款，避免与日扣重复计费。
 */
@Service
public class DeviceDataFeeBillService {

    private static final Logger log = LoggerFactory.getLogger(DeviceDataFeeBillService.class);

    private final DeviceDataFeeBillMapper billMapper;
    private final DeviceInfoMapper deviceMapper;
    private final MerchantFeeLedgerMapper feeLedgerMapper;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final FeeBillMonthResolver monthResolver;
    private final MerchantScopeService merchantScopeService;
    /** 自注入代理：逐台独立事务（setter 注入，存量构造器不变）。 */
    private DeviceDataFeeBillService self;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSelf(@org.springframework.context.annotation.Lazy DeviceDataFeeBillService self) {
        this.self = self;
    }

    private DeviceDataFeeBillService txSelf() {
        return self != null ? self : this;
    }

    public DeviceDataFeeBillService(DeviceDataFeeBillMapper billMapper,
                                    DeviceInfoMapper deviceMapper,
                                    MerchantFeeLedgerMapper feeLedgerMapper,
                                    PermissionService permissionService,
                                    AdminAuditService auditService,
                                    DistributedLockService distributedLockService,
                                    FeeBillMonthResolver monthResolver,
                                    MerchantScopeService merchantScopeService) {
        this.billMapper = billMapper;
        this.deviceMapper = deviceMapper;
        this.feeLedgerMapper = feeLedgerMapper;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.monthResolver = monthResolver;
        this.merchantScopeService = merchantScopeService;
    }

    /**
     * 资费账单分页：设备范围**下推**（`null`=不限，空集=无可见柜机）。
     *
     * <p>R23X C43 同族：原实现只把 {@code deviceId} 塞进 WHERE，`operatorId` 收下后只用于鉴权，
     * 于是域受限账号不传 deviceId 就能翻到**全部商户**的流量费账单（含金额）。
     */
    @Transactional(readOnly = true)
    public PageResult<DeviceDataFeeBillDto> list(Long operatorId, String billMonth, String status,
                                                 String deviceId, int page, int size) {
        return list(operatorId, billMonth, status, deviceId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<DeviceDataFeeBillDto> list(Long operatorId, String billMonth, String status,
                                                 String deviceId, String keyword, int page, int size) {
        permissionService.requirePermission(operatorId, "ops:org:list");
        String month = billMonth == null || billMonth.isBlank() ? null
                : monthResolver.requireValid(billMonth.trim());
        String st = blankToNull(status);
        if (st != null && !java.util.Set.of("UNPAID", "PAID", "VOID").contains(st.toUpperCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status：" + st);
        }
        int p = monthResolver.clampPage(page);
        int s = monthResolver.clampPageSize(size);
        var result = billMapper.searchPage(month, st == null ? null : st.toUpperCase(),
                merchantScopeService.pushdownDeviceIds(operatorId, deviceId), keyword, p, s);
        return new PageResult<>(result.getRecords().stream().map(this::toDto).toList(), p, s, result.getTotal());
    }

    public DeviceDataFeeBillDto generateForDevice(Long operatorId, String deviceId,
                                                  GenerateMonthlyFeeBillsRequest request) {
        String month = monthResolver.resolve(request == null ? null : request.billMonth());
        // 锁在事务外层（同 SiteRentBillService §10#70）：旧版 @Transactional 包住取锁，
        // unlock 先于 commit，并发防重窗口敞开
        return runWithLock(deviceId, month,
                () -> txSelf().doGenerateOneTx(operatorId, deviceId, month));
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public DeviceDataFeeBillDto doGenerateOneTx(Long operatorId, String deviceId, String month) {
        return doGenerateOne(operatorId, deviceId, month);
    }

    public List<DeviceDataFeeBillDto> generateForAllCharged(Long operatorId, GenerateMonthlyFeeBillsRequest request) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        return generateAllInternal(operatorId, monthResolver.resolve(request == null ? null : request.billMonth()));
    }

    /** 定时任务入口：无操作员鉴权。 */
    public List<DeviceDataFeeBillDto> autoGenerate(String billMonthOrBlank) {
        return generateAllInternal(null, monthResolver.resolve(billMonthOrBlank));
    }

    private List<DeviceDataFeeBillDto> generateAllInternal(Long operatorId, String month) {
        List<DeviceDataFeeBillDto> created = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        int attempted = 0;
        // 受限运营只出自己范围内的柜机（旧版一键全平台出账）；定时任务 operatorId=null 不受限
        java.util.Set<String> allowed = operatorId == null ? null
                : merchantScopeService.allowedDeviceIds(operatorId);
        for (DeviceInfo device : deviceMapper.findAllOrderByDeviceIdAsc()) {
            if (allowed != null && !allowed.contains(device.getDeviceId())) {
                continue;
            }
            long perDay = device.getDataFeeCents() == null ? 0L : device.getDataFeeCents();
            if (perDay <= 0 && ledgerFeeForMonth(device.getDeviceId(), month) <= 0) {
                // 0/NULL=不收或没配卡：合法状态，直接跳过（不出 0 元账单、不报错）。
                // 审计 §10#68：台账有逐台行（月中改过费率、现已改为 0）仍要出账，不能静默漏掉真扣过的钱。
                continue;
            }
            if (billMapper.countNonVoidByDeviceAndMonth(device.getDeviceId(), month) > 0) {
                continue;
            }
            attempted++;
            try {
                // 逐台独立事务：旧版整批一个事务，一台失败全批回滚且运营只看到「没账单」
                created.add(runWithLock(device.getDeviceId(), month,
                        () -> txSelf().doGenerateOneTx(operatorId, device.getDeviceId(), month)));
            } catch (ResponseStatusException e) {
                if (e.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                    continue;
                }
                failures.add(device.getDeviceId() + ": " + e.getMessage());
                log.warn("data fee bill generation failed deviceId={} month={} reason={}",
                        device.getDeviceId(), month, e.getMessage());
            } catch (Exception e) {
                failures.add(device.getDeviceId() + ": " + e.getMessage());
                log.warn("data fee bill generation failed deviceId={} month={}",
                        device.getDeviceId(), month, e);
            }
        }
        if (!failures.isEmpty() && created.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "流量费批量出账全部失败（" + failures.size() + "/" + attempted + "）：" + failures);
        }
        log.info("data fee bills generated month={} count={} attempted={} failed={} operatorId={}",
                month, created.size(), attempted, failures.size(), operatorId);
        return created;
    }

    @Transactional
    public DeviceDataFeeBillDto markPaid(Long operatorId, Long billId) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        // R14-G2：读后写补行锁——无锁时并发 markPaid/voidBill 可产生「VOID 但 paidAt 残留」
        // （人工留痕通道无资金移动，但脏数据会污染月结口径）
        DeviceDataFeeBill bill = requireBillForUpdate(billId);
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已作废账单不可标记已付");
        }
        if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(bill.getStatus())) {
            return toDto(bill);
        }
        Instant now = Instant.now();
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_PAID);
        bill.setPaidAt(now);
        bill.setUpdatedAt(now);
        billMapper.updateById(bill);
        auditService.appendLog(operatorId, "DEVICE_DATA_FEE_PAID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth() + " amount=" + bill.getAmountCents());
        return toDto(bill);
    }

    @Transactional
    public DeviceDataFeeBillDto voidBill(Long operatorId, Long billId) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        // R14-G2：同 markPaid，行锁防状态竞态
        DeviceDataFeeBill bill = requireBillForUpdate(billId);
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已付账单不可作废");
        }
        if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(bill.getStatus())) {
            return toDto(bill);
        }
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_VOID);
        bill.setUpdatedAt(Instant.now());
        billMapper.updateById(bill);
        auditService.appendLog(operatorId, "DEVICE_DATA_FEE_VOID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth());
        return toDto(bill);
    }

    private DeviceDataFeeBillDto doGenerateOne(Long operatorId, String deviceId, String month) {
        if (operatorId != null) {
            permissionService.requirePermission(operatorId, "ops:org:edit");
        }
        if (operatorId != null) {
            merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        }
        DeviceInfo device = deviceMapper.findById(deviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不存在"));
        if (billMapper.countNonVoidByDeviceAndMonth(deviceId, month) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该柜机 " + month + " 流量费已出账");
        }
        long perDay = device.getDataFeeCents() == null ? 0L : device.getDataFeeCents();
        // 审计 §10#68：原实现只按「当前日额 × 当月天数」快照，而日结台账（merchant_fee_ledger
        // 的 DATA 行）按**当日配置**逐日扣——月中改过费率时，同一个月的「月结账单」「台账合计」
        // 「商户月账单」三张表三个数。改为：台账有逐台行就以台账合计为账（那是真扣过的钱），
        // 没有逐台行（开关未开/历史月/未改造日）才回落日额快照，并在备注里写明来源。
        long ledgerFee = ledgerFeeForMonth(deviceId, month);
        if (perDay <= 0 && ledgerFee <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该柜机未配置流量费或为 0（不收），无法出账");
        }
        long fee = ledgerFee > 0 ? ledgerFee : perDay * YearMonth.parse(month).lengthOfMonth();
        if (fee > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "流量费金额过大");
        }
        Instant now = Instant.now();
        DeviceDataFeeBill bill = new DeviceDataFeeBill();
        bill.setDeviceId(device.getDeviceId());
        bill.setDeviceName(device.getDeviceName());
        bill.setMerchantId(device.getMerchantId());
        bill.setBillMonth(month);
        bill.setAmountCents((int) fee);
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_UNPAID);
        bill.setRemark(ledgerFee > 0
                ? "由流量费日结台账(" + month + "合计)取数生成；标记已付不触发自动扣款"
                : "由柜机流量费(分/天)×" + YearMonth.parse(month).lengthOfMonth()
                        + "天快照生成；标记已付不触发自动扣款");
        bill.setCreatedAt(now);
        bill.setUpdatedAt(now);
        billMapper.insert(bill);
        if (operatorId != null) {
            auditService.appendLog(operatorId, "DEVICE_DATA_FEE_GEN", "DEVICE", deviceId,
                    "month=" + month + " amount=" + fee);
        }
        log.info("data fee bill generated deviceId={} month={} amountCents={} operatorId={}",
                deviceId, month, fee, operatorId);
        return toDto(bill);
    }

    /**
     * 该柜机该账期的流量费日结台账合计（分），无逐台行返回 0。
     *
     * <p>审计 §10#68：不筛 status——日结写入的行恒为 SETTLED（行即收据，没扣到钱不留行），
     * PENDING 只用于人工补录的历史行，钱同样已发生；口径与
     * {@code MerchantFeeLedgerMapper#sumAmountByMerchantsAndTypeAndMonth} 一致。</p>
     */
    long ledgerFeeForMonth(String deviceId, String month) {
        YearMonth ym = YearMonth.parse(month);
        List<MerchantFeeLedger> rows = feeLedgerMapper.selectList(Wrappers.<MerchantFeeLedger>lambdaQuery()
                .eq(MerchantFeeLedger::getDeviceId, deviceId)
                .eq(MerchantFeeLedger::getFeeType, MerchantFeeLedger.FEE_TYPE_DATA)
                .ge(MerchantFeeLedger::getFeeDate, ym.atDay(1))
                .le(MerchantFeeLedger::getFeeDate, ym.atEndOfMonth()));
        long sum = 0L;
        for (MerchantFeeLedger row : rows) {
            sum += row.getAmountCents() == null ? 0L : row.getAmountCents();
        }
        return sum;
    }

    private DeviceDataFeeBill requireBill(Long billId) {
        DeviceDataFeeBill bill = billMapper.selectById(billId);
        if (bill == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "流量费账单不存在");
        }
        return bill;
    }

    /** R14-G2：行锁版 requireBill（FOR UPDATE），供 markPaid/voidBill 读后写使用。 */
    private DeviceDataFeeBill requireBillForUpdate(Long billId) {
        DeviceDataFeeBill bill = billMapper.findByIdForUpdate(billId).orElse(null);
        if (bill == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "流量费账单不存在");
        }
        return bill;
    }

    private DeviceDataFeeBillDto toDto(DeviceDataFeeBill b) {
        return new DeviceDataFeeBillDto(
                b.getBillId(), b.getDeviceId(), b.getDeviceName(), b.getMerchantId(),
                b.getBillMonth(), b.getAmountCents(), b.getStatus(),
                b.getPaidAt(), b.getRemark(), b.getCreatedAt(), b.getUpdatedAt());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    static String billLockKey(String deviceId, String billMonth) {
        return "device-data-fee-bill:" + deviceId + ":" + billMonth;
    }

    private <T> T runWithLock(String deviceId, String billMonth, java.util.function.Supplier<T> action) {
        String key = billLockKey(deviceId, billMonth);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "流量费账单生成中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }
}
