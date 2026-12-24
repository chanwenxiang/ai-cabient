-- COMPETITOR_REF: CB-108
-- MIGRATION_KIND: backfill
-- 种类说明：feature + backfill（第五轮审查路A：全局刹车+活动门禁+短信配额+录像清理）（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（2026-12-24：全局停售默认关、活动日折扣熔断默认 ¥5000/活动/日、
--           短信全局日配额默认 10000/IP 小时 20/IP 日 50、识别图清理默认关）
-- LOCK_RISK: low（仅 CREATE TABLE IF NOT EXISTS 新表与新表唯一索引、scheduled_task 单行种子、
--           system_config 条件插入新键，不改存量行）
-- ROLLBACK: 可逆——DROP video_storage_snapshot、删除 promotion-daily-discount-circuit 种子行
--           与本批 system_config 新键行；已自动暂停的活动/已删识别图不回滚（运营手动处置）
-- TABLES: video_storage_snapshot（新表）, scheduled_task (+1), system_config (+11 键)
-- NOTES:
--   · 编号：V619（核对时 V618 为最新；并行路 V620/V621 已占用，勿改号）。
--   · sales.global_stop 默认 false：开启后消费者建会话/开门 503（SALES_GLOBAL_STOP），
--     补货/盘点不受影响；开启自动生成 URGENT 公告草稿（不自动发布）+ 审计留痕。
--     紧急刹车刻意不入危险键族（不走双人复核，单人即时生效），配置变更本身恒留痕。
--   · 活动门禁为代码校验（无表变更）：SKU 定价活动上线 userLimit/totalOrderLimit
--     至少一限必填，ALL 范围两限必填或折扣幅度 ≤ promotion.all_scope.max_discount_bps。
--     存量已 ACTIVE 且两限皆空的活动不被本迁移停用——上线门禁只拦新上线/重新上线，
--     存量敞口靠日折扣熔断兜底，运营应逐个补限购（见汇报风险）。
--   · promotion.daily_discount.cap_cents 默认 500000 分：周期扫描当日活动折扣额，
--     达阈自动暂停+异常卡 PROMOTION_DAILY_DISCOUNT_CAP；0=关闭熔断。
--   · 短信配额计数走 Redis（无表）：sms.global.daily_limit / sms.ip.hourly_limit /
--     sms.ip.daily_limit，0=关闭对应层；sms.quota.warn_percent 默认 80 预警。
--   · video_storage_snapshot 每日一行：MinIO 字节/对象数 + 将邑台账行数 + 会话录像数，
--     增速/预计满盘超阈异常卡 VIDEO_STORAGE_GROWTH / VIDEO_STORAGE_CAPACITY。
--   · 识别图保留为骨架：recognition.image.purge_enabled 默认 false（双闸），
--     确认前缀/保留天数/争议豁免口径后由运营开启。

CREATE TABLE IF NOT EXISTS video_storage_snapshot (
    snapshot_id         BIGSERIAL PRIMARY KEY,
    snapshot_date       DATE NOT NULL UNIQUE,
    jiangyi_row_count   BIGINT NOT NULL DEFAULT 0,
    session_video_count BIGINT NOT NULL DEFAULT 0,
    minio_object_count  BIGINT NOT NULL DEFAULT 0,
    minio_bytes         BIGINT NOT NULL DEFAULT -1,
    scan_truncated      BOOLEAN NOT NULL DEFAULT FALSE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
COMMENT ON TABLE video_storage_snapshot IS
    '录像存储每日占用快照（V619）：MinIO 字节可枚举、将邑 OSS 只记台账行数；minio_bytes=-1=枚举失败未知';
COMMENT ON COLUMN video_storage_snapshot.minio_bytes IS
    'MinIO 桶总字节（扫描上限内，truncated 时为下限）；-1=枚举失败，不得当 0 算增速';

INSERT INTO scheduled_task (task_key, task_name, task_group, schedule_desc, enabled, remark) VALUES
('promotion-daily-discount-circuit', '活动日折扣额熔断', 'TRADE', '每 10 分钟', TRUE,
 'V619：扫描 ACTIVE 的 SKU 定价活动当日折扣额（activity_discount_cents，分），达 promotion.daily_discount.cap_cents（默认500000，0=关闭）自动暂停+异常卡PROMOTION_DAILY_DISCOUNT_CAP+审计；周期扫描非结算实时拦截，阈值留余量')
ON CONFLICT (task_key) DO NOTHING;

INSERT INTO system_config (config_key, config_value, description, updated_at) VALUES
  ('sales.global_stop', 'false', '全局停售开关（默认关）：开启后消费者建会话/开门一律503拒绝（补货/盘点不受影响），自动生成公告草稿+审计；紧急刹车即时生效不走双人复核', NOW()),
  ('sales.global_stop.reason', '', '全局停售原因（开启停售前先填；进拒绝文案与公告草稿正文）', NOW()),
  ('promotion.all_scope.max_discount_bps', '5000', 'ALL范围SKU_DISCOUNT活动折扣幅度上限（bps，5000=五折）；超限须每人限购与总单数两限必填', NOW()),
  ('promotion.daily_discount.cap_cents', '500000', 'SKU定价活动日折扣额熔断阈值（分/活动/日，默认¥5000）；达阈自动暂停+异常卡，0=关闭熔断', NOW()),
  ('sms.global.daily_limit', '10000', '短信验证码全局日配额（条/日，默认10000）；超限当日拒绝发码+异常卡，0=关闭', NOW()),
  ('sms.ip.hourly_limit', '20', '短信验证码单IP小时上限（条，默认20）；0=关闭', NOW()),
  ('sms.ip.daily_limit', '50', '短信验证码单IP日上限（条，默认50）；0=关闭', NOW()),
  ('sms.quota.warn_percent', '80', '短信全局日配额预警百分比（默认80）；跨线落预警异常卡', NOW()),
  ('recognition.image.retention_days', '90', '识别图保留天数（默认90）；清理骨架开启后按对象修改时间删超期图', NOW()),
  ('recognition.image.purge_enabled', 'false', '识别图到期清理开关（默认关，骨架双闸）；开启前须确认前缀与争议豁免口径，属删证据动作走双人复核', NOW()),
  ('recognition.image.prefix', 'recognition/', '识别图MinIO对象前缀（默认recognition/）；为空/根路径拒绝执行防误清桶', NOW())
ON CONFLICT (config_key) DO NOTHING;
