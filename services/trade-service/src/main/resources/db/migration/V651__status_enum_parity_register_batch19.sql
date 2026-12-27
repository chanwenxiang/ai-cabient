-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（CI 红灯 R20 P3-1 status-enum-parity 收口：10 份存量迁移的 13 个状态
--   列 CHECK 定义落在未登记迁移，三方对齐全盲；已发布迁移不改 checksum，本迁移前向重建为
--   NOT VALID 并登记 MIGRATIONS + status-check-inventory + 字典族）
-- LOCK_RISK: low（12 张表中 4 张为新建空表、其余为配置/治理小表，DROP/ADD CHECK ... NOT VALID
--   只取短暂 ACCESS EXCLUSIVE，不扫存量行；新写入即受约束）
-- ROLLING_COMPAT: breaking（约束 DROP 后以同值域重建；尚无生产数据，测试服可停机窗口执行，
--   迁移前停旧副本/停写。值域与原定义完全一致，旧副本合法写入不受影响）
-- ROLLBACK: 可逆——各 CHECK 恢复原迁移形态（同值域，去 NOT VALID）；
--   重建约束名前须先删除本迁移新增的 chk_settlement_payee_status /
--   chk_settlement_payee_account_status / chk_merchant_debt_recovery_status
-- TABLES: notification_dispatch_outbox, settlement_payee, settlement_payee_account,
--         device_settlement_credential, device_event_outbox, merchant_wallet_adjust_hold,
--         merchant, merchant_debt_recovery, provider_profit_sharing_instruction,
--         recall_target, cs_money_action, merchant_incident_alert（仅状态 CHECK NOT VALID 重建）
-- COMPETITOR_REF: CB-088（服务号通知重试终态）, CB-093（第三方收款方主数据）, CB-022（设备凭据与鉴权）, CB-062（设备上报留痕）, CB-086（商户钱包可为负边界）, CB-058（积分待扣与批次溯源）, CB-083（消息触达双通道）, CB-102（短信兜底与告警）
-- NOTES:
--   · CI build job `check-status-enum-parity` 红：13 个状态列的 CHECK 最后定义落在未登记迁移
--     （V531/V534/V595/V596/V605/V608/V611/V621/V625/V626），门禁按最后定义取域 ⇒ 三方对齐
--     完全失明。已发布迁移不得重写（Flyway checksum，铁律 50），故本迁移把 13 条 CHECK 以
--     原值域 NOT VALID 前向重建，再登记进 MIGRATIONS + status-check-inventory + 字典族
--     （同 V643/V647/V649 先例）。
--   · 约束名：原内联未命名约束（settlement_payee / settlement_payee_account /
--     merchant_debt_recovery）DROP 旧默认名后统一命名 chk_<table>_status；其余保留原名。
--     旧命名约束（chk_notification_dispatch_outbox_status 等）先 DROP IF EXISTS 再同名重建。
--   · 值域逐列照抄原迁移（一字不改）：
--       notification_dispatch_outbox.status   PENDING/FAILED/SENT/DEAD（V534 已扩 DEAD）
--       settlement_payee.status               ACTIVE/DISABLED
--       settlement_payee_account.status       ACTIVE/DISABLED
--       device_settlement_credential.status   ACTIVE/REVOKED
--       device_event_outbox.status            PENDING/FAILED/SENT/DEAD
--       merchant_wallet_adjust_hold.status    HELD/RELEASED/REVERSED
--       merchant.qualification_status         PENDING/APPROVED/REJECTED
--       merchant.exit_status                  NONE/EXIT_FROZEN/EXIT_OBSERVING/EXIT_SETTLED/EXIT_COMPLETED
--       merchant_debt_recovery.status         OPEN/RECOVERED/WRITTEN_OFF
--       provider_profit_sharing_instruction.status PENDING/SUBMITTED/RETURN_PENDING/RETURNED/FAILED
--       recall_target.status                  ISSUED/CONTROL_HELD/SKIPPED_COOLDOWN
--       cs_money_action.status                RESERVED/PENDING_APPROVAL/APPROVED/REJECTED/EXECUTED/RELEASED
--       merchant_incident_alert.status        PENDING/SENT/ACKED/RESOLVED
--   · 部署前脏值探针（应全部返回 0 行；非 0 先处置再考虑 VALIDATE，迁移内不 VALIDATE）：
--       SELECT 'notification_dispatch_outbox', status, count(*) FROM notification_dispatch_outbox
--        WHERE status NOT IN ('PENDING','FAILED','SENT','DEAD') GROUP BY 1,2
--       UNION ALL SELECT 'settlement_payee', status, count(*) FROM settlement_payee
--        WHERE status NOT IN ('ACTIVE','DISABLED') GROUP BY 1,2
--       UNION ALL SELECT 'settlement_payee_account', status, count(*) FROM settlement_payee_account
--        WHERE status NOT IN ('ACTIVE','DISABLED') GROUP BY 1,2
--       UNION ALL SELECT 'device_settlement_credential', status, count(*) FROM device_settlement_credential
--        WHERE status NOT IN ('ACTIVE','REVOKED') GROUP BY 1,2
--       UNION ALL SELECT 'device_event_outbox', status, count(*) FROM device_event_outbox
--        WHERE status NOT IN ('PENDING','FAILED','SENT','DEAD') GROUP BY 1,2
--       UNION ALL SELECT 'merchant_wallet_adjust_hold', status, count(*) FROM merchant_wallet_adjust_hold
--        WHERE status NOT IN ('HELD','RELEASED','REVERSED') GROUP BY 1,2
--       UNION ALL SELECT 'merchant', qualification_status, count(*) FROM merchant
--        WHERE qualification_status NOT IN ('PENDING','APPROVED','REJECTED') GROUP BY 1,2
--       UNION ALL SELECT 'merchant', exit_status, count(*) FROM merchant
--        WHERE exit_status NOT IN ('NONE','EXIT_FROZEN','EXIT_OBSERVING','EXIT_SETTLED','EXIT_COMPLETED') GROUP BY 1,2
--       UNION ALL SELECT 'merchant_debt_recovery', status, count(*) FROM merchant_debt_recovery
--        WHERE status NOT IN ('OPEN','RECOVERED','WRITTEN_OFF') GROUP BY 1,2
--       UNION ALL SELECT 'provider_profit_sharing_instruction', status, count(*) FROM provider_profit_sharing_instruction
--        WHERE status NOT IN ('PENDING','SUBMITTED','RETURN_PENDING','RETURNED','FAILED') GROUP BY 1,2
--       UNION ALL SELECT 'recall_target', status, count(*) FROM recall_target
--        WHERE status NOT IN ('ISSUED','CONTROL_HELD','SKIPPED_COOLDOWN') GROUP BY 1,2
--       UNION ALL SELECT 'cs_money_action', status, count(*) FROM cs_money_action
--        WHERE status NOT IN ('RESERVED','PENDING_APPROVAL','APPROVED','REJECTED','EXECUTED','RELEASED') GROUP BY 1,2
--       UNION ALL SELECT 'merchant_incident_alert', status, count(*) FROM merchant_incident_alert
--        WHERE status NOT IN ('PENDING','SENT','ACKED','RESOLVED') GROUP BY 1,2;
--   · 字典族：13 个族同步写入 SysDictBootstrap + packages/shared-dict（与 CHECK 同源），
--     文案来自各迁移 COMMENT；inventory maxPendingColumns 87 − 81 = 6。

