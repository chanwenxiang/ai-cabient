-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-24 识别报文可靠性：复用 V596 device_event_outbox 承接归一化前原始报文 inbox）
-- LOCK_RISK: low（仅放宽 device_event_outbox 一条 CHECK 约束并更新注释；约束校验扫描该表，表为转发失败事件量级）
-- ROLLING_COMPAT: breaking（DROP CONSTRAINT事件类型CHECK；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——先确认无 event_type='RECOGNITION_RAW' 未处置行，再把 CHECK 收回 ('RECOGNITION','OPEN_FAILED')
-- TABLES: device_event_outbox（改 CHECK 约束，无新表/新列）
-- COMPETITOR_REF: N/A——设备上报转发可靠性基础设施（durable inbox/outbox），非竞品功能对标项
-- NOTES: 此前原始识别报文只在 gateway 归一化/转发后于 finally 里 fire-and-forget 留档
--        （jiangyi_recognition_report），trade 不可达或归一化抛异常时原文即丢，只剩日志。
--        本迁移新增事件类型 RECOGNITION_RAW：gateway 入口在归一化前先把原始报文入队本表
--        （trade 不可达时 Redis 暂存补入队，同 V596 机制），trade 定时投递落
--        jiangyi_recognition_report（outcome=RAW_INBOX）后标记 SENT，失败退避重试、
--        超限 DEAD + 运营异常卡。biz_key=RECOGNITION_RAW:{sessionId}:{原文哈希16}，
--        只含不可变元素（会话 + 原文内容），同报文重报幂等、更正报文不同键不被吞。
--        结算语义不变：归一化后转发失败仍走既有 RECOGNITION 事件重投。

ALTER TABLE device_event_outbox
    DROP CONSTRAINT IF EXISTS ck_device_event_outbox_event_type;

ALTER TABLE device_event_outbox
    ADD CONSTRAINT ck_device_event_outbox_event_type
        CHECK (event_type IN ('RECOGNITION', 'OPEN_FAILED', 'RECOGNITION_RAW'));

COMMENT ON TABLE device_event_outbox IS '设备事件 durable outbox/inbox：识别原始报文归一化前入队（RECOGNITION_RAW）、gateway 转发识别/开门失败失败入队，trade 定时重试投递，超限 DEAD+运营告警';
COMMENT ON COLUMN device_event_outbox.biz_key IS '幂等业务键（不可变元素）：RECOGNITION:{sessionId}:{items哈希16} / OPEN_FAILED:{sessionId}:{pullFailed} / RECOGNITION_RAW:{sessionId}:{原文哈希16}';
COMMENT ON COLUMN device_event_outbox.payload_json IS '投递原文 JSON：RECOGNITION=VisionRecognitionResultDto，OPEN_FAILED={sessionId,reason,deviceId,pullFailed}，RECOGNITION_RAW=将邑识别原始请求体{orderNo,transactionId,payType,forms}';
