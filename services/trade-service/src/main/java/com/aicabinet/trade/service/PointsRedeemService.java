package com.aicabinet.trade.service;
import com.aicabinet.common.constants.CabinetConstants;

import com.aicabinet.common.dto.CouponDto;
import com.aicabinet.common.dto.MemberLevelRuleDto;
import com.aicabinet.common.dto.MemberPointsLogDto;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class PointsRedeemService {

    private final MemberService memberService;
    private final MemberMapper memberRepository;
    private final MemberPointsLogMapper pointsLogRepository;
    private final PointsRedeemItemMapper redeemItemRepository;
    private final CouponService couponService;
    private final CouponDefinitionMapper couponDefinitionRepository;
    private final DistributedLockService distributedLockService;
    private final AdminAuditService auditService;
    /** V607：发券后登记 points_cost 供过期退分；可选 setter 注入，避免改构造器签名。 */
    private com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setUserCouponRepository(com.aicabinet.trade.mapper.UserCouponMapper userCouponRepository) {
        this.userCouponRepository = userCouponRepository;
    }

    /** V618（C12）：积分批次账（可选 setter 注入同上）。 */
    private PointsLotService pointsLotService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPointsLotService(PointsLotService pointsLotService) {
        this.pointsLotService = pointsLotService;
    }

    /** V621：兑换扣分批次溯源（可选 setter 注入同上）。 */
    private com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper allocationRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAllocationRepository(
            com.aicabinet.trade.mapper.PointsRedeemLotAllocationMapper allocationRepository) {
        this.allocationRepository = allocationRepository;
    }

    public PointsRedeemService(MemberService memberService,
                               MemberMapper memberRepository,
                               MemberPointsLogMapper pointsLogRepository,
                               PointsRedeemItemMapper redeemItemRepository,
                               CouponService couponService,
                               CouponDefinitionMapper couponDefinitionRepository,
                               DistributedLockService distributedLockService,
                               AdminAuditService auditService) {
        this.memberService = memberService;
        this.memberRepository = memberRepository;
        this.pointsLogRepository = pointsLogRepository;
        this.redeemItemRepository = redeemItemRepository;
        this.couponService = couponService;
        this.couponDefinitionRepository = couponDefinitionRepository;
        this.distributedLockService = distributedLockService;
        this.auditService = auditService;
    }

    // 🔴 2026-11-20 生产实炸（追踪号 046be09544ac）：本方法在无会员行时会
    // orElseGet(createMember)，而 createMember 内 `SELECT … FOR UPDATE` 在只读事务里
    // 直接 PSQLException「cannot execute SELECT FOR UPDATE in a read-only transaction」，
    // 积分页两个接口一起 500。与 ConsumerMemberFacade.profile 同构——那里本来就是可写事务。
    // 保持「按需建档」的既有语义，故这里必须是可写事务，不能标 readOnly。
    @Transactional
    public MemberPointsSummaryDto summary(Long userId) {
        Member member = memberService.getMemberByUserId(userId)
                .orElseGet(() -> memberService.createMember(userId));
        var rules = memberService.levelRulesActive();
        var current = rules.stream()
                .filter(r -> r.levelCode().equals(member.getMemberLevel()))
                .findFirst().orElse(null);
        var next = rules.stream()
                .filter(r -> r.sortOrder() > (current != null ? current.sortOrder() : 0))
                .min(Comparator.comparingInt(MemberLevelRuleDto::sortOrder))
                .orElse(null);
        int gap = 0;
        if (next != null && next.minPoints() > 0) {
            gap = Math.max(0, next.minPoints() - nz(member.getTotalPoints()));
        }
        // V607：展示倍率按实际权益等级（冻结期低于展示等级），与 earnPoints 实际发放一致
        String benefitLevel = memberService.effectiveBenefitLevel(member);
        var benefitRule = rules.stream()
                .filter(r -> r.levelCode().equals(benefitLevel))
                .findFirst().orElse(current);
        return new MemberPointsSummaryDto(
                nz(member.getAvailablePoints()),
                nz(member.getTotalPoints()),
                nz(member.getUsedPoints()),
                nz(member.getExpiredPoints()),
                member.getMemberLevel(),
                current != null ? current.levelName() : member.getMemberLevel(),
                benefitRule != null && benefitRule.pointsRate() != null ? benefitRule.pointsRate() : BigDecimal.ONE,
                gap
        );
    }

    // 同 summary：缺会员行时会建档并持锁，不能用只读事务（同上追踪号）。
    @Transactional
    public List<MemberPointsLogDto> pointsLog(Long userId, int limit) {
        Member member = memberService.getMemberByUserId(userId)
                .orElseGet(() -> memberService.createMember(userId));
        return pointsLogRepository.findByMemberIdOrderByCreatedDesc(member.getMemberId(), limit)
                .stream().map(l -> new MemberPointsLogDto(
                        l.getId(),
                        l.getPoints(),
                        l.getPointsType(),
                        l.getSourceType(),
                        l.getDescription(),
                        l.getCreatedAt(),
                        l.getExpireAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<PointsRedeemItemDto> redeemItems() {
        return redeemItemRepository.findActiveOrdered().stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public List<PointsRedeemItemDto> adminList() {
        return redeemItemRepository.findAllOrdered().stream().map(this::toDto).toList();
    }

    /** 老签名（不带幂等键）：行为与接入前逐字节一致。 */
    @Transactional
    public CouponDto redeem(Long userId, Long itemId) {
        return redeem(userId, itemId, null);
    }

    /**
     * 积分兑换（2026-12-10 审查 P2：补幂等凭据）。
     *
     * <p>{@code idempotencyKey} 为空 ⇒ 非幂等路径（老客户端），行为与接入前一致。
     * 非空时拼成发券来源幂等引用 {@code REDEEM:<itemId>:<key>}，复用 WA-052 的
     * {@code user_coupon.source_ref} 口径（局部唯一索引 + ON CONFLICT DO NOTHING）：
     * <ul>
     *   <li>兑换前先查同 (userId, sourceRef) 的已发券 —— 命中直接返回那张券，
     *       **不再扣积分、不再占库存、不再发券**（响应丢失后用户再点一次走这条）；</li>
     *   <li>没命中才走原流程，发券时带 sourceRef，由唯一索引兜住并发竞态。</li>
     * </ul>
     * 幂等键与发券、扣积分在同一事务里（发券事务加入本事务），要么一起提交要么一起回滚，
     * 所以「券已发出」与「积分已扣」永远同时成立，不会出现只记幂等不扣分的情况。
     */
    @Transactional
    public CouponDto redeem(Long userId, Long itemId, String idempotencyKey) {
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        // 幂等引用（user_coupon.source_ref，VARCHAR(64)）：空 key = 非幂等路径
        String sourceRef = null;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String key = idempotencyKey.trim();
            if (key.length() < 8 || key.length() > 32) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "idempotencyKey 长度需在 8–32 之间");
            }
            sourceRef = "REDEEM:" + itemId + ":" + key;
            if (sourceRef.length() > 64) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "idempotencyKey 过长");
            }
        }
        if (!distributedLockService.tryLock(MemberService.memberUserLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会员处理中，请稍后重试");
        }
        String lockKey = "redeem:item:" + itemId + ":user:" + userId;
        if (!distributedLockService.tryLock(lockKey, 30, 3)) {
            distributedLockService.unlock(MemberService.memberUserLockKey(userId));
            throw new ResponseStatusException(HttpStatus.CONFLICT, "兑换繁忙，请稍后重试");
        }
        try {
            // 🔴 幂等预检必须在**任何副作用之前**（建档 / 行锁 / 占库存 / 扣积分 / 发券）：
            // 同一意图已兑过 ⇒ 直接返回那张券。
            if (sourceRef != null) {
                Optional<CouponDto> existing = couponService.findIssuedBySourceRef(userId, sourceRef);
                if (existing.isPresent()) {
                    return existing.get();
                }
            }
            if (memberService.getMemberByUserId(userId).isEmpty()) {
                memberService.createMember(userId);
            }
            Member member = memberRepository.findByUserIdForUpdate(userId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "会员不存在"));
            PointsRedeemItem item = redeemItemRepository.findById(itemId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换商品不存在"));
            if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(item.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该兑换已下架");
            }
            int cost = item.getPointsCost() == null ? 0 : item.getPointsCost();
            if (nz(member.getAvailablePoints()) < cost) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "积分不足");
            }
            // V607 per-user 限兑：历史累计（含已过期退分，防循环刷券）；NULL/0=不限。
            // 在占库存/扣分之前判，幂等重放已提前返回；同用户并发由 memberUserLock 串行。
            int perUserLimit = item.getPerUserLimit() == null ? 0 : item.getPerUserLimit();
            if (perUserLimit > 0 && pointsLogRepository
                    .countRedeemsByMemberAndItem(member.getMemberId(), itemId) >= perUserLimit) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "该兑换每人限兑 " + perUserLimit + " 次，您已达上限");
            }
            if (redeemItemRepository.tryClaimStock(itemId) <= 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该兑换已兑完");
            }

            CouponDto coupon = sourceRef == null
                    ? couponService.issueToUser(userId, item.getCouponDefId())
                    : couponService.issueToUser(null, userId, item.getCouponDefId(), sourceRef);

            member.setAvailablePoints(nz(member.getAvailablePoints()) - cost);
            if (userCouponRepository != null && coupon.couponId() != null && cost > 0) {
                userCouponRepository.writePointsCostIfAbsent(coupon.couponId(), cost);
            }
            member.setUsedPoints(nz(member.getUsedPoints()) + cost);
            member.setUpdatedAt(Instant.now());
            memberRepository.save(member);
            // V618（C12）：兑换消费按到期 FIFO 扣批次剩余，最早到期的积分先花掉
            // V621：同时落批次溯源行——退分按原到期日恢复、原单退款溯源冻结未用券
            if (pointsLotService != null && cost > 0) {
                java.util.List<PointsLotService.LotAllocation> allocations =
                        pointsLotService.consumeFifoAllocations(member.getMemberId(), cost);
                if (allocationRepository != null && coupon.couponId() != null) {
                    for (PointsLotService.LotAllocation a : allocations) {
                        com.aicabinet.trade.domain.PointsRedeemLotAllocation row =
                                new com.aicabinet.trade.domain.PointsRedeemLotAllocation();
                        row.setCouponId(coupon.couponId());
                        row.setMemberId(member.getMemberId());
                        row.setLotId(a.lotId());
                        row.setPoints(a.points());
                        row.setLotExpireAt(a.expireAt());
                        row.setLotSourceRef(a.sourceRef());
                        allocationRepository.save(row);
                    }
                }
            }

            MemberPointsLog log = new MemberPointsLog();
            log.setMemberId(member.getMemberId());
            log.setPoints(-cost);
            log.setPointsType("USE");
            log.setSourceType("REDEEM");
            log.setSourceId(coupon.couponId() == null ? "REDEEM-" + itemId : "REDEEM-" + itemId + ":" + coupon.couponId());
            log.setDescription("兑换" + item.getTitle());
            log.setExpireAt(Instant.now().plus(365, ChronoUnit.DAYS));
            pointsLogRepository.save(log);
            return coupon;
        } finally {
            distributedLockService.unlock(lockKey);
            distributedLockService.unlock(MemberService.memberUserLockKey(userId));
        }
    }

    /**
     * 兑换项增改（运营台）。
     *
     * <p>MA-096：这些字段是**积分 → 可兑资产**的兑换率，原来原样落库零校验：
     * {@code pointsCost} 为负时，兑换判定 {@code available < cost} 恒假，扣积分那段
     * 变成 {@code available - (负数)} ⇒ **每兑一次给会员倒增积分**（可反复刷 = 持续铸分）；
     * {@code stockTotal} 为负让库存口径失真；指向不存在/已停用的券模板则整项一兑就 400/409。
     */
    @Transactional
    public PointsRedeemItemDto adminUpsert(Long operatorId, PointsRedeemItemDto dto) {
        // CONCURRENCY: 运营后台低频配置写入，按 itemId 单行 save + 审计；积分/库存的实际扣减在兑换路径
        // 由用户维度分布式锁串行（本方法不改用户积分/库存余额）。
        requireRedeemParams(dto);
        PointsRedeemItem item = dto.itemId() != null
                ? redeemItemRepository.findById(dto.itemId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换项不存在"))
                : new PointsRedeemItem();
        item.setTitle(dto.title());
        item.setSubtitle(dto.subtitle());
        item.setCoverEmoji(dto.coverEmoji() == null ? "🎁" : dto.coverEmoji());
        item.setPointsCost(dto.pointsCost());
        item.setCouponDefId(dto.couponDefId());
        item.setStockTotal(dto.stockTotal());
        // V607：NULL=不修改（新建默认 3）；0=不限
        item.setPerUserLimit(dto.perUserLimit() != null ? dto.perUserLimit()
                : (item.getPerUserLimit() != null ? item.getPerUserLimit() : 3));
        item.setSortOrder(dto.sortOrder());
        item.setStatus(requireRedeemStatus(dto.status()));
        item.setUpdatedAt(Instant.now());
        PointsRedeemItem saved = redeemItemRepository.save(item);
        auditService.appendLog(operatorId, "POINTS_REDEEM_UPSERT", "POINTS_REDEEM_ITEM",
                String.valueOf(saved.getItemId()),
                "title=" + saved.getTitle() + ",pointsCost=" + saved.getPointsCost()
                        + ",couponDefId=" + saved.getCouponDefId()
                        + ",stockTotal=" + saved.getStockTotal() + ",status=" + saved.getStatus());
        return toDto(saved);
    }

    /**
     * MA-096：兑换率与库存的写侧闸（积分为负 = 兑换即铸分）。
     * 判定用 {@code available < cost}，负 cost 让这个门恒假，随后
     * {@code available - cost} 反而给会员**倒增**积分，可反复刷。
     */
    private void requireRedeemParams(PointsRedeemItemDto dto) {
        if (dto.title() == null || dto.title().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "title 必填");
        }
        if (dto.pointsCost() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "pointsCost 不得为负（负数会让兑换时倒增积分 = 持续铸分）");
        }
        if (dto.perUserLimit() != null && dto.perUserLimit() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "perUserLimit 不得为负（0 表示不限）");
        }
        if (dto.stockTotal() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "stockTotal 不得为负");
        }
        if (dto.sortOrder() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sortOrder 不得为负");
        }
        if (dto.couponDefId() == null) {
            // 列本就 NOT NULL（V163），缺它只会撞成没有字段名的泛化 409
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "couponDefId 必填（兑换发放的券模板）");
        }
        CouponDefinition def = couponDefinitionRepository.findById(dto.couponDefId()).orElse(null);
        if (def == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "券模板不存在：" + dto.couponDefId());
        }
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(def.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "券模板当前状态是 " + def.getStatus() + "，不能挂成在架兑换项（用户一点兑换就失败）");
        }
    }

    /** 状态词表与券模板同源（ACTIVE/INACTIVE）；写错的值会让兑换项静默下线。 */
    private static String requireRedeemStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return CabinetConstants.PROMOTION_STATUS_ACTIVE;
        }
        String status = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(status) && !"INACTIVE".equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 只能是 ACTIVE/INACTIVE");
        }
        return status;
    }

    @Transactional
    public PointsRedeemItemDto adminSetStatus(Long operatorId, Long itemId, String status) {
        PointsRedeemItem item = redeemItemRepository.findById(itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换项不存在"));
        item.setStatus(CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(status) ? CabinetConstants.PROMOTION_STATUS_ACTIVE : "INACTIVE");
        item.setUpdatedAt(Instant.now());
        PointsRedeemItem saved = redeemItemRepository.save(item);
        auditService.appendLog(operatorId, "POINTS_REDEEM_STATUS", "POINTS_REDEEM_ITEM",
                String.valueOf(saved.getItemId()), "status=" + saved.getStatus());
        return toDto(saved);
    }

    private PointsRedeemItemDto toDto(PointsRedeemItem item) {
        String couponName = null;
        Integer denomination = null;
        Integer minSpend = null;
        Integer validityDays = null;
        String deviceScope = null;
        Optional<CouponDefinition> def = item.getCouponDefId() == null
                ? Optional.empty()
                : couponDefinitionRepository.findById(item.getCouponDefId());
        if (def.isPresent()) {
            CouponDefinition d = def.get();
            couponName = d.getCouponName();
            denomination = d.getDenominationCents();
            minSpend = d.getMinSpendCents();
            validityDays = d.getValidityDays();
            deviceScope = d.getDeviceScope();
        }
        return new PointsRedeemItemDto(
                item.getItemId(),
                item.getTitle(),
                item.getSubtitle(),
                item.getCoverEmoji(),
                nz(item.getPointsCost()),
                item.getCouponDefId(),
                couponName,
                nz(item.getStockTotal()),
                nz(item.getRedeemedCount()),
                Math.max(0, nz(item.getStockTotal()) - nz(item.getRedeemedCount())),
                nz(item.getSortOrder()),
                item.getStatus(),
                item.getCreatedAt(),
                denomination,
                minSpend,
                validityDays,
                deviceScope,
                item.getPerUserLimit()
        );
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
