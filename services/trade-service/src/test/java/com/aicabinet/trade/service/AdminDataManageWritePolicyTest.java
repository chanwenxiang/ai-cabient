package com.aicabinet.trade.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 通用数据管理**写通道**保护（P0-2）的策略单测。
 *
 * <p>🔴 缺陷（2026-12-04 取证）：P0-2 上一版给 {@code updateRow} / {@code insertRow} 加了
 * {@code requireWritable}，但判据直接复用 {@link AdminDataManageService#isFundsLedgerTable} ——
 * 那份清单是 R22-5 为「**删除**」设计的（按语义后缀 + 点名枚举），要解决的是
 * 「无下游 FK、删掉后对账对象静默消失」。而「写」的风险面完全不同：删除怕账本凭证消失，
 * 写入怕**余额被直接改写**。余额主表 {@code wallet_account} 既不匹配任何后缀、也不在那份清单里，
 * 于是修完之后 {@code wallet_account.balance_cents} **仍然可以经通用通道改成任意值** ——
 * 与 {@code requireWritable} 自己 javadoc 里举的头号危害例证自相矛盾。</p>
 *
 * <p>本类**刻意不连库、不启 Spring**（判据是包级可见纯函数）：枚举型清单的失效形态是
 * **fail-open**（新增一张资金表，没有任何东西提醒你补清单），所以判据必须是纯逻辑、必跑、
 * 且能对「哪些表该挡 / 哪些表不该挡」双向对账——只测一边会被「把所有表都禁掉」式的过度收紧骗过。</p>
 */
class AdminDataManageWritePolicyTest {

    /** 余额 / 金额主表：改一格就是改钱，必须挡。 */
    private static final List<String> MUST_BE_WRITE_PROTECTED = List.of(
            "wallet_account", // 钱包余额主表，V544 外键的父表 —— 上一版漏掉的正是这张
            "platform_fund_account", // 平台资金余额
            "platform_fund_flow", // 平台资金流水
            "refund_flow", // 退款流水
            "cabinet_order_line", // line_amount_cents 是分账/退款分摊/结算的共同分母
            "member", // total_spent 参与会员等级与累计口径（净额回收，MA-284）
            "finance_margin_daily_lock", // 日毛利固化值，历史日只读不回算（P1-39）
            // ↓ 报告 §17.2 补漏（2026-12-04）：外审实库扫出 20 张「改了就是改钱」，
            // 以下 9 张是纯资金账本/交易记录，运营无订正需求（核对走只读）且有独立业务接口。
            "order_split_return_leg", "merchant_settlement_bill_adjustment",
            "line_withdraw_request", "merchant_withdraw_request",
            "consumer_preauth_hold", "device_rental_deposit",
            "supplier_payable", "supplier_payment", "payscore_order",
            // 实库盘点补漏：纯事件流水（无 status，运营无订正需求）
            "device_rental_deposit_event",
            // 2026-12-23 审批闸表：直改可绕过审批入库/盘盈
            "inventory_adjustment", "warehouse_inbound_adjustment",
            // 2026-12-24 凭据表：直改 hash 等于给任意柜机换一把自己知道的钥匙
            "device_settlement_credential", "device_http_credential",
            // 2026-12-24 前端异常聚合：直改等于伪造/抹除异常事实
            "client_error_report", "device_sku_lot", "device_sku_inventory", "warehouse_inventory", "warehouse_bin_stock", "warehouse_transfer_in_transit",
            // 安全修复路1：审批直改绕 maker-checker、黑名单直改自我解封、附件直改挂公开命名空间
            "approval_definition", "approval_instance", "approval_node", "approval_task",
            "user_blacklist", "file_attachment",
            // 2026-12-24 落码自审 A9：V594-V627 新表补登记（告警/客服消息/outbox/调账冻结/
            // 债务追偿/批量退款/漂移信号/存储快照/退款成本台账），直改等于伪造事实或改钱
            "merchant_incident_alert", "wechat_kf_message", "device_event_outbox",
            "merchant_wallet_adjust_hold", "merchant_debt_recovery",
            "batch_refund", "batch_refund_item", "inventory_drift_signal",
            "video_storage_snapshot", "platform_refund_cost_ledger",
            "cs_money_action", "user_feedback_message");

    /** 删除侧清单里的账本语义表：写侧同样必须挡（判据是 isFundsLedgerTable 的超集）。 */
    private static final List<String> LEDGER_SEMANTIC_TABLES = List.of(
            "wallet_ledger", "payment_operation", "order_revenue_split",
            "merchant_settlement_bill", "recharge_order");

    /**
     * 运营本来就该能订正的业务表 —— **不得**被写保护误伤。
     *
     * <p>前四个与 {@code AdminDataManageTablePolicyTest.MUST_STAY_MANAGED} 同源；
     * {@code cabinet_order} 单独说明见 {@link #cabinetOrder_isNotWriteProtected_pendingSignature()}。</p>
     */
    private static final List<String> MUST_STAY_WRITABLE = List.of(
            "ops_exception", "ops_department", "ops_device_org", "ops_org_node",
            "repair_ticket", "user_info", "shopping_session",
            "cabinet_order");

    @Test
    void fundsMainTables_areWriteProtected() {
        List<String> leaks = MUST_BE_WRITE_PROTECTED.stream()
                .filter(t -> !AdminDataManageService.isWriteProtectedTable(t))
                .sorted()
                .toList();
        assertTrue(leaks.isEmpty(),
                "这些余额/金额主表仍可经通用通道直改（P0-2 未修彻底）：" + leaks
                        + "。若确属业务需要，请走 §15.2 签字后从 WRITE_PROTECTED_TABLES 移除并留记录");
    }

    @Test
    void ledgerSemanticTables_areWriteProtected() {
        List<String> leaks = LEDGER_SEMANTIC_TABLES.stream()
                .filter(t -> !AdminDataManageService.isWriteProtectedTable(t))
                .sorted()
                .toList();
        assertTrue(leaks.isEmpty(),
                "账本语义表（删除侧已保护）没有继承到写保护，写闸退化成只挡删除：" + leaks);
    }

    @Test
    void businessTables_stayWritable() {
        List<String> wronglyBlocked = MUST_STAY_WRITABLE.stream()
                .filter(AdminDataManageService::isWriteProtectedTable)
                .sorted()
                .toList();
        assertTrue(wronglyBlocked.isEmpty(),
                "这些是运营本来就该能订正的业务表，却被写保护误伤（过度收紧会让数据管理对它们彻底不可用）："
                        + wronglyBlocked
                        + "。⚠️ ops_exception 是集成测试的夹具表，被挡会让 AdminDataManage* 测试全红");
    }

    /**
     * {@code cabinet_order} 当前**刻意不**写保护 —— 钉住这个待签字状态，防止有人单方面在代码里
     * 推翻 {@code AdminDataManageTablePolicyTest.MUST_STAY_MANAGED} 登记的既有决策。
     *
     * <p>它带 {@code total_amount_cents} / {@code refunded_cents}，改一格就是改资金事实；
     * 但既有测试明确把它列为「运营本来就该能订正」。两者冲突属业务判断，§15.2 签字前不在代码里猜。
     * 签字后若决定要挡，**必须同时**改本判据与 {@code MUST_STAY_MANAGED}，否则两处会互相矛盾。</p>
     */
    @Test
    void cabinetOrder_isNotWriteProtected_pendingSignature() {
        assertFalse(AdminDataManageService.isWriteProtectedTable("cabinet_order"),
                "cabinet_order 的写保护状态变了。若 §15.2 已签字决定要挡，"
                        + "请同步把它从 AdminDataManageTablePolicyTest.MUST_STAY_MANAGED 移除，"
                        + "否则那条既有判据会与本条直接矛盾");
    }

    /**
     * 反向对账：写保护清单里不该混进「运营该订正」的表。
     *
     * <p>与 {@link #businessTables_stayWritable()} 一起锁住两端：只测「该挡的挡住了」，
     * 会被「把所有表都禁掉」骗过；只测「不该挡的没挡」，会被「清单清空」骗过。</p>
     */
    @Test
    void writeProtectedSet_hasNoBusinessTable() {
        Set<String> business = Set.copyOf(MUST_STAY_WRITABLE);
        List<String> overlap = MUST_BE_WRITE_PROTECTED.stream()
                .filter(business::contains)
                .sorted()
                .toList();
        assertTrue(overlap.isEmpty(),
                "同一张表同时出现在「必须挡」与「必须可写」两份清单里 —— 测试自身已自相矛盾：" + overlap);
    }

    /**
     * 写保护必须是删除侧判据的**超集**：任何删除侧已保护的账本表，写侧不得放开。
     *
     * <p>这条钉住「两份清单分开演进但不能互相掩护」——若有人把写闸改回只判
     * {@code isFundsLedgerTable}，余额主表会重新可写，而删除侧判据照样绿。</p>
     */
    @Test
    void writeProtection_isSupersetOfDeleteProtection() {
        List<String> ledgerTables = List.of(
                "wallet_ledger", "payment_operation", "order_revenue_split",
                "merchant_settlement_bill", "recharge_order",
                "balance_refund_request", "line_commission_daily");
        List<String> regressions = ledgerTables.stream()
                .filter(AdminDataManageService::isFundsLedgerTable)
                .filter(t -> !AdminDataManageService.isWriteProtectedTable(t))
                .sorted()
                .toList();
        assertTrue(regressions.isEmpty(),
                "删除侧判 isFundsLedgerTable=true 的表，写侧却没有保护 —— 写闸漏了账本表：" + regressions);
    }

    // —— 列级：cabinet_order 金额列「看得见、改不了」 ————————————————————————

    /**
     * 🔴 {@code cabinet_order} 的金额列必须**写保护**（P0-2 补漏）。
     *
     * <p>整表挡会推翻 {@code MUST_STAY_MANAGED} 的既有决策（运营该能订正状态/备注），
     * 但金额列必须挡：{@code total_amount_cents} / {@code paid_amount_cents} /
     * {@code refunded_cents} 是分账、退款上限、结算单、日毛利锁、佣金基数的**共同分母**，
     * 改一格等于同时改所有下游口径，而通用通道无幂等键、无流水、无写前镜像。</p>
     */
    @Test
    void cabinetOrderAmountColumns_areWriteProtected() {
        Set<String> protectedCols = AdminDataManageService.writeProtectedColumns("cabinet_order");
        List<String> mustBlock = List.of(
                "total_amount_cents", "paid_amount_cents", "refunded_cents",
                "gross_amount_cents", "original_amount_cents",
                "member_discount_cents", "activity_discount_cents", "coupon_discount_cents",
                "balance_before_cents", "balance_after_cents");
        List<String> leaks = mustBlock.stream()
                .filter(c -> !protectedCols.contains(c))
                .sorted()
                .toList();
        assertTrue(leaks.isEmpty(),
                "cabinet_order 的金额列仍可经通用通道直改（改一格即改所有下游口径）：" + leaks);
    }

    /**
     * 🔴 反向对账：非金额列必须仍可写 —— 否则等于把整表挡了，
     * 推翻 {@code MUST_STAY_MANAGED} 的既有决策、打断运营订正状态/备注的能力。
     */
    @Test
    void cabinetOrderNonAmountColumns_stayWritable() {
        Set<String> protectedCols = AdminDataManageService.writeProtectedColumns("cabinet_order");
        List<String> business = List.of("status", "device_id", "user_id", "session_id", "remark");
        List<String> wronglyBlocked = business.stream()
                .filter(protectedCols::contains)
                .sorted()
                .toList();
        assertTrue(wronglyBlocked.isEmpty(),
                "这些是运营本来就该能订正的非金额列，却被列级写保护误伤（等于整表挡）：" + wronglyBlocked);
    }

    /** 表名大小写不敏感（表名来自 URL path，大小写不可控）。 */
    @Test
    void writeProtectedColumns_areCaseInsensitiveOnTable() {
        assertTrue(AdminDataManageService.writeProtectedColumns("CABINET_ORDER")
                        .contains("total_amount_cents"),
                "表名大写时列级写保护必须照样生效");
    }

    /** 未登记的表 ⇒ 空集（不做默认拒绝，避免把数据管理整体关掉）。 */
    @Test
    void tablesWithoutWriteProtectedColumns_areUntouched() {
        // ⚠️ user_info / shopping_session 已于 2026-12-04 登记列级保护（实库盘点补漏），
        //    repair_ticket 已于 V665 登记 source 列级写保护（工单来源口径只读），
        //    故不在本清单里 —— 本清单只留真正没有任何写保护列的表
        List<String> untouched = List.of("ops_exception", "ops_department");
        List<String> wronglyBlocked = untouched.stream()
                .filter(t -> !AdminDataManageService.writeProtectedColumns(t).isEmpty())
                .toList();
        assertTrue(wronglyBlocked.isEmpty(),
                "这些表没有登记写保护列，不该被本规则排除任何列：" + wronglyBlocked);
        // null / 空白单独断言（List.of 不接受 null）
        assertTrue(AdminDataManageService.writeProtectedColumns(null).isEmpty(), "null ⇒ 空集");
        assertTrue(AdminDataManageService.writeProtectedColumns("  ").isEmpty(), "空白 ⇒ 空集");
    }

    /** V665：repair_ticket.source 决定商户可否取消与工作台待办口径，通用通道只读。 */
    @Test
    void repairTicketSource_isWriteProtected() {
        assertEquals(Set.of("source"), AdminDataManageService.writeProtectedColumns("repair_ticket"),
                "repair_ticket 只应保护 source 列（其余列运营仍可订正）");
    }

    // —— 列级：业务主表带金额列（报告 §17.2 剩余 3 张，2026-12-04） ————————————

    /**
     * 🔴 业务主表的**金额列**必须写保护 —— 整表挡会打断运营订正非金额列。
     *
     * <p>这三张与 {@code cabinet_order} 同类：表里既有「改了就是改钱」的列，也有运营必须能改的列。
     * 判据是「该列的错会直接变成钱，且有独立业务接口可走」。</p>
     */
    @Test
    void businessMainTables_amountColumns_areWriteProtected() {
        assertTrue(AdminDataManageService.writeProtectedColumns("user_info")
                        .contains("total_spent_cents"),
                "user_info.total_spent_cents 仍可直改：34 列里唯一的金额列被漏掉");
        assertTrue(AdminDataManageService.writeProtectedColumns("invoice_request")
                        .contains("amount_cents"),
                "invoice_request.amount_cents 仍可直改：发票金额可被改成任意值");
        Set<String> recon = AdminDataManageService.writeProtectedColumns("payment_reconciliation");
        List<String> reconMustBlock = List.of(
                "platform_total", "ledger_total", "diff_cents", "channel_fee_cents");
        List<String> leaks = reconMustBlock.stream().filter(c -> !recon.contains(c)).sorted().toList();
        assertTrue(leaks.isEmpty(),
                "payment_reconciliation 的对账结果列仍可直改（改了等于伪造对账）：" + leaks);
    }

    /**
     * 🔴 反向对账：这三张表的**非金额列**必须仍可写 —— 否则等于整表挡。
     *
     * <p>运营要改的是：用户资料（user_info 34 列）、开票信息（抬头/税号/邮箱/驳回原因）、
     * 对账状态标记。挡住它们会让数据管理对这三张表彻底不可用。</p>
     */
    @Test
    void businessMainTables_nonAmountColumns_stayWritable() {
        List<String> wronglyBlocked = new java.util.ArrayList<>();
        // user_info：资料字段
        for (String c : List.of("phone", "nickname", "email", "status", "remark")) {
            if (AdminDataManageService.writeProtectedColumns("user_info").contains(c)) {
                wronglyBlocked.add("user_info." + c);
            }
        }
        // invoice_request：开票信息
        for (String c : List.of("title", "tax_no", "email", "status", "reject_reason")) {
            if (AdminDataManageService.writeProtectedColumns("invoice_request").contains(c)) {
                wronglyBlocked.add("invoice_request." + c);
            }
        }
        // payment_reconciliation：对账状态标记
        for (String c : List.of("status", "detail", "recon_date", "channel")) {
            if (AdminDataManageService.writeProtectedColumns("payment_reconciliation").contains(c)) {
                wronglyBlocked.add("payment_reconciliation." + c);
            }
        }
        assertTrue(wronglyBlocked.isEmpty(),
                "这些是运营必须能订正的非金额列，却被列级写保护误伤（等于整表挡）：" + wronglyBlocked);
    }

    /**
     * 🔴 实库盘点补漏的三张表：金额列挡、非金额业务列留（2026-12-04）。
     *
     * <p>判据来自实库表结构 —— 运营要订正的列就在那里：
     * {@code inventory_write_off} 的责任方/索赔单号/原因分类、
     * {@code payment_platform_bill_line} 的对账标记、
     * {@code purchase_order_line} 的质检状态与备注。</p>
     */
    @Test
    void ledgerLikeBusinessTables_amountColumnsBlocked_businessColumnsOpen() {
        assertEquals(
                Set.of("cost_cents", "claim_amount_cents"),
                AdminDataManageService.writeProtectedColumns("inventory_write_off"),
                "inventory_write_off 应只挡两个金额列（运营要改责任方/索赔单号/原因分类）");
        assertEquals(
                Set.of("amount_cents", "fee_cents"),
                AdminDataManageService.writeProtectedColumns("payment_platform_bill_line"),
                "payment_platform_bill_line 应只挡两个金额列（运营要改 matched 对账标记）");
        assertEquals(
                Set.of("unit_cost_cents"),
                AdminDataManageService.writeProtectedColumns("purchase_order_line"),
                "purchase_order_line 应只挡采购单价（运营要改 quality_status/quality_note）");
    }

    /** 纯事件流水整表挡：无 status 可订正，运营只能读。 */
    @Test
    void depositEventLedger_isWholeTableProtected() {
        assertTrue(AdminDataManageService.isWriteProtectedTable("device_rental_deposit_event"),
                "device_rental_deposit_event 是纯事件流水（event_type/amount_cents/reason），"
                        + "运营无订正需求，应整表挡");
    }
}
