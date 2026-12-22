-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-22 四端审查 B-1/B-3：多柜同步任务状态落库，新建小表）
-- LOCK_RISK: low（CREATE TABLE IF NOT EXISTS，表量级小、按 TTL 回收）
-- ROLLBACK: 可逆——删除新增表 jiangyi_multi_shelf_job（无存量数据依赖）
-- TABLES: jiangyi_multi_shelf_job（新建运营异步任务状态表，量级小）
-- COMPETITOR_REF: CB-071, CB-038
-- NOTES: B-1/B-3（四端代码审查 2026-12-22）——多柜同步上架任务状态此前只存进程内
--        ConcurrentHashMap：集群/滚动部署后轮询落到其他实例即 404，而提交动作已下发柜机，
--        运营会重复提交；prune 也只回收 COMPLETED，卡死 RUNNING 永不回收。
--        本表把任务快照落库（跨实例可读、重启可追溯失败），应用层对超过阈值的 RUNNING
--        标记为中断失败并在提示中要求到柜机核实（不自动重放已下发的提交）。

CREATE TABLE IF NOT EXISTS jiangyi_multi_shelf_job (
    job_id            VARCHAR(64)  PRIMARY KEY,
    operator_id       BIGINT,
    sku_id            VARCHAR(64)  NOT NULL,
    sku_name          VARCHAR(255),
    bar_code          VARCHAR(128),
    floor_num         INTEGER      NOT NULL DEFAULT 1,
    requested_devices INTEGER      NOT NULL DEFAULT 0,
    status            VARCHAR(16)  NOT NULL,
    devices_json      TEXT,
    created_at_ms     BIGINT       NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_jiangyi_multi_shelf_job_created
    ON jiangyi_multi_shelf_job (created_at_ms);

COMMENT ON TABLE jiangyi_multi_shelf_job IS '将邑多柜同步上架异步任务状态（B-1：跨实例/重启可查询）';
COMMENT ON COLUMN jiangyi_multi_shelf_job.status IS 'RUNNING / COMPLETED；RUNNING 超过阈值由 prune 标记为中断失败';
COMMENT ON COLUMN jiangyi_multi_shelf_job.devices_json IS '逐柜结果快照 JSON（BatchDeviceResult 列表）';
