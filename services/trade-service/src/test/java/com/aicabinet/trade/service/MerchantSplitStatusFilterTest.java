package com.aicabinet.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aicabinet.trade.domain.Merchant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 工作台「分账异常」下钻筛选口径：计数与列表必须同源，否则点进全部记录。 */
class MerchantSplitStatusFilterTest {

    @Test
    void exceptionAliasMatchesWorkbenchCountStatuses() {
        assertThat(MerchantService.resolveSplitStatuses("EXCEPTION"))
                .containsExactlyElementsOf(OpsWorkbenchQueryService.SPLIT_EXCEPTION_STATUSES)
                .containsExactlyInAnyOrder("FAILED", "WECHAT_FAILED", "LEDGER_ONLY")
                .doesNotContain("ACCRUED");
        assertThat(MerchantService.resolveSplitStatuses(" exception "))
                .containsExactlyElementsOf(OpsWorkbenchQueryService.SPLIT_EXCEPTION_STATUSES);
    }

    @Test
    void pendingAndSingleStatusUnchanged() {
        assertThat(MerchantService.resolveSplitStatuses("PENDING"))
                .containsExactly("ACCRUED", "LEDGER_ONLY", "WECHAT_FAILED", "FAILED");
        assertThat(MerchantService.resolveSplitStatuses("ledger_only"))
                .containsExactly("LEDGER_ONLY");
        assertThat(MerchantService.resolveSplitStatuses(null)).isEqualTo(List.of());
        assertThat(MerchantService.resolveSplitStatuses(" ")).isEqualTo(List.of());
    }

    @Test
    void unknownStatusRejectedInsteadOfEmptyPage() {
        assertThatThrownBy(() -> MerchantService.resolveSplitStatuses("WECHAT_FINISHED"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(MerchantService.resolveSplitStatuses("VOIDED")).containsExactly("VOIDED");
    }

    private static Merchant merchant(String id, String name) {
        Merchant m = new Merchant();
        m.setMerchantId(id);
        m.setMerchantName(name);
        return m;
    }

    @Test
    void merchantKeywordMatchesNameOrExactIdWithinScope() {
        List<Merchant> merchants = List.of(
                merchant("M-001", "审核测试商户"),
                merchant("M-002", "另一家商户"),
                merchant("M-003", "审核测试商户分店"));
        // 名称模糊：页面只展示名称时也能查
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, null, "审核测试"))
                .containsExactlyInAnyOrder("M-001", "M-003");
        // 编号精确：不把编号前缀当模糊匹配
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, null, "M-002"))
                .containsExactly("M-002");
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, null, "M-00"))
                .isEmpty();
        // 范围外商户不解析出来（不靠 403 泄露存在）
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, Set.of("M-002"), "审核测试"))
                .isEmpty();
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, Set.of("M-002"), "M-001"))
                .isEmpty();
        // 未填 = 不限商户（仍受 allowed 约束）
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, null, " ")).isNull();
        assertThat(MerchantService.resolveMerchantKeywordIds(merchants, null, null)).isNull();
    }

    @Test
    void profitSharingNoteDoesNotPromiseSwitchAloneEnablesRealSplit() {
        String note = MerchantService.profitSharingNote(false, false, true, false);
        assertThat(note).contains("仅记账", "单改开关不能直接分账")
                .doesNotContain("PROFIT_SHARING_ENABLED=true");
        assertThat(MerchantService.profitSharingNote(true, true, true, true))
                .contains("联调模拟", "不产生真实资金分账");
        assertThat(MerchantService.profitSharingNote(true, false, true, true))
                .contains("接口就绪", "不重复提交");
    }
}
