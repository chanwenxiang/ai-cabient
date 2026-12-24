package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.AccountDeletionPreviewDto;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * 注销前资产作废提示数据面（第二轮审查 #13）：只读汇总将作废资产
 * （余额/冻结、可用积分、会员等级、未用券数）与阻断项。
 *
 * <p>blockers 与 {@link AccountService#deleteOwnAccount} 的 fail-closed 守卫逐条同口径
 * （余额/冻结未清零、免密协议未解除、PROCESSING 余额退款、非 ACTIVE/非消费者），
 * 前端据此在注销页列明，服务端注销时仍独立复核——预览不是放行凭证。
 */
@Service
public class AccountDeletionPreviewService {

    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final MemberMapper memberRepository;
    private final UserCouponMapper userCouponRepository;
    private final BalanceRefundRequestMapper balanceRefundRequestMapper;
    private final NewcomerCooldownService newcomerCooldownService;

    public AccountDeletionPreviewService(UserInfoMapper userInfoRepository,
                                         UserAccountMapper userAccountRepository,
                                         MemberMapper memberRepository,
                                         UserCouponMapper userCouponRepository,
                                         BalanceRefundRequestMapper balanceRefundRequestMapper,
                                         NewcomerCooldownService newcomerCooldownService) {
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.memberRepository = memberRepository;
        this.userCouponRepository = userCouponRepository;
        this.balanceRefundRequestMapper = balanceRefundRequestMapper;
        this.newcomerCooldownService = newcomerCooldownService;
    }

    @Transactional(readOnly = true)
    public AccountDeletionPreviewDto preview(Long userId) {
        if (userId == null || userId >= CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅消费者账号支持自助注销");
        }
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        UserAccount account = userAccountRepository.findById(userId).orElse(null);
        long balanceCents = account != null ? account.getBalanceCents() : 0;
        long frozenCents = account != null ? account.getFrozenCents() : 0;
        Member member = memberRepository.findByUserId(userId).orElse(null);
        int availablePoints = member != null && member.getAvailablePoints() != null
                ? member.getAvailablePoints() : 0;
        int totalPoints = member != null && member.getTotalPoints() != null
                ? member.getTotalPoints() : 0;
        String memberLevel = member != null ? member.getMemberLevel() : null;
        long unusedCouponCount = userCouponRepository.countUnusedNotExpired(userId, Instant.now());
        int cooldownDays = newcomerCooldownService.cooldownDays();

        List<String> blockers = new ArrayList<>();
        if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
            blockers.add("账号状态不允许注销");
        }
        if (balanceCents != 0 || frozenCents != 0) {
            blockers.add("账户余额未清零（含冻结），请先消费或提现到 0 后再注销");
        }
        if (user.isPayscoreEnabled()
                || PayScoreService.isActiveAlipayAgreementId(user.getAlipayAgreementId())) {
            blockers.add("请先在「免密支付设置」解除微信支付分/支付宝免密协议后再注销");
        }
        if (balanceRefundRequestMapper.countByUserIdAndStatus(userId, "PROCESSING") > 0) {
            blockers.add("有进行中的余额退款，请待退款完成后再注销");
        }

        List<String> warnings = new ArrayList<>();
        if (availablePoints > 0) {
            warnings.add("可用积分 " + availablePoints + " 分将作废，不可恢复");
        }
        if (unusedCouponCount > 0) {
            warnings.add("未使用优惠券 " + unusedCouponCount + " 张将作废，不可恢复");
        }
        if (memberLevel != null && !memberLevel.isBlank()) {
            warnings.add("会员等级「" + memberLevel + "」及累计消费记录将作废，重注册从零开始");
        }
        warnings.add("注销后 " + cooldownDays + " 天内以同一手机号/微信重注册，不视为新人（不享新人/邀请权益）");
        warnings.add("注销不可撤销，个人标识将被匿名化清除");

        return new AccountDeletionPreviewDto(
                balanceCents, frozenCents, availablePoints, totalPoints, memberLevel,
                unusedCouponCount, cooldownDays, blockers.isEmpty(),
                List.copyOf(blockers), List.copyOf(warnings));
    }
}
