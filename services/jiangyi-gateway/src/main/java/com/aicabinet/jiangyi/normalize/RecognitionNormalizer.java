package com.aicabinet.jiangyi.normalize;

import com.aicabinet.common.dto.VisionRecognitionResultDto;
import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.MappingView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 将邑识别上报归一（CB-022，方案 §4.3）：forms → {@link VisionRecognitionResultDto.Item}
 * [{skuId,quantity,confidence}]。
 *
 * <p><b>报文形状（2026-10-21 依真机固件重定）</b>：同一个端点在 V16 里有两套字段表——
 * §4.2.10（第四章 普通对接）只列 classId/quantity/specialId，§5.2.9（第五章 使用将邑后台）
 * 则把 thirdPid/price/productName 列为 <b>M 必填</b>。旧实现只照抄了前者，并写下
 * 「将邑识别上报无金额字段」的铁律——APK 反编译证明该结论不成立：
 * {@code data/service/Forms.smali} 的字段集是 barCode/classId/floorNum/price/productCode/
 * productName/quantity/specialId/thirdPid/txtName，上传前
 * {@code rknn/tool/UploadInfo2Server.smali} 会用设备侧补货表（{@code ReplenishGoodsInfos}）
 * 按 classId 逐行回填 thirdPid/productName/price。⇒ 全字段建模，未知字段不再静默丢弃。</p>
 *
 * <p><b>SKU 解析优先级</b>：{@code thirdPid > 0} 先按挂接关系（stdSku id 唯一键）解析，
 * 命中即免逐设备映射；未命中或 thirdPid=0（设备侧补货表为空/未挂接）回落
 * {@code classId → jiangyi_class_mapping}。两条都落空 = fail-closed。</p>
 *
 * <p>🔴 <b>金额铁律不变（A 档，2026-10-21 用户拍板）</b>：上报里的 {@code price}
 * <b>只存档不参与结算</b>——金额一律由 trade 侧按我方 SKU 现价合计（分）。采信厂商标价的
 * B 档要把资金金额来源交给对方，须等真机跑通、拿到真实报文比对两侧价差后再议。
 * 存档落 {@code jiangyi_recognition_report}（原样 forms，含未命中/空上报）。</p>
 *
 * <p>fail-closed 语义：任一 form 解析不到 SKU ⇒ <b>整单</b>不转发结算，交
 * recognize-timeout 转 DISPUTED（部分转发会算错账，宁可人工介入）。</p>
 *
 * <p>modelVersion = {@code jiangyi:<modelName>}，超长截断至 64
 * （{@link VisionRecognitionResultDto#MODEL_VERSION_MAX_LENGTH}，平台落库硬约束）。</p>
 */
@Component
public class RecognitionNormalizer {

    private static final Logger log = LoggerFactory.getLogger(RecognitionNormalizer.class);

    private final TradeInternalClient tradeInternalClient;

    public RecognitionNormalizer(TradeInternalClient tradeInternalClient) {
        this.tradeInternalClient = tradeInternalClient;
    }

    /**
     * @return 全部 form 都能解析到 SKU → 归一化 items；任一解析不到 → empty（调用方 fail-closed）
     */
    public List<VisionRecognitionResultDto.Item> normalize(String deviceId, List<Form> forms) {
        if (deviceId == null || deviceId.isBlank() || forms == null || forms.isEmpty()) {
            return List.of();
        }
        // 🔴 P1-14（2026-12-05）：**forms 数量与字段长度都必须有上限**。
        //
        // 每条 form 至少一次 resolveSkuId → 内部 HTTP 调 trade，且这段在 session 锁内串行。
        // 一次 POST body 有 N 个 form 就能放大成 N 次内部调用（N 无上限时可到数万），
        // 单连接即可把 trade 的内部接口压垮 —— 这是 P1-12 的最佳放大器。
        //
        // 50 是实测口径：一台柜一次开门识别不可能超过 50 件。
        if (forms.size() > MAX_FORMS) {
            log.warn("jiangyi recognition rejected: forms count {} exceeds limit {} deviceId={}",
                    forms.size(), MAX_FORMS, deviceId);
            return List.of();
        }
        // 批次B：先全量校验再逐条解析——总量上限/负价/负 classId 在打 trade 内部接口前拒绝，
        // 避免脏报文既放大内部调用又把异常数量带进结算。任一不合规整单 fail-closed（同映射未命中口径）。
        long totalQuantity = 0;
        for (Form form : forms) {
            if (form == null || form.quantity() == null || form.quantity() <= 0
                    || (form.price() != null && form.price() < 0)
                    || (form.classId() != null && form.classId() < 0)
                    || (form.thirdPid() != null && form.thirdPid() < 0)) {
                log.warn("jiangyi recognition form invalid deviceId={} form={}", deviceId, form);
                return List.of();
            }
            totalQuantity += form.quantity();
            if (totalQuantity > MAX_TOTAL_QUANTITY) {
                log.warn("jiangyi recognition rejected: total quantity {} exceeds limit {} deviceId={}",
                        totalQuantity, MAX_TOTAL_QUANTITY, deviceId);
                return List.of();
            }
            if (hasOverlongField(form)) {
                log.warn("jiangyi recognition rejected: form field longer than {} deviceId={} form={}",
                        MAX_FIELD_LEN, deviceId, form);
                return List.of();
            }
        }
        // 重复 SKU 合并（同 SKU 多行 classId/thirdPid 混报时下游只见一行，数量求和）
        java.util.Map<String, Integer> quantityBySku = new java.util.LinkedHashMap<>();
        for (Form form : forms) {
            String skuId = resolveSkuId(deviceId, form);
            if (skuId == null) {
                return List.of();
            }
            quantityBySku.merge(skuId, form.quantity(), Integer::sum);
        }
        List<VisionRecognitionResultDto.Item> items = new ArrayList<>(quantityBySku.size());
        quantityBySku.forEach((skuId, quantity) -> items.add(
                new VisionRecognitionResultDto.Item(skuId, quantity, VENDOR_FINAL_CONFIDENCE)));
        return items;
    }

    /** P1-14：单次识别上报的 form 数量上限（一台柜一次开门不可能超过这个量）。 */
    static final int MAX_FORMS = 50;
    /** 批次B：单次识别总件数上限（与 MAX_FORMS 同口径，防单行 quantity 塞天文数字）。 */
    static final int MAX_TOTAL_QUANTITY = 50;
    /**
     * 批次B置信度策略（显式化，非实测值）：将邑协议不提供置信信号，厂商上报即终局——
     * 归一化统一标 1.0、needReview=false，trade 侧置信度闸（SettlementConfidenceService）
     * 对将邑单因此恒放行。补偿控制在别处：映射未复核/未命中 fail-closed 转争议、
     * 总量与字段校验（本类）、原始报文留档抽检。金额/数量异常进争议的阈值属资金语义，
     * 需用户拍板后另行接入，禁止在此臆造阈值。厂商若将来提供置信字段，必须透传并退役本常量。
     */
    public static final double VENDOR_FINAL_CONFIDENCE = 1.0d;
    /** P1-14：映射输入字段长度上限（防「一个字段塞几十万字」放大解析与日志开销）。 */
    static final int MAX_FIELD_LEN = 128;

    /** 只校验会参与映射/落库/日志的字符串字段；price/quantity 是数字，另有取值范围。 */
    static boolean hasOverlongField(Form form) {
        return overlong(form.barCode())
                || overlong(form.productCode())
                || overlong(form.txtName())
                || overlong(form.specialId())
                || overlong(form.productName())
                || overlong(form.floorNum());
    }

    private static boolean overlong(String v) {
        return v != null && v.length() > MAX_FIELD_LEN;
    }

    /** thirdPid（将邑标准商品 id）优先，回落 classId 映射；两条都落空返回 null。 */
    private String resolveSkuId(String deviceId, Form form) {
        Integer thirdPid = form.thirdPid();
        if (thirdPid != null && thirdPid > 0) {
            Optional<String> linked = tradeInternalClient.resolveSkuByProduct(String.valueOf(thirdPid));
            if (linked.isPresent()) {
                log.info("jiangyi recognition resolved by thirdPid deviceId={} thirdPid={} classId={} skuId={}",
                        deviceId, thirdPid, form.classId(), linked.get());
                return linked.get();
            }
            log.warn("jiangyi thirdPid MISS deviceId={} thirdPid={} classId={} — 回落 classId 映射",
                    deviceId, thirdPid, form.classId());
        }
        if (form.classId() == null) {
            log.warn("jiangyi recognition form without classId deviceId={} form={} — fail-closed", deviceId, form);
            return null;
        }
        MappingView mapping = tradeInternalClient.resolveMapping(deviceId, form.classId()).orElse(null);
        if (mapping == null || mapping.skuId() == null || mapping.skuId().isBlank()) {
            log.warn("jiangyi class mapping MISS deviceId={} classId={} — fail-closed", deviceId, form.classId());
            return null;
        }
        return mapping.skuId();
    }

    /**
     * 厂商上报价合计（分）——CB-062 留档列，🔴 <b>绝不参与结算</b>（A 档：金额一律按我方 SKU 现价）。
     * 全无 price 字段（§4.2.10 形态报文）返回 null，用于区分「0 元单」与「报文不带价」。
     */
    public static Long vendorAmountCents(List<Form> forms) {
        if (forms == null || forms.isEmpty()) {
            return null;
        }
        long total = 0;
        boolean anyPriced = false;
        for (Form form : forms) {
            if (form.price() == null || form.quantity() == null) {
                continue;
            }
            anyPriced = true;
            total += (long) form.price() * form.quantity();
        }
        return anyPriced ? total : null;
    }

    /** modelVersion 组装（截断防护，不因超长让结算链路 400）。 */
    public static String modelVersion(String modelName) {
        String raw = "jiangyi:" + (modelName == null ? "unknown" : modelName);
        return raw.length() <= VisionRecognitionResultDto.MODEL_VERSION_MAX_LENGTH
                ? raw : raw.substring(0, VisionRecognitionResultDto.MODEL_VERSION_MAX_LENGTH);
    }

    /**
     * 上报商品行——字段名逐字对齐固件 {@code Forms} DTO（V16 §4.2.10 + §5.2.9 并集）。
     * 除 classId/quantity 外的字段在 §4.2.10 形态下可能整体缺席，故一律装箱类型。
     *
     * @param thirdPid    将邑标准商品 id（§5.2.9 M）；0/缺席 = 设备侧补货表没有这一行
     * @param price       厂商标价，<b>单位分</b>（§5.2.9 M）；仅存档，不参与结算
     * @param specialId   商户商品特殊 ID（§4.2.10 C，来源仍未经厂商定义，不用于解析）
     * @param txtName     模型 classes.txt 行名（固件按 CLASSES_NAME[classId] 回填）
     * @param barCode     条码（补货表有值时固件才带）
     * @param floorNum    货道号（固件字段为 String，原样保留）
     */
    public record Form(Integer classId,
                       Integer quantity,
                       Integer thirdPid,
                       Integer price,
                       String productName,
                       String specialId,
                       String barCode,
                       String txtName,
                       String productCode,
                       String floorNum) {}
}
