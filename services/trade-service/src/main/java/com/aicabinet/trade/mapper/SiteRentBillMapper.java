package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.SiteRentBill;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Optional;

@Mapper
public interface SiteRentBillMapper extends BaseTradeMapper<SiteRentBill> {

    /** H30(a)：行锁重查，markPaid/void 持锁后再判断状态，避免与重出账/并发操作竞态。 */
    SiteRentBill selectByIdForUpdateRaw(@Param("billId") Long billId);

    default Optional<SiteRentBill> selectByIdForUpdate(Long billId) {
        return Optional.ofNullable(selectByIdForUpdateRaw(billId));
    }

    default List<SiteRentBill> findByContractAndMonth(Long contractId, String billMonth) {
        return selectList(Wrappers.<SiteRentBill>lambdaQuery()
                .eq(SiteRentBill::getContractId, contractId)
                .eq(SiteRentBill::getBillMonth, billMonth)
                .orderByAsc(SiteRentBill::getBillId));
    }

    /**
     * P1-27（2026-12-04）：分页查询**必须**带设备范围下推集合。
     *
     * <p>{@code deviceIds} 契约与 {@code MerchantScopeService.allowedDeviceIds} 一致：
     * {@code null} = 全局账号（不加谓词）；空集 = 范围内一台柜机都没有（直接返回空页，
     * <b>绝不能</b>退化成「查全部」）；非空 = 限定设备。</p>
     *
     * <p>为什么必须下推到 SQL：报告 P1-27 指出原实现「任何持 ops:org:edit 的受限运营可读全部合同
     * 租金账单（含金额、场地、收款账户掩码）」。若先查全量再内存过滤，超额取数会造成窗口截断
     * （铁律 85），分页总数也会错。</p>
     */
    default Page<SiteRentBill> searchPage(String billMonth, String status, Long contractId,
                                          java.util.Collection<String> deviceIds, int page, int size) {
        return searchPage(billMonth, status, contractId, deviceIds, null, page, size);
    }

    /** keyword 按场地/设备/收款方/备注包含匹配，数字时另精确匹配账单/合同号；与设备范围取交集。 */
    default Page<SiteRentBill> searchPage(String billMonth, String status, Long contractId,
                                          java.util.Collection<String> deviceIds, String keyword,
                                          int page, int size) {
        return searchPage(billMonth, status, contractId, deviceIds, keyword, null, page, size);
    }

    /** overdueBeforeMonth 非空=逾期口径（UNPAID 且账期 < 该月；场地租金无到期日字段）。 */
    default Page<SiteRentBill> searchPage(String billMonth, String status, Long contractId,
                                          java.util.Collection<String> deviceIds, String keyword,
                                          String overdueBeforeMonth, int page, int size) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            // 受限账号范围内无设备 ⇒ 空结果。**不能**落到下面那条「不加谓词」的分支。
            return new Page<>(page, size);
        }
        var q = Wrappers.<SiteRentBill>lambdaQuery()
                .eq(billMonth != null && !billMonth.isBlank(), SiteRentBill::getBillMonth, billMonth)
                .eq(status != null && !status.isBlank(), SiteRentBill::getStatus, status)
                .eq(contractId != null, SiteRentBill::getContractId, contractId)
                .eq(overdueBeforeMonth != null, SiteRentBill::getStatus, "UNPAID")
                .lt(overdueBeforeMonth != null, SiteRentBill::getBillMonth, overdueBeforeMonth)
                .in(deviceIds != null, SiteRentBill::getDeviceId, deviceIds)
                .orderByDesc(SiteRentBill::getBillMonth)
                .orderByDesc(SiteRentBill::getBillId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(SiteRentBill::getSiteName, kw)
                        .or().like(SiteRentBill::getDeviceId, kw)
                        .or().like(SiteRentBill::getPartyId, kw)
                        .or().like(SiteRentBill::getPayeeNameSnapshot, kw)
                        .or().like(SiteRentBill::getPaidVoucherNo, kw)
                        .or().like(SiteRentBill::getRemark, kw);
                if (idKw != null) {
                    w.or().eq(SiteRentBill::getBillId, idKw)
                            .or().eq(SiteRentBill::getContractId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page, size), q);
    }

    default long countVoidByContractAndMonth(Long contractId, String billMonth) {
        return selectCount(Wrappers.<SiteRentBill>lambdaQuery()
                .eq(SiteRentBill::getContractId, contractId)
                .eq(SiteRentBill::getBillMonth, billMonth)
                .eq(SiteRentBill::getStatus, "VOID"));
    }

    default long countNonVoidByContractAndMonth(Long contractId, String billMonth) {
        return selectCount(Wrappers.<SiteRentBill>lambdaQuery()
                .eq(SiteRentBill::getContractId, contractId)
                .eq(SiteRentBill::getBillMonth, billMonth)
                .ne(SiteRentBill::getStatus, "VOID"));
    }
}
