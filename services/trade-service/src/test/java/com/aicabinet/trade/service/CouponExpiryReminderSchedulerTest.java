package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.UserCoupon;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.UserCouponMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 2026-12-12 回归钉：券临期提醒的单条失败隔离。
 *
 * <p>旧形态：scan/remind 带事务 ⇒ 通知落库（persistInAppLog，REQUIRED）抛错把共享事务标
 * rollback-only ⇒ catch 吞掉 ⇒ finish(SUCCESS) 以 REQUIRES_NEW 先提交 ⇒ 外层提交抛
 * UnexpectedRollbackException：整批提醒标记回滚而运营台记 SUCCESS，每 6 小时重演。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CouponExpiryReminderSchedulerTest {

    @Mock UserCouponMapper couponRepository;
    @Mock CouponDefinitionMapper definitionRepository;
    @Mock NotificationService notificationService;
    @Mock ScheduledTaskService taskService;

    private CouponExpiryReminderScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new CouponExpiryReminderScheduler(
                couponRepository, definitionRepository, notificationService, null, taskService);
        org.mockito.Mockito.lenient()
                .when(couponRepository.markExpiryRemindedIfUnused(anyLong(), any())).thenReturn(1);
    }

    private static UserCoupon coupon(long couponId, long userId, Instant expireAt) {
        UserCoupon c = new UserCoupon();
        c.setCouponId(couponId);
        c.setUserId(userId);
        c.setExpireAt(expireAt);
        c.setStatus("UNUSED");
        return c;
    }

    @Test
    void remind_singleNotificationFailure_otherUsersStillProcessed() {
        Instant expireAt = Instant.now().plus(2, ChronoUnit.DAYS);
        UserCoupon first = coupon(1L, 10001L, expireAt);
        UserCoupon second = coupon(2L, 10002L, expireAt);
        when(couponRepository.findByStatusAndExpireAtBetween(eq("UNUSED"), any(), any()))
                .thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("通知落库失败"))
                .when(notificationService)
                .notifyConsumer(eq(10001L), anyString(), any(), anyString(), anyString());

        int reminded = scheduler.remind(3);

        // V618（C13）：失败不计数、不标记（下一轮重试）；其余用户照常处理
        assertEquals(1, reminded, "单条通知失败不得让其余用户被跳过，失败者不计已提醒");
        assertNull(first.getRemindedAt(), "发送失败不得标记已提醒，否则提醒永久丢失");
        assertNotNull(second.getRemindedAt(), "另一用户必须照常标记已提醒");
    }

    @Test
    void scan_singleNotificationFailure_finishesWithoutWholeBatchRollback() {
        ReflectionTestUtils.setField(scheduler, "self", scheduler);
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        Instant expireAt = Instant.now().plus(2, ChronoUnit.DAYS);
        UserCoupon first = coupon(1L, 10001L, expireAt);
        UserCoupon second = coupon(2L, 10002L, expireAt);
        when(couponRepository.findByStatusAndExpireAtBetween(eq("UNUSED"), any(), any()))
                .thenReturn(List.of(first, second));
        doThrow(new IllegalStateException("通知落库失败"))
                .when(notificationService)
                .notifyConsumer(eq(10001L), anyString(), any(), anyString(), anyString());

        scheduler.scan();

        assertNull(first.getRemindedAt(), "发送失败不得标记已提醒（C13）");
        assertNotNull(second.getRemindedAt(), "另一用户必须照常标记已提醒");
        // 逐用户隔离但失败冒泡：台账记 FAILED（旧实现吞成 SUCCESS）
        verify(taskService).finish(eq("coupon-expiry-remind"), eq("FAILED"), anyString(), anyLong());
    }

    /** scan/remind 不得再带事务：单条通知落库失败只影响单条。 */
    @Test
    void scanAndRemind_mustNotCarryTransactionalAnnotation() throws Exception {
        assertNull(CouponExpiryReminderScheduler.class.getMethod("scan")
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "scan 又带上了 @Transactional —— 整批回滚 + 台账 SUCCESS 的回归");
        assertNull(CouponExpiryReminderScheduler.class.getMethod("remind", int.class)
                        .getAnnotation(org.springframework.transaction.annotation.Transactional.class),
                "remind 又带上了 @Transactional —— 单条通知失败会把整批标 rollback-only");
    }

    /** V618（C13）：同一用户多张临期券汇总一条，全部券名+张数都报，成功后全部标记。 */
    @Test
    void remind_multipleCouponsSameUser_aggregatesAllNamesAndCount() {
        Instant expireAt = Instant.now().plus(2, ChronoUnit.DAYS);
        UserCoupon a = coupon(1L, 10001L, expireAt);
        a.setSnapshotCouponName("满50减10");
        UserCoupon b = coupon(2L, 10001L, expireAt.plus(1, ChronoUnit.DAYS));
        b.setSnapshotCouponName("满100减20");
        UserCoupon c = coupon(3L, 10001L, expireAt);
        c.setSnapshotCouponName("满50减10");
        when(couponRepository.findByStatusAndExpireAtBetween(eq("UNUSED"), any(), any()))
                .thenReturn(List.of(a, b, c));
        org.mockito.ArgumentCaptor<java.util.Map> vars =
                org.mockito.ArgumentCaptor.forClass(java.util.Map.class);

        int reminded = scheduler.remind(3);

        assertEquals(1, reminded);
        verify(notificationService).notifyConsumer(eq(10001L), eq("coupon_expiring"),
                vars.capture(), eq("COUPON"), eq("1"));
        String couponName = String.valueOf(vars.getValue().get("couponName"));
        org.junit.jupiter.api.Assertions.assertTrue(couponName.contains("满50减10"), couponName);
        org.junit.jupiter.api.Assertions.assertTrue(couponName.contains("满100减20"),
                "其余临期券不得被静默吞掉: " + couponName);
        org.junit.jupiter.api.Assertions.assertTrue(couponName.contains("共3张"), couponName);
        assertEquals("3", vars.getValue().get("couponCount"));
        assertNotNull(a.getRemindedAt());
        assertNotNull(b.getRemindedAt());
        assertNotNull(c.getRemindedAt());
        verify(couponRepository, org.mockito.Mockito.never()).save(any());
    }

    /** 回归：通知期间券被核销（CAS 返回 0）不得全字段 save 复活，也不得本地标记。 */
    @Test
    void remind_couponUsedDuringNotify_casLosesAndNeverSaves() {
        Instant expireAt = Instant.now().plus(2, ChronoUnit.DAYS);
        UserCoupon used = coupon(7L, 10001L, expireAt);
        when(couponRepository.findByStatusAndExpireAtBetween(eq("UNUSED"), any(), any()))
                .thenReturn(List.of(used));
        when(couponRepository.markExpiryRemindedIfUnused(eq(7L), any())).thenReturn(0);

        int[] outcome = scheduler.remindWithOutcome(3);

        assertEquals(1, outcome[0], "通知已发出仍计提醒人数");
        assertEquals(0, outcome[1], "CAS 抢输不是失败");
        assertNull(used.getRemindedAt());
        verify(couponRepository, org.mockito.Mockito.never()).save(any());
    }
}
