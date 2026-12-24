package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.MerchantIncidentAlert;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * 商户 P0 事件告警台账（V626）。全部状态推进走 CAS（WHERE 带前置状态），
 * 0 行 = 并发已推进，调用方不得重复发送 / 重复计费短信。
 */
@Mapper
public interface MerchantIncidentAlertMapper extends BaseTradeMapper<MerchantIncidentAlert> {

    /** 活跃行唯一（部分唯一索引）：并发重复上报只落一行，冲突静默。 */
    @Insert("INSERT INTO merchant_incident_alert "
            + "(device_id, alert_type, status, title, detail, first_seen_at, created_at, updated_at) "
            + "VALUES (#{deviceId}, #{alertType}, 'PENDING', #{title}, #{detail}, #{now}, #{now}, #{now}) "
            + "ON CONFLICT (device_id, alert_type) WHERE status IN ('PENDING','SENT','ACKED') DO NOTHING")
    int insertActiveIgnore(@Param("deviceId") String deviceId,
                           @Param("alertType") String alertType,
                           @Param("title") String title,
                           @Param("detail") String detail,
                           @Param("now") Instant now);

    @Select("SELECT * FROM merchant_incident_alert "
            + "WHERE device_id = #{deviceId} AND alert_type = #{alertType} "
            + "AND status IN ('PENDING','SENT','ACKED') LIMIT 1")
    MerchantIncidentAlert selectActive(@Param("deviceId") String deviceId,
                                       @Param("alertType") String alertType);

    /**
     * 商户可见的活跃告警（设备范围下推 SQL）。fail-closed：deviceIds 为 null 或空集
     * 一律返回 0 行，绝不退化为全表查询——调用方漏短路/范围解析异常时不越权泄露
     * 其他商户告警。全局范围（显式 admin）须走 {@link #selectActiveAll} 显式入口。
     */
    @Select({"<script>",
            "SELECT * FROM merchant_incident_alert",
            "WHERE status IN ('PENDING','SENT','ACKED')",
            "<choose>",
            "<when test='deviceIds != null and !deviceIds.isEmpty()'> AND device_id IN",
            "<foreach collection='deviceIds' item='did' open='(' separator=',' close=')'>#{did}</foreach></when>",
            "<otherwise> AND 1 = 0</otherwise>",
            "</choose>",
            "ORDER BY first_seen_at ASC LIMIT 200",
            "</script>"})
    List<MerchantIncidentAlert> selectActiveByDevices(@Param("deviceIds") Collection<String> deviceIds);

    /** 全局范围活跃告警：仅供服务层已核实全局范围（显式 admin）后调用，勿作默认查询。 */
    @Select("SELECT * FROM merchant_incident_alert "
            + "WHERE status IN ('PENDING','SENT','ACKED') "
            + "ORDER BY first_seen_at ASC LIMIT 200")
    List<MerchantIncidentAlert> selectActiveAll();

    /** 补报扫描：未确认且（待发送，或已发送但短信兜底到期）——到期判定在服务层按配置算。 */
    @Select("SELECT * FROM merchant_incident_alert "
            + "WHERE status IN ('PENDING','SENT') AND acked_at IS NULL "
            + "ORDER BY first_seen_at ASC LIMIT #{limit}")
    List<MerchantIncidentAlert> selectUnacked(@Param("limit") int limit);

    /** 认领一次发送尝试（节流 + 防多实例重复推）：距上次尝试不足 retryBefore 不认领。 */
    @Update("UPDATE merchant_incident_alert "
            + "SET attempt_count = attempt_count + 1, last_attempt_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING' "
            + "AND (last_attempt_at IS NULL OR last_attempt_at < #{retryBefore})")
    int claimAttempt(@Param("id") Long id,
                     @Param("now") Instant now,
                     @Param("retryBefore") Instant retryBefore);

    @Update("UPDATE merchant_incident_alert SET ops_sent_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND ops_sent_at IS NULL AND status IN ('PENDING','SENT')")
    int markOpsSent(@Param("id") Long id, @Param("now") Instant now);

    /** 商户腿送达：PENDING → SENT（边沿标记由服务层在此成功后才落 Redis）。 */
    @Update("UPDATE merchant_incident_alert "
            + "SET status = 'SENT', merchant_sent_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int markMerchantSent(@Param("id") Long id, @Param("now") Instant now);

    /**
     * 认领一次短信兜底（先占额再发）：未确认、未超每事件上限、距上次短信已过间隔才认领。
     * 发送失败由 {@link #releaseSmsClaim} 回退计数（间隔锚点保留，防失败重试刷短信）。
     */
    @Update("UPDATE merchant_incident_alert "
            + "SET sms_count = sms_count + 1, last_sms_at = #{now}, updated_at = #{now} "
            + "WHERE id = #{id} AND status IN ('PENDING','SENT') AND acked_at IS NULL "
            + "AND sms_count < #{maxSms} "
            + "AND (last_sms_at IS NULL OR last_sms_at < #{smsBefore})")
    int claimSms(@Param("id") Long id,
                 @Param("now") Instant now,
                 @Param("smsBefore") Instant smsBefore,
                 @Param("maxSms") int maxSms);

    @Update("UPDATE merchant_incident_alert "
            + "SET sms_count = GREATEST(sms_count - 1, 0), updated_at = #{now} WHERE id = #{id}")
    int releaseSmsClaim(@Param("id") Long id, @Param("now") Instant now);

    /** 商户确认回执：确认后停补报与短信兜底（幂等，已确认/已恢复 0 行）。 */
    @Update("UPDATE merchant_incident_alert "
            + "SET status = 'ACKED', acked_at = #{now}, acked_by_user_id = #{userId}, updated_at = #{now} "
            + "WHERE device_id = #{deviceId} AND alert_type = #{alertType} "
            + "AND status IN ('PENDING','SENT')")
    int ack(@Param("deviceId") String deviceId,
            @Param("alertType") String alertType,
            @Param("userId") Long userId,
            @Param("now") Instant now);

    /** 设备恢复 / 解锁结案：活跃行全部转 RESOLVED，下次同类事件新建行。 */
    @Update("UPDATE merchant_incident_alert "
            + "SET status = 'RESOLVED', resolved_at = #{now}, updated_at = #{now} "
            + "WHERE device_id = #{deviceId} AND alert_type = #{alertType} "
            + "AND status IN ('PENDING','SENT','ACKED')")
    int resolve(@Param("deviceId") String deviceId,
                @Param("alertType") String alertType,
                @Param("now") Instant now);
}
