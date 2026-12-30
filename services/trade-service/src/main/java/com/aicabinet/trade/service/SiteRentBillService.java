package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.GenerateMonthlyFeeBillsRequest;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.SiteRentBillDto;
import com.aicabinet.trade.domain.SiteContract;
import com.aicabinet.trade.domain.SiteRentBill;
import com.aicabinet.trade.domain.SiteRentSplitRule;
import com.aicabinet.trade.mapper.SiteContractMapper;
import com.aicabinet.trade.mapper.SiteRentBillMapper;
import com.aicabinet.trade.mapper.SiteRentSplitRuleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * 场地租金应付账单：按合同月费与分账规则出账；人工标记已付，不触发自动打款。
 */
@Service
public class SiteRentBillService {

    private static final Logger log = LoggerFactory.getLogger(SiteRentBillService.class);

    private final SiteRentBillMapper billMapper;
    private final SiteContractMapper contractMapper;
    private final SiteRentSplitRuleMapper ruleMapper;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final DistributedLockService distributedLockService;
    private final FeeBillMonthResolver monthResolver;
    private final SettlementPayeeService settlementPayeeService;
    /** P1-27：租金账单带设备维度，读写两侧都必须过操作者设备范围。 */
    private final MerchantScopeService merchantScopeService;
    /** 自注入：保证出账事务体（doGenerateForContractTx / doGenerateOneContractInNewTx）经 Spring 代理生效（P1-26 / §10#70）。 */
    private final SiteRentBillService self;

    public SiteRentBillService(SiteRentBillMapper billMapper,
                               SiteContractMapper contractMapper,
                               SiteRentSplitRuleMapper ruleMapper,
                               PermissionService permissionService,
                               AdminAuditService auditService,
                               DistributedLockService distributedLockService,
                               FeeBillMonthResolver monthResolver,
                               SettlementPayeeService settlementPayeeService,
                               MerchantScopeService merchantScopeService,
                               @Lazy SiteRentBillService self) {
        this.billMapper = billMapper;
        this.contractMapper = contractMapper;
        this.ruleMapper = ruleMapper;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.monthResolver = monthResolver;
        this.settlementPayeeService = settlementPayeeService;
        this.merchantScopeService = merchantScopeService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public PageResult<SiteRentBillDto> list(Long operatorId, String billMonth, String status,
                                            Long contractId, int page, int size) {
        return list(operatorId, billMonth, status, contractId, null, page, size);
    }

    @Transactional(readOnly = true)
    public PageResult<SiteRentBillDto> list(Long operatorId, String billMonth, String status,
                                            Long contractId, String keyword, int page, int size) {
        return list(operatorId, billMonth, status, contractId, keyword, false, page, size);
    }

    /** overdue=逾期口径：UNPAID 且账期早于当前月（Asia/Shanghai；无到期日字段，工作台计数同口径）。 */
    @Transactional(readOnly = true)
    public PageResult<SiteRentBillDto> list(Long operatorId, String billMonth, String status,
                                            Long contractId, String keyword, boolean overdue,
                                            int page, int size) {
        permissionService.requirePermission(operatorId, "ops:org:list");
        // 非法账期/状态旧版静默返回空表（假「没账单」）；显式 400
        String month = billMonth == null || billMonth.isBlank() ? null
                : monthResolver.requireValid(billMonth.trim());
        String st = blankToNull(status);
        if (st != null && !java.util.Set.of("UNPAID", "PAID", "VOID").contains(st.toUpperCase())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "非法 status：" + st);
        }
        int p = monthResolver.clampPage(page);
        int s = monthResolver.clampPageSize(size);
        // P1-27：范围下推到 SQL（null=全局不限 / 空集=一台都看不见 / 非空=限定设备）。
        // 原实现不带范围 ⇒ 任何持 ops:org:list 的受限运营都能读到全部合同租金账单（含金额、收款账户掩码）。
        var deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        String overdueBeforeMonth = overdue
                ? YearMonth.now(java.time.ZoneId.of("Asia/Shanghai")).toString() : null;
        var result = billMapper.searchPage(month, st == null ? null : st.toUpperCase(), contractId,
                deviceIds, keyword, overdueBeforeMonth, p, s); 
        return new PageResult<>(result.getRecords().stream().map(this::toDto).toList(), p, s, result.getTotal());
    }

    @Transactional(readOnly = true)
    public List<SiteRentBillDto> listByContract(Long operatorId, Long contractId, String billMonth) {
        permissionService.requirePermission(operatorId, "ops:org:list");
        SiteContract contract = requireContract(contractId);
        // P1-27：按合同维度读也必须过设备范围（合同带 deviceId）。
        merchantScopeService.requireDeviceAccess(operatorId, contract.getDeviceId());
        if (billMonth == null || billMonth.isBlank()) {
            return billMapper.searchPage(null, null, contractId, null, 1, monthResolver.clampPageSize(null))
                    .getRecords().stream().map(this::toDto).toList();
        }
        String month = monthResolver.requireValid(billMonth);
        return billMapper.findByContractAndMonth(contractId, month).stream().map(this::toDto).toList();
    }

