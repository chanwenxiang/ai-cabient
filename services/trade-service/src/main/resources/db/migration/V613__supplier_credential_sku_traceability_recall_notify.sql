-- MIGRATION_KIND: backfill
-- 种类说明：schema（含存量回填/配置写入，按 backfill 显式声明）
-- ROLLING_COMPAT: breaking（本批迁移尚无生产数据，测试服可停机窗口执行；迁移前停旧副本/停写，回滚方案见 ROLLBACK）
-- MIGRATION_REVIEWED: yes（供应商证照+SKU溯源+召回通知；仅新增可空列/索引/模板种子，存量供应商给30天宽限）
-- LOCK_RISK: high（本批无生产数据，热表非并发 CREATE INDEX 在测试服停机窗口执行；ADD COLUMN 可空不重写表；索引普通 CREATE INDEX，表量小可接受；存量 UPDATE 一次）
-- ROLLBACK: 可逆——删本次新增列/索引与 sku_recall_safety 模板行（证照闸与溯源字段停用，不影响已入库库存与已发站内信）
-- TABLES: supplier（+5 列）, sku_catalog（+3 列）, cabinet_order_line（+1 索引）, notification_template（+1 行种子）
-- NOTES: 编号收口（2026-12-24）：原 V612，因 V611 两份撞号顺延改 V613（V611 payscore / V612 recognition_raw / V613 本批 / V614 drift / V615 video）。
--        credential_grace_until 仅回填存量供应商（迁移日+30天）：宽限期内无证照只告警不拦入库，
--        过期后采购收货硬拦；迁移后新建供应商该列为 NULL=无宽限。license_valid_until 为食品经营
--        许可证有效期（营业执照长期有效时以此为准）。召回模板 category=SAFETY 而非 RECALL：
--        RECALL 在 V607 被划为营销类（日上限2条+夜间抑制），食品安全召回通知不得被营销闸吞掉。

ALTER TABLE supplier
    ADD COLUMN IF NOT EXISTS business_license_no VARCHAR(64),
    ADD COLUMN IF NOT EXISTS food_business_license_no VARCHAR(64),
    ADD COLUMN IF NOT EXISTS license_valid_until DATE,
    ADD COLUMN IF NOT EXISTS license_image_url VARCHAR(512),
    ADD COLUMN IF NOT EXISTS credential_grace_until DATE;

COMMENT ON COLUMN supplier.business_license_no IS 'V612 营业执照号（统一社会信用代码）；NULL=未录入';
COMMENT ON COLUMN supplier.food_business_license_no IS 'V612 食品经营许可证号；NULL=未录入';
COMMENT ON COLUMN supplier.license_valid_until IS 'V612 食品经营许可证有效期至；NULL=未录入（到期前30天告警，过期拦采购入库）';
COMMENT ON COLUMN supplier.license_image_url IS 'V612 证照图片URL（可选）';
COMMENT ON COLUMN supplier.credential_grace_until IS 'V612 存量宽限截止日（迁移回填+30天）；NULL=无宽限（新建供应商）';

-- 存量宽限：迁移时已存在的供应商一律给 30 天补证照窗口，宽限期内告警不拦。
UPDATE supplier
SET credential_grace_until = CURRENT_DATE + INTERVAL '30 days'
WHERE credential_grace_until IS NULL;

CREATE INDEX IF NOT EXISTS idx_supplier_license_valid_until
    ON supplier (license_valid_until)
    WHERE status = 'ACTIVE';

ALTER TABLE sku_catalog
    ADD COLUMN IF NOT EXISTS manufacturer VARCHAR(128),
    ADD COLUMN IF NOT EXISTS production_license_no VARCHAR(64),
    ADD COLUMN IF NOT EXISTS origin_place VARCHAR(128);

COMMENT ON COLUMN sku_catalog.manufacturer IS 'V612 生产厂家；存量可空，召回/溯源展示用';
COMMENT ON COLUMN sku_catalog.production_license_no IS 'V612 生产许可证号（SC编号）；存量可空';
COMMENT ON COLUMN sku_catalog.origin_place IS 'V612 产地；存量可空';

-- 召回按 SKU/批次反查已购订单行。
CREATE INDEX IF NOT EXISTS idx_cabinet_order_line_sku_batch
    ON cabinet_order_line (sku_id, batch_no);

INSERT INTO notification_template (template_code, template_name, channel, channels, title_template, body_template, audience, category, status)
VALUES ('sku_recall_safety', '商品召回安全通知', 'IN_APP', 'IN_APP',
        '商品召回通知：{productName}',
        '您购买的「{productName}」（订单 {orderId}）已被召回{reason}。请勿食用/使用该商品，可联系客服办理退款。',
        'CONSUMER', 'SAFETY', 'ACTIVE')
ON CONFLICT (template_code) DO NOTHING;
