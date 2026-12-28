package com.aicabinet.trade.service;

import com.aicabinet.common.dto.CouponDto;
import com.aicabinet.common.dto.MemberLevelRuleDto;
import com.aicabinet.common.dto.MemberPointsSummaryDto;
import com.aicabinet.common.dto.PointsRedeemItemDto;
import com.aicabinet.trade.domain.CouponDefinition;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.MemberPointsLog;
import com.aicabinet.trade.domain.PointsRedeemItem;
import com.aicabinet.trade.mapper.CouponDefinitionMapper;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.MemberPointsLogMapper;
import com.aicabinet.trade.mapper.PointsRedeemItemMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PointsRedeemServiceTest {

    @Mock private MemberService memberService;
    @Mock private MemberMapper memberRepository;
    @Mock private MemberPointsLogMapper pointsLogRepository;
    @Mock private PointsRedeemItemMapper redeemItemRepository;
    @Mock private CouponService couponService;
    @Mock private CouponDefinitionMapper couponDefinitionRepository;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    @InjectMocks private PointsRedeemService service;

    @BeforeEach
    void setUpLambdaCache() {
        // adminUpsert/adminSetStatus 走 Wrappers.lambdaUpdate()：纯 Mockito 单测无 MyBatis 容器，
        // 若 JVM 内尚无其他测试初始化 PointsRedeemItem 的 TableInfo，Lambda 列解析会报 lambda cache 缺失。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                PointsRedeemItem.class);
    }

    private void stubRedeemLocks(long userId, long itemId) {
        lenient().when(distributedLockService.tryLock(
                MemberService.memberUserLockKey(userId), 60L, 5L)).thenReturn(true);
        lenient().when(distributedLockService.tryLock(
                eq("redeem:item:" + itemId + ":user:" + userId), eq(30L), eq(3L))).thenReturn(true);
    }

    private static Member member(int available, int total, int used) {
        Member m = new Member();
        m.setMemberId(10L);
        m.setUserId(100L);
        m.setMemberLevel("NORMAL");
        m.setAvailablePoints(available);
        m.setTotalPoints(total);
        m.setUsedPoints(used);
        m.setExpiredPoints(0);
        m.setTotalSpent(BigDecimal.ZERO);
        return m;
    }

    private static PointsRedeemItem item(int stockTotal, int redeemed, int pointsCost) {
        PointsRedeemItem item = new PointsRedeemItem();
        item.setItemId(1L);
        item.setTitle("满 20 减 5 券");
        item.setPointsCost(pointsCost);
        item.setCouponDefId(2L);
        item.setStockTotal(stockTotal);
        item.setRedeemedCount(redeemed);
        item.setStatus("ACTIVE");
        return item;
    }

    @Test
    void redeem_shouldDeductPointsIssueCouponAndIncrementStock() {
        Member member = member(500, 500, 0);
        PointsRedeemItem item = item(10, 0, 100);
        CouponDto coupon = new CouponDto(9L, "满 20 减 5 券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE1");
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(redeemItemRepository.tryClaimStock(1L)).thenReturn(1);
        when(couponService.issueToUser(100L, 2L)).thenReturn(coupon);

        CouponDto result = service.redeem(100L, 1L);

        assertEquals(9L, result.couponId());
        assertEquals(400, member.getAvailablePoints());
        assertEquals(100, member.getUsedPoints());
        verify(memberRepository).save(member);
        verify(redeemItemRepository).tryClaimStock(1L);
        verify(redeemItemRepository, never()).save(item);
        ArgumentCaptor<MemberPointsLog> logCaptor = ArgumentCaptor.forClass(MemberPointsLog.class);
        verify(pointsLogRepository).save(logCaptor.capture());
        assertEquals(-100, logCaptor.getValue().getPoints());
        assertEquals("USE", logCaptor.getValue().getPointsType());
        assertEquals("REDEEM", logCaptor.getValue().getSourceType());
    }

    @Test
    void redeem_shouldRejectInsufficientPoints() {
        Member member = member(50, 50, 0);
        PointsRedeemItem item = item(10, 0, 100);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));

        assertThrows(ResponseStatusException.class, () -> service.redeem(100L, 1L));
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
    }

    @Test
    void redeem_shouldRejectSoldOut() {
        Member member = member(500, 500, 0);
        PointsRedeemItem item = item(10, 10, 100);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(redeemItemRepository.tryClaimStock(1L)).thenReturn(0);

        assertThrows(ResponseStatusException.class, () -> service.redeem(100L, 1L));
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
    }

    @Test
    void summary_shouldExposeBalancesAndRate() {
        Member member = member(320, 680, 160);
        MemberLevelRuleDto rule = new MemberLevelRuleDto(
                1L, "NORMAL", "普通会员", BigDecimal.ZERO, new BigDecimal("1000"),
                0, BigDecimal.ONE, BigDecimal.ZERO, 1, "ACTIVE");
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberService.levelRulesActive()).thenReturn(List.of(rule));

        MemberPointsSummaryDto summary = service.summary(100L);

        assertEquals(320, summary.availablePoints());
        assertEquals(680, summary.totalPoints());
        assertEquals(BigDecimal.ONE, summary.pointsRate());
        assertEquals(0, summary.nextLevelPointsGap());
    }

    @Test
    void adminList_shouldMapCouponName() {
        PointsRedeemItem item = item(10, 2, 100);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(2L);
        def.setCouponName("满 20 减 5 券");
        when(redeemItemRepository.findAllOrdered()).thenReturn(List.of(item));
        when(couponDefinitionRepository.selectBatchIds(
                org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(def));

        List<PointsRedeemItemDto> rows = service.adminList();

        assertEquals(1, rows.size());
        assertEquals("满 20 减 5 券", rows.get(0).couponName());
        assertEquals(8, rows.get(0).availableStock());
    }

    /** 批次1假状态：券模板停用后用户端不再展示可兑；未知状态词不静默下线报成功。 */
    @Test
    void redeemItems_hidesItemWhoseCouponDefInactive_andAdminSetStatusRejectsUnknown() {
        PointsRedeemItem item = item(10, 0, 100);
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(2L);
        def.setStatus("INACTIVE");
        when(redeemItemRepository.findActiveOrdered()).thenReturn(List.of(item));
        when(couponDefinitionRepository.selectBatchIds(
                org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(def));

        assertEquals(0, service.redeemItems().size());
        assertThrows(ResponseStatusException.class,
                () -> service.adminSetStatus(42L, 1L, "ENABLED"));
        assertThrows(ResponseStatusException.class,
                () -> service.adminSetStatus(42L, 1L, null));
    }

    @Test
    void adminUpsert_and_status_shouldAuditOperator() {
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(2L);
        def.setCouponName("满 20 减 5 券");
        def.setStatus("ACTIVE");
        when(couponDefinitionRepository.findById(2L)).thenReturn(Optional.of(def));
        when(redeemItemRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            PointsRedeemItem saved = inv.getArgument(0);
            saved.setItemId(7L);
            return saved;
        });
        PointsRedeemItem persisted = item(10, 0, 100);
        persisted.setItemId(7L);
        when(redeemItemRepository.findByIdForUpdate(7L)).thenReturn(Optional.of(persisted));
        PointsRedeemItemDto dto = new PointsRedeemItemDto(null, "满 20 减 5 券", null, "🎁",
                100, 2L, null, 10, 0, 10, 1, "ACTIVE", null);

        service.adminUpsert(42L, dto);
        service.adminSetStatus(42L, 7L, "INACTIVE");

        verify(auditService).appendLog(eq(42L), eq("POINTS_REDEEM_UPSERT"),
                eq("POINTS_REDEEM_ITEM"), eq("7"),
                org.mockito.ArgumentMatchers.contains("pointsCost=100"));
        verify(auditService).appendLog(eq(42L), eq("POINTS_REDEEM_STATUS"),
                eq("POINTS_REDEEM_ITEM"), eq("7"),
                org.mockito.ArgumentMatchers.contains("status=INACTIVE"));
    }

    // ── MA-096 写侧闸钉测（防重构回退：兑换率参数是「积分→可兑资产」的汇率）──

    private static PointsRedeemItemDto redeemDto(String title, int pointsCost, Long couponDefId,
                                                 int stockTotal, int sortOrder, String status) {
        return new PointsRedeemItemDto(null, title, null, "🎁", pointsCost, couponDefId, null,
                stockTotal, 0, stockTotal, sortOrder, status, null);
    }

    private void stubCouponDef(long couponDefId, String status) {
        CouponDefinition def = new CouponDefinition();
        def.setCouponDefId(couponDefId);
        def.setStatus(status);
        when(couponDefinitionRepository.findById(couponDefId)).thenReturn(Optional.of(def));
    }

    private void assertRedeemRejected(String fragment, PointsRedeemItemDto dto) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminUpsert(42L, dto));
        assertEquals(400, ex.getStatusCode().value(), fragment + " ⇒ " + ex.getReason());
        org.junit.jupiter.api.Assertions.assertTrue(ex.getReason() != null && ex.getReason().contains(fragment),
                "文案漂移成泛化 400：" + ex.getReason());
        verify(redeemItemRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void adminUpsert_paramGates_reject400BeforeAnyDbRead() {
        assertRedeemRejected("title 必填", redeemDto("  ", 100, 2L, 10, 1, "ACTIVE"));
        // 负 pointsCost 是铸分参数：判定 available < cost 恒假，扣积分变成倒增；0 分是免费发券
        assertRedeemRejected("pointsCost 必须大于 0", redeemDto("券", -1, 2L, 10, 1, "ACTIVE"));
        assertRedeemRejected("pointsCost 必须大于 0", redeemDto("券", 0, 2L, 10, 1, "ACTIVE"));
        assertRedeemRejected("stockTotal 不得为负", redeemDto("券", 100, 2L, -1, 1, "ACTIVE"));
        assertRedeemRejected("sortOrder 不得为负", redeemDto("券", 100, 2L, 10, -1, "ACTIVE"));
        assertRedeemRejected("couponDefId 必填", redeemDto("券", 100, null, 10, 1, "ACTIVE"));
        // couponDefId 为 null 时必须先判空再打库（否则撞成无字段名的泛化 409）
        verify(couponDefinitionRepository, never()).findById(anyLong());
    }

    @Test
    void adminUpsert_stockTotalBelowRedeemed_rejected400() {
        stubCouponDef(2L, "ACTIVE");
        when(redeemItemRepository.findByIdForUpdate(1L))
                .thenReturn(Optional.of(item(10, 5, 100)));
        PointsRedeemItemDto dto = new PointsRedeemItemDto(1L, "券", null, "🎁",
                100, 2L, null, 3, 5, 0, 1, "ACTIVE", null);
        assertRedeemRejected("stockTotal 不能小于已兑换数 5", dto);
    }

    @Test
    void adminUpsert_missingCouponDef_rejected400() {
        when(couponDefinitionRepository.findById(2L)).thenReturn(Optional.empty());
        assertRedeemRejected("券模板不存在：2", redeemDto("券", 100, 2L, 10, 1, "ACTIVE"));
    }

    /** 2026-11-20 追踪号 046be09544ac：积分页两个 GET 在无会员行时会建档并 FOR UPDATE，
     *  只读事务下 PG 直接拒绝。钉住事务属性，防止有人「优化」成 readOnly 再炸一次。 */
    @Test
    void lazyMemberCreatingReadsMustNotUseReadOnlyTransaction() throws Exception {
        Method summary = PointsRedeemService.class.getMethod("summary", Long.class);
        Method pointsLog = PointsRedeemService.class.getMethod("pointsLog", Long.class, int.class);
        for (Method m : List.of(summary, pointsLog)) {
            Transactional tx = m.getAnnotation(Transactional.class);
            assertNotNull(tx, m.getName() + " 必须显式声明事务");
            assertFalse(tx.readOnly(), m.getName() + " 缺会员时会 createMember/FOR UPDATE，禁用只读事务");
        }
    }

    @Test
    void adminUpsert_inactiveCouponDef_rejected400() {
        stubCouponDef(2L, "DRAFT");
        assertRedeemRejected("不能挂成在架兑换项", redeemDto("券", 100, 2L, 10, 1, "ACTIVE"));
    }

    /** 目标 INACTIVE 时券模板停用也可保存（改标题/保持停用），不必被迫换在架券。 */
    @Test
    void adminUpsert_inactiveItemWithInactiveCouponDef_allowed() {
        stubCouponDef(2L, "INACTIVE");
        when(redeemItemRepository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        PointsRedeemItemDto saved = service.adminUpsert(42L,
                redeemDto("券", 100, 2L, 10, 1, "INACTIVE"));

        assertEquals("INACTIVE", saved.status());
    }

    /** 当前档已停用：摘要倍率走实际权益倍率、下一档按停用档权重定位，不假报 1 倍/最低档。 */
    @Test
    void summary_inactiveCurrentLevel_usesBenefitRateAndSortOrder() {
        Member member = member(320, 680, 160);
        member.setMemberLevel("GOLD");
        MemberLevelRuleDto platinum = new MemberLevelRuleDto(
                4L, "PLATINUM", "白金会员", new BigDecimal("10000"), null,
                1000, new BigDecimal("2.00"), BigDecimal.ZERO, 4, "ACTIVE");
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberService.levelRulesActive()).thenReturn(List.of(platinum));
        when(memberService.sortOrderOf("GOLD")).thenReturn(3);
        when(memberService.benefitPointsRate(member)).thenReturn(new BigDecimal("1.50"));

        MemberPointsSummaryDto summary = service.summary(100L);

        assertEquals(new BigDecimal("1.50"), summary.pointsRate());
        assertEquals(320, summary.nextLevelPointsGap());
        assertEquals("黄金会员", summary.levelName());
    }

    /** 切 ACTIVE 与 adminUpsert 同闸：券模板停用/不存在不得上架；切 INACTIVE 不受模板状态影响。 */
    @Test
    void adminSetStatus_activeRequiresActiveCouponDef_inactiveAlwaysAllowed() {
        PointsRedeemItem persisted = item(10, 0, 100);
        persisted.setStatus("INACTIVE");
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(persisted));
        stubCouponDef(2L, "INACTIVE");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminSetStatus(42L, 1L, "ACTIVE"));
        assertEquals(400, ex.getStatusCode().value());
        assertEquals("INACTIVE", persisted.getStatus(), "被拒后不得改状态");

        // 下架方向不查模板：模板已停用时更要能把兑换项下架
        service.adminSetStatus(42L, 1L, "INACTIVE");
        assertEquals("INACTIVE", persisted.getStatus());
    }

    @Test
    void adminSetStatus_activeWithMissingCouponDefOrZeroCost_rejected() {
        PointsRedeemItem persisted = item(10, 0, 100);
        persisted.setStatus("INACTIVE");
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(persisted));
        when(couponDefinitionRepository.findById(2L)).thenReturn(Optional.empty());
        assertThrows(ResponseStatusException.class,
                () -> service.adminSetStatus(42L, 1L, "ACTIVE"));

        persisted.setPointsCost(0);
        stubCouponDef(2L, "ACTIVE");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminSetStatus(42L, 1L, "ACTIVE"));
        assertEquals(true, ex.getReason() != null && ex.getReason().contains("pointsCost 必须大于 0"));
        assertEquals("INACTIVE", persisted.getStatus());
    }

    /** 存量 0 分在架行兑换 fail-closed，不得免费发券。 */
    @Test
    void redeem_zeroPointsCostLegacyItem_rejectedBeforeStockAndCoupon() {
        Member member = member(500, 500, 0);
        PointsRedeemItem zeroCost = item(10, 0, 0);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(zeroCost));

        assertThrows(ResponseStatusException.class, () -> service.redeem(100L, 1L));
        assertEquals(500, member.getAvailablePoints());
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
    }

    @Test
    void adminUpsert_normalizesStatus_trimUpperCaseAndDefaultActive() {
        stubCouponDef(2L, "ACTIVE");
        when(redeemItemRepository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> inv.getArgument(0));

        service.adminUpsert(42L, redeemDto("券", 100, 2L, 10, 1, " inactive "));
        service.adminUpsert(42L, redeemDto("券", 100, 2L, 10, 1, null));

        ArgumentCaptor<PointsRedeemItem> captor = ArgumentCaptor.forClass(PointsRedeemItem.class);
        verify(redeemItemRepository, org.mockito.Mockito.times(2)).save(captor.capture());
        assertEquals("INACTIVE", captor.getAllValues().get(0).getStatus(), "status 须 trim+大写归一");
        assertEquals("ACTIVE", captor.getAllValues().get(1).getStatus(), "未传 status 默认在架");
    }

    // ── 2026-12-10 审查 P2：积分兑换幂等凭据 ─────────────────────────────

    /** 同一意图重放（响应丢失后用户再点一次）⇒ 返回首次那张券，**零副作用**。 */
    @Test
    void redeem_withIdempotencyKey_replaysExistingCouponWithoutSideEffects() {
        CouponDto existing = new CouponDto(77L, "满 20 减 5 券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE-EXIST");
        stubRedeemLocks(100L, 1L);
        when(couponService.findIssuedBySourceRef(100L, "REDEEM:1:abcdefgh12345678"))
                .thenReturn(Optional.of(existing));

        CouponDto result = service.redeem(100L, 1L, "abcdefgh12345678");

        assertEquals(77L, result.couponId());
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
        verify(memberRepository, never()).save(org.mockito.ArgumentMatchers.any());
        verify(pointsLogRepository, never()).save(org.mockito.ArgumentMatchers.any());
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
        verify(couponService, never()).issueToUser(
                org.mockito.ArgumentMatchers.any(), anyLong(), anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    /** 首次兑换：预检未命中 ⇒ 走原流程，发券带 sourceRef（并发由唯一索引兜住）。 */
    @Test
    void redeem_withIdempotencyKey_issuesWithSourceRefOnFirstAttempt() {
        Member member = member(500, 500, 0);
        PointsRedeemItem item = item(10, 0, 100);
        CouponDto coupon = new CouponDto(9L, "满 20 减 5 券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE1");
        stubRedeemLocks(100L, 1L);
        when(couponService.findIssuedBySourceRef(100L, "REDEEM:1:abcdefgh12345678"))
                .thenReturn(Optional.empty());
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(redeemItemRepository.tryClaimStock(1L)).thenReturn(1);
        when(couponService.issueToUser(null, 100L, 2L, "REDEEM:1:abcdefgh12345678"))
                .thenReturn(coupon);

        CouponDto result = service.redeem(100L, 1L, "abcdefgh12345678");

        assertEquals(9L, result.couponId());
        assertEquals(400, member.getAvailablePoints());
        verify(couponService).issueToUser(null, 100L, 2L, "REDEEM:1:abcdefgh12345678");
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
    }

    /** 幂等键长度不合法 ⇒ 400，且**在取锁/查券之前**就拒（不占任何资源）。 */
    @Test
    void redeem_rejectsIdempotencyKeyWithInvalidLength() {
        assertThrows(ResponseStatusException.class, () -> service.redeem(100L, 1L, "short"));
        assertThrows(ResponseStatusException.class, () -> service.redeem(100L, 1L, "x".repeat(33)));

        verify(distributedLockService, never()).tryLock(
                org.mockito.ArgumentMatchers.anyString(), anyLong(), anyLong());
        verify(couponService, never()).findIssuedBySourceRef(
                anyLong(), org.mockito.ArgumentMatchers.anyString());
    }

    /** 不带幂等键（老客户端）⇒ 行为与接入前一致：不查重、发券不带 sourceRef。 */
    @Test
    void redeem_withoutIdempotencyKey_keepsLegacyPath() {
        Member member = member(500, 500, 0);
        PointsRedeemItem item = item(10, 0, 100);
        CouponDto coupon = new CouponDto(9L, "满 20 减 5 券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE1");
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(redeemItemRepository.tryClaimStock(1L)).thenReturn(1);
        when(couponService.issueToUser(100L, 2L)).thenReturn(coupon);

        CouponDto result = service.redeem(100L, 1L, null);

        assertEquals(9L, result.couponId());
        verify(couponService).issueToUser(100L, 2L);
        verify(couponService, never()).findIssuedBySourceRef(
                anyLong(), org.mockito.ArgumentMatchers.anyString());
    }

    // ── V607 积分限兑（默认 3）+ 过期退分幂等 ────────────────────────────────

    @Test
    void redeem_perUserLimitReached_rejectsBeforeStockAndPoints() {
        Member member = member(500, 500, 300);
        PointsRedeemItem item = item(10, 3, 100);
        item.setPerUserLimit(3);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(pointsLogRepository.countRedeemsByMemberAndItem(10L, 1L)).thenReturn(3L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.redeem(100L, 1L));

        assertEquals(true, ex.getMessage().contains("每人限兑 3 次"));
        assertEquals(500, member.getAvailablePoints());
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
        verify(couponService, never()).issueToUser(anyLong(), anyLong());
    }

    /** 回归：存量 perUserLimit=null 按默认 3 限兑，不得当 0=不限。 */
    @Test
    void redeem_nullPerUserLimit_defaultsToThree() {
        Member member = member(500, 500, 300);
        PointsRedeemItem item = item(10, 3, 100);
        item.setPerUserLimit(null);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(pointsLogRepository.countRedeemsByMemberAndItem(10L, 1L)).thenReturn(3L);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.redeem(100L, 1L));

        assertEquals(true, ex.getMessage().contains("每人限兑 3 次"));
        verify(redeemItemRepository, never()).tryClaimStock(anyLong());
    }

    @Test
    void redeem_underPerUserLimit_succeedsAndRecordsPointsCostForRefund() {
        Member member = member(500, 500, 200);
        PointsRedeemItem item = item(10, 2, 100);
        item.setPerUserLimit(3);
        CouponDto coupon = new CouponDto(9L, "满 20 减 5 券", "AMOUNT_OFF", 500, 0,
                "UNUSED", null, null, null, "CODE1");
        com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository =
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.UserCouponMapper.class);
        service.setUserCouponRepository(userCouponRepository);
        stubRedeemLocks(100L, 1L);
        when(memberService.getMemberByUserId(100L)).thenReturn(Optional.of(member));
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(redeemItemRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(item));
        when(pointsLogRepository.countRedeemsByMemberAndItem(10L, 1L)).thenReturn(2L);
        when(redeemItemRepository.tryClaimStock(1L)).thenReturn(1);
        when(couponService.issueToUser(100L, 2L)).thenReturn(coupon);

        service.redeem(100L, 1L);

        assertEquals(400, member.getAvailablePoints());
        verify(userCouponRepository).writePointsCostIfAbsent(9L, 100);
    }

    @Test
    void adminUpsert_newItemDefaultsPerUserLimitToThree_explicitZeroMeansUnlimited() {
        stubCouponDef(2L, "ACTIVE");
        when(redeemItemRepository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        PointsRedeemItemDto unspecified = new PointsRedeemItemDto(null, "券", null, "🎁",
                100, 2L, null, 10, 0, 10, 1, "ACTIVE", null, null, null, null, null, null);
        PointsRedeemItemDto unlimited = new PointsRedeemItemDto(null, "券", null, "🎁",
                100, 2L, null, 10, 0, 10, 1, "ACTIVE", null, null, null, null, null, 0);

        assertEquals(3, service.adminUpsert(42L, unspecified).perUserLimit());
        assertEquals(0, service.adminUpsert(42L, unlimited).perUserLimit());
    }

    @Test
    void adminUpsert_negativePerUserLimit_rejected() {
        PointsRedeemItemDto dto = new PointsRedeemItemDto(null, "券", null, "🎁",
                100, 2L, null, 10, 0, 10, 1, "ACTIVE", null, null, null, null, null, -1);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.adminUpsert(42L, dto));
        assertEquals(true, ex.getMessage().contains("perUserLimit 不得为负"));
    }

    @Test
    void expiredCouponPointsRefund_isIdempotentViaCasClaim() {
        com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository =
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.UserCouponMapper.class);
        com.aicabinet.trade.domain.UserCoupon uc = new com.aicabinet.trade.domain.UserCoupon();
        uc.setCouponId(9L);
        uc.setUserId(100L);
        uc.setStatus("EXPIRED");
        uc.setPointsCost(100);
        Member member = member(400, 500, 100);
        when(userCouponRepository.findById(9L)).thenReturn(Optional.of(uc));
        when(userCouponRepository.claimPointsRefund(eq(9L),
                org.mockito.ArgumentMatchers.any())).thenReturn(1, 0);
        when(memberRepository.findByUserIdForUpdate(100L)).thenReturn(Optional.of(member));
        when(pointsLogRepository.existsByMemberAndSource(10L, "REDEEM_REFUND", "COUPON:9"))
                .thenReturn(false);
        PointsCouponRefundService refundService = new PointsCouponRefundService(
                userCouponRepository, memberRepository, pointsLogRepository, null);

        assertEquals(true, refundService.refundForExpiredCoupon(9L));
        assertEquals(false, refundService.refundForExpiredCoupon(9L), "CAS 未命中不得重复退分");

        assertEquals(500, member.getAvailablePoints());
        assertEquals(0, member.getUsedPoints());
        verify(memberRepository, org.mockito.Mockito.times(1)).save(member);
        ArgumentCaptor<MemberPointsLog> logCaptor = ArgumentCaptor.forClass(MemberPointsLog.class);
        verify(pointsLogRepository, org.mockito.Mockito.times(1)).save(logCaptor.capture());
        assertEquals(100, logCaptor.getValue().getPoints());
        assertEquals("REDEEM_REFUND", logCaptor.getValue().getSourceType());
        assertEquals("COUPON:9", logCaptor.getValue().getSourceId());
    }

    @Test
    void usedCouponPointsRefund_neverClaimsOrRefunds() {
        com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository =
                org.mockito.Mockito.mock(com.aicabinet.trade.mapper.UserCouponMapper.class);
        com.aicabinet.trade.domain.UserCoupon uc = new com.aicabinet.trade.domain.UserCoupon();
        uc.setCouponId(9L);
        uc.setUserId(100L);
        uc.setStatus("USED");
        uc.setPointsCost(100);
        when(userCouponRepository.findById(9L)).thenReturn(Optional.of(uc));
        PointsCouponRefundService refundService = new PointsCouponRefundService(
                userCouponRepository, memberRepository, pointsLogRepository, null);

        assertEquals(false, refundService.refundForExpiredCoupon(9L));
        verify(userCouponRepository, never()).claimPointsRefund(anyLong(),
                org.mockito.ArgumentMatchers.any());
        verify(memberRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }
}
