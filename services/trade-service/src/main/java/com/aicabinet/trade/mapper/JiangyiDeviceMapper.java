package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.JiangyiDevice;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

import java.time.Instant;
import java.util.List;

@Mapper
public interface JiangyiDeviceMapper extends BaseTradeMapper<JiangyiDevice> {

    /** 全部已绑定柜机（商品学习库的柜机清单：只有 BOUND 才谈得上采集与上架）。 */
    default List<JiangyiDevice> listBound() {
        return selectList(Wrappers.<JiangyiDevice>lambdaQuery()
                .eq(JiangyiDevice::getStatus, "BOUND")
                .orderByAsc(JiangyiDevice::getCreatedAt)
                .orderByAsc(JiangyiDevice::getDeviceId));
    }

    /** SN 点查（入驻幂等判定、token 签发按 SN 查）。 */
    default JiangyiDevice findByDeviceSn(String deviceSn) {
        return selectOne(Wrappers.<JiangyiDevice>lambdaQuery()
                .eq(JiangyiDevice::getDeviceSn, deviceSn));
    }

    /** identifier 点查（设备 WS 握手路径标识反查）。 */
    default JiangyiDevice findByIdentifier(String identifier) {
        return selectOne(Wrappers.<JiangyiDevice>lambdaQuery()
                .eq(JiangyiDevice::getIdentifier, identifier));
    }

    /**
     * token 签发回执：只记签发时间（方案 §3：吊销才 token_version+1，签发不 bump）。
     * gateway 经内部接口调用，本表不落 token 本体。
     */
    default int markTokenIssued(String deviceId, Instant issuedAt) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getTokenIssuedAt, issuedAt)
                .set(JiangyiDevice::getUpdatedAt, Instant.now())
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** 吊销：token_version+1，所有旧 token（claims.ver 落后于表值）即刻失效。 */
    default int bumpTokenVersion(String deviceId, Instant revokedAt) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .setSql("token_version = COALESCE(token_version, 0) + 1")
                .set(JiangyiDevice::getUpdatedAt, revokedAt)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** 激活开关（审计 A1/P0-3）：enabled=false 时调用方须随后 bumpTokenVersion 吊销存量 token。 */
    default int setAuthEnabled(String deviceId, boolean enabled, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getAuthEnabled, enabled)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** WS 在线心跳回执（gateway 维护）。 */
    default int markWsOnline(String deviceId, Instant onlineAt) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getLastWsOnlineAt, onlineAt)
                .set(JiangyiDevice::getUpdatedAt, Instant.now())
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    // ---------- 模型同步面（CB-023） ----------

    /** 模型下发回执回填：model_name/classes_version（classes_version=我方计算的 classes.txt sha256 前 12 位）。 */
    default int updateModelInfo(String deviceId, String modelName, String classesVersion, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getModelName, modelName)
                .set(JiangyiDevice::getClassesVersion, classesVersion)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /**
     * 记录设备自报的当前模型 classes.txt 地址（V498）：开机回执每次报回即覆盖。
     * <p>与 {@link #updateModelInfo} 分开：那条在「模型下发确认」时写，要求 classesVersion
     * 已计算好；本列只记设备事实地址，出厂预置模型（我方无下发记录）也要能写。</p>
     */
    default int markCurrentTxtUrl(String deviceId, String currentTxtUrl, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getCurrentTxtUrl, currentTxtUrl)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /**
     * 认领柜机当前模型版本（V400）：仅在 classes_version 未知（历史厂商直推、我方无下发记录）时写入，
     * 已有版本不覆盖——已知版本与审阅版本不符必须走人工确认，不能让一次重算顺手改掉版本。
     */
    default int adoptClassesVersionIfAbsent(String deviceId, String classesVersion, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getClassesVersion, classesVersion)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId)
                .and(w -> w.isNull(JiangyiDevice::getClassesVersion)
                        .or().eq(JiangyiDevice::getClassesVersion, "")));
    }

    /**
     * 映射复核通过（V400）：记录「审阅的是哪个 classes 版本」。
     * <p>🔴 只写戳，不写 classes_version —— 版本是柜机事实，复核是对该事实的确认；两者混写会让
     * 「复核」能把未知模型直接认证成审阅版本。</p>
     */
    default int stampMappingVerified(String deviceId, String classesVersion, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getMappingVerifiedVersion, classesVersion)
                .set(JiangyiDevice::getMappingVerifiedAt, at)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** 撤销复核戳（未知模型到达/下发超时：无法认定柜机到底在跑哪版 ⇒ 结算 fail-closed）。 */
    default int clearMappingVerification(String deviceId, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getMappingVerifiedVersion, null)
                .set(JiangyiDevice::getMappingVerifiedAt, null)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /**
     * 条件撤戳（MA-388）：只在复核戳<b>仍是比对时那一版</b>时才清空。
     *
     * <p>成因：开机回执的漂移检测在比完指纹→清戳之间有一段窗口（拉 OSS 那步本身可长到 3s+10s 超时），
     * 运营恰在此间复核通过并盖了新戳，无条件 {@code UPDATE … SET version=null} 会把刚盖的新戳抹掉。
     * 与「定时清扫禁拿快照直写状态」同一形态：判据读的是旧快照，写入必须带快照态谓词，
     * 0 行即说明状态已被别人推进 ⇒ 本条放弃。</p>
     *
     * @param expectedVersion 比对时读到的 {@code mapping_verified_version}
     * @return 受影响行数；0 = 戳已不是该版本（被并发复核换掉），调用方不得当成「撤成功」
     */
    default int clearMappingVerificationIfStill(String deviceId, String expectedVersion, Instant at) {
        if (expectedVersion == null || expectedVersion.isBlank()) {
            // 没有快照态就不能做条件更新，直接放弃（调用方本就在「戳为空即早退」之后）
            return 0;
        }
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getMappingVerifiedVersion, null)
                .set(JiangyiDevice::getMappingVerifiedAt, null)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId)
                .eq(JiangyiDevice::getMappingVerifiedVersion, expectedVersion));
    }

    /** 登记工控机机型（将邑原值 "76"/"88"，admin 录入/采集链路回填）。 */
    default int updateIndustrialControlModel(String deviceId, String industrialControlModel, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getIndustrialControlModel, industrialControlModel)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /**
     * 拓扑建档写入（V594）：topology_json 已由 JiangyiTopologyService 校验并规范化，
     * 版本在 SQL 内原子 +1（并发建档不丢版本）。传 null = 清除建档回退缺省，版本照样 +1 留痕。
     */
    default int updateTopology(String deviceId, String topologyJson, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getTopologyJson, topologyJson)
                .setSql("topology_version = COALESCE(topology_version, 0) + 1")
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** 进入采集模式（gather_locked_at=at，营业开门 409）。 */
    default int markGatherLocked(String deviceId, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getGatherLockedAt, at)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }

    /** 退出采集模式（清锁）。 */
    default int markGatherUnlocked(String deviceId, Instant at) {
        return update(null, Wrappers.<JiangyiDevice>lambdaUpdate()
                .set(JiangyiDevice::getGatherLockedAt, null)
                .set(JiangyiDevice::getUpdatedAt, at)
                .eq(JiangyiDevice::getDeviceId, deviceId));
    }
}
