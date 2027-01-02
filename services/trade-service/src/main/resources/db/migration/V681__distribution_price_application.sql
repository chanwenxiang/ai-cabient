-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes（2026-12-31 Muse 审查修复：铺货覆盖价来源追踪。记录模板铺货写入的
--   设备覆盖价，清除模板/条目覆盖时只删除仍等于当时写入价的设备覆盖价，避免误删后续人工改价）
-- LOCK_RISK: low（仅新建空表与索引；不回填存量，存量设备覆盖价无法证明来源，保持不动）
-- ROLLING_COMPAT: compatible（旧副本不读写新表；新副本对无来源记录的存量覆盖价不做清理，
--   只清理后续经新铺货链路写入且可追溯的覆盖价）
-- ROLLBACK: 可逆——按逆序移除本迁移新建的 distribution_price_application 表；回滚后覆盖价清理
--   能力下线，但设备价格与库存不受影响
-- TABLES: distribution_price_application（新）
-- COMPETITOR_REF: CB-109
-- NOTES:
--   · 号段：dev 最大 V676，Loomy 占 V677，本批已占 V678/V679/V680，本修复顺延 V681。
--   · 主键 (template_id, device_id, sku_id)：同一模板对同一柜同一 SKU 只保留一条最新应用记录。
--   · price_cents 为整数分；仅记录铺货实际写入的覆盖价，目录原价（无覆盖）不落应用记录。

CREATE TABLE IF NOT EXISTS distribution_price_application (
    template_id      BIGINT      NOT NULL REFERENCES distribution_template (template_id) ON DELETE CASCADE,
    device_id        VARCHAR(64) NOT NULL REFERENCES device_info (device_id) ON DELETE CASCADE,
    sku_id           VARCHAR(64) NOT NULL REFERENCES sku_catalog (sku_id) ON DELETE RESTRICT,
    library_item_id  BIGINT      NOT NULL,
    price_cents      INT         NOT NULL,
    applied_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (template_id, device_id, sku_id),
    CONSTRAINT ck_distribution_price_application_price CHECK (price_cents > 0)
);

COMMENT ON TABLE distribution_price_application IS '铺货覆盖价应用台账（CB-109）：清除覆盖时只移除仍等于当时写入价的设备覆盖价';
COMMENT ON COLUMN distribution_price_application.price_cents IS '铺货实际写入 device_sku_price 的覆盖价（整数分）';

CREATE INDEX IF NOT EXISTS idx_distribution_price_app_template
    ON distribution_price_application (template_id);

CREATE INDEX IF NOT EXISTS idx_distribution_price_app_library
    ON distribution_price_application (library_item_id);