ALTER TABLE notification_dispatch_outbox
    DROP CONSTRAINT IF EXISTS chk_notification_dispatch_outbox_status;
ALTER TABLE notification_dispatch_outbox
    ADD CONSTRAINT chk_notification_dispatch_outbox_status
    CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD'))
    NOT VALID;

ALTER TABLE settlement_payee
    DROP CONSTRAINT IF EXISTS chk_settlement_payee_status;
ALTER TABLE settlement_payee
    DROP CONSTRAINT IF EXISTS settlement_payee_status_check;
ALTER TABLE settlement_payee
    ADD CONSTRAINT chk_settlement_payee_status
    CHECK (status IN ('ACTIVE', 'DISABLED'))
    NOT VALID;

ALTER TABLE settlement_payee_account
    DROP CONSTRAINT IF EXISTS chk_settlement_payee_account_status;
ALTER TABLE settlement_payee_account
    DROP CONSTRAINT IF EXISTS settlement_payee_account_status_check;
ALTER TABLE settlement_payee_account
    ADD CONSTRAINT chk_settlement_payee_account_status
    CHECK (status IN ('ACTIVE', 'DISABLED'))
    NOT VALID;

ALTER TABLE device_settlement_credential
    DROP CONSTRAINT IF EXISTS ck_device_settlement_credential_status;
