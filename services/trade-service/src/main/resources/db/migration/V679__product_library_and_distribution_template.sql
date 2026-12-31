-- MIGRATION_KIND: backfill（建 4 张空表 + 后台/商户权限码种子；含数据写语句，按 flyway 种子分离门禁须声明 backfill 而非 schema）
-- MIGRATION_REVIEWED: yes（2026-12-31 P1 第1批：商品库/铺货模板后台+商户端均缺。
--   新建 4 张空表：product_library_item（平台共享/商户自有商品库条目，关联 sku_catalog）、
--   product_library_org（平台商品关联组织）、distribution_template（铺货模板头）、
--   distribution_template_item（模板商品行，带价格/容量覆盖）；并种子后台/商户权限码）
-- LOCK_RISK: low（仅新建空表 + 索引 + 权限种子；不触碰存量表，无数据回填）
-- ROLLING_COMPAT: compatible（纯新增表与权限码；旧副本不读写新表，新副本部署前无入口；
--   回滚旧副本后多出的表与权限行无访问副作用，可保留待下次发布）
-- ROLLBACK: 可逆——按逆序移除本迁移新建的四张表（distribution_template_item、
--   distribution_template、product_library_org、product_library_item），并删除 ops_permission
--   中本迁移新增的 ops:product-library:* 与 merchant:product-library:* 权限码及对应
--   ops_role_permission 行（代码须同步回滚，否则新页面接口因无表/无权限码不可用）
-- TABLES: product_library_item（新）、product_library_org（新）、distribution_template（新）、
--   distribution_template_item（新）、ops_permission、ops_role_permission
-- COMPETITOR_REF: CB-109
-- NOTES:
--   · 号段：2026-12-31 落码时 dev 最大号 V676；并行 lane 已占 V677（商户商品上下架），
--     本批从 V678 起顺延（V678 备货单权限 / V679 本文件 / V680 滞销配置种子）。
--   · 商品库条目口径：owner_type=PLATFORM 为平台共享商品（owner_merchant_id 为空），
--     owner_type=MERCHANT 为商户自有商品（owner_merchant_id 必填，fail-closed CHECK）；
--     每条必须关联一个 sku_catalog.sku_id（不复制商品主数据，避免两套商品真相）。
--     商户对平台共享商品的修改只落在自己的 MERCHANT 条目/模板上，绝不改 sku_catalog 全局状态。
--   · 组织关联：product_library_org 仅对 PLATFORM 条目生效；无关联行=全平台共享可见，
--     有关联行=仅这些组织可见（fail-closed 按 merchantScope 收窄）。
--   · 金额列 price_cents 为整数分（可空=沿用 sku_catalog.price_cents 原价）；
--     capacity 为空/≤0 时铺货回落 8（与 V368 模板 par_level 默认同口径）。
--   · 不加 status 列 CHECK 登记负担：商品库条目 status 仅 ACTIVE/INACTIVE 由 service 白名单写入，
--     模板与条目均软删（deleted），不物理删除历史。

CREATE TABLE IF NOT EXISTS product_library_item (
    item_id            BIGSERIAL PRIMARY KEY,
    owner_type         VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM',
    owner_merchant_id  VARCHAR(64),
    sku_id             VARCHAR(64)  NOT NULL,
    display_name       VARCHAR(128),
    price_cents        INT,
    capacity           INT          NOT NULL DEFAULT 8,
    status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    remark             VARCHAR(255),
    created_by         BIGINT,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by         BIGINT,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted            BOOLEAN      NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_product_library_owner
        CHECK (owner_type IN ('PLATFORM', 'MERCHANT')),
    CONSTRAINT ck_product_library_owner_merchant
        CHECK ((owner_type = 'PLATFORM' AND owner_merchant_id IS NULL)
            OR (owner_type = 'MERCHANT' AND owner_merchant_id IS NOT NULL)),
    CONSTRAINT ck_product_library_price
        CHECK (price_cents IS NULL OR price_cents > 0),
    CONSTRAINT ck_product_library_capacity
        CHECK (capacity > 0)
);

COMMENT ON TABLE product_library_item IS '商品库条目（CB-109）：平台共享/商户自有商品，关联 sku_catalog；商户修改不改全局 SKU 状态';
COMMENT ON COLUMN product_library_item.owner_type IS 'PLATFORM=平台共享 / MERCHANT=商户自有';
COMMENT ON COLUMN product_library_item.owner_merchant_id IS '商户自有条目的归属商户（PLATFORM 条目为空）';
COMMENT ON COLUMN product_library_item.price_cents IS '库内定价（整数分；NULL=沿用 sku_catalog.price_cents 原价）';
COMMENT ON COLUMN product_library_item.capacity IS '默认容量（铺货建库存行时的 capacity；模板行可覆盖）';

CREATE UNIQUE INDEX IF NOT EXISTS uk_product_library_platform_sku
    ON product_library_item (sku_id)
    WHERE deleted = FALSE AND owner_type = 'PLATFORM';

CREATE UNIQUE INDEX IF NOT EXISTS uk_product_library_merchant_sku
    ON product_library_item (owner_merchant_id, sku_id)
    WHERE deleted = FALSE AND owner_type = 'MERCHANT' AND owner_merchant_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_product_library_owner
    ON product_library_item (owner_type, owner_merchant_id);

CREATE TABLE IF NOT EXISTS product_library_org (
    item_id      BIGINT      NOT NULL REFERENCES product_library_item (item_id) ON DELETE CASCADE,
    merchant_id  VARCHAR(64) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (item_id, merchant_id)
);

