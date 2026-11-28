-- MA-487 月结调整单审批定义与财务复核节点。
-- 重复执行只补缺节点；定义存在时重新启用，避免自动调整 refund 因停用定义而回滚。

INSERT INTO approval_definition (biz_type, def_name, enabled, remark)
VALUES ('SETTLEMENT_BILL_ADJUSTMENT', '月结调整单审批', TRUE,
        '财务审核后纳入原 CONFIRMED 月结汇总，原账单与调整业务字段不可变')
ON CONFLICT (biz_type) DO UPDATE SET enabled = TRUE;

INSERT INTO approval_node (def_id, seq, node_name, assignee_type, assignee_value, pass_rule)
SELECT d.def_id, 1, '财务复核', 'PERM', 'ops:merchant-withdraw:review', 'ANY'
FROM approval_definition d
WHERE d.biz_type = 'SETTLEMENT_BILL_ADJUSTMENT'
  AND NOT EXISTS (SELECT 1 FROM approval_node n WHERE n.def_id = d.def_id AND n.seq = 1);
