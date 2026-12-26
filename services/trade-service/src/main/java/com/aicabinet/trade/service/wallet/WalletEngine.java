package com.aicabinet.trade.service.wallet;

import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.domain.WalletAccount;
import com.aicabinet.trade.domain.WalletLedger;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.aicabinet.trade.mapper.WalletAccountMapper;
import com.aicabinet.trade.mapper.WalletLedgerMapper;
import com.aicabinet.trade.service.DistributedLockService;
import com.aicabinet.trade.support.ApiMessages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 三域钱包<b>写原语引擎</b>（V388 物理统一后的唯一资金写入口）。
 *
 * <p>把 Merchant/Line/Staff 三个 {@code *WalletService} 里同构的「分布式锁 + 行锁 + 幂等查重 +
 * 余额/冻结增减 + 流水记账」收敛为一份实现，按 {@link WalletDomain}+{@code ownerId} 参数化。
 * 能力差异（商户可用余额扣、补货员余额直扣提现、冻结生命周期仅商户/线长）通过<b>不同方法</b>表达，
 * 而非 {@code if(domain)} 分支——每个域只调用它本就拥有的能力。
 *
 * <p>🔴 锁串由 {@link WalletDomain#lockKey} 逐字沿用统一前的原语，且与各提现服务的
 * {@code runWith*WalletLock} 同一把可重入锁；改串会击穿钱包↔提现互斥 ⇒ 双扣。
 */
@Service
public class WalletEngine {

    private static final Logger log = LoggerFactory.getLogger(WalletEngine.class);

    private final WalletAccountMapper accountMapper;
    private final WalletLedgerMapper ledgerMapper;
    private final MerchantMapper merchantMapper;
    private final DistributedLockService distributedLockService;

    /**
     * 批次B：自注入代理，先抢钱包锁再经代理开事务（原 @Transactional 外层包等锁占连接池）。
     * 橙项A：注入为必填（required=true 为 @Autowired 默认，此处显式写明防误改 optional）；
     * 无代理时 fail-closed——旧实现 tx() 退回 this 会静默绕过事务边界（余额更新与流水
     * 不再原子），手工构造的单测须显式注入 self（见 WalletWithdrawFreezeIdempotencyTest）。
     */
    private WalletEngine self;

    @Autowired(required = true)
    void setSelf(@Lazy WalletEngine self) {
        this.self = self;
    }

    /** 生产装配校验：Spring 生命周期内 self 未注入即启动失败，不带病上线。 */
    @jakarta.annotation.PostConstruct
    void verifySelfInjected() {
        if (self == null) {
            throw new IllegalStateException("WalletEngine 自注入代理未装配，钱包写原语禁止无事务运行");
        }
    }

    private WalletEngine tx() {
        WalletEngine proxy = self;
        if (proxy == null) {
            throw new IllegalStateException("WalletEngine 自注入代理未装配，钱包写原语禁止无事务运行");
        }
        return proxy;
    }

    /**
     * 会改动「冻结占用额」的流水类型：冻结记负、释放/扣款记正 ⇒ 本单占用额 = {@code -Σamount}。
     * 新增任何动冻结的 entryType 必须加进来，否则该单的幂等判据会把占用额算小（多释放）。
     *
     * <p>§05#30（2026-12-06）：清单上收 {@link WalletLedgerEntryTypes#FROZEN_ENTRY_TYPES} 单源，
     * 本类不再手写字面清单。
     */
    private static final Set<String> FROZEN_ENTRY_TYPES = WalletLedgerEntryTypes.FROZEN_ENTRY_TYPES;

    public WalletEngine(WalletAccountMapper accountMapper,
                        WalletLedgerMapper ledgerMapper,
                        MerchantMapper merchantMapper,
                        DistributedLockService distributedLockService) {
        this.accountMapper = accountMapper;
        this.ledgerMapper = ledgerMapper;
        this.merchantMapper = merchantMapper;
        this.distributedLockService = distributedLockService;
    }

    // ==== 建户 / 读 ====

    public WalletAccount ensureAccount(WalletDomain domain, String ownerId) {
        return runWithWalletLock(domain, ownerId, () -> tx().txEnsureAccount(domain, ownerId));
    }

    @Transactional
    public WalletAccount txEnsureAccount(WalletDomain domain, String ownerId) {
        return doEnsureAccount(domain, ownerId);
    }

    /** 只读查询：不自动建户（readOnly 事务防 INSERT 失败）。 */
    @Transactional(readOnly = true)
    public WalletAccount findAccount(WalletDomain domain, String ownerId) {
        return accountMapper.findByOwnerRaw(domain.column(), ownerId);
    }

    @Transactional(readOnly = true)
    public List<WalletAccount> listWallets(WalletDomain domain) {
        return accountMapper.selectList(Wrappers.<WalletAccount>lambdaQuery()
                .eq(WalletAccount::getDomain, domain.column())
                .orderByDesc(WalletAccount::getBalanceCents));
    }

    /** 批次B：钱包列表分页（余额降序），替代全量 listWallets 给运营列表用。 */
    @Transactional(readOnly = true)
    public List<WalletAccount> listWalletsPaged(WalletDomain domain, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        return accountMapper.selectList(Wrappers.<WalletAccount>lambdaQuery()
                .eq(WalletAccount::getDomain, domain.column())
                .orderByDesc(WalletAccount::getBalanceCents)
                .last("LIMIT " + safeSize + " OFFSET " + (safePage * safeSize)));
    }

    @Transactional(readOnly = true)
    public long countWallets(WalletDomain domain) {
        Long n = accountMapper.selectCount(Wrappers.<WalletAccount>lambdaQuery()
                .eq(WalletAccount::getDomain, domain.column()));
        return n == null ? 0L : n;
    }

    @Transactional(readOnly = true)
    public List<WalletLedger> listLedger(WalletDomain domain, String ownerId) {
        return ledgerMapper.listByOwnerOrderByLedgerIdDesc(domain.column(), ownerId);
    }

    @Transactional(readOnly = true)
    public List<WalletLedger> listLedgerByCreatedAtDesc(WalletDomain domain, String ownerId, int limit) {
        return ledgerMapper.listByOwnerOrderByCreatedAtDesc(domain.column(), ownerId, limit);
    }

    /** 域内全量某类流水求和（绝对值口径，[from,to) 左闭右开）——对账/运营汇总用，禁止给单 owner 算账。 */
    @Transactional(readOnly = true)
    public long sumAmountByEntryTypeBetween(WalletDomain domain, String entryType, Instant from, Instant to) {
        return ledgerMapper.sumAmountByEntryTypeBetween(domain.column(), entryType, from, to);
    }

    /** 自某时刻起累计（无上界）——「今日/近 N 日手续费收入」滚动口径。 */
    @Transactional(readOnly = true)
    public long sumAmountByEntryTypeSince(WalletDomain domain, String entryType, Instant since) {
        return ledgerMapper.sumAmountByEntryTypeSince(domain.column(), entryType, since);
    }

    /**
     * 按 (refType, refId) 读已落流水（幂等回放的金额核对用，无则空）。
     *
     * <p>2026-12-15 审查 P1-1：运营调账要区分「同键同额＝重放」与「同键异额＝409」，光靠
     * {@code creditIfAbsent/debitIfAbsent} 的 boolean 判不出金额，必须能读到那条流水。
     */
    @Transactional(readOnly = true)
    public java.util.Optional<WalletLedger> findLedgerByRef(WalletDomain domain, String ownerId,
                                                            String refType, String refId) {
        if (ownerId == null || refType == null || refId == null) {
            return java.util.Optional.empty();
        }
        return ledgerMapper.findByRef(domain.column(), ownerId, refType, refId);
    }

    private WalletAccount doEnsureAccount(WalletDomain domain, String ownerId) {
        WalletAccount account = accountMapper.findByOwnerRaw(domain.column(), ownerId);
        if (account != null) {
            return account;
        }
        account = new WalletAccount();
        account.setDomain(domain.column());
        account.setOwnerId(ownerId);
        account.setBalanceCents(0L);
        account.setFrozenCents(0L);
        account.setUpdatedAt(Instant.now());
        accountMapper.insert(account);
        return account;
    }

    // ==== 入账 ====

    /**
     * 非幂等入账（商户/线长历史口径保留：每次调用都记一笔）。
     * @deprecated 批次B：新调用一律用 {@link #creditIfAbsent} 带幂等键；本入口仅供
     * 历史同 ref 多笔语义的存量调用方，调用方未穷举前不改语义，重复 ref 只告警留痕。
     */
    @Deprecated
    public void credit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                       String refType, String refId, String remark) {
        runWithWalletLock(domain, ownerId, () -> {
            tx().txCredit(domain, ownerId, amountCents, entryType, refType, refId, remark);
            return null;
        });
    }

    @Transactional
    public void txCredit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                       String refType, String refId, String remark) {
        doCredit(domain, ownerId, amountCents, entryType, refType, refId, remark);
    }

    /** 幂等入账：相同 refType+refId 已存在流水则跳过。@return true=本次新入账。 */
    public boolean creditIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                  String refType, String refId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txCreditIfAbsent(domain, ownerId, amountCents, entryType, refType, refId, remark));
    }

    @Transactional
    public boolean txCreditIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                  String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            return false;
        }
        doCredit(domain, ownerId, amountCents, entryType, refType, refId, remark);
        return true;
    }

    private void doCredit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                          String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        warnIfDuplicateRef(domain, ownerId, refType, refId, "credit");
        WalletAccount account = reload(domain, ownerId);
        long balance = value(account.getBalanceCents()) + amountCents;
        persistBalances(domain, ownerId, balance, value(account.getFrozenCents()));
        appendLedger(domain, ownerId, entryType, amountCents,
                new BalanceSnapshot(balance, value(account.getFrozenCents())), refType, refId, remark);
    }

    // ==== 扣款 ====

    /**
     * 非幂等扣款（可用余额校验）。
     * @deprecated 批次B：新调用一律用 {@link #debitIfAbsent} 带幂等键；存量语义保留，重复 ref 只告警。
     */
    @Deprecated
    public void debit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                      String refType, String refId, String remark) {
        runWithWalletLock(domain, ownerId, () -> {
            tx().txDebit(domain, ownerId, amountCents, entryType, refType, refId, remark);
            return null;
        });
    }

    @Transactional
    public void txDebit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                      String refType, String refId, String remark) {
        doDebit(domain, ownerId, amountCents, entryType, refType, refId, remark);
    }

    /** 幂等扣款（可用余额校验）。@return true=本次新扣款。 */
    public boolean debitIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                 String refType, String refId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txDebitIfAbsent(domain, ownerId, amountCents, entryType, refType, refId, remark));
    }

    @Transactional
    public boolean txDebitIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                 String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            return false;
        }
        doDebit(domain, ownerId, amountCents, entryType, refType, refId, remark);
        return true;
    }

    /**
     * 幂等扣款且<b>允许扣成负数挂账</b>（2026-10-14 拍板口径：日扣费/佣金冲正/租赁计费/
     * 押金负扣允许欠费挂账）：无余额校验、无冻结闸，refType+refId 查重防重复扣。
     *
     * <p>WA-060（2026-11-29 审计）：冻结闸曾被加进本<b>共享负向挂账原语</b>，令提现冻结窗口内
     * 商户日费漏收且当日不补（DAILY_FEE catch 后不补扣）、佣金冲正/租赁计费被静默挡死——共享原语
     * 改动必须全调用方披露。冻结保护收敛到：冲正专用 {@link #reverseCreditAllowNegativeIfPresent}
     * 与扣回专用 {@link #debitIfAbsentGuarded}（均以 {@link WalletMutationOutcome#FROZEN_DEFERRED}
     * 表达撞冻结，不动账不抛异常——异常穿事务代理即 rollback-only，复核 2026-11-29）。
     * @return true=本次新扣款。
     */
    public boolean debitIfAbsentAllowNegative(WalletDomain domain, String ownerId, long amountCents,
                                              String entryType, String refType, String refId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txDebitIfAbsentAllowNegative(domain, ownerId, amountCents, entryType, refType, refId, remark));
    }

    @Transactional
    public boolean txDebitIfAbsentAllowNegative(WalletDomain domain, String ownerId, long amountCents,
                                              String entryType, String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            return false;
        }
        WalletAccount account = reload(domain, ownerId);
        long frozen = value(account.getFrozenCents());
        long balance = value(account.getBalanceCents()) - amountCents;
        persistBalances(domain, ownerId, balance, frozen);
        appendLedger(domain, ownerId, entryType, -amountCents,
                new BalanceSnapshot(balance, frozen), refType, refId, remark);
        return true;
    }

    private void doDebit(WalletDomain domain, String ownerId, long amountCents, String entryType,
                         String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        warnIfDuplicateRef(domain, ownerId, refType, refId, "debit");
        WalletAccount account = reload(domain, ownerId);
        long available = value(account.getBalanceCents()) - value(account.getFrozenCents());
        if (available < amountCents) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足");
        }
        long balance = value(account.getBalanceCents()) - amountCents;
        persistBalances(domain, ownerId, balance, value(account.getFrozenCents()));
        appendLedger(domain, ownerId, entryType, -amountCents,
                new BalanceSnapshot(balance, value(account.getFrozenCents())), refType, refId, remark);
    }

    /**
     * 标记线下打款出账（补货员提现）：按<b>余额</b>（非可用额，无冻结）校验，不足即失败——
     * 对齐「没存钱就会提现失败」口径。幂等 refType+refId 查重。@return true=本次新出账。
     */
    public boolean payoutIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                  String refType, String refId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txPayoutIfAbsent(domain, ownerId, amountCents, entryType, refType, refId, remark));
    }

    @Transactional
    public boolean txPayoutIfAbsent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                  String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            return false;
        }
        WalletAccount account = reload(domain, ownerId);
        if (value(account.getBalanceCents()) < amountCents) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "余额不足，提现失败");
        }
        long balance = value(account.getBalanceCents()) - amountCents;
        long frozen = value(account.getFrozenCents());
        persistBalances(domain, ownerId, balance, frozen);
        appendLedger(domain, ownerId, entryType, -amountCents,
                new BalanceSnapshot(balance, frozen), refType, refId, remark);
        return true;
    }

    /** 幂等冲正入账：仅当原始 ref 流水存在、且冲正 ref 未记过时，按可用余额扣回。 */
    public boolean reverseCreditIfPresent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                          String reverseRefType, String reverseRefId,
                                          String originalRefType, String originalRefId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txReverseCreditIfPresent(domain, ownerId, amountCents, entryType, reverseRefType, reverseRefId, originalRefType, originalRefId, remark));
    }

    @Transactional
    public boolean txReverseCreditIfPresent(WalletDomain domain, String ownerId, long amountCents, String entryType,
                                          String reverseRefType, String reverseRefId,
                                          String originalRefType, String originalRefId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, reverseRefType, reverseRefId);
        requireRefWithinColumn(null, originalRefType, originalRefId);
        if (originalRefType == null || originalRefId == null
                || ledgerMapper.findByRef(domain.column(), ownerId, originalRefType, originalRefId).isEmpty()) {
            return false;
        }
        if (reverseRefType != null && reverseRefId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, reverseRefType, reverseRefId).isPresent()) {
            return false;
        }
        doDebit(domain, ownerId, amountCents, entryType, reverseRefType, reverseRefId, remark);
        return true;
    }

    /**
     * AU-181（2026-10-18 批次 5）：与 {@link #reverseCreditIfPresent} 同构的「允许扣成负数」冲正——
     * 全额退款 void 链的分账冲正（doVoidSplitOnFullRefund → reverseWalletCredit）此前走
     * {@code doDebit} 的 412 余额闸 ⇒ 余额已提空/为负的商户退款 finalize 永久回滚、split 永不
     * VOIDED（T4 当年只给了 clawbackWalletDelta 旁路，本条是被漏改的同族路径）。
     * 冲正语义保留：原 ref 流水不存在不冲、冲正 ref 已记不冲（幂等不变）。
     *
     * <p>🔴 冻结闸保留（扣回类不得击穿提现冻结）。WA-061 复核版（2026-11-29）：撞冻结
     * <b>不再抛任何异常</b>（抛了就穿事务代理边界 ⇒ rollback-only ⇒ 外层 catch 照样回滚），
     * 由 {@code RevenueSplitService.reverseWalletCredit} 捕获后落人工跟进 + 告警，退款 finalize 继续。
     */
    public WalletMutationOutcome reverseCreditAllowNegativeIfPresent(WalletDomain domain, String ownerId, long amountCents,
                                                       String entryType, String reverseRefType,
                                                       String reverseRefId, String originalRefType,
                                                       String originalRefId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txReverseCreditAllowNegativeIfPresent(domain, ownerId, amountCents, entryType, reverseRefType, reverseRefId, originalRefType, originalRefId, remark));
    }

    @Transactional
    public WalletMutationOutcome txReverseCreditAllowNegativeIfPresent(WalletDomain domain, String ownerId, long amountCents,
                                                       String entryType, String reverseRefType,
                                                       String reverseRefId, String originalRefType,
                                                       String originalRefId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, reverseRefType, reverseRefId);
        requireRefWithinColumn(null, originalRefType, originalRefId);
        if (originalRefType == null || originalRefId == null
                || ledgerMapper.findByRef(domain.column(), ownerId, originalRefType, originalRefId).isEmpty()) {
            return WalletMutationOutcome.IDEMPOTENT_SKIP;
        }
        if (reverseRefType != null && reverseRefId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, reverseRefType, reverseRefId).isPresent()) {
            return WalletMutationOutcome.IDEMPOTENT_SKIP;
        }
        WalletAccount account = reload(domain, ownerId);
        long frozen = value(account.getFrozenCents());
        // 🔴 WA-061 复核版（2026-11-29）：冻结预检<b>内联在锁内</b>、以返回值表达分歧——
        //    绝不在 @Transactional 方法内抛异常（穿代理边界即 rollback-only，外层 catch 救不回）。
        //    撞冻结 = 未动账 + FROZEN_DEFERRED，调用方转人工（failureReason + 告警）。
        if (value(account.getBalanceCents()) - amountCents < frozen) {
            return WalletMutationOutcome.FROZEN_DEFERRED;
        }
        long balance = value(account.getBalanceCents()) - amountCents;
        persistBalances(domain, ownerId, balance, frozen);
        appendLedger(domain, ownerId, entryType, -amountCents,
                new BalanceSnapshot(balance, frozen), reverseRefType, reverseRefId, remark);
        return WalletMutationOutcome.APPLIED;
    }

    /**
     * 幂等扣减且<b>带冻结预检</b>（WA-060 复核版）：部分退差额冲正等「扣回类」动作专用——
     * 与 {@link #debitIfAbsentAllowNegative} 同构，但扣后余额将击穿提现冻结时<b>不动账</b>，
     * 返回 {@link WalletMutationOutcome#FROZEN_DEFERRED} 交调用方转人工。
     * 日扣费/佣金/租赁等挂账原语继续用 {@code debitIfAbsentAllowNegative}（无闸，2026-10-14 拍板）。
     */
    public WalletMutationOutcome debitIfAbsentGuarded(WalletDomain domain, String ownerId, long amountCents,
                                                      String entryType, String refType, String refId, String remark) {
        return runWithWalletLock(domain, ownerId, () -> tx().txDebitIfAbsentGuarded(domain, ownerId, amountCents, entryType, refType, refId, remark));
    }

    @Transactional
    public WalletMutationOutcome txDebitIfAbsentGuarded(WalletDomain domain, String ownerId, long amountCents,
                                                      String entryType, String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(entryType, refType, refId);
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            return WalletMutationOutcome.IDEMPOTENT_SKIP;
        }
        WalletAccount account = reload(domain, ownerId);
        long frozen = value(account.getFrozenCents());
        if (value(account.getBalanceCents()) - amountCents < frozen) {
            return WalletMutationOutcome.FROZEN_DEFERRED;
        }
        long balance = value(account.getBalanceCents()) - amountCents;
        persistBalances(domain, ownerId, balance, frozen);
        appendLedger(domain, ownerId, entryType, -amountCents,
                new BalanceSnapshot(balance, frozen), refType, refId, remark);
        return WalletMutationOutcome.APPLIED;
    }

    /** 某业务动作实际扣减金额（分，正数），无流水返回 0（展示口径 F-5）。 */
    @Transactional(readOnly = true)
    public long debitedCentsByRef(WalletDomain domain, String ownerId, String refType, String refId) {
        if (ownerId == null || refType == null || refId == null) {
            return 0L;
        }
        return ledgerMapper.findByRef(domain.column(), ownerId, refType, refId)
                .map(ledger -> {
                    long amount = value(ledger.getAmountCents());
                    return amount < 0L ? -amount : 0L;
                })
                .orElse(0L);
    }

    // ==== 提现冻结生命周期（仅商户/线长调用）====

    public void freezeForWithdraw(WalletDomain domain, String ownerId, long amountCents,
                                  String refType, String refId, String remark) {
        runWithWalletLock(domain, ownerId, () -> {
            tx().txFreezeForWithdraw(domain, ownerId, amountCents, refType, refId, remark);
            return null;
        });
    }

    @Transactional
    public void txFreezeForWithdraw(WalletDomain domain, String ownerId, long amountCents,
                                  String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(null, refType, refId);
        WalletAccount account = reload(domain, ownerId);
        long available = value(account.getBalanceCents()) - value(account.getFrozenCents());
        if (available < amountCents) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "可用余额不足");
        }
        long frozen = value(account.getFrozenCents()) + amountCents;
        persistBalances(domain, ownerId, value(account.getBalanceCents()), frozen);
        appendLedger(domain, ownerId, "WITHDRAW_FREEZE", -amountCents,
                new BalanceSnapshot(value(account.getBalanceCents()), frozen), refType, refId, remark);
    }

    /**
     * 释放提现冻结。<b>同一 ref 幂等</b>，且只释放本单仍占用的部分。
     *
     * <p>MA-262（R23Q-01，P1）：原实现是「账户冻结合计 ≥ 金额就减一次」，不带任何 ref 判据 ——
     * 打款失败（{@code finalizePayout} 落 FAILED）已经释放过一次，运营再点「打款失败取消」
     * （{@code cancelFailed}）又释放一次：本单冻结被清空后，第二次减掉的是<b>别的在途单</b>的
     * 冻结额；那张单后续打款成功走 {@code consumeFrozenSplit} 时冻结已不足 ⇒ 事务回滚，
     * 而渠道钱已经出账（「钱出账、余额未扣」）。单据状态挡不住这类重复（FAILED 不区分是否已释放）。
     *
     * <p>判据改为流水自证：{@code held = -(Σ WITHDRAW_FREEZE/RELEASE/PAID/FEE 金额)}，
     * {@code held<=0} ⇒ 已释放或已消费，直接空转（记 info，不再动账户）；{@code 0<held<金额}
     * ⇒ 只释放 {@code held}（历史脏数据下不stranded、也不越界吃别单）。
     * 无任何相关流水（{@code held} 不可判）时退回旧口径并留 warn —— 老单据/迁移前数据没有
     * 冻结流水，此时按账户级判定是唯一可行口径。
     *
     * <p>🔴 MA-313：{@code held} 必须在**拿到账户行锁之后**才读。这把 Redis 锁是在本方法内取、
     * {@code finally} 里放，而事务提交发生在方法返回**之后** ⇒ 解锁早于提交；并发同 ref 的两个请求
     * 都先读流水时，第二个读到的是第一个尚未提交的旧值（它的 RELEASE 不可见），夹取形同失效，
     * 仍会把别的在途单的冻结释放掉——正是本方法要修的 MA-262 形态在并发下复活。
     * 提现冻结流水按 V388 被 {@code uk_wallet_ledger_ref} 显式排除（一 ref 多行），DB 唯一键**不兜**这一类，
     * 所以顺序本身就是判据，不得调换。
     */
    public void releaseFrozen(WalletDomain domain, String ownerId, long amountCents,
                              String refType, String refId, String remark) {
        runWithWalletLock(domain, ownerId, () -> {
            tx().txReleaseFrozen(domain, ownerId, amountCents, refType, refId, remark);
            return null;
        });
    }

    @Transactional
    public void txReleaseFrozen(WalletDomain domain, String ownerId, long amountCents,
                              String refType, String refId, String remark) {
        requirePositive(amountCents);
        requireRefWithinColumn(null, refType, refId);
        WalletAccount account = reload(domain, ownerId);
        Long held = heldFrozenCents(domain, ownerId, refType, refId);
        if (held != null && held <= 0L) {
            log.info("release skipped (freeze already released/consumed) domain={} owner={} ref={}/{} amount={}",
                    domain, ownerId, refType, refId, amountCents);
            return;
        }
        long release = held == null ? amountCents : Math.min(held, amountCents);
        if (release < amountCents) {
            log.warn("release clamped to held freeze domain={} owner={} ref={}/{} request={} held={}",
                    domain, ownerId, refType, refId, amountCents, held);
        }
        if (value(account.getFrozenCents()) < release) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "冻结金额不足");
        }
        long frozen = value(account.getFrozenCents()) - release;
        persistBalances(domain, ownerId, value(account.getBalanceCents()), frozen);
        appendLedger(domain, ownerId, "WITHDRAW_RELEASE", release,
                new BalanceSnapshot(value(account.getBalanceCents()), frozen), refType, refId, remark);
    }

    public void consumeFrozen(WalletDomain domain, String ownerId, long amountCents,
                              String refType, String refId, String remark) {
        consumeFrozenSplit(domain, ownerId, amountCents, 0L, refType, refId, remark);
    }

    /**
     * V308 拆分记账：余额与冻结合计只扣一次 {@code net+fee}（与扣毛额等价），流水拆
     * {@code WITHDRAW_PAID -net} + {@code WITHDRAW_FEE -fee}，两行相加==毛额。
     * {@code fee=0} 时只记一行（行为等同拆分前）。
     */
    public void consumeFrozenSplit(WalletDomain domain, String ownerId, long netCents, long feeCents,
                                   String refType, String refId, String remark) {
        runWithWalletLock(domain, ownerId, () -> {
            tx().txConsumeFrozenSplit(domain, ownerId, netCents, feeCents, refType, refId, remark);
            return null;
        });
    }

    @Transactional
    public void txConsumeFrozenSplit(WalletDomain domain, String ownerId, long netCents, long feeCents,
                                   String refType, String refId, String remark) {
        long net = Math.max(0L, netCents);
        long fee = Math.max(0L, feeCents);
        long gross = net + fee;
        if (gross < 0L) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "提现金额不合法");
        }
        requirePositive(gross);
        // MA-262 另一半：账户冻结合计够 ≠ **本单**冻结够。本单冻结被别处释放/被吃后，
        // 只判合计会扣掉别的在途单的冻结额 ⇒ 那张单打款成功时回滚（钱已出账、余额未扣）。
        // 有冻结流水时按 ref 判：本单占用不足即拒付，把资损挡在渠道调用之前。
        // 🔴 MA-313：与 releaseFrozen 同纪律——行锁先于 held 读，否则并发下读到的是别人未提交的旧值。
        WalletAccount account = reload(domain, ownerId);
        Long held = heldFrozenCents(domain, ownerId, refType, refId);
        if (held != null && held < gross) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "本单冻结不足：可扣 " + held + " 分 < 应付 " + gross + " 分");
        }
        // 2026-12-03：仅校验冻结额（held + frozen >= gross），不再以 balance < gross 阻断——
        // WA-060 明确放开日扣费/押金扣款/线长佣金冲回的无冻结闸负扣（debitIfAbsentAllowNegative），
        // 在途提现期间挂账扣费可令 balance < frozen；若此处拦 balance < gross，外部真实打款成功后的
        // 收尾事务会被 412 回滚（「钱出账、钱包未扣」）。消费冻结后 balance 允许落负以体现欠费挂账。
        if (value(account.getFrozenCents()) < gross) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "冻结金额不足");
        }
        long balance = value(account.getBalanceCents()) - gross;
        long frozen = value(account.getFrozenCents()) - gross;
        persistBalances(domain, ownerId, balance, frozen);
        if (net > 0L) {
            appendLedger(domain, ownerId, "WITHDRAW_PAID", -net,
                    new BalanceSnapshot(balance + fee, frozen + fee), refType, refId, remark);
        }
        if (fee > 0L) {
            appendLedger(domain, ownerId, "WITHDRAW_FEE", -fee,
                    new BalanceSnapshot(balance, frozen), refType, refId, remark);
        }
    }

    // ==== 内部原语 ====

    private WalletAccount reload(WalletDomain domain, String ownerId) {
        doEnsureAccount(domain, ownerId);
        return accountMapper.findByOwnerForUpdate(domain.column(), ownerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "钱包不存在"));
    }

    private void persistBalances(WalletDomain domain, String ownerId, long balanceCents, long frozenCents) {
        accountMapper.updateBalances(domain.column(), ownerId, balanceCents, frozenCents, Instant.now());
    }

    /**
     * 该 ref 在冻结账上**仍被占用**的金额（分）；{@code null} = 无法判定（无 ref 或缺冻结流水）。
     *
     * <p>用流水自证而不是单据状态：提现单据的 FAILED 不区分「冻结已释放」（打款失败即释放）
     * 与「冻结仍在」（重试打款重新冻结后又失败），靠状态判重必然漏。冻结账是唯一事实源。
     * 无任何相关流水时返回 null 让调用方退回账户级旧口径（老单据/迁移前数据没有冻结流水）。
     *
     * <p>🔴 三类流水必须**分别**算，不能合并成一个 {@code Σamount}：{@code amount_cents} 记的是
     * **余额**方向（负=出账），而冻结方向不同——FREEZE 负记但冻结 +、RELEASE 正记且冻结 -、
     * PAID/FEE 负记且冻结 -。真库实例（ref=1：FREEZE -1000 / PAID -994 / FEE -6，frozen_after
     * 最终 0）若按 {@code -Σamount} 会得出「仍占用 2000」，恰恰是「多释放吃别人冻结」的方向。
     */
    private Long heldFrozenCents(WalletDomain domain, String ownerId, String refType, String refId) {
        if (refType == null || refId == null) {
            return null;
        }
        List<WalletLedger> rows = ledgerMapper.listByRefAndEntryTypes(
                domain.column(), ownerId, refType, refId, FROZEN_ENTRY_TYPES);
        if (rows.isEmpty()) {
            return null;
        }
        long frozen = 0L;
        long released = 0L;
        long consumed = 0L;
        for (WalletLedger row : rows) {
            long amount = row.getAmountCents() == null ? 0L : Math.abs(row.getAmountCents());
            String type = row.getEntryType();
            if (WalletLedgerEntryTypes.WITHDRAW_FREEZE.equals(type)) {
                frozen += amount;
            } else if (WalletLedgerEntryTypes.WITHDRAW_RELEASE.equals(type)) {
                released += amount;
            } else {
                // WITHDRAW_PAID / WITHDRAW_FEE：渠道已付，冻结同样被消耗
                consumed += amount;
            }
        }
        return Math.max(0L, frozen - released - consumed);
    }

    /** 流水列宽（wallet_ledger）：ref_type/entry_type 32、ref_id 64。 */
    static final int MAX_REF_TYPE_CHARS = 32;
    static final int MAX_REF_ID_CHARS = 64;
    static final int MAX_ENTRY_TYPE_CHARS = 32;

    /**
     * 幂等键列宽校验（第10轮批次2）：查重按全长 ref、落库此前截断 64/32——
     * 超长 ref 两次调用查重都查不到截断行，幂等失效可双入账/双扣；且不同
     * 超长 ref 截断后可能撞同一行。超长直接抛错（调用方须只用不可变业务元素
     * 拼短键，如单号/会话号，禁止把原因/时间戳拼进 ref），不静默截断。
     * 校验在 appendLedger 收口：所有写路径都经此落流水，抛错使同事务余额
     * 变更一并回滚（fail-closed）。
     */
    static void requireRefWithinColumn(String entryType, String refType, String refId) {
        requireWithinColumn("entryType", entryType, MAX_ENTRY_TYPE_CHARS);
        requireWithinColumn("refType", refType, MAX_REF_TYPE_CHARS);
        requireWithinColumn("refId", refId, MAX_REF_ID_CHARS);
    }

    private static void requireWithinColumn(String field, String value, int maxChars) {
        if (value != null && value.trim().length() > maxChars) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    field + " 超过 " + maxChars + " 字符上限（实际 " + value.trim().length()
                            + "），幂等键只允许不可变业务元素拼短键，禁止截断落库");
        }
    }

    private void appendLedger(WalletDomain domain, String ownerId, String entryType, long amountCents,
                              BalanceSnapshot snapshot, String refType, String refId, String remark) {
        requireRefWithinColumn(entryType, refType, refId);
        WalletLedger ledger = new WalletLedger();
        ledger.setDomain(domain.column());
        ledger.setOwnerId(ownerId);
        ledger.setEntryType(trim(entryType, 32));
        ledger.setAmountCents(amountCents);
        ledger.setBalanceAfter(snapshot.balanceAfter());
        ledger.setFrozenAfter(snapshot.frozenAfter());
        ledger.setOwnerSnapshotName(resolveSnapshotName(domain, ownerId));
        ledger.setRefType(trim(refType, 32));
        ledger.setRefId(trim(refId, 64));
        ledger.setRemark(trim(remark, 255));
        ledger.setCreatedAt(Instant.now());
        ledgerMapper.insert(ledger);
    }

    /** 仅商户域承接旧 merchant_name 快照（V241），线长/补货员为 NULL。 */
    private String resolveSnapshotName(WalletDomain domain, String ownerId) {
        if (domain != WalletDomain.MERCHANT) {
            return null;
        }
        Merchant merchant = merchantMapper.selectById(ownerId);
        return merchant == null ? null : merchant.getMerchantName();
    }

    private <T> T runWithWalletLock(WalletDomain domain, String ownerId, Supplier<T> action) {
        String key = domain.lockKey(ownerId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "钱包处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            // 资金路径的原始异常报文（MyBatis 会把 mapper 名/SQL/SQLSTATE 写进 message）不得当客户端可见 reason，
            // 详情只进日志；状态码仍是 500，话术由 GlobalExceptionHandler 统一给追踪号。
            log.error("wallet action failed domain={} owner={}", domain, ownerId, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, ApiMessages.INTERNAL_ERROR, e);
        } finally {
            distributedLockService.unlock(key);
        }
    }

    private record BalanceSnapshot(long balanceAfter, long frozenAfter) {}

    /** 批次B：非幂等入口重复 ref 告警（不改语义），供收口存量调用方时取证。 */
    private void warnIfDuplicateRef(WalletDomain domain, String ownerId,
                                    String refType, String refId, String op) {
        if (refType != null && refId != null
                && ledgerMapper.findByRef(domain.column(), ownerId, refType, refId).isPresent()) {
            log.warn("non-idempotent wallet {} with duplicate ref domain={} owner={} ref={}/{}"
                    + " - migrate caller to IfAbsent variant", op, domain, ownerId, refType, refId);
        }
    }

    private static void requirePositive(long amountCents) {
        if (amountCents <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "金额必须大于 0");
        }
    }

    private static long value(Long v) {
        return v == null ? 0L : v;
    }

    private static String trim(String v, int maxLen) {
        if (v == null) {
            return null;
        }
        String t = v.trim();
        if (t.isEmpty()) {
            return null;
        }
        return t.length() > maxLen ? t.substring(0, maxLen) : t;
    }
}
