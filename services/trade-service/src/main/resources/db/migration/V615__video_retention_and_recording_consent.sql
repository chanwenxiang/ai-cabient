-- MIGRATION_KIND: backfill（scheduled_task 种子 + 索引 + 注释）
-- MIGRATION_REVIEWED: yes（2026-12-24 录像删除+同意：隐私政策承诺录像保存 90 天到期自动删除此前无实现；首次开门录像单独同意无服务端证据链）
-- LOCK_RISK: low（scheduled_task 单行条件插入；jiangyi_order_video 上建普通索引——该表为视频台账量级，若存量已达百万级请改 CONCURRENTLY 分步执行；仅改注释）
-- ROLLBACK: 可逆——删除 video-retention-purge 种子行（或运营台停用）、DROP INDEX idx_jiangyi_order_video_reported_at；已删除的录像对象不可逆（本就是到期删除语义）
-- TABLES: scheduled_task (+1), jiangyi_order_video (index), user_consent_log (comment)
-- NOTES:
--   · VideoRetentionScheduler 每日 03:40（Asia/Shanghai）删超保留期录像：jiangyi_order_video
--     经 gateway 内部面删 OSS 对象后删行；shopping_session.video_uri/video_clips 删 MinIO
--     对象后清字段。对象删失败保留 DB 行重试 + 运营异常卡 VIDEO_RETENTION_DELETE_FAILED。
--   · 争议豁免选「结案后 90 天」：会话 DISPUTED / 工单 OPEN·RESOLVED 不删，CLOSED 后再留 90 天。
--   · 保留天数 aicabinet.video.retention-days 默认 90（与隐私政策承诺一致）。
--   · 默认启用（enabled=TRUE）：政策已承诺自动删除，默认停用等于继续违约；与库存类
--     默认停用任务不同，本任务只删到期录像、不动资金/库存。
--   · 录像单独同意复用 user_consent_log：consent_type=VIDEO_RECORDING，版本 2026-12，
--     (user_id, consent_type, policy_version) 唯一键天然幂等，无需新表。
--   · 前置条件：网关 RAM 角色须授予 oss:DeleteObject（inline Policy 只能收窄不能扩权），
--     未授权时删除恒失败并落异常卡，不会假装删成功。

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('video-retention-purge', '录像90天到期删除', 'DEVICE', '每日 03:40（Asia/Shanghai）', TRUE,
 'V614：删超保留期（默认90天）录像对象+DB同步（将邑OSS经网关内部面、会话MinIO直删）；对象删失败保留DB重试+异常卡VIDEO_RETENTION_DELETE_FAILED；争议中（DISPUTED/未结工单）豁免至结案后90天')
ON CONFLICT (task_key) DO NOTHING;

CREATE INDEX IF NOT EXISTS idx_jiangyi_order_video_reported_at
    ON jiangyi_order_video (reported_at);

COMMENT ON TABLE user_consent_log IS
    '用户同意留痕（AU-149/V614）：PRIVACY_POLICY=登录时隐私政策同意；ACCOUNT_DELETE=自助注销动作；VIDEO_RECORDING=首次开门录像单独同意（版本2026-12起）';
