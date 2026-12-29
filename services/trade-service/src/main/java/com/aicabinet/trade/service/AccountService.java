package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.constants.PayChannels;
import com.aicabinet.common.dto.AccountDto;
import com.aicabinet.common.dto.PayContractDto;
import com.aicabinet.common.dto.VerifyIdentityRequest;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.identity.IdentityVerifyClient;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    /**
     * P1-10：注销后立刻作废该用户全部既有会话。
     *
     * <p>setter 注入（不是构造参数）：本类只有注销这一处需要它，不值得为此改动所有装配点；
     * 测试装配下为 null 时跳过（等同改动前行为）。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aicabinet.trade.auth.SessionRevocationService sessionRevocationService;

    /**
     * 第二轮审查 #13：注销时记录标识哈希供重注册新人冷却判定。setter 可选注入同上口径；
     * 测试装配下为 null 时跳过（等同改动前行为），生产装配必有此 bean。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NewcomerCooldownService newcomerCooldownService;

    /**
     * 第19轮A面：注销残留清理（反馈联系方式/通知偏好与日志/短信验证码行/客服消息 openid）。
     * setter 可选注入同上口径；与注销同事务，清理失败则注销整体回滚，不留半匿名化账号。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final PayScoreService payScoreService;
    private final BalanceLedgerService balanceLedgerService;
    private final DistributedLockService distributedLockService;
    private final IdentityVerifyClient identityVerifyClient;
    private final AccountService self;
    private final BalanceRefundRequestMapper balanceRefundRequestMapper;
    private final UserConsentLogService userConsentLogService;

    public AccountService(UserInfoMapper userInfoRepository,
                          UserAccountMapper userAccountRepository,
                          PayScoreService payScoreService,
                          BalanceLedgerService balanceLedgerService,
                          DistributedLockService distributedLockService,
                          IdentityVerifyClient identityVerifyClient,
                          BalanceRefundRequestMapper balanceRefundRequestMapper,
                          UserConsentLogService userConsentLogService,
                          @Lazy AccountService self) {
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.payScoreService = payScoreService;
        this.balanceLedgerService = balanceLedgerService;
        this.distributedLockService = distributedLockService;
        this.identityVerifyClient = identityVerifyClient;
        this.balanceRefundRequestMapper = balanceRefundRequestMapper;
        this.userConsentLogService = userConsentLogService;
        this.self = self;
    }

    @Transactional(readOnly = true)
    public com.aicabinet.common.dto.PageResult<com.aicabinet.common.dto.BalanceTransactionDto> transactions(
            Long userId, int page, int size) {
        return balanceLedgerService.list(userId, page, size);
    }

    @Transactional(readOnly = true)
    public AccountDto getAccount(Long userId) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        UserAccount account = userAccountRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        boolean alipayReady = PayScoreService.isActiveAlipayAgreementId(user.getAlipayAgreementId());
        int frozen = Math.max(0, account.getFrozenCents());
        int available = Math.max(0, account.getBalanceCents() - frozen);
        return new AccountDto(
                userId,
                user.getPhoneNumber(),
                user.getName(),
                user.getNickname(),
                user.getWxOpenId() != null && !user.getWxOpenId().isBlank(),
                account.getBalanceCents(),
                frozen,
                available,
                user.isVerified(),
                userId >= CabinetConstants.OPERATOR_USER_ID_START,
                user.isPayscoreEnabled(),
                alipayReady,
                payScoreService.isPasswordFreeReady(user)
        );
    }

    /** 用户自助设置微信昵称（「我的」页身份展示；openid 用户无手机号时的可辨识身份）。 */
    @Transactional
    public void updateNickname(Long userId, String nickname) {
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        String trimmed = nickname == null ? "" : nickname.trim();
        if (trimmed.isEmpty() || trimmed.length() > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "昵称需为 1-20 个字符");
        }
        user.setNickname(trimmed);
        userInfoRepository.save(user);
    }

    /**
     * AU-149（2026-10-19 拍板）：消费者<b>自助注销账户</b>——PIPL 删除权与小程序审核硬要求；
     * 网信办 2026-09 通报明确「仅人工客服、响应迟缓」也算无效注销 ⇒ 必须服务端闭环（CB-059）。
     *
     * <p>口径：
     * <ul>
     *   <li><b>fail-closed 守卫</b>：仅消费者账号可自助注销；余额/冻结未清零、免密协议未解除、
     *       有 PROCESSING 余额退款 ⇒ 409 拒绝并提示先处理；</li>
     *   <li><b>匿名化而非物理删</b>：行保留（交易记录属 PIPL 例外条款的法定留存，钱包/订单
     *   外键不断链），个人标识字段（手机号/姓名/邮箱/头像/微信 openid/密码/TOTP/支付协议
     *   标识）全部清空，status=DELETED；手机号/openid 清空后原凭据无法再登录；</li>
     *   <li><b>同意留痕</b>：user_consent_log 落 ACCOUNT_DELETE 行（旁路，失败不阻断）。</li>
     * </ul>
     */
    @Transactional
    public void deleteOwnAccount(Long userId) {
        if (userId == null || userId >= CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅消费者账号支持自助注销");
        }
        UserInfo user = userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账号状态不允许注销");
        }
        UserAccount account = userAccountRepository.findById(userId).orElse(null);
        if (account != null && (account.getBalanceCents() != 0 || account.getFrozenCents() != 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户余额未清零（含冻结），请先消费或提现到 0 后再注销");
        }
        if (user.isPayscoreEnabled()
                || PayScoreService.isActiveAlipayAgreementId(user.getAlipayAgreementId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "请先在「免密支付设置」解除微信支付分/支付宝免密协议后再注销");
        }
        if (balanceRefundRequestMapper.countByUserIdAndStatus(userId, "PROCESSING") > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "有进行中的余额退款，请待退款完成后再注销");
        }

        // 第二轮审查 #13：匿名化清空标识之前，先落标识哈希留痕（只存 SHA-256，不存明文），
        // 供重注册新人冷却判定。与注销同事务：留痕失败则注销整体回滚，不留无冷却的注销。
        if (newcomerCooldownService != null) {
            newcomerCooldownService.recordDeletion(
                    userId, user.getPhoneNumber(), user.getWxOpenId(), Instant.now());
        }

        // P1-10：注销是账号级动作 —— 先 bump 会话纪元，让该用户全部既有 token 立即失效。
        // 放在匿名化落库之前：即使后续 DB 语句失败，用户已被踢下线（宁可多输一次，不可留活会话）。
        if (sessionRevocationService != null) {
            sessionRevocationService.bumpUserEpochQuietly(userId);
        }

        // 匿名化落库：M01——MyBatis-Plus updateById 忽略 null 列，清列必须 wrapper 显式
        // set(field, null)（check:mybatis-null-clear 门禁口径）；行保留（外键不断链）。
        userInfoRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, userId)
                .set(UserInfo::getPhoneNumber, null)
                .set(UserInfo::getName, null)
                .set(UserInfo::getEmail, null)
                .set(UserInfo::getAvatarUrl, null)
                .set(UserInfo::getNickname, "已注销用户")
                .set(UserInfo::getWxOpenId, null)
                .set(UserInfo::getWxMerchantOpenId, null)
                .set(UserInfo::getWxConsumerAppId, null)
                .set(UserInfo::getWxMerchantAppId, null)
                .set(UserInfo::getWxOfficialOpenId, null)
                .set(UserInfo::getWxOfficialAppId, null)
                .set(UserInfo::getWxOfficialBoundAt, null)
                .set(UserInfo::getPasswordHash, null)
                .set(UserInfo::getTotpSecret, null)
                .set(UserInfo::isTotpEnabled, false)
                .set(UserInfo::isVerified, false)
                .set(UserInfo::isPayscoreEnabled, false)
                .set(UserInfo::getPayscoreContractId, null)
                .set(UserInfo::getAlipayAgreementId, null)
                .set(UserInfo::getAlipayUserId, null)
                .set(UserInfo::isMustChangePassword, false)
                .set(UserInfo::getStatus, "DELETED"));

        wipeResidualPersonalData(userId, user.getPhoneNumber(), user.getWxOpenId());

        userConsentLogService.recordAccountDelete(userId);
        log.warn("consumer account deleted (self-service) userId={} phone/anon wiped", userId);
    }

    /**
     * 第19轮A面：注销后 user_info 之外的个人数据残留清理（与注销同事务）。
     * 只清无保留义务的直连标识：反馈联系方式（正文/图片属服务记录保留）、通知偏好、
     * 通知日志（本有 6 个月保留窗，注销即删）、已用/过期短信验证码行（明文手机号）、
     * 客服消息 openid（正文保留供争议举证，openid 置匿名占位满足 NOT NULL）。
     * 订单/钱包/发票/积分券账本属法定或账务留存，不在此动（见第19轮报告残留项）。
     */
    private void wipeResidualPersonalData(Long userId, String phoneNumber, String wxOpenId) {
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE user_feedback SET contact_info = NULL WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM user_notify_pref WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM notification_log WHERE user_id = ?", userId);
        if (phoneNumber != null && !phoneNumber.isBlank()) {
            jdbcTemplate.update("DELETE FROM sms_verification_code WHERE phone_number = ? "
                    + "AND (used_at IS NOT NULL OR expires_at < NOW())", phoneNumber);
        }
        if (wxOpenId != null && !wxOpenId.isBlank()) {
            jdbcTemplate.update(
                    "UPDATE wechat_kf_message SET openid = 'ANONYMIZED' WHERE openid = ?", wxOpenId);
        }
    }

    @Transactional
    public PayContractDto signWeChatPayScore(Long userId) {
        return runWithUserAccountLock(userId, () -> {
            var result = payScoreService.signWeChatPayScore(userId);
            if (result.pending()) {
                // 真实渠道：signFormHtml 字段复用为签约凭据载体（支付宝=HTML 表单，微信=apply_permissions_token，
                // 小程序拿它调 wx.openBusinessView 拉起授权页）；激活走微信回调，此刻未开通。
                return new PayContractDto(PayChannels.WECHAT, false, result.contractId(),
                        "请在微信支付分授权页确认开通，成功后自动生效",
                        true, result.applyPermissionsToken());
            }
            return new PayContractDto(PayChannels.WECHAT, true, result.contractId(), "微信支付分免密已开通，购物将优先免密扣款");
        });
    }

    @Transactional
    public PayContractDto signAlipayAgreement(Long userId) {
        return runWithUserAccountLock(userId, () -> {
            var result = payScoreService.signAlipayAgreement(userId);
            if (result.pending()) {
                return new PayContractDto(
                        PayChannels.ALIPAY,
                        false,
                        result.contractId(),
                        "请在支付宝内完成免密签约，签约成功后自动生效",
                        true,
                        result.signFormHtml());
            }
            return new PayContractDto(
                    PayChannels.ALIPAY,
                    result.active(),
                    result.contractId(),
                    "支付宝免密代扣已开通",
                    false,
                    null);
        });
    }

    /**
     * G9：**用户主动解约**（关闭免密代扣），返回刷新后的账户。
     *
     * <p>返回 {@code AccountDto} 而非签约流的 {@code PayContractDto} 是刻意的：解约必然同时改变
     * {@code payscoreEnabled / alipayAgreementEnabled / passwordFreeReady} 三个字段，
     * 回一份账户快照比回一句 message 更不容易让前端状态与后端漂移。
     *
     * <p>幂等：没有已开通合约时也返回 200 + 当前账户，绝不 500；文案由前端按
     * {@code passwordFreeReady} 前后差异决定，避免后端与 UI 两处各写一套判断。
     */
    @Transactional
    public AccountDto cancelPasswordFree(Long userId) {
        return runWithUserAccountLock(userId, () -> {
            payScoreService.cancelPasswordFree(userId);
            return self.getAccount(userId);
        });
    }

    @Transactional
    public void bindWxOpenId(Long userId, String openId) {
        runWithUserAccountLock(userId, () -> {
            UserInfo user = requireUserForUpdate(userId);
            user.setWxOpenId(openId);
            userInfoRepository.save(user);
            return null;
        });
    }

    /**
     * 2026-12-09 CB-085：服务号通知解绑——wrapper 显式 set(null)（updateById 跳 null 铁律）。
     * 只清公众号绑定列，不动 wx_open_id（消费者小程序身份列，清了会影响账号识别）。
     */
    @Transactional
    public void unbindWxOfficialAccount(Long userId) {
        userInfoRepository.update(null, com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserInfo>lambdaUpdate()
                .eq(UserInfo::getUserId, userId)
                .set(UserInfo::getWxOfficialOpenId, null)
                .set(UserInfo::getWxOfficialAppId, null)
                .set(UserInfo::getWxOfficialBoundAt, null));
    }

    @Transactional
    public void bindWxOfficialOpenId(Long userId, String appId, String openId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅正常账号支持绑定服务号通知");
        }
        UserInfo user = requireUserForUpdate(userId);
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅正常账号支持绑定服务号通知");
        }
        requireOfficialOpenIdAvailable(user, appId, openId);
        user.setWxOfficialOpenId(openId);
        user.setWxOfficialAppId(appId);
        user.setWxOfficialBoundAt(Instant.now());
        userInfoRepository.save(user);
    }

    /**
     * CB-100：同一 appid 下，一个 openid 只能绑到一个<b>同端</b>（同 {@code account_type}）账号。
     *
     * <p><b>为什么必须拦</b>：日报等通知按「操作员账号」fan-out，幂等键是
     * {@code (user_id × 商户 × 日期)}、<b>不含 openid</b> ⇒ 同一个微信号绑到同商户的两个操作员账号时，
     * 该微信每天会收到两条一模一样的「账单结算成功通知」（2026-12-11 生产实锤：
     * {@code 100000007} 与 {@code 100000008} 共用 openid，notification_log 两行 SENT）。
     * {@code wx_open_id} / {@code wx_merchant_open_id} 都有 DB 唯一索引兜底，唯独
     * {@code wx_official_open_id} 没有任何约束，只能在应用层拦。</p>
     *
     * <p><b>为什么按端而不是全局唯一（有意不同）</b>：同一个人同时是消费者与商户操作员是合法场景
     * （生产 {@code user 1} 与 {@code 100000007} 共用 openid）——日报只 fan-out 商户操作员，
     * 跨端不会双发；做成全局唯一会误伤这种正常用户。</p>
     *
     * <p>商户小程序 openid 不走本方法：{@code uk_user_wx_merchant_open_id} 已有 DB 唯一索引，
     * 冲突由 {@link MerchantNotifyService#persistWxOpenId} 兜成业务错误。</p>
     */
    private void requireOfficialOpenIdAvailable(UserInfo user, String appId, String openId) {
        if (openId == null || openId.isBlank()) {
            return;
        }
        java.util.List<UserInfo> others = userInfoRepository.selectList(
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserInfo>lambdaQuery()
                        .eq(UserInfo::getWxOfficialOpenId, openId)
                        .eq(UserInfo::getWxOfficialAppId, appId)
                        .ne(UserInfo::getUserId, user.getUserId()));
        String audience = resolveAudience(user);
        for (UserInfo other : others) {
            if (other == null || !audience.equals(resolveAudience(other))) {
                continue;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该微信已绑定到另一个" + audienceLabel(audience) + "账号（" + maskPhone(other.getPhoneNumber())
                            + "），请先在原账号解绑后再绑定");
        }
    }

    /**
     * account_type 为空的历史数据回退 userId 号段（与 {@code UserInfoMapper.findOperatorsOrderByUserIdDesc} 同口径）。
     */
    private static String resolveAudience(UserInfo user) {
        String type = user == null ? null : user.getAccountType();
        if (type != null && !type.isBlank()) {
            return type.trim().toUpperCase(java.util.Locale.ROOT);
        }
        return user != null && user.getUserId() != null
                && user.getUserId() >= CabinetConstants.OPERATOR_USER_ID_START
                ? CabinetConstants.ACCOUNT_TYPE_OPERATOR
                : CabinetConstants.ACCOUNT_TYPE_CONSUMER;
    }

    private static String audienceLabel(String audience) {
        return CabinetConstants.ACCOUNT_TYPE_OPERATOR.equals(audience) ? "商户" : "消费者";
    }

    private static String maskPhone(String phone) {
        // 第19轮A面：原实现对 <7 位短号原样返回，错误文案会把他人短号明文回给请求者；统一走 PhoneMask。
        String p = phone == null ? "" : phone.trim();
        return p.isEmpty() ? "其他" : com.aicabinet.common.util.PhoneMask.mask(p);
    }

    @Transactional(readOnly = true)
    public UserInfo officialAccountBinding(Long userId) {
        return userInfoRepository.findById(userId).orElse(null);
    }

    /**
     * M-12：实名二要素是外部网络调用，不得在 {@code @Transactional} + 用户行锁/
     * 分布式锁内等待（旧形态被登记为事务边界门禁豁免）。拆段：先只读判已实名、
     * 事务外调渠道核验、最后短事务 + 锁内落库（{@link #applyVerifiedIdentity}）。
     * 并发两请求都过核验时，落库段串行化且复核 verified，先落者胜、后到者不覆盖。
     */
    public AccountDto verifyIdentity(Long userId, VerifyIdentityRequest request) {
        // M14（外部82条）：商户主账号正是 OPERATOR 号段（≥1亿），此前按号段拒绝实名，
        // 而提现资格要求申请人 verified——商户永远无法实名、永远不能提现（死循环）。
        // 号段仅作回退、鉴权以 account_type 为准（CabinetConstants 注释），实名不再按号段拦；
        // mock 不置 verified 的资金保护在 doApplyVerifiedIdentity 保持不变。
        AccountDto current = self.getAccount(userId);
        if (current.verified()) {
            return current;
        }
        var outcome = identityVerifyClient.verify(request.realName(), request.idCard());
        return self.applyVerifiedIdentity(userId, request, outcome);
    }

    /** 核验结果落库段：短事务 + 账户锁 + 行锁，复核已实名后才写。 */
    @Transactional
    public AccountDto applyVerifiedIdentity(Long userId, VerifyIdentityRequest request,
                                            IdentityVerifyClient.VerifyOutcome outcome) {
        return runWithUserAccountLock(userId, () -> doApplyVerifiedIdentity(userId, request, outcome));
    }

    private AccountDto doApplyVerifiedIdentity(Long userId, VerifyIdentityRequest request,
                                               IdentityVerifyClient.VerifyOutcome outcome) {
        UserInfo user = requireUserForUpdate(userId);
        if (user.isVerified()) {
            return self.getAccount(userId);
        }
        // 🔴 V322：mock 环境下verify 返回的是「假通过」。
        //   **不能**因此 setVerified(true) ⇒ 否则开发/测试环境里
        //   输入任意姓名即实名成功 ⇒ 可提现 ⇒ 🔴 资金出口失守。
        //   ⇒ mock 时只记姓名（便于调试），verified 保持 false。
        //   2026-10-20：idCardLast4 → 完整 idCard（权威库二要素前提）；X 归一大写。
        user.setName(request.realName().trim());
        if (outcome.trusted()) {
            user.setVerified(true);
        } else {
            log.warn("identity verify not trusted (mock) userId={} —— 姓名已记录但未标记为已实名", userId);
        }
        userInfoRepository.save(user);
        return self.getAccount(userId);
    }

    static String userAccountLockKey(Long userId) {
        return "user:account:" + userId;
    }

    private UserInfo requireUserForUpdate(Long userId) {
        return userInfoRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
    }

    private <T> T runWithUserAccountLock(Long userId, java.util.function.Supplier<T> action) {
        String key = userAccountLockKey(userId);
        if (!distributedLockService.tryLock(key, 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "账户处理中，请稍后重试");
        }
        try {
            return action.get();
        } finally {
            distributedLockService.unlock(key);
        }
    }
}
