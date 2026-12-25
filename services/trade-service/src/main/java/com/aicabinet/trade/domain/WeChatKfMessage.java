package com.aicabinet.trade.domain;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;

/**
 * 微信小程序客服消息推送落库（V627，CB-039）：用户经 open-type=contact 进入客服会话后，
 * 微信把消息/进入会话事件推到回调端点，验签通过后逐条落行，供运营侧按 session_from
 * （mp_order:&lt;订单号&gt; / mp_dispute:&lt;争议单号&gt;）关联订单/争议上下文。
 * 只存必要字段，不存原始报文，避免无关个人信息沉淀。
 */
@TableName("wechat_kf_message")
@Getter
@Setter
public class WeChatKfMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 幂等键：SHA-256(openid|msgId 或 event|createTime|sessionFrom|content)，唯一索引防微信重推重复落行。 */
    private String dedupeKey;

    /** 发送者 openid（FromUserName）。 */
    private String openid;

    /** MsgType：text/image/miniprogrampage/event 等。 */
    private String msgType;

    /** Event（msgType=event 时，如 user_enter_tempsession）。 */
    private String event;

    /** 文本内容（截断 2048）；非文本为空。 */
    private String content;

    /** 图片/小程序卡片等媒体标识（MediaId），无则为空。 */
    private String mediaId;

    /** 进入会话来源（SessionFrom，含订单/争议非敏感标识）。 */
    private String sessionFrom;

    /** 微信消息 ID（MsgId），事件类可能为空。 */
    private String msgId;

    /** 微信侧创建时间（CreateTime，秒级 epoch）。 */
    private Long wxCreateTime;

    @TableField(fill = FieldFill.INSERT)
    private Instant createdAt;
}