ALTER TABLE device_settlement_credential
    ADD CONSTRAINT ck_device_settlement_credential_status
    CHECK (status IN ('ACTIVE', 'REVOKED'))
    NOT VALID;

ALTER TABLE device_event_outbox
    DROP CONSTRAINT IF EXISTS ck_device_event_outbox_status;
ALTER TABLE device_event_outbox
    ADD CONSTRAINT ck_device_event_outbox_status
    CHECK (status IN ('PENDING', 'FAILED', 'SENT', 'DEAD'))
    NOT VALID;

ALTER TABLE merchant_wallet_adjust_hold
    DROP CONSTRAINT IF EXISTS ck_merchant_adjust_hold_status;
ALTER TABLE merchant_wallet_adjust_hold
    ADD CONSTRAINT ck_merchant_adjust_hold_status
    CHECK (status IN ('HELD', 'RELEASED', 'REVERSED'))
    NOT VALID;

ALTER TABLE merchant
    DROP CONSTRAINT IF EXISTS ck_merchant_qualification_status;
ALTER TABLE merchant
    ADD CONSTRAINT ck_merchant_qualification_status
    CHECK (qualification_status IN ('PENDING', 'APPROVED', 'REJECTED'))
    NOT VALID;

ALTER TABLE merchant
    DROP CONSTRAINT IF EXISTS ck_merchant_exit_status;
ALTER TABLE merchant
    ADD CONSTRAINT ck_merchant_exit_status
    CHECK (exit_status IN ('NONE', 'EXIT_FROZEN', 'EXIT_OBSERVING', 'EXIT_SETTLED', 'EXIT_COMPLETED'))
    NOT VALID;

ALTER TABLE merchant_debt_recovery
    DROP CONSTRAINT IF EXISTS chk_merchant_debt_recovery_status;
ALTER TABLE merchant_debt_recovery
    DROP CONSTRAINT IF EXISTS merchant_debt_recovery_status_check;
ALTER TABLE merchant_debt_recovery
    ADD CONSTRAINT chk_merchant_debt_recovery_status
    CHECK (status IN ('OPEN', 'RECOVERED', 'WRITTEN_OFF'))
    NOT VALID;

ALTER TABLE provider_profit_sharing_instruction
    DROP CONSTRAINT IF EXISTS ck_provider_ps_status;
ALTER TABLE provider_profit_sharing_instruction
    ADD CONSTRAINT ck_provider_ps_status
    CHECK (status IN ('PENDING', 'SUBMITTED', 'RETURN_PENDING', 'RETURNED', 'FAILED'))
    NOT VALID;

ALTER TABLE recall_target
    DROP CONSTRAINT IF EXISTS ck_recall_target_status;
ALTER TABLE recall_target
    ADD CONSTRAINT ck_recall_target_status
    CHECK (status IN ('ISSUED', 'CONTROL_HELD', 'SKIPPED_COOLDOWN'))
    NOT VALID;

ALTER TABLE cs_money_action
    DROP CONSTRAINT IF EXISTS ck_cs_money_action_status;
ALTER TABLE cs_money_action
    ADD CONSTRAINT ck_cs_money_action_status
    CHECK (status IN ('RESERVED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'EXECUTED', 'RELEASED'))
    NOT VALID;

ALTER TABLE merchant_incident_alert
    DROP CONSTRAINT IF EXISTS ck_merchant_incident_alert_status;
ALTER TABLE merchant_incident_alert
    ADD CONSTRAINT ck_merchant_incident_alert_status
    CHECK (status IN ('PENDING', 'SENT', 'ACKED', 'RESOLVED'))
    NOT VALID;
