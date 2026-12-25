package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.DeviceInfo;
import com.aicabinet.trade.domain.MerchantOpsConfig;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.config.CheckoutProperties;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.MerchantOpsConfigMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class UserValidationService {

    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final RiskControlService riskControlService;
    private final PayScoreService payScoreService;
    private final CheckoutProperties checkoutProperties;
    private final ConsumerPreauthService consumerPreauthService;
    private final DeviceInfoMapper deviceRepository;
    private final MerchantOpsConfigMapper opsConfigRepository;
    private final CabinetOrderMapper orderRepository;
    private final SystemConfigService systemConfigService;
    /** 争议会话计数；setter 注入避免构造夹具全量改动，未注入时回落订单口径。 */
    private ShoppingSessionMapper sessionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSessionRepository(ShoppingSessionMapper sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    public UserValidationService(UserInfoMapper userInfoRepository,
                                 UserAccountMapper userAccountRepository,
                                 RiskControlService riskControlService,
                                 PayScoreService payScoreService,
                                 CheckoutProperties checkoutProperties,
                                 ConsumerPreauthService consumerPreauthService,
                                 DeviceInfoMapper deviceRepository,
                                 MerchantOpsConfigMapper opsConfigRepository,
                                 CabinetOrderMapper orderRepository,
                                 SystemConfigService systemConfigService) {
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.riskControlService = riskControlService;
        this.payScoreService = payScoreService;
        this.checkoutProperties = checkoutProperties;
        this.consumerPreauthService = consumerPreauthService;
        this.deviceRepository = deviceRepository;
        this.opsConfigRepository = opsConfigRepository;
        this.orderRepository = orderRepository;
        this.systemConfigService = systemConfigService;
    }

    /**
     * 参考旧 M8MachineService.openDoor 前置校验。
     * 2026-11-11（2535dcd2）起运营号段不再跳过：同样过风险闸与欠款闸（R14-D1 钉测在位）。
     */
    public void validateCanOpenDoor(Long userId) {
        validateCanOpenDoor(userId, null, null);
    }

    public void validateCanOpenDoor(Long userId, String deviceId) {
        validateCanOpenDoor(userId, deviceId, null);
    }

    public void validateCanOpenDoor(Long userId, String deviceId, String entryChannel) {
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }

        riskControlService.validateCanOpenDoor(userId, deviceId);
        enforceOpenDisputeBlock(userId);
        enforceUnpaidDebtBlock(userId);
        enforceMaxInflightOrders(userId, deviceId);

        // 🔴 V326（CB-014）：**已移除 `user.verified` 硬拦开门**。
        //
        // 为什么移除（用户 2026-10-07 拍板 + 竞品与官方双重取证）：
        //   ① 官方：《微信支付分用户服务协议》2.3 —— 平台向商户返回的是
        //      「是否可以使用商户服务的结果（不含你的具体个人信息或微信支付分分值）」，
        //      判据含「是否存在尚未支付订单 / 是否超出限额」。
        //      ⇒ **准入与逃单风控由平台替我们做**，我们不需要、也不应该拿身份信息。
        //   ② 竞品：友宝（刷脸即核身）/美智微/哈哈零兽/小麦便利/丰e足食 五家，
        //      消费者流程都是 **扫码 → 开门 → 拿货 → 关门自动扣款**，
        //      厂商口径是「支付授权 / 确认用户身份（=识别账号）」，**没有一家要消费者实名**。
        //   ③ 转化：多一步实名表单就是一道流失点（用户原话「顾客购买要实名肯定不愿意，流失客源」）。
        //   ④ 我们自己的核验通道**从未配置**（V322 已修：mock 恒不置 verified=true）
        //      ⇒ 该拦截等于「开发环境必然 401」，功能实际不可用。
        //
        // ⚠️ `user.verified` **没有变成废字段**，它仍有两处正当用途：
        //   - `WithdrawEligibilityService:98`：提现实名（**B 端/资金合规，必须保留**）
        //   - admin 用户列表的实名标记（运营可见）
        //   判据：字段应服务于「我们真的需要核验的场景」，而不是「开门看一眼」。

        // ⚠️ 仍需取 user：判「免密代扣是否就绪」要用它的支付分/免密签约状态（不是实名）
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));

        // 真实业务：优先按扫码渠道的免密能力开门；余额仅兜底。
        // 纠纷降级用户（2026-12-24 拍板：驳回达阈值先降级不自动拉黑）不走免密放行，
        // 强制余额冻结预授权；用户侧只看到通用余额不足文案，不透传降级原因。
        // 真正的冻结在 SessionOpenService（降级时不建支付分单），此处只负责余额闸。
        if (!checkoutProperties.balanceOnly()
                && !riskControlService.isDisputeDegraded(userId)
                && payScoreService.isPasswordFreeReadyForChannel(user, entryChannel)) {
            return;
        }

        UserAccount account = userAccountRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        int need = consumerPreauthService.resolvePreauthCents(deviceId);
        int available = consumerPreauthService.availableCents(account);
        if (available < need) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "可用余额不足，开门需预授权冻结 ¥" + String.format("%.2f", need / 100.0)
                            + "（可用 ¥" + String.format("%.2f", available / 100.0) + "）");
        }
    }

    /**
     * 争议中开门上限（2026-12-24 拍板，2026-12-25 放宽）：未结争议会话达到阈值
     * （默认 3）禁止开门，防批量制造争议单囤货；≤2 笔未结可继续购物。
     * dispute.open_block_threshold=0 关闭。
     */
    private void enforceOpenDisputeBlock(Long userId) {
        int threshold = systemConfigService.getInt(SystemConfigService.DISPUTE_OPEN_BLOCK_THRESHOLD, 3);
        if (threshold <= 0) {
            return;
        }
        long disputed = sessionRepository != null
                ? sessionRepository.countByUserIdAndState(userId, SessionState.DISPUTED)
                : orderRepository.countByUserIdAndStatus(userId, "DISPUTED");
        if (disputed >= threshold) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "您有 " + disputed + " 笔账单争议处理中，请等待处理结果后再开门");
        }
    }

    /**
     * 欠款闭环：有待支付订单时默认禁止开门（可通过 debt.block_open_on_pending=false 关闭）。
     */
    private void enforceUnpaidDebtBlock(Long userId) {
        boolean block = systemConfigService.getBoolean("debt.block_open_on_pending", true);
        if (!block) {
            return;
        }
        long pending = orderRepository.countByUserIdAndStatus(userId, "PENDING");
        if (pending > 0) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "您有 " + pending + " 笔待支付账单，请先补缴后再开门");
        }
    }

    /**
     * 商户「进行中订单上限」：0=不限制；否则用户 PENDING 未支付订单达到上限时禁止开门。
     */
    private void enforceMaxInflightOrders(Long userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        DeviceInfo device = deviceRepository.findById(deviceId).orElse(null);
        if (device == null || device.getMerchantId() == null || device.getMerchantId().isBlank()) {
            return;
        }
        int max = opsConfigRepository.findById(device.getMerchantId())
                .map(MerchantOpsConfig::getMaxInflightOrders)
                .orElse(0);
        if (max <= 0) {
            return;
        }
        long pending = orderRepository.countByUserIdAndStatus(userId, "PENDING");
        if (pending >= max) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED,
                    "待支付订单已达上限（" + pending + "/" + max + "），请先完成支付后再开门");
        }
    }

    /** 纠纷降级（驳回达阈值，30 天内）：开门须冻结预授权。供 SessionOpenService 决定是否建支付分单。 */
    public boolean isDisputeDegraded(Long userId) {
        return riskControlService.isDisputeDegraded(userId);
    }

    public boolean isPasswordFreeReady(Long userId, String entryChannel) {
        if (userId == null) {
            return true;
        }
        if (checkoutProperties.balanceOnly()) {
            return false;
        }
        UserInfo user = userInfoRepository.findById(userId).orElse(null);
        return payScoreService.isPasswordFreeReadyForChannel(user, entryChannel);
    }

    /** 结算前：若已可按渠道免密扣款，则不强制要求余额覆盖订单金额。 */
    public boolean canChargeViaPasswordFree(Long userId, String entryChannel) {
        return isPasswordFreeReady(userId, entryChannel);
    }

    /** 结算前校验可用余额是否覆盖订单金额（2026-11-11 起运营号段同样校验）。 */
    public void validateSufficientBalanceForCharge(Long userId, int amountCents) {
        validateSufficientBalanceForCharge(userId, amountCents, 0);
    }

    /** 结算前校验：计入本会话已冻结预授权（2026-11-11 起运营号段同样校验）。 */
    public void validateSufficientBalanceForCharge(Long userId, int amountCents, int sessionPreauthHoldCents) {
        if (userId == null || amountCents <= 0) {
            return;
        }
        UserAccount account = userAccountRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.ACCOUNT_NOT_FOUND));
        int frozen = Math.max(0, account.getFrozenCents());
        int hold = Math.max(0, Math.min(frozen, sessionPreauthHoldCents));
        int spendable = account.getBalanceCents() - frozen + hold;
        if (spendable < amountCents) {
            throw new BalanceInsufficientException(ApiMessages.INSUFFICIENT_BALANCE);
        }
    }
}