    /**
     * §10#70（2026-12-06）：手动出账，**Redis 锁在最外层、事务在内**。
     *
     * <p>原实现本方法整体 {@code @Transactional}，{@code runWithBillLock} 在事务**内**取锁，
     * {@code finally} 解锁发生在事务提交**前**——并发出账的第二个事务在锁释放后、
     * 第一个事务提交前执行 {@code countNonVoidByContractAndMonth}，读不到未提交的插入
     * ⇒ 防重只剩应用层一行查询，双写重复账单（{@code site_rent_bill} 唯一键已被 V277
     * 降级为普通索引，DB 层无兜底）。修法对齐 DisputeService 的 {@code runWithOrderLockOnly}
     * 范式：锁最外层，事务体经 {@code self} 代理（{@link #doGenerateForContractTx}）在锁内。
     */
    public List<SiteRentBillDto> generateForContract(Long operatorId, Long contractId,
                                                     GenerateMonthlyFeeBillsRequest request) {
        String month = monthResolver.resolve(request == null ? null : request.billMonth());
        // strict=true：手动出账时账期落在合同租期之外要明确报错（不是静默 0 张）
        return runWithBillLock(contractId, month,
                () -> self.doGenerateForContractTx(operatorId, contractId, month, true));
    }

    /** §10#70：出账事务体。必须经 {@code self.} 调用才走代理——同类直调 {@code @Transactional} 失效。 */
    @Transactional
    public List<SiteRentBillDto> doGenerateForContractTx(Long operatorId, Long contractId,
                                                         String month, boolean strict) {
        return doGenerateForContract(operatorId, contractId, month, strict);
    }

