package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.JiangyiClassMapping;
import com.aicabinet.trade.mapper.JiangyiClassMappingMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

/**
 * 将邑 class_id → SKU 映射服务（CB-022）。
 * <p>gateway 收识别上报后经内部接口调用 {@link #resolveActive}：命中 → 以映射 SKU
 * 生成 items（金额我方算，分）；未命中 → gateway 对该会话触发 recognize-timeout，
 * fail-closed 转 DISPUTED（宁可人工介入，不算错账）。</p>
 *
 * <p>低频查询（每会话识别一次）直接查库，不设缓存：映射状态在管理侧随时变更，
 * 缓存一致性复杂度高于查询成本。</p>
 */
@Service
public class JiangyiClassMappingService {

    private final JiangyiClassMappingMapper jiangyiClassMappingMapper;
    private final AdminAuditService auditService;

    public JiangyiClassMappingService(JiangyiClassMappingMapper jiangyiClassMappingMapper,
                                      AdminAuditService auditService) {
        this.jiangyiClassMappingMapper = jiangyiClassMappingMapper;
        this.auditService = auditService;
    }

    /** ACTIVE 映射点查；empty = 未命中（调用方 fail-closed）。 */
    public Optional<JiangyiClassMapping> resolveActive(String deviceId, Integer classId) {
        if (deviceId == null || deviceId.isBlank() || classId == null) {
            return Optional.empty();
        }
        return jiangyiClassMappingMapper.findActive(deviceId, classId);
    }

    public List<JiangyiClassMapping> listByDevice(String deviceId) {
        return jiangyiClassMappingMapper.listByDevice(deviceId);
    }

    /**
     * 幂等 upsert（admin 人工建立 / 后续模型同步预生成共用入口）。
     *
     * <p>服务层统一校验（admin 与 internal 两入口共用）：负 classId 是复核重算的
     * 腾位哨兵（V400），人工/内部入口写入或激活会把已失效挂接重新点亮成错映射；
     * ACTIVE 但无 SKU 的行识别仍 fail-closed，却在页面上显示「已生效」，同样拒绝。</p>
     */
    public JiangyiClassMapping upsert(Long operatorId, JiangyiClassMapping mapping) {
        if (mapping == null || mapping.getDeviceId() == null || mapping.getDeviceId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 不能为空");
        }
        mapping.setDeviceId(mapping.getDeviceId().trim());
        requireNonNegativeClassId(mapping.getClassId());
        String status = mapping.getStatus() == null ? "DISABLED" : mapping.getStatus().trim();
        if (!"ACTIVE".equals(status) && !"DISABLED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 仅支持 ACTIVE/DISABLED");
        }
        mapping.setStatus(status);
        if (mapping.getSkuId() != null && mapping.getSkuId().isBlank()) {
            mapping.setSkuId(null);
        }
        if ("ACTIVE".equals(status) && mapping.getSkuId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "启用映射必须先挂 SKU：无 SKU 的 ACTIVE 行识别仍会转争议，却显示已生效");
        }
        jiangyiClassMappingMapper.upsert(mapping);
        if (mapping.getSkuId() == null) {
            // internal 入口传空 SKU = 解除挂接，必须真清列；mapper.upsert 的 NOT_NULL
            // 策略是给 MODEL_SYNC 保 SKU 用的，不能在此沿用。
            // modelName 传空是「保留」语义（admin 编辑不回传 modelName），不清列。
            jiangyiClassMappingMapper.clearSkuAndModel(mapping.getDeviceId(), mapping.getClassId(),
                    true, false);
        }
        JiangyiClassMapping saved = jiangyiClassMappingMapper
                .findOne(mapping.getDeviceId(), mapping.getClassId())
                .orElse(mapping);
        auditService.appendLog(operatorId, "JIANGYI_CLASS_MAPPING_UPSERT", "JIANGYI_CLASS_MAPPING",
                mapping.getDeviceId() + ":" + mapping.getClassId(),
                "modelName=" + mapping.getModelName() + ",textName=" + mapping.getTextName()
                        + ",skuId=" + mapping.getSkuId() + ",status=" + mapping.getStatus()
                        + ",source=" + mapping.getSource());
        return saved;
    }

    /**
     * MODEL_SYNC 预生成行人工确认后激活；停用即时生效（下次解析即 fail-closed）。
     *
     * <p>行不存在、负哨兵编号、无 SKU 启用都显式报错，不再回 rows=0 的假成功
     * （前端据此提示「已启用，下次识别即生效」会误导运营）。</p>
     */
    public int setStatus(Long operatorId, String deviceId, Integer classId, boolean active) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "deviceId 不能为空");
        }
        String device = deviceId.trim();
        requireNonNegativeClassId(classId);
        JiangyiClassMapping row = jiangyiClassMappingMapper.findOne(device, classId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "识别映射不存在：" + device + ":" + classId));
        if (active && (row.getSkuId() == null || row.getSkuId().isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该映射尚未挂 SKU，不能启用：请先编辑挂接 SKU 再启用");
        }
        int rows = jiangyiClassMappingMapper.setStatus(device, classId, active);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "识别映射状态未变更（可能已被并发修改），请刷新后重试");
        }
        auditService.appendLog(operatorId, "JIANGYI_CLASS_MAPPING_STATUS", "JIANGYI_CLASS_MAPPING",
                device + ":" + classId, "active=" + active + ",rows=" + rows);
        return rows;
    }

    private static void requireNonNegativeClassId(Integer classId) {
        if (classId == null || classId < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "classId 必须为非负整数（负编号是复核腾位哨兵，不可人工写入或启停）");
        }
    }
}
