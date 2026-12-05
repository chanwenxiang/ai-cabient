-- MIGRATION_KIND: schema
-- MIGRATION_REVIEWED: yes
-- LOCK_RISK: high
-- ROLLBACK: 可逆——DROP 局部索引 + 按各索引原始定义（V3/V76/V144/V300/V148/V301/V520）重建全量索引
-- TABLES: user_info (~演示数十行；生产按账号规模), merchant, device_info, sku_catalog
-- COMPETITOR_REF: N/A（数据库约束修复，无对外业务语义变更）
-- LOCK_RISK 说明：热表（user_info）非 CONCURRENTLY 建索引，V301 同款惯例（CONCURRENTLY 不能进
-- 事务，Flyway 每迁移一个事务）。dev/staging 实测毫秒级短锁；生产须低峰执行（每条 DROP+CREATE
-- 短持 AccessExclusive/Create 锁）。约束只放宽不收紧（局部化），存量数据必满足，无 dedupe 长事务。
-- NOTES: P1-8 —— 软删除行不再永久占用业务唯一键（报告 §03 P1-8）。五张 @TableLogic 表
--        （UserInfo/DeviceInfo/Merchant/SkuCatalog/RepairTicket）中 repair_ticket 无唯一索引；
--        其余四张表上 8 个业务语义唯一索引全是全量唯一（V3/V76/V144/V300/V148/V301/V520），
--        逻辑删除行会把手机号/商户名/设备名/商品名+规格/条码/OAuth 绑定标识永久占死：
--        用户删号后同手机号无法再注册（23505 报「已存在」）、删 SKU 后同「名称+规格」无法重建。
--        修法：全部改局部唯一索引 WHERE is_deleted = false（约束只放宽不收紧，存量数据必满足）。
--        读侧安全性：按 phone/wx_open_id/alipay 的查询全部走 MyBatis-Plus lambdaQuery
--        （UserInfoMapper.java L41/L49、PayScoreService L248），@TableLogic 自动追加
--        is_deleted = false 过滤；user_info 仅有的 5 处原生 SQL 均按 user_id join，不受影响。
--        不动的索引：*_pkey、uk_device_info_id(id 主键)、uk_sku_catalog_sku_code(sequence 生成
--        永不复用，删除行占号不构成业务冲突)。
--        V300 的 dedupe（'重复-' || sku_id 污染业务数据）记 notAdopted：V300 已应用不可重写
--        （checksum 铁律），且为一次性回填不再运行；未来新迁移遇重复键会直接建索引失败报错交人工。

-- ========== user_info：手机号（V3 建 idx_user_phone，V242 改名 uk_user_phone）==========
DROP INDEX IF EXISTS uk_user_phone;
CREATE UNIQUE INDEX IF NOT EXISTS uk_user_phone
    ON user_info (phone_number)
    WHERE is_deleted = false;

-- ========== user_info：支付宝绑定标识（V148）==========
DROP INDEX IF EXISTS uk_user_alipay_user_id;
CREATE UNIQUE INDEX IF NOT EXISTS uk_user_alipay_user_id
    ON user_info (alipay_user_id)
    WHERE alipay_user_id IS NOT NULL AND alipay_user_id <> ''
      AND is_deleted = false;

-- ========== user_info：消费者小程序 OpenID（V301）==========
DROP INDEX IF EXISTS uk_user_wx_open_id;
CREATE UNIQUE INDEX IF NOT EXISTS uk_user_wx_open_id
    ON user_info (wx_open_id)
    WHERE wx_open_id IS NOT NULL AND btrim(wx_open_id) <> ''
      AND is_deleted = false;

-- ========== user_info：商户小程序 OpenID（V520）==========
DROP INDEX IF EXISTS uk_user_wx_merchant_open_id;
CREATE UNIQUE INDEX IF NOT EXISTS uk_user_wx_merchant_open_id
    ON user_info (wx_merchant_open_id)
    WHERE wx_merchant_open_id IS NOT NULL AND btrim(wx_merchant_open_id) <> ''
      AND is_deleted = false;

-- ========== merchant：商户名（V76 UNIQUE CONSTRAINT）==========
ALTER TABLE merchant DROP CONSTRAINT IF EXISTS uk_merchant_name;
CREATE UNIQUE INDEX IF NOT EXISTS uk_merchant_name
    ON merchant (merchant_name)
    WHERE is_deleted = false;

-- ========== device_info：设备名（V76 UNIQUE CONSTRAINT）==========
ALTER TABLE device_info DROP CONSTRAINT IF EXISTS uk_device_name;
CREATE UNIQUE INDEX IF NOT EXISTS uk_device_name
    ON device_info (device_name)
    WHERE is_deleted = false;

-- ========== sku_catalog：名称+规格（V300）==========
DROP INDEX IF EXISTS uk_sku_catalog_name_spec;
CREATE UNIQUE INDEX IF NOT EXISTS uk_sku_catalog_name_spec
    ON sku_catalog (LOWER(TRIM(sku_name)), LOWER(TRIM(COALESCE(spec, ''))))
    WHERE is_deleted = false;

-- ========== sku_catalog：条码（V144，原 WHERE barcode IS NOT NULL）==========
DROP INDEX IF EXISTS uk_sku_catalog_barcode_not_null;
CREATE UNIQUE INDEX IF NOT EXISTS uk_sku_catalog_barcode_not_null
    ON sku_catalog (barcode)
    WHERE barcode IS NOT NULL AND is_deleted = false;

COMMENT ON INDEX uk_user_phone IS '同手机号仅一个未删除账号；已删除行不占用手机号';
COMMENT ON INDEX uk_merchant_name IS '未删除商户名唯一；已删除商户不再占用名称';
COMMENT ON INDEX uk_device_name IS '未删除设备名唯一；已删除设备不再占用名称';
COMMENT ON INDEX uk_sku_catalog_name_spec IS '未删除商品「名称+规格」唯一；已删除商品可重建';
