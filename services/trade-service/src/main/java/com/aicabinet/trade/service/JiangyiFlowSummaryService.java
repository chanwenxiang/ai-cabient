package com.aicabinet.trade.service;

import com.aicabinet.trade.mapper.JiangyiDeviceMapper;
import com.aicabinet.trade.mapper.JiangyiSkuJiangyiLinkMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * 识别链路四步总览的数字面板（flow stepper 数据源）：
 * 商品挂接/建档 → 手机采集审核 → 补货上架与参数下发 → 柜内采集（可选）。
 *
 * <p>只读本地库（挂接快照状态 / 柜机）。现行 V16 商品特征识别不需要旧 69 类模型映射，
 * 旧厂商读面（审核/学习中/模型）随旧柜学习链退场，不再外呼。</p>
 */
@Service
public class JiangyiFlowSummaryService {

    /** 待手机采集（含被驳回需重拍）。 */
    private static final Set<String> NEED_PHONE_STATES = Set.of("NEED_PHONE", "REJECTED");
    /** 手机图审核中。 */
    private static final Set<String> PHONE_REVIEWING_STATES = Set.of("REVIEWING");
    /** 可补货上架：READY 免采集 / CABINET_PENDING 手机图审核通过。 */
    private static final Set<String> READY_TO_RESTOCK_STATES = Set.of("READY", "CABINET_PENDING");
    /** 待柜内采集（可选增强）。 */
    private static final Set<String> CABINET_PENDING_STATES = Set.of("CABINET_PENDING");

    private final JiangyiSkuJiangyiLinkMapper linkMapper;
    private final JiangyiDeviceMapper deviceMapper;

    public JiangyiFlowSummaryService(JiangyiSkuJiangyiLinkMapper linkMapper,
                                     JiangyiDeviceMapper deviceMapper) {
        this.linkMapper = linkMapper;
        this.deviceMapper = deviceMapper;
    }

    public FlowSummaryView view() {
        List<com.aicabinet.trade.domain.JiangyiSkuJiangyiLink> links = linkMapper.listBoundAll();
        int linkedSkus = links.size();
        int boundCabinets = deviceMapper.listBound().size();
        int needPhoneCapture = countState(links, NEED_PHONE_STATES);
        int phoneReviewing = countState(links, PHONE_REVIEWING_STATES);
        int readyToRestock = countState(links, READY_TO_RESTOCK_STATES);
        int cabinetPending = countState(links, CABINET_PENDING_STATES);
        return new FlowSummaryView(linkedSkus, boundCabinets, needPhoneCapture, phoneReviewing,
                readyToRestock, cabinetPending, null);
    }

    private static int countState(List<com.aicabinet.trade.domain.JiangyiSkuJiangyiLink> links,
                                  Set<String> states) {
        return (int) links.stream()
                .filter(l -> l.getJiangyiState() != null && states.contains(l.getJiangyiState()))
                .count();
    }

    /** 四步数字面板（参数下发进度由设备页轮询 §7.12 获取，本读面不外呼）。 */
    public record FlowSummaryView(int linkedSkus, int boundCabinets, int needPhoneCapture,
                                  int phoneReviewing, int readyToRestock, int cabinetPending,
                                  String vendorError) {}
}
