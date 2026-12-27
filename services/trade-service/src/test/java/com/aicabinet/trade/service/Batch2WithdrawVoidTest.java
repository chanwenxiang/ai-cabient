package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.Announcement;
import com.aicabinet.trade.domain.InvoiceRequest;
import com.aicabinet.trade.domain.MerchantFeeLedger;
import com.aicabinet.trade.domain.UserFeedback;
import com.aicabinet.trade.mapper.AnnouncementMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DeviceInfoMapper;
import com.aicabinet.trade.mapper.InvoiceRequestMapper;
import com.aicabinet.trade.mapper.MerchantFeeLedgerMapper;
import com.aicabinet.trade.mapper.MerchantTaxProfileMapper;
import com.aicabinet.trade.mapper.UserFeedbackMapper;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 批次2「信息/撤回」状态守卫单测：公告删除/恢复/发布守卫、反馈撤回、
 * 开票撤回、费用撤销。资金类撤回（退余额/提现/押金/退货）靠既有锁+CAS 范式，
 * 本文件只覆盖可纯 mock 验证的守卫与审计落点。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Batch2WithdrawVoidTest {

    @Mock private AnnouncementMapper announcementMapper;
    @Mock private UserFeedbackMapper feedbackMapper;
    @Mock private InvoiceRequestMapper invoiceMapper;
    @Mock private MerchantFeeLedgerMapper feeLedgerMapper;
    @Mock private DistributedLockService lockService;
    @Mock private AdminAuditService auditService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantDailyIncomeNotifyScheduler feeScheduler;
    @Mock private MerchantScopeService merchantScopeService;

    /**
     * 纯单测没有 Spring 容器，MyBatis-Plus 的 lambda 列缓存不会自动初始化；
     * AnnouncementService.restore → clearPublishAtOnRestore 用
     * Wrappers.<Announcement>lambdaUpdate().set(Announcement::getPublishAt, null)，
     * 缺缓存直接抛「can not find lambda cache」。不显式注册时本类只能碰巧在全量
     * 测试里排在 @SpringBootTest 之后才绿——单跑必红的顺序依赖假绿（CI 2026-12-27 实锤）。
     */
    @BeforeEach
    void initLambdaTableInfo() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), Announcement.class);
    }

    private Announcement announcement(String status) {
        Announcement a = new Announcement();
        a.setAnnounceId(7L);
        a.setTitle("t");
        a.setStatus(status);
        when(lockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(announcementMapper.findByIdForUpdate(7L)).thenReturn(Optional.of(a));
        return a;
    }

    @Test
    void announcement_deleteDraft_ok_publishedRejected_restoreToDraft() {
        AnnouncementService service =
                new AnnouncementService(announcementMapper, lockService, auditService);
        Announcement draft = announcement("DRAFT");
        assertEquals("DELETED", service.delete(1L, 7L).getStatus());
        verify(auditService).appendLog(eq(1L), eq("ANNOUNCEMENT_DELETE"), anyString(),
                anyString(), anyString());

        draft.setStatus("PUBLISHED");
        assertThrows(ResponseStatusException.class, () -> service.delete(1L, 7L));
        // 已归档不可直接发布，须先恢复
        draft.setStatus("ARCHIVED");
        assertThrows(ResponseStatusException.class, () -> service.publish(1L, 7L));
        assertEquals("DRAFT", service.restore(1L, 7L).getStatus());
        verify(auditService).appendLog(eq(1L), eq("ANNOUNCEMENT_RESTORE"), anyString(),
                anyString(), anyString());
    }

    @Test
    void feedback_withdrawOnlyOwnerPending() {
        UserFeedbackService service = new UserFeedbackService(
                feedbackMapper, permissionService, lockService, auditService);
        UserFeedback item = new UserFeedback();
        item.setFeedbackId(3L);
        item.setUserId(9L);
        item.setStatus("PENDING");
        item.setFeedbackType("BUG");
        when(lockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(feedbackMapper.findByIdForUpdate(3L)).thenReturn(Optional.of(item));
        when(feedbackMapper.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThrows(ResponseStatusException.class, () -> service.withdrawMine(8L, 3L));
        assertEquals("WITHDRAWN", service.withdrawMine(9L, 3L).status());
        verify(auditService).appendLog(eq(9L), eq("USER_FEEDBACK_WITHDRAW"), anyString(),
                anyString(), anyString());
        // 已撤回重复调用幂等；已处理不可撤
        assertEquals("WITHDRAWN", service.withdrawMine(9L, 3L).status());
        item.setStatus("HANDLED");
        assertThrows(ResponseStatusException.class, () -> service.withdrawMine(9L, 3L));
    }

    @Test
    void invoice_withdrawOnlyOwnerPending() {
        InvoiceService service = new InvoiceService(invoiceMapper,
                org.mockito.Mockito.mock(MerchantTaxProfileMapper.class),
                org.mockito.Mockito.mock(CabinetOrderMapper.class),
                org.mockito.Mockito.mock(DeviceInfoMapper.class),
                permissionService, merchantScopeService, lockService,
                org.mockito.Mockito.mock(MerchantPortalGuard.class), auditService);
        InvoiceRequest row = new InvoiceRequest();
        row.setInvoiceId(5L);
        row.setUserId(9L);
        row.setOrderId("O1");
        row.setStatus("PENDING");
        when(lockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
        when(invoiceMapper.findByIdForUpdate(5L)).thenReturn(Optional.of(row));

        assertThrows(ResponseStatusException.class, () -> service.withdrawMine(8L, 5L));
        assertEquals("WITHDRAWN", service.withdrawMine(9L, 5L).status());
        row.setStatus("ISSUED");
        assertThrows(ResponseStatusException.class, () -> service.withdrawMine(9L, 5L));
    }

    @Test
    void feeLedger_voidPendingOnly_reasonRequired() {
        MerchantFeeLedgerService service = new MerchantFeeLedgerService(
                feeLedgerMapper, feeScheduler, auditService, merchantScopeService);
        MerchantFeeLedger row = new MerchantFeeLedger();
        row.setLedgerId(11L);
        row.setMerchantId("M1");
        row.setFeeType("DATA");
        row.setAmountCents(100L);
        row.setStatus("PENDING");
        when(feeLedgerMapper.selectById(11L)).thenReturn(row);
        when(feeLedgerMapper.update(any(), any())).thenReturn(1);

        assertThrows(ResponseStatusException.class, () -> service.voidLedger(1L, 11L, " "));
        row.setStatus("VOIDED");
        assertEquals("VOIDED", service.voidLedger(1L, 11L, "误录").getStatus());
        row.setStatus("SETTLED");
        assertThrows(ResponseStatusException.class, () -> service.voidLedger(1L, 11L, "误录"));
    }
}
