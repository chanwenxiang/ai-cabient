-- MIGRATION_KIND: backfill
-- 种类说明：feature（太严放宽 P0 机制：危险配置双人复核撤回/无复核人预警/超管破窗延迟生效，
--   scope 统一与最后超管保护为纯代码，菜单停用超管可见置灰为前端；本迁移只落破窗 schema、
--   RBAC 入口菜单恢复与破窗扫描任务种子）
-- MIGRATION_REVIEWED: yes（2026-12-25 用户批准太严放宽推荐全做；破窗=TOTP+原因+强审计+
--   1h 延迟生效可撤销+事后通知，有可用复核人时破窗不开放）
-- LOCK_RISK: low（system_config_change_request 小表加可空列/改 CHECK/重建部分唯一索引；
--   ops_permission 单行级恢复；scheduled_task 1 行种子）
-- ROLLING_COMPAT: breaking（状态 CHECK 扩 WITHDRAWN/BREAK_GLASS_PENDING；尚无生产数据，
--   测试服可停机窗口执行，迁移前停旧副本/停写）
-- ROLLBACK: 可逆——CHECK 恢复四态（须先处理 WITHDRAWN/BREAK_GLASS_PENDING 行）、
--   DROP 新增三列、部分唯一索引恢复仅 PENDING、删除调度种子行；菜单恢复不回滚（恢复入口）
-- TABLES: system_config_change_request (+3 columns, 状态域 +2, 去重索引扩),
--         ops_permission (RBAC 入口 3 行恢复 ACTIVE), scheduled_task (+1)
-- COMPETITOR_REF: N/A（内部运维治理：maker-checker 死锁的 break-glass 逃生口，无竞品功能面）
-- NOTES:
--   · break_glass/break_glass_reason/effective_at：破窗单延迟生效时刻=申请+1h，
--     窗口内申请人可撤回（WITHDRAWN），到期由 config-break-glass-apply 每分钟扫描生效
--     （APPROVED 且 break_glass=true，reviewer 恒空以满足 no-self-review CHECK）。
--   · 去重部分唯一索引扩到 BREAK_GLASS_PENDING：同键同动作至多一张未审结单，
--     破窗待生效期间不得再提交同键新单互相覆盖生效顺序。
--   · ops:rbac:role/menu/assign 恢复 ACTIVE：RBAC/菜单入口恒可达，停用会让权限码
--     从 findPermCodesByUserId 消失、连恢复入口一起没；代码侧 isBuiltInPermission
--     已同步保护（不可再停用/删除）。

ALTER TABLE system_config_change_request
    ADD COLUMN IF NOT EXISTS break_glass BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS break_glass_reason VARCHAR(512),
    ADD COLUMN IF NOT EXISTS effective_at TIMESTAMPTZ;

COMMENT ON COLUMN system_config_change_request.break_glass IS '破窗标记：APPROVED 且 true 表示超管单人破窗延迟生效';
COMMENT ON COLUMN system_config_change_request.break_glass_reason IS '破窗原因（必填，强审计与通知原文）';
COMMENT ON COLUMN system_config_change_request.effective_at IS '破窗延迟生效时刻（申请+1h），到期扫描生效，窗口内可撤回';

ALTER TABLE system_config_change_request
    DROP CONSTRAINT IF EXISTS ck_sys_cfg_change_status;
ALTER TABLE system_config_change_request
    ADD CONSTRAINT ck_sys_cfg_change_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED',
                          'WITHDRAWN', 'BREAK_GLASS_PENDING'));

DROP INDEX IF EXISTS ux_sys_cfg_change_pending_key_action;
CREATE UNIQUE INDEX ux_sys_cfg_change_pending_key_action
    ON system_config_change_request (config_key, action)
    WHERE status IN ('PENDING', 'BREAK_GLASS_PENDING');

CREATE INDEX IF NOT EXISTS idx_sys_cfg_change_break_glass_due
    ON system_config_change_request (effective_at)
    WHERE status = 'BREAK_GLASS_PENDING';

UPDATE ops_permission
   SET status = 'ACTIVE'
 WHERE perm_code IN ('ops:rbac:role', 'ops:rbac:menu', 'ops:rbac:assign')
   AND status <> 'ACTIVE';

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('config-break-glass-apply', '危险配置破窗延迟生效', 'OPS', '每 60 秒', TRUE,
 'V639：扫描到期 BREAK_GLASS_PENDING 破窗单并生效（Spring常驻，CAS审结+验旧值，超72h置EXPIRED告警）')
ON CONFLICT (task_key) DO NOTHING;

-- 零残留断言：调度种子必须在且启用（fail-loud，防「写了迁移却没生效」）
DO $config_dual_review_relax_break_glass$
DECLARE
    n bigint;
BEGIN
    SELECT count(*) INTO n FROM scheduled_task
    WHERE task_key = 'config-break-glass-apply' AND enabled;
    IF n <> 1 THEN
        RAISE EXCEPTION 'V639 断言失败：config-break-glass-apply 种子启用行数=%（期望 1）', n;
    END IF;
END
$config_dual_review_relax_break_glass$;
