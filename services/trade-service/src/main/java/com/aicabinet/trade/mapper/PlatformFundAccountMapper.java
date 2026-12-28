package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PlatformFundAccount;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

import java.util.Optional;

@Mapper
public interface PlatformFundAccountMapper extends BaseTradeMapper<PlatformFundAccount> {

    default Optional<PlatformFundAccount> findByChannel(String channel) {
        return Optional.ofNullable(selectOne(Wrappers.<PlatformFundAccount>lambdaQuery()
                .eq(PlatformFundAccount::getChannel, channel)));
    }

    default Optional<PlatformFundAccount> findByIdForUpdate(long accountId) {
        return Optional.ofNullable(selectOne(Wrappers.<PlatformFundAccount>lambdaQuery()
                .eq(PlatformFundAccount::getAccountId, accountId)
                .last("FOR UPDATE")));
    }

    /**
     * 余额原子推进（入账正 / 出账负）。余额不足扣为负是<b>允许的</b>——负值本身就是
     * 「台账与实际不符」的显式信号，由巡检/日检告警兜住，不在 SQL 层静默拒绝。
     *
     * @return 是否命中行（false = 账户不存在）
     */
    // updated_at 必须随余额推进：此前只改 balance_cents，页面「更新时间」停在建账/停启用时刻，
    // 余额明明被登记/打款/对账调整推进过也看不出新鲜度（2026-12-28 验收：余额 ¥0、更新时间
    // 停在 2026-11-24，与当日对账成功并存，运营无法判断余额是否可信）。
    @Update("UPDATE platform_fund_account SET balance_cents = balance_cents + #{deltaCents}, "
            + "updated_at = now() WHERE account_id = #{accountId}")
    boolean adjustBalance(long accountId, long deltaCents);

    /**
     * 对账核对无差异时只推进「余额核对时间」，不改余额数值。
     *
     * <p>账单期末余额与台账算出的期末余额逐分相等，本身就是一次新鲜度确认；若不落
     * updated_at，页面会把「今日已核对平」显示成「一个多月没更新」。跳过类结果
     * （账单未就绪/未登记账户/当日已核对）不得调用本方法冒充已核对。</p>
     *
     * @return 是否命中行（false = 账户不存在）
     */
    @Update("UPDATE platform_fund_account SET updated_at = now() WHERE account_id = #{accountId}")
    boolean touchBalanceVerified(long accountId);
}
