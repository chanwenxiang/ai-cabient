package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.PlatformRefundCostLedger;
import com.aicabinet.trade.mapper.PlatformRefundCostLedgerMapper;
import com.aicabinet.trade.support.RefundResponsibility;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * 平台退款成本台账写入口（V605）。只记账：不改分账基数 / 钱包 / 微信分账。
 * 调用方（{@link RevenueSplitService}）在决定「不冲商户」的同一事务内调用，
 * 台账与分账状态同生共死；幂等键由不可变元素拼成，重放不双记。
 */
@Service
public class PlatformRefundCostLedgerService {

    private static final Logger log = LoggerFactory.getLogger(PlatformRefundCostLedgerService.class);

    private final PlatformRefundCostLedgerMapper mapper;

    public PlatformRefundCostLedgerService(PlatformRefundCostLedgerMapper mapper) {
        this.mapper = mapper;
    }

    /** 全额退 / 免单：商户份额整笔由平台承担。 */
    @Transactional
    public void recordFullRefund(String orderId, String splitId, String merchantId,
                                 String responsibilityParty, long merchantShareCents) {
        record("FULL:" + splitId, orderId, splitId, merchantId,
                responsibilityParty, "FULL", merchantShareCents);
    }

    /** 部分退 / 改单减额：商户份额差额由平台承担。键含冲正前后份额（不可变）。 */
    @Transactional
    public void recordPartialRefund(String orderId, String splitId, String merchantId,
                                    String responsibilityParty, long oldMerchantCents,
                                    long newMerchantCents) {
        record("PARTIAL:" + splitId + ":" + oldMerchantCents + "->" + newMerchantCents,
                orderId, splitId, merchantId, responsibilityParty, "PARTIAL",
                oldMerchantCents - newMerchantCents);
    }

    private void record(String idempotencyKey, String orderId, String splitId, String merchantId,
                        String responsibilityParty, String refundKind, long amountCents) {
        if (!RefundResponsibility.isPlatformBorne(responsibilityParty) || amountCents <= 0) {
            return;
        }
        PlatformRefundCostLedger row = new PlatformRefundCostLedger();
        row.setIdempotencyKey(idempotencyKey);
        row.setOrderId(orderId);
        row.setSplitId(splitId);
        row.setMerchantId(merchantId);
        row.setResponsibilityParty(responsibilityParty);
        row.setRefundKind(refundKind);
        row.setAmountCents(amountCents);
        row.setCreatedAt(Instant.now());
        int inserted = mapper.insertIgnore(row);
        log.info("平台退款成本台账 {} order={} splitId={} merchant={} party={} amount={} inserted={}",
                refundKind, orderId, splitId, merchantId, responsibilityParty, amountCents, inserted);
    }
}
