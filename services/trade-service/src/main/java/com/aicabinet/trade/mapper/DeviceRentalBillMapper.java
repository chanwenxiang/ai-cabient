package com.aicabinet.trade.mapper;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.trade.domain.DeviceRentalBill;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface DeviceRentalBillMapper extends BaseTradeMapper<DeviceRentalBill> {

    default long countNonVoidByDeviceAndMonth(String deviceId, String billMonth) {
        return selectCount(Wrappers.<DeviceRentalBill>lambdaQuery()
                .eq(DeviceRentalBill::getDeviceId, deviceId)
                .eq(DeviceRentalBill::getBillMonth, billMonth)
                .ne(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_VOID));
    }

    /** 同柜同账期全部账单（含 VOID）：作废后重出账须复活 VOID 行而非撞唯一键（外部82条 4-2）。 */
    default List<DeviceRentalBill> findByDeviceAndMonth(String deviceId, String billMonth) {
        return selectList(Wrappers.<DeviceRentalBill>lambdaQuery()
                .eq(DeviceRentalBill::getDeviceId, deviceId)
                .eq(DeviceRentalBill::getBillMonth, billMonth)
                .orderByAsc(DeviceRentalBill::getBillId));
    }

    /**
     * 月租账单分页：设备范围**下推**（`null`=不限，空集=无可见柜机）。
     * 旧签名只有单值 deviceId，不传即全平台账单（R23X C43 同族）。
     */
    default Page<DeviceRentalBill> searchPage(String billMonth, String status,
                                              java.util.Collection<String> deviceIds, int page, int size) {
        return searchPage(billMonth, status, deviceIds, null, page, size);
    }

    /** keyword 按设备名/设备号/商户/备注包含匹配，数字时另精确匹配账单号；与设备范围取交集。 */
    default Page<DeviceRentalBill> searchPage(String billMonth, String status,
                                              java.util.Collection<String> deviceIds, String keyword,
                                              int page, int size) {
        return searchPage(billMonth, status, deviceIds, keyword, null, page, size);
    }

    /** overdueBeforeMonth 非空=逾期口径（UNPAID 且账期 ≤ 该月，与欠租锁柜同判据）。 */
    default Page<DeviceRentalBill> searchPage(String billMonth, String status,
                                              java.util.Collection<String> deviceIds, String keyword,
                                              String overdueBeforeMonth, int page, int size) {
        if (deviceIds != null && deviceIds.isEmpty()) {
            return new Page<>(page, size);
        }
        var q = Wrappers.<DeviceRentalBill>lambdaQuery()
                .eq(billMonth != null && !billMonth.isBlank(), DeviceRentalBill::getBillMonth, billMonth)
                .eq(status != null && !status.isBlank(), DeviceRentalBill::getStatus, status)
                .eq(overdueBeforeMonth != null, DeviceRentalBill::getStatus,
                        CabinetConstants.FEE_BILL_STATUS_UNPAID)
                .le(overdueBeforeMonth != null, DeviceRentalBill::getBillMonth, overdueBeforeMonth)
                .orderByDesc(DeviceRentalBill::getBillMonth)
                .orderByDesc(DeviceRentalBill::getBillId);
        if (deviceIds != null) {
            q.in(DeviceRentalBill::getDeviceId, deviceIds);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            Long numericId = null;
            try { numericId = Long.valueOf(keyword.trim()); } catch (NumberFormatException ignored) { }
            Long idKw = numericId;
            q.and(w -> {
                w.like(DeviceRentalBill::getDeviceName, kw)
                        .or().like(DeviceRentalBill::getDeviceId, kw)
                        .or().like(DeviceRentalBill::getMerchantId, kw)
                        .or().like(DeviceRentalBill::getRemark, kw);
                if (idKw != null) {
                    w.or().eq(DeviceRentalBill::getBillId, idKw);
                }
            });
        }
        return selectPage(new Page<>(page, size), q);
    }

    /** 已出账期早于或等于指定账期且未付清的账单（欠租判定用）。 */
    default List<DeviceRentalBill> findUnpaidUpTo(String billMonth) {
        return selectList(Wrappers.<DeviceRentalBill>lambdaQuery()
                .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID)
                .le(DeviceRentalBill::getBillMonth, billMonth)
                .orderByAsc(DeviceRentalBill::getBillMonth));
    }

    default List<DeviceRentalBill> findUnpaidByDevice(String deviceId) {
        return selectList(Wrappers.<DeviceRentalBill>lambdaQuery()
                .eq(DeviceRentalBill::getDeviceId, deviceId)
                .eq(DeviceRentalBill::getStatus, CabinetConstants.FEE_BILL_STATUS_UNPAID));
    }
}
