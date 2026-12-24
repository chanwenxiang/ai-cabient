-- MIGRATION_KIND: backfill
-- MIGRATION_REVIEWED: yes（2026-12-24 业务审查拍板：充值入账自动补扣欠款后通知消费者）
-- LOCK_RISK: low（单行 INSERT，ON CONFLICT DO NOTHING 幂等）
-- ROLLBACK: 可逆——删除 template_code='unpaid_auto_collected' 行（通知静默降级，补扣本身不受影响）
-- TABLES: notification_template（+1 行种子）
-- COMPETITOR_REF: N/A（站内信模板种子）
-- NOTES: UnpaidAutoCollectService 引用 unpaid_auto_collected，参数 {orderId}/{amount}（元字符串）。
--        未种库时 NotificationService 模板未命中只 log.debug 后 return，用户扣了钱收不到通知。
--        仅站内信（IN_APP），不配 aliyun_template_code ⇒ 不发短信（见 V441 口径）。

INSERT INTO notification_template (template_code, template_name, channel, channels, title_template, body_template, audience, category, status)
VALUES ('unpaid_auto_collected', '欠款已自动补扣', 'IN_APP', 'IN_APP',
        '欠款已补扣',
        '您充值后已自动补扣待支付订单 {orderId}，金额 ¥{amount}。如有疑问可在订单详情申诉。',
        'CONSUMER', 'ORDER', 'ACTIVE')
ON CONFLICT (template_code) DO NOTHING;
