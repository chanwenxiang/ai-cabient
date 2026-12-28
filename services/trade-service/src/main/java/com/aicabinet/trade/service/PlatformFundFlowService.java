package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PlatformFundAccount;
import com.aicabinet.trade.domain.PlatformFundFlow;
import com.aicabinet.trade.mapper.PlatformFundAccountMapper;
import com.aicabinet.trade.mapper.PlatformFundFlowMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;

@Service
public class PlatformFundFlowService {

    public static final String FUND_BILL_REF = "WECHAT_FUND_BILL";

    /**
     * 运营台手动资金动作（充值 / 归集 / 调账）的 refType。
     *
     * <p>与 {@link PlatformFundService#FLOW_REF_OPS_MANUAL} 逐字一致（跨类引用会引入循环依赖，
     * 故各自声明并由 V578 迁移注释钉住同一字面量）。
     */
    public static final String OPS_MANUAL_REF = "OPS_MANUAL";

    private final PlatformFundAccountMapper accountMapper;
    private final PlatformFundFlowMapper flowMapper;

    public PlatformFundFlowService(PlatformFundAccountMapper accountMapper,
                                   PlatformFundFlowMapper flowMapper) {
        this.accountMapper = accountMapper;
        this.flowMapper = flowMapper;
    }

    @Transactional
    public boolean recordOnce(long accountId, String flowType, long amountCents,
                              String refType, String refId, Long operatorId, String remark) {
        PlatformFundAccount account = accountMapper.findByIdForUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "平台资金账户不存在或已被删除"));
        if (refId != null && !refId.isBlank()) {
            // PAYOUT 幂等必须带 refType：商户/线长提现单号各自独立自增，只按 refId 查重
            // 会把同号的另一侧打款当重复静默吞掉（余额不扣、流水不记）。DB 侧唯一索引
            // 同步改为 (ref_type, ref_id)（见新迁移），两侧口径一致。
            if (PlatformFundFlow.TYPE_PAYOUT.equals(flowType)) {
                // refType 空时单号命名空间不明（商户/线长同号）：既不能按 refId 查重
                // （会吞另一侧），也不能放行（新唯一索引对 NULL ref_type 不去重，
                // 重试即第二笔扣账）。fail-closed 拒绝，由调用方补齐归类后重试。
                if (refType == null || refType.isBlank()) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "平台资金池打款流水缺少 refType，无法幂等登记");
                }
                if (flowMapper.countByRefTypeAndRefId(refType, refId) > 0) {
                    return false;
                }
            }
            if (FUND_BILL_REF.equals(refType) && flowMapper.countByRefTypeAndRefId(refType, refId) > 0) {
                return false;
            }
            // 2026-12-15 审查 P1-1：运营台手动资金动作（充值/归集/调账）此前 refId 恒为 null，
            // 查重分支被整段跳过 ⇒ 超时重试即第二笔真实记账。V578 给本 refType 建了 partial unique。
            if (OPS_MANUAL_REF.equals(refType) && flowMapper.countByRefTypeAndRefId(refType, refId) > 0) {
                return false;
            }
        }
        if (!accountMapper.adjustBalance(accountId, amountCents)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "平台资金账户不存在或已被删除");
        }
        PlatformFundFlow flow = new PlatformFundFlow();
        flow.setAccountId(accountId);
        flow.setFlowType(flowType);
        flow.setAmountCents(amountCents);
        flow.setBalanceAfterCents(accountMapper.findById(accountId)
                .map(PlatformFundAccount::getBalanceCents).orElse(0L));
        flow.setRefType(refType);
        flow.setRefId(refId);
        flow.setOperatorId(operatorId);
        flow.setRemark(remark);
        flow.setCreatedAt(Instant.now());
        flowMapper.insert(flow);
        return true;
    }
}
