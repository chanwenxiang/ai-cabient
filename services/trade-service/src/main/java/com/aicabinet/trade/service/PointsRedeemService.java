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

    /** 自代理：兑换锁在事务外取放，事务边界在锁内（第10轮批次1防并发双扣）。 */
    private PointsRedeemService self;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSelf(@org.springframework.context.annotation.Lazy PointsRedeemService self) {
        this.self = self;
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
        // 当前档已停用时不在 ACTIVE 列表里：权重按规则行 sortorder 取（sortOrderOf），
        // 不能回落 0 把最低档当「下一档」算出假的距下一档积分差
        int currentOrder = current != null ? current.sortOrder()
                : memberService.sortOrderOf(member.getMemberLevel());
        var next = rules.stream()
                .filter(r -> r.sortOrder() > currentOrder)
                .min(Comparator.comparingInt(MemberLevelRuleDto::sortOrder))
                .orElse(null);
        if (current == null && currentOrder == 0) {
            next = null; // 等级编码无对应规则行：下一档未知，不臆造进度
        }
        int gap = 0;
        if (next != null && next.minPoints() > 0) {
            gap = Math.max(0, next.minPoints() - nz(member.getTotalPoints()));
        }
        // V607：展示倍率按实际权益等级（冻结期低于展示等级），与 earnPoints 实际发放一致。
        // 权益档已停用时不在 ACTIVE 列表里，须走 benefitPointsRate 按规则行取，
        // 否则展示假报 1 倍而实际按停用档倍率发分。
        BigDecimal benefitRate = memberService.benefitPointsRate(member);
        return new MemberPointsSummaryDto(
                nz(member.getAvailablePoints()),
                nz(member.getTotalPoints()),
                nz(member.getUsedPoints()),
                nz(member.getExpiredPoints()),
                member.getMemberLevel(),
                current != null ? current.levelName()
                        : MemberService.displayLevelName(member.getMemberLevel(), null),
                benefitRate != null ? benefitRate : BigDecimal.ONE,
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
        // 批次1假状态修复：兑换项 ACTIVE 但券模板已停用/被删时，用户端仍展示可兑、
        // 点兑换才失败。用户端只展示券模板仍 ACTIVE 的项（运营 adminList 仍全量可见）。
        // 一次 selectBatchIds 批量取定义，避免逐项 findById 的 N+1。
        List<PointsRedeemItem> items = redeemItemRepository.findActiveOrdered();
        java.util.Set<Long> defIds = items.stream()
                .map(PointsRedeemItem::getCouponDefId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (defIds.isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, CouponDefinition> defs = couponDefinitionRepository.selectBatchIds(defIds)
                .stream()
                .collect(java.util.stream.Collectors.toMap(CouponDefinition::getCouponDefId, d -> d,
                        (a, b) -> a));
        return items.stream()
                .filter(item -> {
                    CouponDefinition def = defs.get(item.getCouponDefId());
                    return def != null
                            && CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(def.getStatus());
                })
                .map(item -> toDto(item, defs.get(item.getCouponDefId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<PointsRedeemItemDto> adminList() {
        // 与 redeemItems 同口径批量取券定义，避免逐项 findById 的 N+1（运营全量列表）
        List<PointsRedeemItem> items = redeemItemRepository.findAllOrdered();
        java.util.Set<Long> defIds = items.stream()
                .map(PointsRedeemItem::getCouponDefId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, CouponDefinition> defs = defIds.isEmpty() ? java.util.Map.of()
                : couponDefinitionRepository.selectBatchIds(defIds).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                CouponDefinition::getCouponDefId, d -> d, (a, b) -> a));
        return items.stream().map(item -> toDto(item, defs.get(item.getCouponDefId()))).toList();
    }

    /** 老签名（不带幂等键）。 */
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
    public CouponDto redeem(Long userId, Long itemId, String idempotencyKey) {
        if (userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        if (itemId == null || itemId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少 itemId");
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
        // 第10轮批次1并发双扣：锁必须在事务外取放。此前锁在 @Transactional 体内
        // finally 释放，解锁早于提交，同键并发第二笔预检读不到未提交的券、行锁后
        // 又不复检 ⇒ 双扣积分+双占库存只发一券。现在事务在锁内完整提交后才解锁，
        // 且事务内行锁后复检 sourceRef（见 redeemInTransaction）。
        if (!distributedLockService.tryLock(MemberService.memberUserLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "会员处理中，请稍后重试");
        }
        String lockKey = "redeem:item:" + itemId + ":user:" + userId;
        if (!distributedLockService.tryLock(lockKey, 30, 3)) {
            distributedLockService.unlockImmediately(MemberService.memberUserLockKey(userId));
            throw new ResponseStatusException(HttpStatus.CONFLICT, "兑换繁忙，请稍后重试");
        }
        try {
            // 走 self 代理确保事务在锁内开启；单测无代理时回落 this（静态归因解析器只认字段接收者）
            if (self != null) {
                return self.redeemInTransaction(userId, itemId, sourceRef);
            }
            return redeemInTransaction(userId, itemId, sourceRef);
        } finally {
            distributedLockService.unlockImmediately(lockKey);
            distributedLockService.unlockImmediately(MemberService.memberUserLockKey(userId));
        }
    }

    /** 兑换事务体（锁内执行）：幂等预检 + 会员行锁后复检 + 占库存/发券/扣分同事务。 */
    @Transactional
    public CouponDto redeemInTransaction(Long userId, Long itemId, String sourceRef) {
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
        // 行锁后复检：并发同键第一笔提交后第二笔才拿到行锁，此时已能读到已发券，
        // 直接返回不再扣分/占库存（防双扣双占的第二道闸）。
        if (sourceRef != null) {
            Optional<CouponDto> existing = couponService.findIssuedBySourceRef(userId, sourceRef);
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        // 行锁读兑换项（锁序：会员行 → 兑换项行；运营改项只锁兑换项行，无环）：
        // 此前普通读 + tryClaimStock 原子扣库存，运营并发改 pointsCost/perUserLimit/
        // couponDefId 时本笔仍按旧快照扣分发券，tryClaimStock 只复检 status/库存。
        PointsRedeemItem item = redeemItemRepository.findByIdForUpdate(itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换商品不存在"));
        if (!CabinetConstants.PROMOTION_STATUS_ACTIVE.equalsIgnoreCase(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该兑换已下架");
        }
        int cost = item.getPointsCost() == null ? 0 : item.getPointsCost();
        // 存量 0/负分行同样 fail-closed：0 分 = 免费发券，负分 = 兑换倒增积分。
        if (cost <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "兑换积分配置异常");
        }
        if (nz(member.getAvailablePoints()) < cost) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "积分不足");
        }
        // null = 默认 3 次（与 adminUpsert 新建默认、admin 列表标注一致）；0 才是不限。
        // 旧判定 null→0 让存量 null 行实际不限，与界面「默认 3」相悖。
        int perUserLimit = item.getPerUserLimit() == null ? 3 : item.getPerUserLimit();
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
        log.setSourceId(coupon.couponId() == null ? "REDEEM-" + itemId
                : "REDEEM-" + itemId + ":" + coupon.couponId());
        log.setDescription("兑换" + item.getTitle());
        log.setExpireAt(Instant.now().plus(365, ChronoUnit.DAYS));
        pointsLogRepository.save(log);
        return coupon;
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
        requireRedeemParams(dto);
        // 并发覆盖修复：此前普通读 + 全字段 save(updateById)，与兑换 tryClaimStock 并发时
        // 会把已递增的 redeemed_count 写回读时旧值（已兑库存复活、可超兑），两名运营
        // 并发编辑也后写覆盖先写。现行锁读（与兑换同锁）+ 定向更新（不写 redeemed_count）。
        PointsRedeemItem item = dto.itemId() != null
                ? redeemItemRepository.findByIdForUpdate(dto.itemId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换项不存在"))
                : new PointsRedeemItem();
        if (dto.itemId() != null && dto.stockTotal() < nz(item.getRedeemedCount())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "stockTotal 不能小于已兑换数 " + nz(item.getRedeemedCount())
                            + "（库存口径会倒挂；如需停兑请下架）");
        }
        item.setTitle(dto.title().trim());
        item.setSubtitle(dto.subtitle() == null || dto.subtitle().isBlank()
                ? null : dto.subtitle().trim());
        item.setCoverEmoji(dto.coverEmoji() == null || dto.coverEmoji().isBlank()
                ? "🎁" : dto.coverEmoji().trim());
        item.setPointsCost(dto.pointsCost());
        item.setCouponDefId(dto.couponDefId());
        item.setStockTotal(dto.stockTotal());
        // V607：NULL=不修改（新建默认 3）；0=不限
        item.setPerUserLimit(dto.perUserLimit() != null ? dto.perUserLimit()
                : (item.getPerUserLimit() != null ? item.getPerUserLimit() : 3));
        item.setSortOrder(dto.sortOrder());
        item.setStatus(requireRedeemStatus(dto.status()));
        item.setUpdatedAt(Instant.now());
        PointsRedeemItem saved;
        if (dto.itemId() == null) {
            saved = redeemItemRepository.save(item);
        } else {
            redeemItemRepository.update(null,
                    com.baomidou.mybatisplus.core.toolkit.Wrappers.<PointsRedeemItem>lambdaUpdate()
                            .eq(PointsRedeemItem::getItemId, item.getItemId())
                            .set(PointsRedeemItem::getTitle, item.getTitle())
                            .set(PointsRedeemItem::getSubtitle, item.getSubtitle())
                            .set(PointsRedeemItem::getCoverEmoji, item.getCoverEmoji())
                            .set(PointsRedeemItem::getPointsCost, item.getPointsCost())
                            .set(PointsRedeemItem::getCouponDefId, item.getCouponDefId())
                            .set(PointsRedeemItem::getStockTotal, item.getStockTotal())
                            .set(PointsRedeemItem::getPerUserLimit, item.getPerUserLimit())
                            .set(PointsRedeemItem::getSortOrder, item.getSortOrder())
                            .set(PointsRedeemItem::getStatus, item.getStatus())
                            .set(PointsRedeemItem::getUpdatedAt, item.getUpdatedAt()));
            saved = item;
        }
        auditService.appendLog(operatorId, "POINTS_REDEEM_UPSERT", "POINTS_REDEEM_ITEM",
                String.valueOf(saved.getItemId()),
                "title=" + saved.getTitle() + ",pointsCost=" + saved.getPointsCost()
                        + ",couponDefId=" + saved.getCouponDefId()
                        + ",stockTotal=" + saved.getStockTotal()
                        + ",perUserLimit=" + saved.getPerUserLimit()
                        + ",status=" + saved.getStatus());
        return toDto(saved);
    }

    /**
     * MA-096：兑换率与库存的写侧闸（积分为负 = 兑换即铸分）。
     * 判定用 {@code available < cost}，负 cost 让这个门恒假，随后
     * {@code available - cost} 反而给会员**倒增**积分，可反复刷。
     */
    private void requireRedeemParams(PointsRedeemItemDto dto) {
        if (dto == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        if (dto.title() == null || dto.title().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "title 必填");
        }
        if (dto.pointsCost() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "pointsCost 必须大于 0（0 分免费发券、负数兑换时倒增积分 = 持续铸分）");
        }
        if (dto.perUserLimit() != null && (dto.perUserLimit() < 0 || dto.perUserLimit() > 9999)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "perUserLimit 不得为负且不得超过 9999（0 表示不限）");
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
        // 目标状态 INACTIVE 时只要求券模板存在：模板停用后兑换项本就下架，运营仍须能
        // 改标题/库存/排序或保持停用，不能被迫先换一张在架券才能保存。切 ACTIVE 时
        // adminSetStatus 与此处 ACTIVE 分支同闸校验模板在架。
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(requireRedeemStatus(dto.status()))) {
            requireActiveCouponDef(dto.couponDefId());
        } else if (couponDefinitionRepository.findById(dto.couponDefId()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "券模板不存在：" + dto.couponDefId());
        }
    }

    /**
     * 券模板在架校验（adminUpsert 与 adminSetStatus 切 ACTIVE 共用）：
     * 模板不存在/已停用时兑换项不得上架，否则用户端展示可兑、一点兑换就失败。
     */
    private void requireActiveCouponDef(Long couponDefId) {
        CouponDefinition def = couponDefId == null ? null
                : couponDefinitionRepository.findById(couponDefId).orElse(null);
        if (def == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "券模板不存在：" + couponDefId);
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
        if (status == null || status.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status 只能是 ACTIVE/INACTIVE");
        }
        // 同 adminUpsert：行锁 + 只更新 status/updated_at，全字段 save 会覆盖并发已兑计数。
        PointsRedeemItem item = redeemItemRepository.findByIdForUpdate(itemId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "兑换项不存在"));
        // 批次1假状态修复：未知状态词此前静默落 INACTIVE 并报成功，运营以为已上架。
        String targetStatus = requireRedeemStatus(status);
        if (CabinetConstants.PROMOTION_STATUS_ACTIVE.equals(targetStatus)) {
            // 切上架与 adminUpsert 同闸：券模板须仍 ACTIVE，且存量 0/负分行不得上架免费兑。
            requireActiveCouponDef(item.getCouponDefId());
            if (nz(item.getPointsCost()) <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "pointsCost 必须大于 0，请先修正兑换积分再上架");
            }
        }
        item.setStatus(targetStatus);
        item.setUpdatedAt(Instant.now());
        redeemItemRepository.update(null,
                com.baomidou.mybatisplus.core.toolkit.Wrappers.<PointsRedeemItem>lambdaUpdate()
                        .eq(PointsRedeemItem::getItemId, item.getItemId())
                        .set(PointsRedeemItem::getStatus, item.getStatus())
                        .set(PointsRedeemItem::getUpdatedAt, item.getUpdatedAt()));
        PointsRedeemItem saved = item;
        auditService.appendLog(operatorId, "POINTS_REDEEM_STATUS", "POINTS_REDEEM_ITEM",
                String.valueOf(saved.getItemId()), "status=" + saved.getStatus());
        return toDto(saved);
    }

    private PointsRedeemItemDto toDto(PointsRedeemItem item) {
        CouponDefinition d = item.getCouponDefId() == null
                ? null
                : couponDefinitionRepository.findById(item.getCouponDefId()).orElse(null);
        return toDto(item, d);
    }

    private PointsRedeemItemDto toDto(PointsRedeemItem item, CouponDefinition d) {
        String couponName = null;
        Integer denomination = null;
        Integer minSpend = null;
        Integer validityDays = null;
        String deviceScope = null;
        if (d != null) {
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