    /**
     * P1-26（2026-12-04）：批量出账**刻意不加 {@code @Transactional}**。
     *
     * <p>原实现整个 for 循环跑在一个事务里 ⇒ 任一合同抛异常（{@code allocate} 的
     * {@code Σfixed > base} 400、或 {@code runWithBillLock} 的 409 锁竞争）就**整批回滚**：
     * 一处分账规则配错，全平台当月账单归零；而运营在「租金账单」页看到的是「本月没有账单」，
     * 不是「出账失败」—— 只有 scheduled_task 一行 FAILED，没有任何合同级的失败线索。
     *
     * <p>修法：逐合同拆成独立事务（{@link #generateOneContract} 的 {@code REQUIRES_NEW}），
     * 单条失败只跳过该合同并记失败清单，成功的照常落库。
     *
     * <p><b>返回语义不变</b>（仍只返回成功生成的账单），失败清单走日志 + 全批失败时抛异常，
     * 不改 DTO ⇒ 不触发 {@code gen:api-types} 与前端改动。
     */
    public List<SiteRentBillDto> generateForAllActive(Long operatorId, GenerateMonthlyFeeBillsRequest request) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        String month = monthResolver.resolve(request == null ? null : request.billMonth());
        List<SiteRentBillDto> created = generateAllInternal(operatorId, month);
        // 写端点归因（S9）：批量出账在聚合层补一条留痕——每合同的 GEN 散条在事务体里，
        // 端点→方法→self 链深度超出端点级归因解析的 4 跳，聚合层这条既修归因可达性，
        // 又让批量操作的审计有一条带总量口径的记录（与逐合同留痕互补，不算重复）。
        auditService.appendLog(operatorId, "SITE_RENT_BILL_GEN_ALL", "CONTRACT", "*",
                "month=" + month + " bills=" + created.size() + " operator=" + operatorId);
        return created;
    }

    /** 定时任务入口：无操作员鉴权。同样不加事务（见 {@link #generateForAllActive}）。 */
    public List<SiteRentBillDto> autoGenerate(String billMonthOrBlank) {
        return generateAllInternal(null, monthResolver.resolve(billMonthOrBlank));
    }

    /**
     * P1-26：单合同出账——**锁在最外层、独立事务在内**（§10#70，2026-12-06）。
     *
     * <p>原实现 {@code REQUIRES_NEW} 事务先开、{@code runWithBillLock} 在事务内取锁/解锁：
     * unlock 先于 commit，防重窗口与 {@link #generateForContract} 相同。批量路径
     * {@link #generateAllInternal} 经 {@code self.} 调用本方法，每合同仍是独立事务
     * （{@code REQUIRES_NEW} 经 {@link #doGenerateOneContractInNewTx} 代理生效）。
     *
     * <p>必须经 {@code self.} 调用才走代理 —— 同类内直接调会让 {@code @Transactional} 失效，
     * 独立事务就退化成「整批一个事务」，等于没修。
     *
     * <p>{@code strict=false}：批量出账时账期落在租期之外不报错（跳过即可），
     * 与手动单条出账（{@link #generateForContract} 的 {@code strict=true}）刻意不同。
     */
    public List<SiteRentBillDto> generateOneContract(Long operatorId, Long contractId, String month) {
        return runWithBillLock(contractId, month,
                () -> self.doGenerateOneContractInNewTx(operatorId, contractId, month));
    }

    /** §10#70：单合同出账事务体（REQUIRES_NEW 保持 P1-26「每合同独立事务」语义）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<SiteRentBillDto> doGenerateOneContractInNewTx(Long operatorId, Long contractId, String month) {
        return doGenerateForContract(operatorId, contractId, month, false);
    }

    /**
     * P1-26：逐合同出账，失败只跳过该合同。
     *
     * <p><b>409 锁竞争不算失败</b>：那意味着另一实例正在处理同一合同，它会出账，
     * 本实例跳过即可（记 info 不记 error，否则告警会被正常的并发派发刷满）。
     *
     * <p><b>只有全批失败才抛异常</b>（让调度台记 FAILED）：部分成功时抛异常会让调度台
     * 显示失败、但库里其实有一半账单已出，反而更误导。
     */
    private List<SiteRentBillDto> generateAllInternal(Long operatorId, String month) {
        List<SiteRentBillDto> created = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        int attempted = 0;
        // 受限运营批量出账只出自己范围内的合同（旧版无范围，一键给全平台出账；
        // 定时任务 operatorId=null 不受限）
        java.util.Set<String> allowed = operatorId == null ? null
                : merchantScopeService.allowedDeviceIds(operatorId);
        for (SiteContract c : contractMapper.findAllOrderByUpdatedDesc()) {
            if (allowed != null && !allowed.contains(c.getDeviceId())) {
                continue;
            }
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(c.getStatus())
                    && !"EXPIRING".equalsIgnoreCase(c.getStatus())) {
                continue;
            }
            if (billMapper.countNonVoidByContractAndMonth(c.getContractId(), month) > 0
                    && billMapper.countVoidByContractAndMonth(c.getContractId(), month) == 0) {
                continue;
            }
            attempted++;
            try {
                created.addAll(self.generateOneContract(operatorId, c.getContractId(), month));
            } catch (ResponseStatusException e) {
                if (e.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                    log.info("site rent bill lock busy, another instance handling contractId={} month={}",
                            c.getContractId(), month);
                    continue;
                }
                failures.add("contractId=" + c.getContractId() + ": " + e.getMessage());
                log.warn("site rent bill generation failed contractId={} month={} reason={}",
                        c.getContractId(), month, e.getMessage());
            } catch (Exception e) {
                failures.add("contractId=" + c.getContractId() + ": " + e.getMessage());
                log.warn("site rent bill generation failed contractId={} month={}",
                        c.getContractId(), month, e);
            }
        }
        if (!failures.isEmpty()) {
            log.error("site rent bill generation partial failure month={} failed={}/{} details={}",
                    month, failures.size(), attempted, failures);
            if (created.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "场地租金批量出账全部失败（" + failures.size() + "/" + attempted + "）：" + failures);
            }
        }
        log.info("site rent bills generated for month={} count={} attempted={} failed={} operatorId={}",
                month, created.size(), attempted, failures.size(), operatorId);
        return created;
    }

    @Transactional
    public SiteRentBillDto markPaid(Long operatorId, Long billId, Long payeeId, Long payeeAccountId,
                                    String voucherNo, Instant paidAt, String remark) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        SiteRentBill bill = requireBill(billId);
        // CONCURRENCY: requireBill 用 selectByIdForUpdate（H30(a) 行锁）与 voidBill/重出账互斥；
        // 已付分支再按 收款方+账户+凭证号+时间 做幂等判定，重复提交不会重复登记付款事实。
        // P1-27：标记已付是**对外付款事实登记**，必须限定在操作者设备范围内。
        // 原实现只有权限校验 ⇒ 任何持 ops:org:edit 的受限运营可把其他片区的账单登记为
        // 「已付 + 凭证号」，付款事实可被伪造且无范围告警（OpsDeviceScopeInterceptor 只拦
        // 路径里的 {deviceId}，/site-rent-bills/{billId}/pay 不被覆盖）。
        // 范式对齐 MachinePayeeBillService 的 R19-3 处置。
        merchantScopeService.requireDeviceAccess(operatorId, bill.getDeviceId());
        if (CabinetConstants.FEE_BILL_STATUS_VOID.equals(bill.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "已作废账单不可标记已付");
        }
        if (CabinetConstants.FEE_BILL_STATUS_PAID.equals(bill.getStatus())) {
            // 历史已付行 payeeId 可能为空：只要凭证号对不上就冲突，不能无条件幂等放行
            if (bill.getPaidVoucherNo() != null && !bill.getPaidVoucherNo().isBlank()
                    && !java.util.Objects.equals(bill.getPaidVoucherNo(),
                            voucherNo == null ? null : voucherNo.trim())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "账单已按其他凭证登记付款");
            }
            if (bill.getPayeeId() != null && (!java.util.Objects.equals(bill.getPayeeId(), payeeId)
                    || !java.util.Objects.equals(bill.getPayeeAccountId(), payeeAccountId)
                    || !java.util.Objects.equals(bill.getPaidVoucherNo(), voucherNo == null ? null : voucherNo.trim())
                    || !java.util.Objects.equals(bill.getPaidAt(), paidAt == null ? null
                            : paidAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS)))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "账单已按其他收款方或凭证登记付款");
            }
            return toDto(bill);
        }
        if (paidAt == null || paidAt.isAfter(Instant.now().plusSeconds(300))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "paidAt 不能为空且不能晚于当前时间");
        }
        if (payeeId == null || payeeAccountId == null || voucherNo == null || voucherNo.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收款方、收款账户与付款凭证号不能为空");
        }
        SettlementPayeeService.OfflinePayeeSnapshot payee = settlementPayeeService.resolveForOffline(
                payeeId, payeeAccountId, null, bill.getContractId(), null);
        Instant now = Instant.now();
        bill.setStatus(CabinetConstants.FEE_BILL_STATUS_PAID);
        bill.setPaidAt(paidAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        bill.setPaidBy(operatorId);
        bill.setPaidVoucherNo(blankToNull(voucherNo));
        bill.setPaidRemark(blankToNull(remark));
        bill.setPayeeId(payee.payeeId());
        bill.setPayeeAccountId(payee.payeeAccountId());
        bill.setPayeeNameSnapshot(payee.payeeName());
        bill.setAccountNameSnapshot(payee.accountName());
        bill.setAccountNoMaskSnapshot(payee.accountNoMask());
        bill.setChannelSnapshot(payee.channel());
        bill.setUpdatedAt(now);
        billMapper.updateById(bill);
        auditService.appendLog(operatorId, "SITE_RENT_BILL_PAID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth() + " amount=" + bill.getAmountCents()
                        + " voucherNo=" + bill.getPaidVoucherNo()
                        + " payeeId=" + payee.payeeId() + " mask=" + payee.accountNoMask());
        return toDto(bill);
    }

    @Transactional
    public SiteRentBillDto voidBill(Long operatorId, Long billId) {
        permissionService.requirePermission(operatorId, "ops:org:edit");
        SiteRentBill bill = requireBill(billId);
        // P1-27：作废同样是资金处置动作，必须过设备范围（与 markPaid 同判据）。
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
        auditService.appendLog(operatorId, "SITE_RENT_BILL_VOID", "BILL", String.valueOf(billId),
                "month=" + bill.getBillMonth());
        return toDto(bill);
    }

    /**
     * @param strict true=手动出账（账期不在租期内抛 400）；false=批量/定时出账（跳过，
     *               否则一张租期外的合同会让整批中断）
     */
    private List<SiteRentBillDto> doGenerateForContract(Long operatorId, Long contractId, String month,
                                                        boolean strict) {
        if (operatorId != null) {
            permissionService.requirePermission(operatorId, "ops:org:edit");
        }
        SiteContract contract = contractMapper.findByIdForUpdate(contractId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "场地合同不存在"));
        if (operatorId != null) {
            merchantScopeService.requireDeviceAccess(operatorId, contract.getDeviceId());
        }
        // 合同状态闸与批量路径同口径：此前手工单条出账不查状态，已终止/过期合同
        // 只要账期落在租期内仍可出账。批量 strict=false 静默跳过，手工明确报错。
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(contract.getStatus())
                && !"EXPIRING".equalsIgnoreCase(contract.getStatus())) {
            String reason = "场地合同状态为 " + contract.getStatus() + "，不能出账（仅 ACTIVE/EXPIRING）";
            if (strict) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
            }
            log.info("site rent bill skipped contractId={} month={} reason={}", contractId, month, reason);
            return List.of();
        }
        // §10#70（DB 兜底方案，**刻意不落地**——V277 已把 site_rent_bill 的唯一键降级为普通索引，
        // 而已应用迁移禁重写（铁律 50 / Flyway checksum）。防重现在由「Redis 锁在事务外层 +
        // 事务内行锁重查」承担，DB 层唯一约束留待后续新迁移补齐）：
        //   CREATE UNIQUE INDEX CONCURRENTLY uk_site_rent_bill_active
        //     ON site_rent_bill (contract_id, bill_month, party_type, COALESCE(party_id, ''))
        //     WHERE status <> 'VOID';
        // 落地前置：① 生产先跑重复扫描（同合同同账期同方 >1 张非 VOID 账单须先清理）；
        // ② party_id 可空，COALESCE 归并 NULL 的语义需业务确认（同合同同账期同方仅一张有效账单）；
        // ③ CONCURRENTLY 不能在 Flyway 事务内跑，迁移需按仓内 no-transaction 迁移先例处理。

        int baseFee = Math.max(0, contract.getMonthlyFeeCents());
        YearMonth ym = YearMonth.parse(month);
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();

        // MA-273：账期与合同租期无交集 ⇒ 不出账。场地租金是对外付款，原实现只看合同 status，
        // 于是「还没起租」和「已经到期」的合同（status 仍是 ACTIVE/EXPIRING）照样按月出账。
        if (!isContractEffectiveInMonth(contract, monthStart, monthEnd)) {
            String reason = describeContractTermMiss(contract, monthStart, monthEnd);
            if (strict) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
            }
            log.info("site rent bill skipped contractId={} month={} reason={}", contractId, month, reason);
            return List.of();
        }

        List<SiteRentSplitRule> allRules = ruleMapper.findByContractId(contractId);
        List<SiteRentSplitRule> rules = allRules.stream()
                .filter(SiteRentBillService::isActiveRule)
                .filter(r -> isEffectiveInMonth(r, monthStart, monthEnd))
                .toList();
        if (!allRules.isEmpty() && rules.isEmpty()) {
            // 配过分账但本账期无一条生效：旧版 allocate 静默回落「房东 100%」，
            // 等于把平台/商户份额全改给房东。显式报错让运营改生效期。
            // 批量路径同样抛：由 generateAllInternal 记入失败清单，而不是静默跳过
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该合同分账规则在本账期（" + month + "）无一生效，请检查规则生效期/状态");
        }
        // 4-1：出账按整月分摊、不按天折算。旧版只判规则与账期有交集就整月计入：
        // 月中切换两期各 100% 时交集子集合计 200% 必失败且报错误导；旧规则
        // 60%（至月中）+新规则 40%（自月中）又能凑满 100% 静默整月错分。
        // 按天折算口径（固定额是否折算、快照份额如何记）未定案前 fail-closed：
        // 参与本账期的规则须整月覆盖，月中起止明确报错，不产生错账。
        requireRulesCoverWholeMonth(rules, month, monthStart, monthEnd);
        // 同方重叠规则：同一 partyType+partyId 两条整月生效规则会生成两张同方账单，
        // 且按方防重 Map 互相覆盖、二次出账判不出重复。份额合计凑满 100% 也照样重复出账。
        java.util.Set<String> seenParties = new java.util.HashSet<>();
        for (SiteRentSplitRule r : rules) {
            if (!seenParties.add(partyKey(r.getPartyType(), blankToNull(r.getPartyId())))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该合同本账期存在同方重复分账规则（" + r.getPartyType()
                                + "），请合并为一条后再出账");
            }
        }
        if (!rules.isEmpty()) {
            int effectiveBps = rules.stream().mapToInt(r -> Math.max(0, r.getShareBps())).sum();
            if (effectiveBps != CabinetConstants.SHARE_BPS_FULL) {
                // 生效子集份额 ≠100% 时 allocate 会把差额全塞给首条（或从首条扣成负数）
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该合同本账期生效分账份额合计 " + effectiveBps
                                + "bps，须为 10000bps（100%），请检查规则生效期");
            }
        }

        List<AllocationLine> lines = allocate(baseFee, rules);
        // 作废后重出：此前任一非作废账单存在即整合同 409，单方作废后永远补不出该方账单。
        // 现按方补出缺失行；存量非作废行必须与当前分摊逐方一致（规则/月费已变则须全作废重出，
        // 不能新旧口径混在一期）。全部已出齐仍 409 防重复。
        List<SiteRentBill> existing = billMapper.findByContractAndMonth(contractId, month);
        if (existing == null) existing = List.of();
        java.util.Map<String, SiteRentBill> nonVoidByParty = new java.util.HashMap<>();
        for (SiteRentBill b : existing) {
            if (!CabinetConstants.FEE_BILL_STATUS_VOID.equals(b.getStatus())) {
                nonVoidByParty.put(partyKey(b.getPartyType(), b.getPartyId()), b);
            }
        }
        if (!nonVoidByParty.isEmpty()) {
            java.util.Map<String, AllocationLine> allocByParty = new java.util.HashMap<>();
            for (AllocationLine l : lines) {
                allocByParty.put(partyKey(l.partyType(), l.partyId()), l);
            }
            for (var e : nonVoidByParty.entrySet()) {
                AllocationLine l = allocByParty.get(e.getKey());
                SiteRentBill b = e.getValue();
                if (l == null || b.getAmountCents() != l.amountCents()
                        || b.getShareBps() != l.shareBps() || b.getFixedCents() != l.fixedCents()
                        || b.getBaseFeeCents() != baseFee) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "该合同 " + month + " 已有账单与当前分账规则/月费不一致，"
                                    + "请先作废本期全部未付账单再重新出账");
                }
            }
            lines = lines.stream()
                    .filter(l -> !nonVoidByParty.containsKey(partyKey(l.partyType(), l.partyId())))
                    .toList();
            if (lines.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该合同 " + month + " 账期已出账");
            }
        }
        Instant now = Instant.now();
        List<SiteRentBillDto> out = new ArrayList<>();
        for (AllocationLine line : lines) {
            SiteRentBill bill = new SiteRentBill();
            bill.setContractId(contractId);
            bill.setDeviceId(contract.getDeviceId());
            bill.setSiteName(contract.getSiteName());
            bill.setBillMonth(month);
            bill.setPartyType(line.partyType());
            bill.setPartyId(line.partyId());
            bill.setShareBps(line.shareBps());
            bill.setFixedCents(line.fixedCents());
            bill.setBaseFeeCents(baseFee);
            bill.setAmountCents(line.amountCents());
            bill.setStatus(CabinetConstants.FEE_BILL_STATUS_UNPAID);
            bill.setRemark("由月费×分账规则生成；标记已付不触发自动打款");
            bill.setCreatedAt(now);
            bill.setUpdatedAt(now);
            billMapper.insert(bill);
            out.add(toDto(bill));
        }
        if (operatorId != null) {
            auditService.appendLog(operatorId, "SITE_RENT_BILL_GEN", "CONTRACT", String.valueOf(contractId),
                    "month=" + month + " bills=" + out.size() + " base=" + baseFee);
        }
        log.info("site rent bill generated contractId={} month={} bills={} baseFeeCents={} operatorId={}",
                contractId, month, out.size(), baseFee, operatorId);
        return out;
    }

    /**
     * 场地月费按分账规则拆到各方（房东/平台/商户/加盟商/其他）。
     *
     * <p><b>分摊口径（2026-10-06 定案）</b>：先从 base 扣除各方 {@code fixedCents} 之和，
     * 剩余 {@code (base − Σfixed)} 再按 {@code shareBps} 拆分，余数补首条 ACTIVE 规则。
     * <b>不变式：Σ账单金额恒等于 base</b>（改造前是「份额切 base + 额外加 fixed」，总额可超月费）。
     *
     * <p><b>为什么选这个口径</b>（<b>已剔除一条错误依据，见下</b>）：
     * <ol>
     *   <li><b>产品文案</b>：{@code OrgSitesView} 分账规则弹窗写「按各方份额拆分合同月费，
     *       <b>并可叠加固定金额</b>」—— 说明「固定额」是合同层面独立于份额的一项；</li>
     *   <li><b>总额守恒更安全</b>：平台应付总额 = 月费，任何口径下「应付总额 &gt; 合同月费」
     *       都需要合同有对应条款支撑；恒等于 base 时<b>不必逐单核对合同附加费条款</b>，
     *       少一类资损来源（改动前Σ账单可超 base 90%，谁写规则谁负责，无第二道校验）。</li>
     * </ol>
     *
     * <p>🔴 <b>本注释曾写过一条错误依据，已删除</b>：原文写「业界通行做法是先扣后分
     * （持牌支付分账强制『总额恒等于订单金额』、百分比租金的固定部分就是 base 本身）」，
     * 并据此断言「接真前必须改造」。<b>该依据是跨域类比，不成立</b> ——
     * <ul>
     *   <li>支付分账的「总额恒等于订单金额」是<b>支付通道</b>的规则，与<b>场地租金</b>是不同域；
     *   <li>2026-10-06 复核：旧系统 easygo（同一产品线上一代）<b>没有场地租金分摊功能</b>
     *       （{@code grep 场地租金|房租|rentFee|siteRent} 零业务命中；{@code BillService:423-435}
     *       只有「销售额 − 退款 = 利润」单层账单）⇒ 本产品线无先例可循；</li>
     *   <li>同业柜机运营方（友宝/丰宜/哈哈零兽）公开资料只有「<b>销售额</b>分成比例」
     *       （15%–35% / 20%–25% / 20%–30%），<b>从未出现「份额 + 固定额」双层结构</b>
     *       ⇒ 无同行先例支持「必须先扣后分」。</li>
     * </ul>
     * ⇒ 结论：口径选择应基于<b>本项目自身的产品语义与资损风险</b>（见上两条），
     * <b>不是</b>「业界主流」这四个字。<b>任何人再想改动此处，请先读这段。</b>
     *
     * <p><b>边界</b>：{@code Σfixed > base} 时剩余为负、无解 ⇒ 本方法显式抛 400，
     * 不静默产生负数或失衡账单。规则保存侧（{@code SiteRentSplitService.replaceRules}）
     * 只校验份额合计 100%，fixedCents 的上限由出账时本校验兜住。
     *
     * <p><b>迁移说明</b>：改动前 {@code site_rent_bill} / {@code site_rent_split_rule} 均无数据、
     * 无历史账单（2026-10-06 实测两表 0 行），故<b>无需数据迁移</b>。若后续已用旧口径出过账，
     * 改此方法即构成数据迁移问题（已出账金额需重算 + 差额说明），届时须先核对 {@code site_rent_bill} 存量。
     *
     * <p><b>UI 文案</b>：{@code OrgSitesView} 分账规则弹窗已同步为
     * 「先从场地月费扣除各方固定金额，剩余部分按份额拆分…<b>分账合计恒等于场地月费</b>」。
     */
    private static String partyKey(String partyType, String partyId) {
        return (partyType == null ? "" : partyType.trim().toUpperCase())
                + "|" + (partyId == null ? "" : partyId.trim());
    }

    static List<AllocationLine> allocate(int baseFeeCents, List<SiteRentSplitRule> rules) {
        int base = Math.max(0, baseFeeCents);
        // H30(c)：仅 ACTIVE 规则参与分摊——INACTIVE 规则不占份额，余额也不会被并入首条 ACTIVE 规则
        List<SiteRentSplitRule> active = rules == null ? List.of() : rules.stream()
                .filter(SiteRentBillService::isActiveRule)
                .toList();
        if (active.isEmpty()) {
            return List.of(new AllocationLine(
                    CabinetConstants.RENT_PARTY_LANDLORD, null, CabinetConstants.SHARE_BPS_FULL, 0, base));
        }
        // 分摊口径（2026-10-06 定案，「先扣固定额，剩余再按份额分」）：
        //   1) 先从 base 扣除各方 fixedCents 之和——fixed 是「该方固定酬劳」，不从份额里出；
        //   2) 剩余 (base − Σfixed) 按 shareBps 拆分，余数补首条 ACTIVE 规则（保证 Σ份额 == 剩余）；
        //   3) 每方账单 = fixedCents + 份额部分。
        // 不变式：Σ账单金额恒等于 base（不再出现「总额超月费」）。
        // 边界：Σfixed > base 时剩余为负、无解 ⇒ 显式 400 而非静默产生负数账单。
        // 🔴 「依据」见本方法 javadoc：不要再写成「对齐业界通行做法」—— 该依据已核实为跨域类比
        //    （旧系统无此功能、同行无「份额+固定额」双层结构），口径选择依据是产品语义与资损风险。
        long sumFixed = 0;
        for (SiteRentSplitRule r : active) {
            sumFixed += Math.max(0, r.getFixedCents());
        }
        if (sumFixed > base) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "固定金额合计 " + sumFixed + " 分超过场地月费 " + base
                            + " 分，无法分摊（固定金额合计须 ≤ 场地月费）");
        }
        long remainAfterFixed = base - sumFixed;

        long allocated = 0;
        long[] shareParts = new long[active.size()];
        for (int i = 0; i < active.size(); i++) {
            SiteRentSplitRule r = active.get(i);
            shareParts[i] = remainAfterFixed * Math.max(0, r.getShareBps()) / CabinetConstants.SHARE_BPS_FULL;
            allocated += shareParts[i];
        }
        long rem = remainAfterFixed - allocated;
        if (!active.isEmpty()) {
            shareParts[0] += rem;
        }
        List<AllocationLine> lines = new ArrayList<>(active.size());
        for (int i = 0; i < active.size(); i++) {
            SiteRentSplitRule r = active.get(i);
            int fixed = Math.max(0, r.getFixedCents());
            int amount = Math.toIntExact(shareParts[i] + fixed);
            lines.add(new AllocationLine(
                    r.getPartyType(),
                    blankToNull(r.getPartyId()),
                    Math.max(0, r.getShareBps()),
                    fixed,
                    amount));
        }
        return lines;
    }

    /** H30(c)：status 为空按 ACTIVE（与保存时的默认一致），仅 ACTIVE 参与 10000bps 校验与分摊。 */
    static boolean isActiveRule(SiteRentSplitRule r) {
        return r != null && (r.getStatus() == null || r.getStatus().isBlank()
                || CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(r.getStatus().trim()));
    }

    /**
     * 4-1：参与本账期的 ACTIVE 规则须整月覆盖（生效起 ≤ 月初或不限、生效止 ≥ 月末或不限）。
     * 月中起止 ⇒ 400 明示，不按交集整月计入（错分）也不静默按天折算（口径未定案）。
     * 包可见供单测。
     */
    static void requireRulesCoverWholeMonth(List<SiteRentSplitRule> rules, String month,
                                            LocalDate monthStart, LocalDate monthEnd) {
        for (SiteRentSplitRule r : rules) {
            boolean startsMidMonth = r.getEffectiveFrom() != null
                    && r.getEffectiveFrom().isAfter(monthStart)
                    && !r.getEffectiveFrom().isAfter(monthEnd);
            boolean endsMidMonth = r.getEffectiveTo() != null
                    && r.getEffectiveTo().isBefore(monthEnd)
                    && !r.getEffectiveTo().isBefore(monthStart);
            if (startsMidMonth || endsMidMonth) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "该合同分账规则在账期（" + month + "）内"
                                + (startsMidMonth ? "自 " + r.getEffectiveFrom() + " 起生效" : "至 " + r.getEffectiveTo() + " 止失效")
                                + "，租金按整月出账不按天折算，无法整月分摊；"
                                + "请将分账切换日对齐到月初/月末后重新出账");
            }
        }
    }

    static boolean isEffectiveInMonth(SiteRentSplitRule r, LocalDate monthStart, LocalDate monthEnd) {
        if (r.getEffectiveFrom() != null && r.getEffectiveFrom().isAfter(monthEnd)) {
            return false;
        }
        if (r.getEffectiveTo() != null && r.getEffectiveTo().isBefore(monthStart)) {
            return false;
        }
        return true;
    }

    /**
     * MA-273：账期与合同租期是否有交集。
     *
     * <p><b>null = 不限</b>，与 UI 一致（{@code OrgSitesView} 列表里起租空着显示「暂无」、
     * 到期空着显示「不限」）；历史合同可能没填日期，若把 null 判成「不在租期」，
     * 加这条判据当天就会让所有未填日期的合同停止出账 —— 那是比原缺陷更大的事故。
     *
     * <p><b>有交集即整月出账，月内部分覆盖不按天折算</b>：合同 3-15 起租时 3 月仍出全额月费。
     * 这是既有口径（首月是否折算属于商务约定，UI 与旧系统都没有折算语义），本条只修
     * 「完全没有交集仍然出账」这一个缺陷，不顺手改金额。
     */
    static boolean isContractEffectiveInMonth(SiteContract c, LocalDate monthStart, LocalDate monthEnd) {
        if (c == null) {
            return false;
        }
        if (c.getStartDate() != null && c.getStartDate().isAfter(monthEnd)) {
            return false;
        }
        if (c.getEndDate() != null && c.getEndDate().isBefore(monthStart)) {
            return false;
        }
        return true;
    }

    /** 租期落空的原因文案（手动出账时直接回给操作员，能看出是没起租还是已到期）。 */
    static String describeContractTermMiss(SiteContract c, LocalDate monthStart, LocalDate monthEnd) {
        if (c != null && c.getStartDate() != null && c.getStartDate().isAfter(monthEnd)) {
            return "合同未起租：起租日 " + c.getStartDate() + " 晚于账期截止 " + monthEnd;
        }
        if (c != null && c.getEndDate() != null && c.getEndDate().isBefore(monthStart)) {
            return "合同已到期：到期日 " + c.getEndDate() + " 早于账期开始 " + monthStart;
        }
        return "账期不在合同租期内";
    }

    private SiteContract requireContract(Long contractId) {
        return contractMapper.findById(contractId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "场地合同不存在"));
    }

    private SiteRentBill requireBill(Long billId) {
        // H30(a)：行锁重查，markPaid/void 与重出账/并发状态变更互斥
        SiteRentBill bill = billMapper.selectByIdForUpdate(billId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "租金账单不存在"));
        return bill;
    }

    private SiteRentBillDto toDto(SiteRentBill b) {
        return new SiteRentBillDto(
                b.getBillId(), b.getContractId(), b.getDeviceId(), b.getSiteName(), b.getBillMonth(),
                b.getPartyType(), b.getPartyId(), b.getShareBps(), b.getFixedCents(),
                b.getBaseFeeCents(), b.getAmountCents(), b.getStatus(),
                b.getPaidAt(), b.getPaidBy(), b.getPaidVoucherNo(), b.getPaidRemark(),
                b.getPayeeId(), b.getPayeeAccountId(), b.getPayeeNameSnapshot(),
                b.getAccountNameSnapshot(), b.getAccountNoMaskSnapshot(), b.getChannelSnapshot(),
                b.getRemark(), b.getCreatedAt(), b.getUpdatedAt());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    static String billLockKey(Long contractId, String billMonth) {
        return "site-rent-bill:" + contractId + ":" + billMonth;
    }

    private <T> T runWithBillLock(Long contractId, String billMonth, java.util.function.Supplier<T> action) {
        String key = billLockKey(contractId, billMonth);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "租金账单生成中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }

    record AllocationLine(String partyType, String partyId, int shareBps, int fixedCents, int amountCents) {}
}
