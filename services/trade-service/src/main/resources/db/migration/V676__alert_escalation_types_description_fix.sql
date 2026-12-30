-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-30 收口小尾巴：V562 种下的
--   ops.alert.escalation_types 描述写「留空表示全类型」，与现行口径相反——
--   2026-12-30 告警升级收紧后，空 = 不升级任何类型（防夜间误呼，开启
--   升级链时必填，见 SystemConfigService.OPS_ALERT_ESCALATION_TYPES 注释与
--   后台页面提示文案，均已改对）。V562 已执行不可改，描述若不修，运营在
--   系统配置页看到的仍是反口径说明，可能误清空以为全类型升级、实际一个
--   都不升级。故前向迁移只订正 description，不动 config_value）
-- LOCK_RISK: low（system_config 单行条件 UPDATE，按 config_key 定位）
-- ROLLING_COMPAT: compatible（只改 description 文案；新旧副本都不读
--   description 做判断，升级白名单的实际口径由代码决定，不受影响）
-- ROLLBACK: 可逆——把 description 改回 V562 原文即可（不建议：原文与
--   现行口径相反）
-- TABLES: system_config（ops.alert.escalation_types 一行）
-- COMPETITOR_REF: not-applicable（既有配置键描述订正，非新建业务表）
-- NOTES:
--   · 号段：2026-12-30 落码时现有最大号 V675，本脚本取 V676；提交前再核
--     最大号，若被并行 lane 占用整体顺延并同步本注释。
--   · 锚定旧值：WHERE 同时限定 config_key 与 V562 的旧 description，
--     运营已手工改过的描述不覆盖；已订正或行不存在时零行更新，幂等。
--     行不存在不补插——该键由 V562 保证种下，新环境先跑 V562 再跑本脚本。
--   · 不动 config_value：存量白名单值保持原样，本迁移不改变任何告警
--     升级行为，只消除说明文案与代码口径的矛盾。
--   · 验证（部署后只读探针）：
--     SELECT config_key, description FROM system_config
--     WHERE config_key = 'ops.alert.escalation_types';
--     预期 description 含「留空表示不升级任何类型」。

UPDATE system_config
SET description = '需要升级的告警类型白名单（逗号分隔），留空表示不升级任何类型（开启升级链时必填）；仅对投递失败的告警生效',
    updated_at = NOW()
WHERE config_key = 'ops.alert.escalation_types'
  AND description = '需要升级的告警类型（逗号分隔），留空表示全类型；仅对投递失败的告警生效';
