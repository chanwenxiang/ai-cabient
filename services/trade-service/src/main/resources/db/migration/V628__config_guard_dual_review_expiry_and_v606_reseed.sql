-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-24 落码自审 B 路 P0/P1 修复：配置守卫补漏 + 双人复核时效/去重/验旧值）
-- LOCK_RISK: low（system_config_change_request 小表改 CHECK/建部分唯一索引；system_config 单行级种子与锚定修复）
-- ROLLING_COMPAT: breaking（DROP CONSTRAINT配置变更状态CHECK扩EXPIRED；尚无生产数据，测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——DROP 部分唯一索引、CHECK 恢复三态（须先处理 EXPIRED 行）；V606 补种行删除后回落代码默认值
-- TABLES: system_config_change_request（状态域 +EXPIRED、PENDING 去重唯一索引、存量超期/重复单置 EXPIRED）,
--         system_config（V606 九键补种、双人复核开关脏值锚定修复/缺行补种）
-- COMPETITOR_REF: N/A（内部运维治理：危险配置 maker-checker 的时效与去重，无竞品功能面对应）
-- NOTES:
--   · 双人复核单时效 72 小时（代码 SystemConfigService.CHANGE_REQUEST_TTL）：存量超期 PENDING
--     在此置 EXPIRED，之后由服务层在批准/新提交时判超期，批准超期单拒绝生效。
--   · 去重：同 config_key+action 至多一张 PENDING（部分唯一索引）；存量重复单保留最新一张，
--     其余置 EXPIRED，避免建索引失败或多张待审单互相覆盖生效顺序。
--   · V606 九键此前未在 SystemConfigService 注册，删除后无法经运营台重建；代码侧已注册，
--     本迁移补种使删行后可由迁移/运营台恢复（ON CONFLICT DO NOTHING，不覆盖现值）。
--   · ops.config.dual_review.enabled 存量拼错值按 fail-closed 锚定修复为 true（显式 false/0 不动，
--     那是经复核批准的关闭态）；缺行补种 true。

ALTER TABLE system_config_change_request
    DROP CONSTRAINT IF EXISTS ck_sys_cfg_change_status;
ALTER TABLE system_config_change_request
    ADD CONSTRAINT ck_sys_cfg_change_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'));

UPDATE system_config_change_request
   SET status = 'EXPIRED', reviewed_at = NOW()
 WHERE status = 'PENDING'
   AND created_at <= NOW() - INTERVAL '72 hours';

UPDATE system_config_change_request
   SET status = 'EXPIRED', reviewed_at = NOW()
 WHERE request_id IN (
       SELECT request_id FROM (
           SELECT request_id,
                  ROW_NUMBER() OVER (PARTITION BY config_key, action
                                     ORDER BY created_at DESC, request_id DESC) AS rn
             FROM system_config_change_request
            WHERE status = 'PENDING'
       ) dup WHERE dup.rn > 1
 );

CREATE UNIQUE INDEX IF NOT EXISTS ux_sys_cfg_change_pending_key_action
    ON system_config_change_request (config_key, action)
    WHERE status = 'PENDING';

INSERT INTO system_config (config_key, config_value, description, updated_at)
VALUES
('account.delete.newcomer_cooldown_days', '180', '注销后重注册新人冷却天数：期内同一手机号/微信不视为新人（不享新人/邀请权益）', NOW()),
('compensation.mischarge.full_refund', 'true', '客服赔付标准：误扣是否全额退', NOW()),
('compensation.mischarge.coupon_cents', '500', '客服赔付标准：误扣补偿券面额（分）', NOW()),
('compensation.expired_item.multiplier', '3', '客服赔付标准：过期品退一赔倍数（赔付部分=商品价×倍数）', NOW()),
('compensation.expired_item.cap_cents', '100000', '客服赔付标准：过期品赔付部分上限（分）', NOW()),
('compensation.dispute_overdue.hours', '72', '客服赔付标准：争议超该小时未结触发补偿', NOW()),
('compensation.dispute_overdue.coupon_cents', '500', '客服赔付标准：争议超时未结补偿券面额（分）', NOW()),
('compensation.approval.auto_max_cents', '2000', '客服赔付审批分级：客服自批上限（分，含）', NOW()),
('compensation.approval.supervisor_max_cents', '20000', '客服赔付审批分级：主管审批上限（分，含），超出经理/财务批', NOW()),
('ops.config.dual_review.enabled', 'true', '危险配置双人复核开关（关闭本身需复核）', NOW())
ON CONFLICT (config_key) DO NOTHING;

UPDATE system_config
   SET config_value = 'true', updated_at = NOW()
 WHERE config_key = 'ops.config.dual_review.enabled'
   AND lower(trim(config_value)) NOT IN ('true', 'false', '1', '0');
