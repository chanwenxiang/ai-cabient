package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.LineManager;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.domain.PayoutAccountStatus;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.LineManagerMapper;
import com.aicabinet.trade.mapper.LineWithdrawRequestMapper;
import com.aicabinet.trade.mapper.MerchantWithdrawRequestMapper;
import com.aicabinet.trade.mapper.PayoutAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.payout.PayoutChannel;
import com.aicabinet.trade.payout.PayoutChannelRegistry;
import com.aicabinet.trade.payout.PayoutConstants;
import com.aicabinet.trade.payout.PayoutFieldCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 收款账户管理：新增/查询/设默认/停用。
 *
 * <p>🔴 <b>三条铁律</b>（改本类前先看）：
 * <ol>
 *   <li><b>明文只进不出</b>：写入时加密、返回时只给掩码。唯一解密出口是
 *       {@link #resolveForPayout}，仅供发起打款时使用。</li>
 *   <li><b>默认账户唯一</b>：由 {@code uk_payout_account_default} 部分唯一索引保证，
 *       本类通过 {@link PayoutAccountMapper#switchDefault} 做常态路径。</li>
 *   <li><b>停用拦打款</b>（2026-12-02 口径变更，用户拍板）：停用既拦「新申请」，也拦「历史单
 *       打款」——两条提现链在 markPaying 后校验 {@code isActive()}，停用走失败落账（FAILED+解冻）。
 *       原口径「停用不影响历史，照常打款」已废止；本类不再承担该校验，调用方负责。</li>
 * </ol>
 */
@Service
public class PayoutAccountService {

    private static final Logger log = LoggerFactory.getLogger(PayoutAccountService.class);

    /** 微信/支付宝个人收款账号：微信为数字；支付宝支持 2088 UID 或 OpenID。 */
    private static final Pattern ACCOUNT_NO_RE = Pattern.compile("^[0-9]{6,32}$");
    private static final Pattern ALIPAY_USER_ID_RE = Pattern.compile("^2088[0-9]{12}$");
    private static final Pattern ALIPAY_OPEN_ID_RE = Pattern.compile("^(?=.*[A-Za-z_-])[A-Za-z0-9_-]{16,128}$");

    private final PayoutAccountMapper accountMapper;
    private final PayoutFieldCipher cipher;
    private final PayoutChannelRegistry channelRegistry;
    /** V308：跨主体额度统计（商户侧 + 线长侧共用渠道池）。 */
    private final MerchantWithdrawRequestMapper withdrawMapper;
    private final LineWithdrawRequestMapper lineWithdrawMapper;
    /** CB-066：LINE_MANAGER 主体「持有人=实名本人」一致性守卫用的两张表。 */
    private final LineManagerMapper lineManagerMapper;
    private final UserInfoMapper userInfoMapper;

    public PayoutAccountService(PayoutAccountMapper accountMapper,
                                PayoutFieldCipher cipher,
                                PayoutChannelRegistry channelRegistry,
                                MerchantWithdrawRequestMapper withdrawMapper,
                                LineWithdrawRequestMapper lineWithdrawMapper,
                                LineManagerMapper lineManagerMapper,
                                UserInfoMapper userInfoMapper) {
        this.accountMapper = accountMapper;
        this.cipher = cipher;
        this.channelRegistry = channelRegistry;
        this.withdrawMapper = withdrawMapper;
        this.lineWithdrawMapper = lineWithdrawMapper;
        this.lineManagerMapper = lineManagerMapper;
        this.userInfoMapper = userInfoMapper;
    }

    /**
     * 新增收款账户。
     *
     * @param accountNo 明文账号，<b>方法内立即加密，调用方不得再持有明文</b>
     */
    @Transactional
    public PayoutAccount create(String ownerType, String ownerId,
                                String accountType, String channel, String accountName,
                                String accountNo, boolean asDefault, Long operatorId) {
        validateOwner(ownerType, ownerId);
        requirePersonalAccount(accountType);
        requireRegisteredChannel(channel);
        validateFields(channel, accountName, accountNo);
        requireHolderMatchesRealName(ownerType, ownerId, accountName);

        PayoutAccount account = new PayoutAccount();
        account.setOwnerType(ownerType);
        account.setOwnerId(ownerId.trim());
        account.setAccountType(accountType);
        account.setChannel(channel);
        account.setAccountName(accountName.trim());
        account.setAccountNo(cipher.encrypt(accountNo.trim(), aadOf(ownerType, ownerId, channel, accountType)));
        account.setAccountNoMask(cipher.mask(accountNo.trim()));
        account.setStatus(PayoutAccountStatus.ACTIVE);
        account.setVersion(0);
        account.setCreatedBy(operatorId);
        account.setCreatedAt(Instant.now());
        account.setUpdatedAt(Instant.now());
        // 首个账户强制为默认：否则主体永远没有默认账户，提现会在申请时找不到收款方
        boolean shouldBeDefault = asDefault
                || accountMapper.findActiveByOwner(ownerType, ownerId).isEmpty();
        // 先非默认插入再 switchDefault 原子切换，避免与既有默认撞部分唯一索引。
        account.setIsDefault(false);
        accountMapper.insert(account);

        if (shouldBeDefault) {
            accountMapper.switchDefault(ownerType, ownerId, accountType, account.getAccountId());
            account.setIsDefault(true);
        }
        // 🔴 日志只记 accountId + mask，绝不记明文账号
        log.info("payout account created: accountId={}, ownerType={}, ownerId={}, type={}, channel={}, mask={}",
                account.getAccountId(), ownerType, ownerId, accountType, channel, account.getAccountNoMask());
        return account;
    }

    public List<PayoutAccount> listByOwner(String ownerType, String ownerId) {
        validateOwner(ownerType, ownerId);
        return accountMapper.findByOwner(ownerType, ownerId);
    }

    /** 设为该主体该类型的默认账户。 */
    @Transactional
    public void setDefault(String ownerType, String ownerId, long accountId) {
        PayoutAccount account = requireOwned(ownerType, ownerId, accountId);
        if (!account.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已停用的账户不能设为默认");
        }
        accountMapper.switchDefault(ownerType, ownerId, account.getAccountType(), accountId);
    }

    /**
     * 停用账户。
     *
     * <p><b>不做物理删除</b>：历史提现单靠快照展示收款方，删账户会让已打款记录失去可追溯性。
     *
     * <p>整行 {@code updateById} 不带版本条件：{@code payout_account.version} 目前是预留列
     * （见 {@link com.aicabinet.trade.domain.PayoutAccount}）。现有写入口只有「新建 / 设默认 /
     * 停用」，没有并发改同一账户资料的路径；{@code switchDefault} 只更新 ACTIVE 行，
     * 停用与设默认交错时最坏是默认标记短暂指向停用账户，提现申请会被 {@code resolveForApply}
     * 的 ACTIVE 校验拦下，不动钱。新增「编辑账户」入口时须连同版本条件一起接。
     */
    @Transactional
    public void disable(String ownerType, String ownerId, long accountId, Long operatorId) {
        PayoutAccount account = requireOwned(ownerType, ownerId, accountId);
        boolean wasDefault = Boolean.TRUE.equals(account.getIsDefault());
        Instant now = Instant.now();
        account.setStatus(PayoutAccountStatus.DISABLED);
        account.setIsDefault(false);
        account.setUpdatedAt(now);
        account.setReviewedBy(operatorId);
        accountMapper.updateById(account);
        if (wasDefault) {
            // 默认账户停用后同事务回落到最早的可用账户，避免主体无默认、
            // 提现申请被迫走隐式兜底或直接失败（默认回落显式化）。
            accountMapper.findActiveByOwner(ownerType, ownerId).stream()
                    .filter(a -> account.getAccountType().equals(a.getAccountType()))
                    .findFirst()
                    .ifPresent(next -> accountMapper.switchDefault(
                            ownerType, ownerId, account.getAccountType(), next.getAccountId()));
        }
        log.info("payout account disabled: accountId={}, ownerType={}, ownerId={}, operator={}",
                accountId, ownerType, ownerId, operatorId);
    }

    /**
     * 取提现申请该用的收款账户：指定则用指定的，否则用默认账户。
     *
     * <p>🔴 本方法<b>不解密</b>，返回的是含密文的实体 —— 上层需要的是掩码快照。
     * 真正打款走 {@link #resolveForPayout}。
     */
    public PayoutAccount resolveForApply(String ownerType, String ownerId, Long accountId) {
        PayoutAccount account = accountId == null
                ? accountMapper.findDefault(ownerType, ownerId)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                                "未配置收款账户，请先在「收款账户」中配置微信/支付宝个人账户后再提现"))
                : requireOwned(ownerType, ownerId, accountId);

        if (!account.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "所选收款账户已停用，请另选一个");
        }
        // 通道自洽性：选 WECHAT 却配了对公税号账户 ⇒ 打款必失败，早拦
        PayoutChannel channel = channelRegistry.find(account.getChannel()).orElse(null);
        if (channel == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "收款账户的打款通道未注册：" + account.getChannel());
        }
        if (PayoutConstants.isCompany(account.getAccountType())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "对公收款账户已停用，请改用个人微信/支付宝账户");
        }
        return account;
    }

    /**
     * 取<b>含明文账号</b>的账户，仅供发起打款。
     *
     * <p>🔴 调用方禁止把返回值打进日志/返回给前端/落审计日志。
     * 这是全系统唯一允许解密的地方。
     */
    public ResolvedPayee resolveForPayout(PayoutAccount account) {
        ResolvedPayee payee = new ResolvedPayee();
        payee.accountId = account.getAccountId();
        payee.accountType = account.getAccountType();
        payee.accountName = account.getAccountName();
        payee.channel = account.getChannel();
        payee.accountNoMask = account.getAccountNoMask();
        payee.accountNoPlain = cipher.decrypt(account.getAccountNo(),
                aadOf(account.getOwnerType(), account.getOwnerId(), account.getChannel(), account.getAccountType()));
        return payee;
    }

    /**
     * 渠道幂等键：{@code <prefix><requestId 零填充 10 位>}，例如 {@code MW0000000042}。
     *
     * <p>只由不变业务要素构成（lessons #97/#225）：{@code requestId} 是提现单主键，
     * 同一单据的每次重试得到同一个键，不同单据天然不同。<b>不得</b>再拼随机/时间后缀——
     * 那会让重试换键，渠道侧无法识别为同一笔出款。建单时仍应把键落库（{@code idem_key}）
     * 以便审计与重放。
     *
     * <p>🔴 <b>形态由渠道契约决定，不是审美</b>：微信「商家转账」的 {@code out_bill_no}
     * 只接受 <b>数字 / 大小写字母、6–32 位</b>（官方 4012716434）。旧实现 {@code MW:42} 含冒号，
     * 2026-11-23 复核时确认为「真打款 100% PARAM_ERROR」的隐性阻断——幂等键就是要<b>原样</b>
     * 当渠道单号用（铁律：绝不换单号重试），所以键本身必须生成成渠道可用形态，
     * 而不是发送前临时清洗（清洗后回调 {@code out_bill_no} 反查不回 {@code idem_key}）。
     * 零填充还顺带保证 6 位下限（requestId 很小时 {@code MW42} 只有 4 位）。
     */
    public static String newIdemKey(String prefix, long requestId) {
        return prefix + String.format("%010d", requestId);
    }

    /** 渠道单号形态校验（微信 out_bill_no 规则，判据本体在 {@link PayoutConstants}，供通道侧 fail-closed 前置校验）。 */
    public static boolean isChannelSafeBillNo(String value) {
        return PayoutConstants.isChannelSafeBillNo(value);
    }

    /**
     * V308：某收款账户在 {@code since} 之后已占用的当日额度（分）—— <b>跨商户与线长两侧</b>。
     *
     * <p>🔴 <b>为什么要跨主体</b>：微信「单用户单日 ¥2000」限制的是
     * <b>单商户号向同一用户</b>的转账总额。线长与商户是<b>不同主体、不同收款账户</b>，
     * 各查各的不会漏。但若<b>同一收款账户</b>被两个主体共用（运营配错、或
     * 线长账户与商户账户指向同一人），只查单侧就会漏算 ⇒ 绕过限额。
     * 故这里<b>按账户</b>聚合而非按主体。
     *
     * <p>口径与两张表的 {@code sumAmountByPayeeSince} 一致（非终态集合 + {@code createdAt} 当日），
     * 改一处必须同时改另外两处。
     */
    /** 密文 AAD：绑定主体/渠道/类型，密文被搬到另一账户行解密必失败。 */
    static String aadOf(String ownerType, String ownerId, String channel, String accountType) {
        return String.join(":", String.valueOf(ownerType), String.valueOf(ownerId).trim(),
                String.valueOf(channel), String.valueOf(accountType));
    }

    /**
     * 单收款人当日额度聚合（防拆账户绕限额）：同一渠道下掩码相同的候选账户
     * 逐个解密比对明文账号，相同收款人的全部账户行（跨主体）一并计入；
     * 解密失败时保守按掩码同组全计（宁可误拦不可漏算）。
     */
    public long sumPaidAmountByPayeeIdentitySince(PayoutAccount account, Instant since) {
        if (account == null || account.getAccountId() == null) {
            return 0L;
        }
        long self = sumPaidAmountByAccountSince(account.getAccountId(), since);
        if (account.getAccountNoMask() == null || account.getChannel() == null) {
            return self;
        }
        String plain;
        try {
            plain = cipher.decrypt(account.getAccountNo(),
                    aadOf(account.getOwnerType(), account.getOwnerId(), account.getChannel(), account.getAccountType()));
        } catch (RuntimeException e) {
            plain = null;
        }
        long total = self;
        for (PayoutAccount candidate : accountMapper.findByChannelAndMask(
                account.getChannel(), account.getAccountNoMask())) {
            if (candidate.getAccountId() == null
                    || candidate.getAccountId().equals(account.getAccountId())) {
                continue;
            }
            boolean samePayee;
            if (plain == null) {
                samePayee = true;
            } else {
                try {
                    samePayee = plain.equals(cipher.decrypt(candidate.getAccountNo(),
                            aadOf(candidate.getOwnerType(), candidate.getOwnerId(),
                                    candidate.getChannel(), candidate.getAccountType())));
                } catch (RuntimeException e) {
                    samePayee = true;
                }
            }
            if (samePayee) {
                total += sumPaidAmountByAccountSince(candidate.getAccountId(), since);
            }
        }
        return total;
    }

    public long sumPaidAmountByAccountSince(long accountId, Instant since) {
        // 2026-12-09 复审 #2：原实现只查商户表，与上面「跨商户与线长两侧」的契约自相矛盾；
        // 线长侧的同名聚合当时全仓零调用，等于契约写了两侧、实际只算一侧。
        return withdrawMapper.sumAmountByPayeeSince(accountId, since)
                + lineWithdrawMapper.sumAmountByPayeeSince(accountId, since);
    }

    /**
     * V308：某打款通道当日已出/待出总额（分）—— <b>全平台跨主体</b>。
     *
     * <p>🔴 这是<b>商户提现 + 线长提现共用</b>的池子：微信的 5 万/日限制的是
     * <b>整个商户号</b>，不是「每主体各一份」。按主体分别统计会严重高估可用额度 ——
     * 5 个商户各提 4 万都能过单侧校验，合计 20 万早已超渠道上限。
     *
     * <p>⚠️ 商户侧与线长侧<b>都必须走本方法</b>，不可各自查自己那张表 ——
     * 两侧各查各的等于把池子算了两遍，限额形同虚设。
     */
    public long sumPaidAmountByChannelSince(String channel, Instant since) {
        if (channel == null) {
            return 0L;
        }
        return withdrawMapper.sumAmountByChannelSince(channel, since)
                + lineWithdrawMapper.sumAmountByChannelSince(channel, since);
    }

    // ============ 校验 ============

    private void validateFields(String channel, String accountName, String accountNo) {
        if (isBlank(accountName) || accountName.trim().length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "户名必填且不超过 128 字");
        }
        if (isBlank(accountNo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收款账号必填");
        }
        String no = accountNo.trim();
        if (CabinetConstants.PAY_CHANNEL_ALIPAY.equals(channel)) {
            if (!ALIPAY_USER_ID_RE.matcher(no).matches() && !ALIPAY_OPEN_ID_RE.matcher(no).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "支付宝收款账号须为 2088 开头的 16 位用户 ID（UID）或支付宝 OpenID，不能填手机号或邮箱");
            }
            return;
        }
        // 微信收款账号是 openid（字母数字下划线），不是纯数字银行卡号：
        // 旧格式只认 6-32 位数字会把合法 openid 拦在配置入口。数字形态保留
        // 兼容存量，openid 形态（须含字母/_/-）一并放行。
        if (!ACCOUNT_NO_RE.matcher(no).matches() && !ALIPAY_OPEN_ID_RE.matcher(no).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "收款账号格式不正确（微信应为 openid，不含空格与连字符）");
        }
    }

    private void validateOwner(String ownerType, String ownerId) {
        if (isBlank(ownerType) || isBlank(ownerId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "收款主体无效");
        }
    }

    /**
     * CB-066 持有人一致性守卫：提现收款账户的户名必须与收款主体的实名人一致（微信/支付宝/美团/拉卡拉同向，
     * 见 docs/COMPETITOR_BENCHMARK.md CB-066）。当前落地 LINE_MANAGER 主体：
     * <ul>
     *   <li>必须绑定商户小程序用户（user_id 非空）；</li>
     *   <li>绑定用户必须已实名（verified=true）且线长已完成身份核验（identity_verified_at 非空）；</li>
     *   <li>对私账户户名必须等于实名姓名（C 端二要素 vendor 通过后覆写的 user.name）。</li>
     * </ul>
     * ⚠️ 证件号不入库（V321 隐私拍板）：一致性只比对姓名；MERCHANT 主体的法人一致性待拍板后另接。
     */
    private void requireHolderMatchesRealName(String ownerType, String ownerId,
                                               String accountName) {
        if (!PayoutConstants.PAYEE_OWNER_LINE_MANAGER.equals(ownerType)) {
            return;
        }
        LineManager manager = lineManagerMapper.selectById(Long.valueOf(ownerId.trim()));
        if (manager == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "线长不存在");
        }
        if (manager.getUserId() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "该线长未绑定商户小程序用户，无法配置收款账户；请先在「编辑线长」填写用户编号");
        }
        if (manager.getIdentityVerifiedAt() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "该线长尚未完成身份核验，无法配置收款账户；请在「收款账户」里先完成「身份核验」");
        }
        UserInfo user = userInfoMapper.selectById(manager.getUserId());
        if (user == null || !user.isVerified()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "线长绑定的用户尚未完成实名，无法配置收款账户");
        }
        if (accountName != null
                && !accountName.trim().equals(user.getName() == null ? "" : user.getName().trim())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "收款账户户名须与实名姓名一致（实名姓名：" + user.getName().trim() + "）");
        }
    }

    private void requirePersonalAccount(String accountType) {
        if (!PayoutConstants.PAYEE_TYPE_PERSONAL.equals(accountType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "当前仅支持个人微信/支付宝收款账户");
        }
    }

    private void requireRegisteredChannel(String channel) {
        if (channelRegistry.find(channel).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "打款通道未注册：" + channel);
        }
    }

    private PayoutAccount requireOwned(String ownerType, String ownerId, long accountId) {
        if (isBlank(ownerType) || isBlank(ownerId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ownerType 与 ownerId 必填");
        }
        PayoutAccount account = accountMapper.findByAccountId(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "收款账户不存在"));
        if (!ownerType.equals(account.getOwnerType()) || !ownerId.trim().equals(account.getOwnerId())) {
            // 🔴 跨主体访问一律 404（不泄露「该账户存在」）
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "收款账户不存在");
        }
        return account;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    /**
     * 打款用收款方（含明文账号）。
     *
     * <p>🔴 本对象携带明文账号 ⇒ <b>禁止</b>打日志、禁止直接返回前端、禁止进审计备注。
     */
    public static final class ResolvedPayee {
        public Long accountId;
        public String accountType;
        public String accountName;
        public String channel;
        public String accountNoMask;
        /** 明文账号 —— 仅传递给 {@link PayoutChannel} */
        public String accountNoPlain;

        @Override
        public String toString() {
            // 刻意不输出 accountNoPlain
            return "ResolvedPayee{accountId=" + accountId + ", channel=" + channel
                    + ", type=" + accountType + ", mask=" + accountNoMask + "}";
        }
    }
}
