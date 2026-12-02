-- MIGRATION_KIND: schema
-- COMPETITOR_REF: N/A（打款状态机内部标记列，不涉及业务内容词；见 V537/撤回单号规则）
-- MIGRATION_REVIEWED: yes（2026-12-02 二审 P2：渠道明确拒绝标记，重试入口据此拦截同号重试；
--        微信商家转账官方口径：终态失败必须换单号，同号重试会被判重复）
-- LOCK_RISK: low（ADD COLUMN ... DEFAULT FALSE 非空默认，PostgreSQL 11+ 不重写表）
-- TABLES: merchant_withdraw_request (+1), line_withdraw_request (+1)
-- NOTES: 「渠道明确拒绝」与「本地失败/通道未就绪」必须区分：前者同号重试必然徒劳
--        （且会进 PAYING 假在途 + 多发失败通知），后者应允许重试。落 FAILED 时由
--        finalizeFromChannel 写入；重试入口（replayPayout）遇 true 直接 409 引导重新申请。

ALTER TABLE merchant_withdraw_request
    ADD COLUMN IF NOT EXISTS channel_rejected BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE line_withdraw_request
    ADD COLUMN IF NOT EXISTS channel_rejected BOOLEAN NOT NULL DEFAULT FALSE;
