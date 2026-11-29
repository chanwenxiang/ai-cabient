-- MIGRATION_KIND: schema
-- COMPETITOR_REF: CB-088
-- MIGRATION_REVIEWED: yes（outbox 新增 DEAD 终态，重试超限的行不再无限重试，需人工排查后重放）
-- LOCK_RISK: low（仅替换 CHECK 约束，表内行数有限且校验瞬时完成）
-- TABLES: notification_dispatch_outbox
-- NOTES: WA-022：markFailed 重试达到 MAX_RETRY=10 后转 DEAD（next_retry_at 置空），
--        findDue 只捞 PENDING/FAILED，DEAD 天然退出重试扫描；先 DROP 后 ADD 兼容既有约束替换。
--        同步更新代码侧 NotificationDispatchOutboxService.markFailed 与 mapper.markDead。

ALTER TABLE notification_dispatch_outbox
    DROP CONSTRAINT chk_notification_dispatch_outbox_status;

ALTER TABLE notification_dispatch_outbox
    ADD CONSTRAINT chk_notification_dispatch_outbox_status
        CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD'));

COMMENT ON COLUMN notification_dispatch_outbox.status IS
    'PENDING 待投递 / FAILED 失败退避 / SENT 已投递 / DEAD 重试超限终态需人工排查';
