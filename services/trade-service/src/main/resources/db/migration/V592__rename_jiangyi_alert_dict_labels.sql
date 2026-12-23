-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-23 商户端待办标签去厂商名：告警字典文案改人话）
-- LOCK_RISK: low（仅更新 sys_dict_data 最多 4 行字典配置）
-- ROLLBACK: 可逆——将 dict_label 还原为「将邑货道自动同步失败」「将邑多柜同步上架失败」
-- TABLES: sys_dict_data（字典配置，≤4 行；不涉及业务表结构）
-- COMPETITOR_REF: CB-018
-- NOTES: SysDictBootstrap 对已存在 dict_value 是跳过不覆盖，运行库旧 label 不会随代码发布自动更新，
--        故需本迁移显式改名；商户端展示层另有 merchantSafeTodoText 兜底，避免字典缓存未刷新时仍露厂商名。
--        带旧值条件保持幂等；重跑或新库无该行时 0 行更新，不报错。

UPDATE sys_dict_data
   SET dict_label = '商品上架同步失败'
 WHERE dict_value = 'JIANGYI_AUTO_RESTOCK_SYNC_FAIL'
   AND dict_type IN ('merchant_alert_type', 'exception_type')
   AND dict_label = '将邑货道自动同步失败';

UPDATE sys_dict_data
   SET dict_label = '多柜商品上架失败'
 WHERE dict_value = 'JIANGYI_MULTI_SHELF_FAIL'
   AND dict_type IN ('merchant_alert_type', 'exception_type')
   AND dict_label = '将邑多柜同步上架失败';
