package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.support.PagingSupport;
import com.aicabinet.common.dto.FinanceMarginLockDto;
import com.aicabinet.common.dto.FundDailyBillDto;
import com.aicabinet.common.dto.FundLedgerEntryDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.domain.FinanceMarginDailyLock;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.domain.PaymentReconciliation;
import com.aicabinet.trade.domain.RevenueSplitStatuses;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.FinanceMarginDailyLockMapper;
import com.aicabinet.trade.mapper.InventoryWriteOffMapper;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.OrderRevenueSplitMapper;
import com.aicabinet.trade.mapper.PaymentReconciliationMapper;
import com.aicabinet.trade.domain.DeviceInfo;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class FundBillService {
    private static final String PERM_OPS_FINANCE_VIEW = "ops:finance:view";
    private static final String PERM_OPS_FUND_LIST = "ops:fund:list";
    /** 写权限点（V341 只授 admin）：日毛利锁是全局日键，读权限不足以承担这个写。 */
    private static final String PERM_OPS_FUND_MANAGE = "ops:fund:manage";

    /**
     * 当前日毛利固化所用的营收口径版本（V545 / P1-39）。
     *
     * <p>{@code v1-gross-no-refund} = {@code SUM(cabinet_order.total_amount_cents)}，
     * **无状态过滤、不减退款**。实测该口径 1050 分 vs 净额口径 550 分，差 500 = 两张全额退款单。</p>
     *
     * <p>P1-24 把营收收口到 {@code RevenueCaliber} 后应新增 {@code v2}；
     * <b>不要</b>把本常量改成 v2 去覆盖 v1 存量行 —— 写入侧会拒绝跨版本覆盖，
     * 存量历史日必须保持它当时的口径（历史日不回算是设计约束）。</p>
     */
    private static final String CURRENT_MARGIN_FORMULA_VERSION = "v2-net-countable";


    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * V309：通道费费率（万分比）走运营台配置，不再硬编码。
     *
     * <p>🔴 <b>为什么用 bps（整数）而不是 double 比例</b>：运营手填 {@code 0.006} 极易写成
     * {@code 0.06}（放大 10 倍）或 {@code .6}（放大 100 倍），而<b>这个数字直接乘在商户结算金额上</b>，
     * 填错一行会让平台侧通道费虚高十倍并可能亏穿。整数万分比（60 = 0.6%）配合上界钳制后，
     * 最坏情况也被限在 {@link #CHANNEL_FEE_BPS_MAX} 内。
     *
     * <p>⚠️ <b>口径提醒</b>：这是<b>按实付金额估算的值</b>，不是渠道实际结算出来的费率。
     * 真实通道费应以渠道账单为准；账单没有费用列时，运营台展示与日结支出账本共用此估算。
     * 把它做成可配是为了让运营能按<b>实际签约费率</b>校正，而不是只能看着写死的 0.6% 猜。
     */
    private static final int CHANNEL_FEE_BPS_DEFAULT = 60;
    /** 费率上界 1000 bps = 10%。超过即视为误填并回落默认，避免一个 0 头失误算成通道费倒挂。 */
    private static final int CHANNEL_FEE_BPS_MAX = 1000;


    private final OrderRevenueSplitMapper splitMapper;
    private final DeviceInfoMapper deviceInfoMapper;
    private final MerchantMapper merchantMapper;
    private final FinanceMarginDailyLockMapper marginLockMapper;
    /** CB-020③：读对账主表取日实结通道费（channel_fee_cents），实结优先、估算兜底。 */
    private final PaymentReconciliationMapper reconMapper;
    private final CabinetOrderMapper orderMapper;
    private final CabinetOrderLineMapper lineMapper;
    private final InventoryWriteOffMapper writeOffMapper;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final DistributedLockService distributedLockService;
    private final SystemConfigService systemConfigService;
    /** 经 Spring 代理调用本类 @Transactional 方法，避免自调用失效。 */
    private final FundBillService self;

    public FundBillService(OrderRevenueSplitMapper splitMapper,
                           DeviceInfoMapper deviceInfoMapper,
                           MerchantMapper merchantMapper,
                           FinanceMarginDailyLockMapper marginLockMapper,
                           PaymentReconciliationMapper reconMapper,
                           CabinetOrderMapper orderMapper,
                           CabinetOrderLineMapper lineMapper,
                           InventoryWriteOffMapper writeOffMapper,
                           MerchantScopeService merchantScopeService,
                           PermissionService permissionService,
                           DistributedLockService distributedLockService,
                           SystemConfigService systemConfigService,
                           @Lazy FundBillService self) {
        this.splitMapper = splitMapper;
        this.deviceInfoMapper = deviceInfoMapper;
        this.merchantMapper = merchantMapper;
        this.marginLockMapper = marginLockMapper;
        this.reconMapper = reconMapper;
        this.orderMapper = orderMapper;
        this.lineMapper = lineMapper;
        this.writeOffMapper = writeOffMapper;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.distributedLockService = distributedLockService;
        this.systemConfigService = systemConfigService;
        this.self = self;
    }

    /**
     * V309：读运营台配置的通道费率（bps）。
     *
     * <p>容错口径与 {@code WithdrawPolicyResolver.pick} 一致：配置缺失/非数字/超界都<b>回落默认 60bps</b>，
     * 而不是抛异常 —— 资金看板因为一个手填错的值整体打不开，比费率估错更糟。
     *
     * <p>CB-020③：static 化供 {@code ReconciliationService} 费率差异告警复用同一配置源，
     * 避免「看板估算用一个 bps、对账告警用另一个 bps」的口径分裂。
     */
    static int resolveChannelFeeBps(SystemConfigService systemConfigService) {
        if (systemConfigService == null) {
            return CHANNEL_FEE_BPS_DEFAULT;
        }
        // 用 SystemConfigService 的常量而非字面量 ⇒ 门禁 R4 能静态扫到，漏登记会红
        int bps = systemConfigService.getInt(SystemConfigService.FUND_CHANNEL_FEE_BPS, CHANNEL_FEE_BPS_DEFAULT);
        if (bps < 0 || bps > CHANNEL_FEE_BPS_MAX) {
            return CHANNEL_FEE_BPS_DEFAULT;
        }
        return bps;
    }

    private int channelFeeBps() {
        return resolveChannelFeeBps(systemConfigService);
    }

    /** 按 bps 折算整数分：{@code gross * bps / 10000}，整数交叉相乘避免浮点误差与 long 溢出。 */
    static long estimateChannelFeeCents(long grossCents, int bps) {
        if (grossCents <= 0 || bps <= 0) {
            return 0L;
        }
        return prorateCents(grossCents, bps, 10_000L);
    }

    /**
     * 按比例分摊整数分：{@code amountCents * part / whole} 四舍五入（半入，与 Math.round 同口径）。
     * BigInteger 交叉相乘避免 long 溢出与 double 精度丢失；支持负的被乘数/乘数（如退款净额）。
     */
    static long prorateCents(long amountCents, long part, long whole) {
        if (whole <= 0 || amountCents == 0 || part == 0) {
            return 0L;
        }
        BigInteger numerator = BigInteger.valueOf(amountCents).multiply(BigInteger.valueOf(part));
        BigInteger denominator = BigInteger.valueOf(whole);
        // floor(N/D + 0.5) = floor((2N + D) / 2D)；BigInteger 除法向零截断，负余数需减一取 floor
        BigInteger[] qr = numerator.shiftLeft(1).add(denominator)
                .divideAndRemainder(denominator.shiftLeft(1));
        BigInteger q = qr[0];
        if (qr[1].signum() < 0) {
            q = q.subtract(BigInteger.ONE);
        }
        return q.longValueExact();
    }

    @Transactional(readOnly = true)
    public List<FundDailyBillDto> listDailyBills(Long operatorId, String fromDate, String toDate) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FUND_LIST, PERM_OPS_FINANCE_VIEW);
        LocalDate from = parseDate(fromDate, LocalDate.now(ZONE).minusDays(30));
        LocalDate to = parseDate(toDate, LocalDate.now(ZONE));
        requireValidRange(from, to);
        Instant start = from.atStartOfDay(ZONE).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZONE).toInstant();

        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        var q = Wrappers.<OrderRevenueSplit>lambdaQuery()
                .ge(OrderRevenueSplit::getCreatedAt, start)
                .lt(OrderRevenueSplit::getCreatedAt, end)
                .orderByDesc(OrderRevenueSplit::getCreatedAt);
        if (deviceIds != null) {
            if (deviceIds.isEmpty()) {
                return List.of();
            }
            q.in(OrderRevenueSplit::getDeviceId, deviceIds);
        }
        List<OrderRevenueSplit> splits = splitMapper.selectList(q);
        Map<String, String> merchantNames = merchantMapper.findAll().stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));
        Set<LocalDate> locked = marginLockMapper.findByBizDateBetween(from, to).stream()
                .map(FinanceMarginDailyLock::getBizDate)
                .collect(Collectors.toSet());

        record Key(String date, String merchantId) {}
        Map<Key, Agg> aggs = new HashMap<>();
        for (OrderRevenueSplit s : splits) {
            String status = s.getStatus() == null ? "" : s.getStatus().trim().toUpperCase();
            if ("VOIDED".equals(status) || "REVERSED".equals(status)) {
                continue;
            }
            LocalDate d = LocalDate.ofInstant(s.getCreatedAt(), ZONE);
            Key key = new Key(d.toString(), s.getMerchantId());
            Agg a = aggs.computeIfAbsent(key, k -> new Agg());
            a.orderCount++;
            a.gross += s.getGrossCents();
            a.platform += s.getPlatformCents();
            if (isMerchantCreditedStatus(status)) {
                a.credited += s.getMerchantCents();
            } else {
                a.pending += s.getMerchantCents();
            }
        }

        // CB-020③：日实结通道费 = 当日全部渠道对账主表 channel_fee_cents 非 null 合计。
        // §10#69（2026-12-06）：按 **channel 分桶**（日×渠道），只有 WECHAT 桶参与摊给商户行——
        // order_revenue_split 只承载微信分账（无 channel 列，逐单明细行固定标 WECHAT），
        // 原实现把全渠道 fee 合并成一个日总额后按微信 gross 摊给所有商户行，
        // 分摊基数（微信 gross）与费用基数（全渠道手续费）不同源：ALIPAY 的手续费会被
        // 摊进微信商户行，虚高商户端通道费。非微信渠道当前无分账行作摊分载体 ⇒ 该桶
        // 不摊、丢弃（渠道账单页仍可按 channel 查看实结，ReconciliationService）。
        // 历史/异常渠道值为空的行按 WECHAT 归桶（runDaily 默认渠道即 WECHAT）。
        Map<String, Map<String, Long>> dailyActualFeeByChannel = new HashMap<>();
        if (reconMapper != null) {
            for (PaymentReconciliation r : reconMapper.findByReconDateBetweenOrderByReconDateDesc(from, to)) {
                if (r != null && r.getChannelFeeCents() != null && r.getReconDate() != null) {
                    String channel = r.getChannel() == null || r.getChannel().isBlank()
                            ? CabinetConstants.PAY_CHANNEL_WECHAT
                            : r.getChannel().trim().toUpperCase();
                    dailyActualFeeByChannel
                            .computeIfAbsent(r.getReconDate().toString(), k -> new HashMap<>())
                            .merge(channel, r.getChannelFeeCents(), Long::sum);
                }
            }
        }
        Map<String, Long> dailyGross = new HashMap<>();
        aggs.forEach((k, v) -> dailyGross.merge(k.date(), v.gross, Long::sum));
        // 微信桶可分摊前提：当日有有效分账载体（gross > 0）。仅其它渠道有实结 ⇒ 微信行
        // 整日回落 bps 估算（SOURCE_ESTIMATED），不再把别渠道的费用摊进来。
        Map<String, Long> dailyActualFee = new HashMap<>();
        // 实结费是全渠道日总额，分摊分母 dailyGross 却只含当前操作员范围内的分账：
        // 受限范围若也走实结分摊，等于把全平台通道费摊到他那几台柜的商户行上（虚高）。
        // 故仅全局范围（deviceIds == null）用实结，受限范围回落 bps 估算并如实标 ESTIMATED。
        if (deviceIds == null) {
            dailyActualFeeByChannel.forEach((d, byChannel) -> {
                Long wechatFee = byChannel.get(CabinetConstants.PAY_CHANNEL_WECHAT);
                Long dayGross = dailyGross.get(d);
                if (wechatFee != null && dayGross != null && dayGross > 0) {
                    dailyActualFee.put(d, wechatFee);
                }
            });
        }

        List<FundDailyBillDto> out = new ArrayList<>();
        for (Map.Entry<Key, Agg> e : aggs.entrySet()) {
            Agg a = e.getValue();
            LocalDate biz = LocalDate.parse(e.getKey().date());
            Long dayActual = dailyActualFee.get(e.getKey().date());
            long channelFee;
            String source;
            if (dayActual != null) {
                source = FundDailyBillDto.SOURCE_ACTUAL;
                long dayGross = dailyGross.get(e.getKey().date());
                channelFee = prorateCents(dayActual, a.gross, dayGross);
            } else {
                source = FundDailyBillDto.SOURCE_ESTIMATED;
                channelFee = estimateChannelFeeCents(a.gross, channelFeeBps());
            }
            out.add(new FundDailyBillDto(
                    e.getKey().date(),
                    e.getKey().merchantId(),
                    merchantNames.get(e.getKey().merchantId()),
                    a.gross,
                    a.platform,
                    channelFee,
                    source,
                    a.credited,
                    a.pending,
                    a.orderCount,
                    // 只认真实固化行：历史日无锁行时标「已固化」是假状态（毛利锁可能从未跑过）
                    locked.contains(biz)
            ));
        }
        distributeActualFeeRemainder(out, dailyActualFee);
        out.sort(Comparator.comparing(FundDailyBillDto::bizDate).reversed()
                .thenComparing(FundDailyBillDto::merchantId));
        return out;
    }

    /**
     * CB-020③：把比例分摊的四舍五入尾差归到当日 gross 最大商户行，保证
     * {@code Σmerchant.channelFeeCents == 当日实结合计}（对不平的账比不精确的分摊更糟）。
     */
    private static void distributeActualFeeRemainder(List<FundDailyBillDto> out, Map<String, Long> dailyActualFee) {
        if (dailyActualFee.isEmpty()) {
            return;
        }
        Map<String, List<Integer>> byDate = new HashMap<>();
        for (int i = 0; i < out.size(); i++) {
            byDate.computeIfAbsent(out.get(i).bizDate(), k -> new ArrayList<>()).add(i);
        }
        for (Map.Entry<String, List<Integer>> en : byDate.entrySet()) {
            Long dayActual = dailyActualFee.get(en.getKey());
            if (dayActual == null || en.getValue().size() < 2) {
                continue;
            }
            long spread = 0;
            int biggestIdx = -1;
            for (int idx : en.getValue()) {
                spread += out.get(idx).channelFeeCents();
                if (biggestIdx < 0 || out.get(idx).orderPaidCents() > out.get(biggestIdx).orderPaidCents()) {
                    biggestIdx = idx;
                }
            }
            long remainder = dayActual - spread;
            if (remainder != 0 && biggestIdx >= 0) {
                FundDailyBillDto row = out.get(biggestIdx);
                out.set(biggestIdx, new FundDailyBillDto(
                        row.bizDate(), row.merchantId(), row.merchantName(),
                        row.orderPaidCents(), row.platformFeeCents(),
                        row.channelFeeCents() + remainder, row.channelFeeSource(),
                        row.creditedCents(), row.pendingCents(), row.orderCount(), row.solidified()
                ));
            }
        }
    }

    @Transactional(readOnly = true)
    public PageResult<FundDailyBillDto> listDailyBillsPage(Long operatorId, String fromDate, String toDate,
                                                            String keyword, int page, int size) {
        List<FundDailyBillDto> all = filterDailyBills(self.listDailyBills(operatorId, fromDate, toDate), keyword);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        int from = PagingSupport.offset(p, s, all.size());
        if (from >= all.size()) {
            return new PageResult<>(List.of(), p, s, all.size());
        }
        int to = Math.min(from + s, all.size());
        return new PageResult<>(all.subList(from, to), p, s, all.size());
    }

    static List<FundDailyBillDto> filterDailyBills(List<FundDailyBillDto> rows, String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return rows;
        }
        String kw = keyword.trim().toLowerCase();
        return rows.stream().filter(r -> matchesDailyBillKeyword(r, kw)).toList();
    }

    static boolean matchesDailyBillKeyword(FundDailyBillDto row, String kw) {
        return containsIgnoreCase(row.merchantId(), kw)
                || containsIgnoreCase(row.merchantName(), kw)
                || containsIgnoreCase(row.bizDate(), kw);
    }

    static List<FundLedgerEntryDto> filterLedgerRows(List<FundLedgerEntryDto> rows, String keyword,
                                                     Map<String, String> deviceNames) {
        if (keyword == null || keyword.isBlank()) {
            return rows;
        }
        String kw = keyword.trim().toLowerCase();
        return rows.stream().filter(r -> matchesLedgerKeyword(r, kw, deviceNames)).toList();
    }

    static boolean matchesLedgerKeyword(FundLedgerEntryDto row, String kw, Map<String, String> deviceNames) {
        return containsIgnoreCase(row.entryId(), kw)
                || containsIgnoreCase(row.orderId(), kw)
                || containsIgnoreCase(row.deviceId(), kw)
                || containsIgnoreCase(row.merchantId(), kw)
                || containsIgnoreCase(row.merchantName(), kw)
                || containsIgnoreCase(deviceNames.get(row.deviceId()), kw);
    }

    private static boolean containsIgnoreCase(String value, String kw) {
        return value != null && value.toLowerCase().contains(kw);
    }

    @Transactional(readOnly = true)
    public PageResult<FundLedgerEntryDto> listLedger(Long operatorId, String fromDate, String toDate,
                                                     String financialType, String direction, String keyword,
                                                     int page, int size) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FUND_LIST, PERM_OPS_FINANCE_VIEW);
        LocalDate from = parseDate(fromDate, LocalDate.now(ZONE).minusDays(7));
        LocalDate to = parseDate(toDate, LocalDate.now(ZONE));
        requireValidRange(from, to);
        Instant start = from.atStartOfDay(ZONE).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);

        var q = Wrappers.<OrderRevenueSplit>lambdaQuery()
                .ge(OrderRevenueSplit::getCreatedAt, start)
                .lt(OrderRevenueSplit::getCreatedAt, end)
                .orderByDesc(OrderRevenueSplit::getCreatedAt);
        if (deviceIds != null) {
            if (deviceIds.isEmpty()) {
                return new PageResult<>(List.of(), Math.max(page, 0),
                        Math.min(Math.max(size, 1), 100), 0);
            }
            q.in(OrderRevenueSplit::getDeviceId, deviceIds);
        }
        // 拉取窗口内分账再展开为账务行（演示规模可接受）
        List<OrderRevenueSplit> splits = splitMapper.selectList(q);
        Map<String, String> merchantNames = merchantMapper.findAll().stream()
                .collect(Collectors.toMap(Merchant::getMerchantId, Merchant::getMerchantName, (a, b) -> a, java.util.HashMap::new));

        List<FundLedgerEntryDto> rows = new ArrayList<>();
        for (OrderRevenueSplit s : splits) {
            // 与日账单同口径排除作废/冲正分账：明细此前照单展开，同一笔钱日账单没有、
            // 明细却有 ORDER_PAYMENT/MERCHANT_CREDIT，两张表对不上。
            String status = s.getStatus() == null ? "" : s.getStatus().trim().toUpperCase();
            if ("VOIDED".equals(status) || "REVERSED".equals(status)) {
                continue;
            }
            rows.add(entry(s, "ORDER_PAYMENT", "IN", s.getGrossCents(), merchantNames));
            if (s.getPlatformCents() > 0) {
                rows.add(entry(s, "PLATFORM_FEE", "OUT", s.getPlatformCents(), merchantNames));
            }
            // CB-020③：逐单明细行维持估算——实结费在账单上虽有逐单粒度（账单行 merchantOrderNo ↔ 订单），
            // 但需按 wechatTransactionId↔platformTradeNo 精确关联账单行，成本高；日账单（listDailyBills）
            // 已实结优先，FundBillChannelFeeRateTest 钉住本行为估算口径（契约），逐单实结留后续增量。
            long channel = estimateChannelFeeCents(s.getGrossCents(), channelFeeBps());
            if (channel > 0) {
                rows.add(entry(s, "CHANNEL_FEE", "OUT", channel, merchantNames));
            }
            rows.add(entry(s, "MERCHANT_CREDIT", "IN", s.getMerchantCents(), merchantNames));
        }
        if (financialType != null && !financialType.isBlank()) {
            String ft = financialType.trim().toUpperCase();
            rows = rows.stream().filter(r -> ft.equals(r.financialType())).collect(Collectors.toList());
        }
        if (direction != null && !direction.isBlank()) {
            String dir = direction.trim().toUpperCase();
            rows = rows.stream().filter(r -> dir.equals(r.direction())).collect(Collectors.toList());
        }
        Map<String, String> deviceNames = keyword == null || keyword.isBlank()
                ? Map.of()
                : deviceInfoMapper.findAllOrderByDeviceIdAsc().stream()
                .collect(Collectors.toMap(DeviceInfo::getDeviceId, DeviceInfo::getDeviceName, (a, b) -> a, java.util.HashMap::new));
        rows = filterLedgerRows(rows, keyword, deviceNames);
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 100);
        int fromIdx = PagingSupport.offset(p, s, rows.size());
        int toIdx = Math.min(fromIdx + s, rows.size());
        return new PageResult<>(rows.subList(fromIdx, toIdx), p, s, rows.size());
    }

    @Transactional(readOnly = true)
    public byte[] exportDailyBillsCsv(Long operatorId, String fromDate, String toDate) {
        return exportDailyBillsCsv(operatorId, fromDate, toDate, null);
    }

    /** 导出与列表同口径：keyword 经 filterDailyBills 过滤后再写 CSV。 */
    @Transactional(readOnly = true)
    public byte[] exportDailyBillsCsv(Long operatorId, String fromDate, String toDate, String keyword) {
        // 导出必须同时持导出码与列表码（安全路2；不再用 OR 放宽）
        permissionService.requirePermission(operatorId, "ops:fund:export");
        permissionService.requirePermission(operatorId, PERM_OPS_FUND_LIST);
        StringBuilder sb = new StringBuilder(
                "bizDate,merchantId,merchantName,orderPaidCents,platformFeeCents,channelFeeCents,creditedCents,pendingCents,orderCount,solidified,channelFeeSource\n");
        for (FundDailyBillDto d : filterDailyBills(self.listDailyBills(operatorId, fromDate, toDate), keyword)) {
            sb.append(d.bizDate()).append(',')
                    .append(csv(d.merchantId())).append(',')
                    .append(csvText(d.merchantName())).append(',')
                    .append(d.orderPaidCents()).append(',')
                    .append(d.platformFeeCents()).append(',')
                    .append(d.channelFeeCents()).append(',')
                    .append(d.creditedCents()).append(',')
                    .append(d.pendingCents()).append(',')
                    .append(d.orderCount()).append(',')
                    .append(d.solidified()).append(',')
                    // 通道费口径必须随导出走：实结与估算混在一列无标记，导出后无法区分
                    .append(csv(d.channelFeeSource())).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 固化某营业日的平台毛利快照（R23X-04 / MA-266 修复）。
     *
     * <p>🔴 这里是<b>全局</b>日键写入：行 ID 就是 {@code bizDate}，主键唯一决定「全平台那一天」。
     * 旧实现只要读权限 {@code ops:finance:view} 就放行，且把<b>按操作员范围算出的子集</b>直接
     * upsert 进全局行——受限运营（或零绑定账号）一按就把全平台 revenue/cogs 覆盖成自己那几台柜。
     * 故：① 改按写权限点 {@code ops:fund:manage}（V341 只授 admin）；② 非全局范围一律拒，
     * 定时任务走 {@code operatorId=null} 不受影响。</p>
     */
    @Transactional
    public FinanceMarginLockDto solidifyMargin(Long operatorId, LocalDate bizDate) {
        if (operatorId != null) {
            permissionService.requirePermission(operatorId, PERM_OPS_FUND_MANAGE);
            if (!merchantScopeService.isGlobalScope(operatorId)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "日毛利锁是全平台口径，仅全局范围账号可固化");
            }
        }
        // 显式传今天/未来日期拒绝，不静默改写成昨天固化错日；未传才默认昨天（定时任务口径）。
        if (bizDate != null && !bizDate.isBefore(LocalDate.now(ZONE))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "只能固化已结束营业日（今天及未来日期不可固化）：" + bizDate);
        }
        LocalDate day = bizDate != null ? bizDate : LocalDate.now(ZONE).minusDays(1);
        final LocalDate targetDay = day;
        return runWithMarginSolidifyLock(targetDay, () -> doSolidifyMargin(operatorId, targetDay));
    }

    private FinanceMarginLockDto doSolidifyMargin(Long operatorId, LocalDate day) {
        // CONCURRENCY: 外层 solidifyMargin → runWithMarginSolidifyLock 以 tryLock(marginSolidifyLockKey(day),120s,5) 互斥；
        // 同一 bizDate 同时只有一个固化线程，本方法绝不脱离该锁直接调用。
        // P1-24（2026-12-05）：营收/COGS 切 CommissionBaseCalc 同源净额口径（v2-net-countable）——
        // 原口径 SUM(total_amount_cents) 无状态过滤不减退款，把 PENDING/全额退款单算成营收
        // 且成本不回冲 ⇒ 毛利虚高、与机具分成基数（netGmv）永不相等。历史 v1 固化行不受影响
        // （P1-39 的 formula_version 拒绝跨版本覆盖）。
        Collection<String> countableStatuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        Instant start = day.atStartOfDay(ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = operatorId == null ? null : merchantScopeService.allowedDeviceIds(operatorId);
        long revenue = sumScoped(deviceIds, () -> orderMapper.sumNetRevenue(null, start, end, countableStatuses),
                () -> orderMapper.sumNetRevenue(deviceIds, start, end, countableStatuses));
        long cogs = sumScoped(deviceIds, () -> lineMapper.sumCogsCountable(null, start, end, countableStatuses),
                () -> lineMapper.sumCogsCountable(deviceIds, start, end, countableStatuses));
        long writeOff = sumScoped(deviceIds, () -> writeOffMapper.sumCostCentsBetween(start, end),
                () -> writeOffMapper.sumCostCentsByDeviceIdsBetween(deviceIds, start, end));
        long orderCount = sumScoped(deviceIds, () -> orderMapper.countCountable(null, start, end, countableStatuses),
                () -> orderMapper.countCountable(deviceIds, start, end, countableStatuses));

        FinanceMarginDailyLock lock = marginLockMapper.findById(day).orElseGet(FinanceMarginDailyLock::new);
        // P1-39（V545）：拒绝用**不同口径**覆盖已固化的历史日。
        // 原实现 findById().orElseGet(new) + save ⇒ 同一天重跑会直接覆盖，
        // 于是「口径切换后重跑历史日」会把旧口径的记录换成新口径，而历史日**不回算**是设计约束
        // ⇒ 历史被静默改写且无人察觉。同版本重跑仍允许（保持既有行为，不打断日常重试）。
        if (lock.getFormulaVersion() != null
                && !CURRENT_MARGIN_FORMULA_VERSION.equals(lock.getFormulaVersion())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该日毛利已按口径 " + lock.getFormulaVersion() + " 固化，拒绝用 "
                            + CURRENT_MARGIN_FORMULA_VERSION + " 覆盖（历史日不回算，见 P1-39）");
        }
        lock.setBizDate(day);
        lock.setRevenueCents(revenue);
        lock.setCogsCents(cogs);
        lock.setMarginCents(revenue - cogs);
        lock.setWriteOffCents(writeOff);
        lock.setOrderCount(orderCount);
        lock.setLockedAt(Instant.now());
        lock.setLockedBy(operatorId);
        // 显式写入：MyBatis-Plus 全仓无 FieldStrategy，null 列会被跳过 ⇒ 不写就永远拿 DB 默认值，
        // 口径切换后无法表达「这一行是新口径」。
        lock.setFormulaVersion(CURRENT_MARGIN_FORMULA_VERSION);
        marginLockMapper.save(lock);
        return toLockDto(lock, true);
    }

    @Transactional(readOnly = true)
    public List<FinanceMarginLockDto> listMarginLocks(Long operatorId, String fromDate, String toDate) {
        permissionService.requireAnyPermission(operatorId, PERM_OPS_FINANCE_VIEW, PERM_OPS_FUND_LIST);
        LocalDate from = parseDate(fromDate, LocalDate.now(ZONE).minusDays(30));
        LocalDate to = parseDate(toDate, LocalDate.now(ZONE));
        requireValidRange(from, to);
        // 日毛利锁是全平台一份的全局键：受限范围读历史锁行 = 越权读其他商户营收/成本
        // （marginForDay 已堵，本列表是同族漏网入口）。受限范围逐日按自身设备范围实时算，
        // 与「今天」的口径一致；全局范围保持读固化快照。
        boolean global = merchantScopeService.isGlobalScope(operatorId);
        Map<LocalDate, FinanceMarginDailyLock> locked = global
                ? marginLockMapper.findByBizDateBetween(from, to).stream()
                        .collect(Collectors.toMap(FinanceMarginDailyLock::getBizDate, x -> x, (a, b) -> a,
                                java.util.HashMap::new))
                : Map.of();
        List<FinanceMarginLockDto> out = new ArrayList<>();
        for (LocalDate d = to; !d.isBefore(from); d = d.minusDays(1)) {
            FinanceMarginDailyLock lock = locked.get(d);
            if (lock != null) {
                out.add(toLockDto(lock, true));
            } else {
                // 未固化日按范围实时算（locked=false 区分快照）：原全局范围历史未固化日回全 0，
                // 与「当日真实零销售」不可区分，趋势/列表把未固化读成没生意（假 0）。
                out.add(liveMarginForToday(operatorId, d));
            }
        }
        return out;
    }

    private FinanceMarginLockDto liveMarginForToday(Long operatorId, LocalDate day) {
        // P1-24：今日 live 口径与固化（doSolidifyMargin）同源 —— 净额 + 可计状态。
        // 两侧不同源的话「今天」与「固化后历史日」又会在版本切换点断崖。
        Collection<String> countableStatuses = CommissionBaseCalc.COUNTABLE_STATUSES;
        Instant start = day.atStartOfDay(ZONE).toInstant();
        Instant end = day.plusDays(1).atStartOfDay(ZONE).toInstant();
        Set<String> deviceIds = merchantScopeService.allowedDeviceIds(operatorId);
        long revenue = sumScoped(deviceIds, () -> orderMapper.sumNetRevenue(null, start, end, countableStatuses),
                () -> orderMapper.sumNetRevenue(deviceIds, start, end, countableStatuses));
        long cogs = sumScoped(deviceIds, () -> lineMapper.sumCogsCountable(null, start, end, countableStatuses),
                () -> lineMapper.sumCogsCountable(deviceIds, start, end, countableStatuses));
        long writeOff = sumScoped(deviceIds, () -> writeOffMapper.sumCostCentsBetween(start, end),
                () -> writeOffMapper.sumCostCentsByDeviceIdsBetween(deviceIds, start, end));
        long orderCount = sumScoped(deviceIds, () -> orderMapper.countCountable(null, start, end, countableStatuses),
                () -> orderMapper.countCountable(deviceIds, start, end, countableStatuses));
        return new FinanceMarginLockDto(day.toString(), revenue, cogs, revenue - cogs, writeOff, orderCount,
                null, null, false);
    }

    /**
     * 财务报表：历史日优先读固化快照。
     *
     * <p>P1-25（2026-12-04）：<b>本方法原先完全没用 {@code operatorId}</b>，只做
     * {@code findById(day)} —— 而日毛利锁是<b>全平台一份的全局键</b>（主键就是 {@code biz_date}）。
     * 于是同一张 7/30 天折线里：「今天」按设备范围实时算、「历史日」读全平台快照，受限范围的运营
     * 账号能<b>越权读到其他商户的营收/成本/毛利</b>，且趋势线在「今天」处断崖、报表本身不可用。
     *
     * <p><b>修法：受限范围不得读全局快照</b>（报告 §03 P1-25 建议的第一条）。返回 {@code null}
     * 后，调用方 {@code FinanceReportService.buildDailyFinance} 会自动落到实时范围计算分支，
     * 与同一报表「今天」的口径完全一致 ⇒ 既堵越权读，也让趋势线连续。
     *
     * <p><b>为什么守卫放在本方法而不是调用方</b>：这里是数据出口，任何调用方都受保护；
     * 未来新增调用方不会因为忘了判范围而重新打开越权读。
     *
     * <p><b>判据与写入侧口径一致</b>：{@link #solidifyMargin} 用
     * {@code merchantScopeService.isGlobalScope(operatorId)} 拒绝非全局范围固化（它的 javadoc 早就
     * 写明「受限运营一按就把全平台 revenue/cogs 覆盖成自己那几台柜」）。读取侧必须用**同一个**
     * API 判范围 —— 两侧各用各的（一边 {@code isGlobalScope}、一边 {@code allowedDeviceIds != null}）
     * 迟早漂移。
     *
     * <p>代价：每次调用多一次范围查询（30 天窗口最多 30 次）。本方法只有这一个调用方、
     * 且该查询很轻，优先保证边界正确。
     */
    @Transactional(readOnly = true)
    public FinanceMarginLockDto marginForDay(Long operatorId, LocalDate day) {
        if (!merchantScopeService.isGlobalScope(operatorId)) {
            return null;
        }
        return marginLockMapper.findById(day)
                .map(l -> toLockDto(l, true))
                .orElse(null);
    }

    /**
     * 外部82条 7-4：区间固化快照一次取回（替代逐日 marginForDay 点查 +
     * 逐日 isGlobalScope 范围查询，90 天窗口约 180 次往返）。
     * 范围守卫与 marginForDay 同口径：受限范围返回空 Map（调用方落实时聚合），
     * 全局范围只返回已固化日，未固化日不在 Map 内。区间倒置返回空。
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, FinanceMarginLockDto> marginLocksBetween(
            Long operatorId, LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)
                || !merchantScopeService.isGlobalScope(operatorId)) {
            return new HashMap<>();
        }
        return marginLockMapper.findByBizDateBetween(from, to).stream()
                .collect(Collectors.toMap(FinanceMarginDailyLock::getBizDate,
                        l -> toLockDto(l, true), (a, b) -> a, HashMap::new));
    }

    private FundLedgerEntryDto entry(OrderRevenueSplit s, String type, String dir, long amount,
                                     Map<String, String> merchantNames) {
        return new FundLedgerEntryDto(
                s.getSplitId() + ":" + type,
                type,
                dir,
                amount,
                s.getMerchantId(),
                merchantNames.get(s.getMerchantId()),
                s.getDeviceId(),
                s.getOrderId(),
                s.getWechatTransactionId(),
                "WECHAT",
                s.getCreatedAt()
        );
    }

    private static FinanceMarginLockDto toLockDto(FinanceMarginDailyLock lock, boolean locked) {
        return new FinanceMarginLockDto(
                lock.getBizDate().toString(),
                lock.getRevenueCents(),
                lock.getCogsCents(),
                lock.getMarginCents(),
                lock.getWriteOffCents(),
                lock.getOrderCount(),
                lock.getLockedAt(),
                lock.getLockedBy(),
                locked
        );
    }

    private static LocalDate parseDate(String raw, LocalDate fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日期格式应为 yyyy-MM-dd");
        }
    }

    /**
     * 账期区间校验：起止倒置此前静默返回空表（运营误以为无数据）；无上限区间会把
     * 全量分账拉进内存展开（listDailyBills/listLedger 都是内存聚合）。上限 366 天
     * 覆盖跨年对账，前端另有 90 天更严提示。
     */
    static void requireValidRange(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "账期跨度不能超过 366 天");
        }
    }

    private static String csv(String v) {
        // S3/审计 P1-7：统一走 CsvCells——原实现仅防逗号，补引号/换行包裹与公式注入中和
        return com.aicabinet.trade.support.CsvCells.escape(v);
    }

    /** 自由文本列（商户名）：嵌入 PII 脱敏后再转义。 */
    private static String csvText(String v) {
        return com.aicabinet.trade.support.CsvCells.escapeFreeText(v);
    }

    private static long sumScoped(Set<String> deviceIds,
                                  java.util.function.LongSupplier allScope,
                                  java.util.function.LongSupplier scoped) {
        if (deviceIds == null) {
            return allScope.getAsLong();
        }
        if (deviceIds.isEmpty()) {
            return 0;
        }
        return scoped.getAsLong();
    }

    private static class Agg {
        long orderCount;
        long gross;
        long platform;
        long credited;
        long pending;
    }

    static String marginSolidifyLockKey(LocalDate bizDate) {
        return "fund:margin:solidify:" + bizDate;
    }

    static boolean isMerchantCreditedStatus(String status) {
        // §10#67（2026-12-06）：口径收口到 RevenueSplitStatuses.MERCHANT_CREDITED 单源。
        // 原本本清单把 LEDGER_ONLY 算「已入账」，而商户端（MerchantFinanceService /
        // MerchantWorkbenchQueryService 的 PENDING_SPLIT_STATUSES）把同一状态算「待结算」——
        // 同一笔钱两张报表两个含义。LEDGER_ONLY 的权威语义是「仅记账已入钱包」（V382），
        // 「已入账」侧是对的，商户端已随本条移出。
        return RevenueSplitStatuses.MERCHANT_CREDITED.contains(status);
    }

    private FinanceMarginLockDto runWithMarginSolidifyLock(LocalDate day,
                                                           java.util.function.Supplier<FinanceMarginLockDto> action) {
        if (!distributedLockService.tryLock(marginSolidifyLockKey(day), 120, 5)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "毛利快照固化中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(marginSolidifyLockKey(day));
        }
    }
}