COMMENT ON TABLE product_library_org IS '平台共享商品关联组织（CB-109）：无行=全平台共享；有行=仅列出的商户可见';

CREATE INDEX IF NOT EXISTS idx_product_library_org_merchant
    ON product_library_org (merchant_id);

CREATE TABLE IF NOT EXISTS distribution_template (
    template_id        BIGSERIAL PRIMARY KEY,
    template_name      VARCHAR(64)  NOT NULL,
    owner_type         VARCHAR(16)  NOT NULL DEFAULT 'PLATFORM',
    owner_merchant_id  VARCHAR(64),
    remark             VARCHAR(255),
    created_by         BIGINT,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by         BIGINT,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    deleted            BOOLEAN      NOT NULL DEFAULT FALSE,
    CONSTRAINT ck_distribution_template_owner
        CHECK (owner_type IN ('PLATFORM', 'MERCHANT')),
    CONSTRAINT ck_distribution_template_owner_merchant
        CHECK ((owner_type = 'PLATFORM' AND owner_merchant_id IS NULL)
            OR (owner_type = 'MERCHANT' AND owner_merchant_id IS NOT NULL))
);

COMMENT ON TABLE distribution_template IS '铺货模板头（CB-109）：平台/商户自有，一键铺货到多柜（幂等）';

CREATE UNIQUE INDEX IF NOT EXISTS uk_distribution_template_platform_name
    ON distribution_template (template_name)
    WHERE deleted = FALSE AND owner_type = 'PLATFORM';

CREATE UNIQUE INDEX IF NOT EXISTS uk_distribution_template_merchant_name
    ON distribution_template (owner_merchant_id, template_name)
    WHERE deleted = FALSE AND owner_type = 'MERCHANT' AND owner_merchant_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_distribution_template_owner
    ON distribution_template (owner_type, owner_merchant_id);

CREATE TABLE IF NOT EXISTS distribution_template_item (
    item_id          BIGSERIAL PRIMARY KEY,
    template_id      BIGINT NOT NULL REFERENCES distribution_template (template_id) ON DELETE CASCADE,
    library_item_id  BIGINT NOT NULL REFERENCES product_library_item (item_id),
    price_cents      INT,
    capacity         INT,
    sort_order       INT    NOT NULL DEFAULT 0,
    CONSTRAINT uk_distribution_template_item UNIQUE (template_id, library_item_id),
    CONSTRAINT ck_distribution_template_item_price
        CHECK (price_cents IS NULL OR price_cents > 0),
    CONSTRAINT ck_distribution_template_item_capacity
        CHECK (capacity IS NULL OR capacity > 0)
);

COMMENT ON TABLE distribution_template_item IS '铺货模板商品行（CB-109）：引用商品库条目，price/capacity 可覆盖，空则回落条目/原价/默认8';
COMMENT ON COLUMN distribution_template_item.price_cents IS '覆盖售价（整数分；NULL=回落条目价，再回落 sku_catalog 原价；铺货时写 device_sku_price）';
COMMENT ON COLUMN distribution_template_item.capacity IS '覆盖容量（NULL=回落条目 capacity；铺货时写 device_sku_inventory.capacity）';

CREATE INDEX IF NOT EXISTS idx_distribution_template_item_template
    ON distribution_template_item (template_id);

-- ── 权限种子：后台 ─────────────────────────────────────────────────────────
INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:nav:device'),
       'ops:product-library:list',
       '商品库与铺货模板',
       'C',
       '/product-library',
       95,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:product-library:list');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:product-library:list'),
       'ops:product-library:edit',
       '编辑商品库与铺货模板',
       'F',
       NULL,
       1,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:product-library:edit');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'ops:product-library:list'),
       'ops:product-library:export',
       '导出商品库与铺货模板',
       'F',
       NULL,
       2,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'ops:product-library:export');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:product-library:list'
WHERE p_source.perm_code = 'ops:sku:list'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:product-library:edit'
WHERE p_source.perm_code = 'ops:sku:edit'
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'ops:product-library:export'
WHERE p_source.perm_code = 'ops:sku:export'
ON CONFLICT DO NOTHING;

-- ── 权限种子：商户小程序 ───────────────────────────────────────────────────
INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant'),
       'merchant:product-library:view',
       '商品库与铺货模板',
       'C',
       '/merchant/product-library',
       26,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:product-library:view');

INSERT INTO ops_permission (parent_id, perm_code, perm_name, perm_type, path, sort_order, status)
SELECT (SELECT permission_id FROM ops_permission WHERE perm_code = 'merchant:product-library:view'),
       'merchant:product-library:edit',
       '编辑商品库与铺货模板',
       'F',
       NULL,
       1,
       'ACTIVE'
WHERE NOT EXISTS (SELECT 1 FROM ops_permission WHERE perm_code = 'merchant:product-library:edit');

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'merchant:product-library:view'
WHERE p_source.perm_code IN ('merchant:pricing:view', 'merchant:devices:detail')
ON CONFLICT DO NOTHING;

INSERT INTO ops_role_permission (role_id, permission_id)
SELECT DISTINCT rp.role_id, p_new.permission_id
FROM ops_permission p_source
JOIN ops_role_permission rp ON rp.permission_id = p_source.permission_id
JOIN ops_permission p_new ON p_new.perm_code = 'merchant:product-library:edit'
WHERE p_source.perm_code = 'merchant:pricing:edit'
ON CONFLICT DO NOTHING;
