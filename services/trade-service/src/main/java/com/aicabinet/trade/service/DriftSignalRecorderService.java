package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.DriftMonitorMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 识别扣减库存不足（409）信号落库（V611）。
 *
 * <p>扣减失败发生在结算事务内并整笔回滚，信号必须走 REQUIRES_NEW 独立事务，
 * 否则随回滚丢失（历史 409 正因此无任何落库计数）。记录失败只记日志、
 * 绝不掩盖原始 409。dedup 锚定 refId+sku：同单同 SKU 重试只记一次，
 * 无 ref 时每笔尝试各记一条。</p>
 */
@Service
public class DriftSignalRecorderService {

    private static final Logger log = LoggerFactory.getLogger(DriftSignalRecorderService.class);
    public static final String SIGNAL_DEDUCT_INSUFFICIENT = "DEDUCT_INSUFFICIENT";

    private final DriftMonitorMapper driftMonitorMapper;

    public DriftSignalRecorderService(DriftMonitorMapper driftMonitorMapper) {
        this.driftMonitorMapper = driftMonitorMapper;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDeductInsufficient(String deviceId, String skuId, int quantity,
                                         String refId, String detail) {
        try {
            String dedupKey = (refId != null && !refId.isBlank())
                    ? SIGNAL_DEDUCT_INSUFFICIENT + ":" + refId.trim() + ":" + skuId : null;
            driftMonitorMapper.insertSignalIgnore(deviceId, skuId, SIGNAL_DEDUCT_INSUFFICIENT,
                    refId, truncate(detail), dedupKey);
        } catch (RuntimeException e) {
            log.warn("drift signal record failed device={} sku={} qty={}: {}",
                    deviceId, skuId, quantity, e.toString());
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}
