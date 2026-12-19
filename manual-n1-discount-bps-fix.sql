-- =====================================================================
-- N1 修复：促销 SKU_DISCOUNT discount_bps 历史数据方向订正（幂等、可重跑安全）
-- ---------------------------------------------------------------------
-- 背景：admin 前端 display.ts 曾把「折」按「实付万分比」编码（8.5 折→8500），
--   而后端 PromotionPricingService.priceOf 按「减掉万分比」解释
--   （price = base * (10000 - discount_bps) / 10000）；方向相反导致 8.5 折实际
--   按 1.5 折收款。前端换算函数 + 单测已改对（见 git 提交）。本脚本订正历史数据：
--   new_bps = 10000 - old_bps。
--
-- 写入面（2026-12-18 已用代码穷举核实）：
--   * discount_bps 列自 V419 起存在，V419 仅 ADD COLUMN 未回填；V419 之后无任何迁移写它。
--   * 服务层唯一写入口 = PromotionService.create/update（透传请求 discountBps），即 admin 路径。
--   * V419 CHECK (discount_bps IS NULL OR 0 < discount_bps < 10000) ⇒ 翻转后仍在合法区间。
--   ⇒ 上线时间之前创建/编辑的非空 SKU_DISCOUNT 行都来自旧（pay-rate）编码，需翻转为正确目标态；
--     上线时间之后新建/编辑的行已是新编码（扣减型），绝不能再翻转，脚本用截止时间闸门排除。
--
-- 关键安全设计：朴素翻转「不幂等」（再跑会把值翻回去）。这里用标记表
--   n1_discount_bps_fix_20261218 记录已处理行，重跑只处理未标记行 → 幂等、可断点续跑；
--   同时用 n1_fix_cutoff 截止时间排除「修复版 admin 上线后」的新口径行（见步骤 0 的必填占位符）。
--
-- ⚠️ 不在 Flyway 自动目录内，不会被部署自动执行。请 DBA 在维护窗口手动、事务内执行；
--    顺序：先备份 → 跑 dry-run SELECT 抽样核对 → 执行 UPDATE → 校验 → 提交。
--    我（审查方）未在任何实时库上执行本脚本。
-- =====================================================================

BEGIN;

-- 0) 标记表 + 备份（首次执行创建；重复执行因 IF NOT EXISTS 安全）
CREATE TABLE IF NOT EXISTS n1_discount_bps_fix_20261218 (
    activity_id      BIGINT PRIMARY KEY,
    discount_bps_old INT NOT NULL,
    discount_bps_new INT NOT NULL,
    fixed_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 0b) 截止时间闸门（强制填写）：
--     ⚠️ 必须把下面占位符替换为「修正版 admin 实际部署上线时间」，不得保留原样执行。
--     上线后新建/编辑的活动已是新口径（扣减型），晚于该时间的行排除在翻转范围外；
--     保留占位符会因时间格式非法直接报错，避免脚本被误跑后把新数据再翻错。
CREATE TEMP TABLE IF NOT EXISTS n1_fix_cutoff (cutoff TIMESTAMPTZ NOT NULL);
TRUNCATE n1_fix_cutoff;
INSERT INTO n1_fix_cutoff (cutoff) VALUES (TIMESTAMPTZ 'REPLACE_WITH_ADMIN_FIX_DEPLOY_TIME');

-- 0c) 上线后新建/编辑的行（已是新口径）：切勿翻转，dry-run 单独列出供人工核对
SELECT p.activity_id, p.activity_name, p.status,
       p.discount_bps AS current_bps_deduct,
       p.created_at, p.updated_at
FROM   promotion_activity p
CROSS  JOIN n1_fix_cutoff c
WHERE  p.activity_type = 'SKU_DISCOUNT'
  AND  p.discount_bps IS NOT NULL
  AND  COALESCE(p.updated_at, p.created_at) >= c.cutoff
ORDER  BY p.created_at;

-- 1) dry-run：列出尚未处理、将要翻转的行（人工抽样确认后再继续）
SELECT p.activity_id, p.activity_name, p.status,
       p.discount_bps            AS old_bps_payrate,
       10000 - p.discount_bps    AS new_bps_deduct,
       p.created_at, p.updated_at
FROM   promotion_activity p
CROSS  JOIN n1_fix_cutoff c
WHERE  p.activity_type = 'SKU_DISCOUNT'
  AND  p.discount_bps IS NOT NULL
  AND  COALESCE(p.updated_at, p.created_at) < c.cutoff
  AND  NOT EXISTS (SELECT 1 FROM n1_discount_bps_fix_20261218 m WHERE m.activity_id = p.activity_id)
ORDER  BY p.created_at;

-- 2) 幂等翻转：只处理「未标记且早于截止时间」的行；先写标记再改值，单事务保证一致
--    (确认后取消注释执行)
-- WITH todo AS (
--     SELECT p.activity_id, p.discount_bps AS old_bps, 10000 - p.discount_bps AS new_bps
--     FROM   promotion_activity p
--     CROSS  JOIN n1_fix_cutoff c
--     WHERE  p.activity_type = 'SKU_DISCOUNT'
--       AND  p.discount_bps IS NOT NULL
--       AND  COALESCE(p.updated_at, p.created_at) < c.cutoff
--       AND  NOT EXISTS (SELECT 1 FROM n1_discount_bps_fix_20261218 m WHERE m.activity_id = p.activity_id)
--     FOR UPDATE OF p
-- ), marked AS (
--     INSERT INTO n1_discount_bps_fix_20261218 (activity_id, discount_bps_old, discount_bps_new)
--     SELECT activity_id, old_bps, new_bps FROM todo
--     RETURNING activity_id, discount_bps_new
-- )
-- UPDATE promotion_activity p
--    SET discount_bps = m.discount_bps_new
--   FROM marked m
--  WHERE p.activity_id = m.activity_id;

-- 3) 校验：翻转后应全部落在 (0,10000)，且已处理行数应等于标记表行数
-- SELECT count(*) AS total, min(discount_bps) AS lo, max(discount_bps) AS hi
--   FROM promotion_activity
--  WHERE activity_type='SKU_DISCOUNT' AND discount_bps IS NOT NULL;
-- SELECT count(*) AS marked FROM n1_discount_bps_fix_20261218;

COMMIT;

-- =====================================================================
-- 回滚（仅在需要撤销本次订正时执行；把标记行的值翻回原值并清空标记）
-- =====================================================================
-- BEGIN;
-- UPDATE promotion_activity p
--    SET discount_bps = m.discount_bps_old
--   FROM n1_discount_bps_fix_20261218 m
--  WHERE p.activity_id = m.activity_id;
-- DELETE FROM n1_discount_bps_fix_20261218;   -- 若想保留审计则去掉本行
-- COMMIT;
