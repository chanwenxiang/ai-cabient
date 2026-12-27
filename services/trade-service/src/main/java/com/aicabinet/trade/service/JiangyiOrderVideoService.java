package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiGatewayClient;
import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.dto.OrderVideoPlaylistDto;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 将邑订单视频复核（CB-024 §4.2.14）读写门面。
 *
 * <p>存在意义：{@code jiangyi_order_video} 同时被 {@code AdminJiangyiController}（运营复核）
 * 与 {@code JiangyiInternalController}（gateway 上报转发）使用，而「Controller 不得直连 Mapper」
 * 是本仓的架构门禁（{@code TradeArchitectureTest#controllersShouldNotDependOnMappers}）。
 * 2026-10-10 CB-024 落库时曾让两个 controller 直调 {@link JiangyiOrderVideoMapper}，
 * 触发该 ArchUnit 规则（会挡住推送），故在此收口。</p>
 *
 * <p>除归属比对（AU-040）外只做薄转发，不改语义：幂等 upsert（uk(order_no, serial_num) 冲突整行覆盖）
 * 与查询排序规则仍在 Mapper 的 default 方法里，避免口径两处维护。</p>
 *
 * <p>CB-029 追加：{@link #playUrls(long)} 把设备上报的原始地址换成短时效可播放地址
 * （桶私有，签名在 gateway 侧完成，trade 不持 OSS 凭据）。</p>
 */
@Service
public class JiangyiOrderVideoService {

    private final JiangyiOrderVideoMapper jiangyiOrderVideoMapper;
    private final JiangyiGatewayClient jiangyiGatewayClient;
    private final ShoppingSessionMapper shoppingSessionMapper;
    /**
     * R23X-01 / MA-263：交易视频是「按柜」的受约束对象（团标单列）。独立权限点
     * {@code ops:device:video} 只解决「谁能看视频」，「能看哪些柜的视频」必须再过数据范围——
     * 否则任一持码运营遍历自增 id 就能看任意柜机录像（含跨商户）。
     */
    private final MerchantScopeService merchantScopeService;

    public JiangyiOrderVideoService(JiangyiOrderVideoMapper jiangyiOrderVideoMapper,
                                    JiangyiGatewayClient jiangyiGatewayClient,
                                    ShoppingSessionMapper shoppingSessionMapper,
                                    MerchantScopeService merchantScopeService) {
        this.jiangyiOrderVideoMapper = jiangyiOrderVideoMapper;
        this.jiangyiGatewayClient = jiangyiGatewayClient;
        this.shoppingSessionMapper = shoppingSessionMapper;
        this.merchantScopeService = merchantScopeService;
    }

    /**
     * §4.2.14 幂等落库：uk(order_no, serial_num) 冲突即整行覆盖（设备重试重报以最后一次为准）。
     * 返回是否新插入（false=更新已有行）。上报时间取服务端当前时刻。
     *
     * <p>AU-040：将邑转发链的 {@code deviceId} 取自上报设备自身 token，而 {@code orderNo}
     * 就是我方 sessionId（免映射枢纽约定）——不比对归属时，任一已激活设备拿他人 orderNo
     * 上报即可整行覆盖受害者录像（复核证据被偷换/抹除）。会话查不到（补货/无会话）时
     * 改以存量台账行归属为准：已有行属他柜即拒，首报无存量才放行（保「上报先到」不丢，
     * 且后续他柜无法再覆盖）。设备标识缺失/unknown 一律拒，不再绕过归属校验。</p>
     *
     * <p>片号缺失（补货固件不带 serialNum）不默认 1 互相覆盖：按内容去重——同柜同地址
     * 已有行视为重报直接吸收；新内容分配 max(serial)+1 新片。</p>
     */
    public boolean upsertReport(String orderNo, String deviceId, Integer serialNum,
                                Integer videoQuantity, List<String> videoUrls) {
        String normalizedOrderNo = orderNo == null ? "" : orderNo.trim();
        String normalizedDeviceId = deviceId == null ? "" : deviceId.trim();
        if (normalizedOrderNo.isEmpty() || normalizedDeviceId.isEmpty()
                || "unknown".equalsIgnoreCase(normalizedDeviceId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "录像上报缺少订单号或设备标识，已拒绝落库");
        }
        if (serialNum != null && serialNum < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像片号须 ≥1");
        }
        if (videoQuantity != null && videoQuantity < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "录像总片数须 ≥1");
        }
        ShoppingSession session = shoppingSessionMapper.findById(normalizedOrderNo).orElse(null);
        if (session != null && !normalizedDeviceId.equals(session.getDeviceId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    ApiMessages.DEVICE_MISMATCH + "：录像上报设备与会话归属不一致，已拒绝覆盖");
        }
        List<JiangyiOrderVideo> existingRows = jiangyiOrderVideoMapper.findByOrderNo(normalizedOrderNo);
        if (existingRows == null) {
            existingRows = List.of();
        }
        for (JiangyiOrderVideo row : existingRows) {
            if (row != null && row.getDeviceId() != null && !row.getDeviceId().isBlank()
                    && !normalizedDeviceId.equals(row.getDeviceId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        ApiMessages.DEVICE_MISMATCH + "：该订单录像已归属其他柜机，已拒绝覆盖");
            }
        }
        List<String> safeUrls = videoUrls == null ? List.of()
                : videoUrls.stream().map(u -> u == null ? "" : u.trim()).toList();
        Integer effectiveSerial = serialNum;
        if (effectiveSerial == null) {
            String joined = String.join(",", safeUrls);
            boolean duplicate = existingRows.stream()
                    .anyMatch(row -> row != null && joined.equals(
                            row.getVideoUrls() == null ? "" : row.getVideoUrls().trim()));
            if (duplicate && !joined.isBlank()) {
                return false;
            }
            effectiveSerial = existingRows.stream()
                    .map(JiangyiOrderVideo::getSerialNum)
                    .filter(java.util.Objects::nonNull)
                    .max(Integer::compareTo)
                    .orElse(0) + 1;
        }
        return jiangyiOrderVideoMapper.upsertReport(
                normalizedOrderNo, normalizedDeviceId, effectiveSerial, videoQuantity,
                safeUrls, Instant.now());
    }

    /**
     * 按订单查全部分片原始行（serial 升序；video_urls 空串=该片生成/上传失败）。
     *
     * <p>🔴 DC-11：原始行（含对象键）只允许<b>网络隔离的内部面</b>（JiangyiInternalController，
     * nginx /internal/ 403）消费；运营台 {@code ops:device:list} 面一律走
     * {@link #listByOrderRedacted} 脱敏视图。</p>
     */
    public List<JiangyiOrderVideo> findByOrderNo(String orderNo) {
        return jiangyiOrderVideoMapper.findByOrderNo(orderNo);
    }

    /**
     * 2026-12-23：该订单在将邑台账里是否有可播分片（video_urls 存在非空段）。
     * 只读库，不做预签名/网络调用；失败片 video_urls 为空串按“无可播录像”处理。
     */
    public boolean hasPlayableVideo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return false;
        }
        return findByOrderNo(orderNo.trim()).stream()
                .anyMatch(row -> row != null && countClips(row.getVideoUrls()) > 0);
    }

    /** 列表路径批量判断：返回有可播将邑录像的订单号集合。 */
    public java.util.Set<String> orderNosWithPlayableVideo(Collection<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return java.util.Set.of();
        }
        List<String> cleaned = orderNos.stream()
                .filter(n -> n != null && !n.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (cleaned.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> out = new java.util.HashSet<>();
        for (JiangyiOrderVideo row : jiangyiOrderVideoMapper.findByOrderNoIn(cleaned)) {
            if (row != null && row.getOrderNo() != null && countClips(row.getVideoUrls()) > 0) {
                out.add(row.getOrderNo());
            }
        }
        return out;
    }

    /**
     * DC-11（2026-10-19 拍板）：脱敏台账行——给 {@code ops:device:list} 持有者的列表视图。
     *
     * <p>CB-029 的意图是「看视频须单独授权」：对象键（videoUrls）属视频信息，列表不回——
     * 只回片数统计；看视频仍走 {@code ops:device:video} 的 play-url 端点。</p>
     */
    public record VideoListItem(Long id, String orderNo, String deviceId, Integer serialNum,
                                Integer videoQuantity, int videoCount, Instant reportedAt) {}

    /** 实体 → 脱敏行（videoUrls 不出网，只出解析后的片数；解析口径与前端旧 clipCount 一致）。 */
    public static VideoListItem toListItem(JiangyiOrderVideo row) {
        return new VideoListItem(row.getId(), row.getOrderNo(), row.getDeviceId(),
                row.getSerialNum(), row.getVideoQuantity(), countClips(row.getVideoUrls()),
                row.getReportedAt());
    }

    /** 分片数：videoUrls 按逗号拆、去空段（空串/null=0，即「该片失败」）。 */
    public static int countClips(String videoUrls) {
        String raw = videoUrls == null ? "" : videoUrls.trim();
        if (raw.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (String part : raw.split(",")) {
            if (!part.isBlank()) {
                count++;
            }
        }
        return count;
    }

    /**
     * 补货任务详情「补货视频查看」（收尾E 入口）：按补货会话 id（=orderNo）汇总台账行。
     * 将邑柜补货开门后柜机按 §4.2.14 上报补货视频，orderNo=补货会话 id（协议枢纽不变）。
     */
    public List<JiangyiOrderVideo> findByTask(Long taskId) {
        if (taskId == null) {
            return List.of();
        }
        List<JiangyiOrderVideo> rows = new ArrayList<>();
        for (ShoppingSession session : shoppingSessionMapper.findByReplenishmentTaskId(taskId)) {
            rows.addAll(jiangyiOrderVideoMapper.findByOrderNo(session.getSessionId()));
        }
        rows.sort((a, b) -> b.getReportedAt().compareTo(a.getReportedAt()));
        return rows;
    }

    /**
     * DC-11：补货任务视频的脱敏视图（RestockVideoDialog 走 ops:device:video，仍可用原始行；此重载供统一）。
     *
     * <p>R23X-01：先按行上柜机过数据范围。{@code operatorId} 必填——不提供「无操作员」重载，
     * 否则谁都能拿它绕过范围校验（对象级授权一旦有绕过口等于没有）。</p>
     */
    public List<VideoListItem> listByTaskRedacted(Long taskId, Long operatorId) {
        List<JiangyiOrderVideo> rows = findByTask(taskId);
        requireDeviceAccessForRows(rows, operatorId);
        return rows.stream()
                .map(JiangyiOrderVideoService::toListItem)
                .toList();
    }

    /**
     * 按补货任务取全部分片的播放视图（CB-078 商户自查本柜补货作业录像）。
     *
     * <p>取数与 {@link #findByTask} 完全同一（orderNo=补货会话 id），差别只在逐片签发短时效地址。</p>
     */
    public List<PlayUrlView> playByTask(Long taskId) {
        return findByTask(taskId).stream()
                .map(this::toPlayUrlView)
                .toList();
    }

    /**
     * 按设备查最近上报原始行——仅供网络隔离的内部面（JiangyiInternalController）使用，
     * 运营台走 {@link #listRecentByDeviceRedacted}（DC-11）。
     */
    public List<JiangyiOrderVideo> findRecentByDevice(String deviceId, int limit) {
        return jiangyiOrderVideoMapper.findRecentByDevice(deviceId, limit);
    }

    /** DC-11：按设备查最近上报的脱敏视图（运营台设备详情卡片）。 */
    public List<VideoListItem> listRecentByDeviceRedacted(String deviceId, int limit, Long operatorId) {
        merchantScopeService.requireDeviceAccess(operatorId, deviceId);
        return findRecentByDevice(deviceId, limit).stream()
                .map(JiangyiOrderVideoService::toListItem)
                .toList();
    }

    /** DC-11：按订单查全部分片的脱敏视图（配合 play-url 端点使用）。 */
    public List<VideoListItem> listByOrderRedacted(String orderNo, Long operatorId) {
        List<JiangyiOrderVideo> rows = findByOrderNo(orderNo);
        requireDeviceAccessForRows(rows, operatorId);
        return rows.stream()
                .map(JiangyiOrderVideoService::toListItem)
                .toList();
    }

    /** 复核用播放视图（CB-029）：一行记录 + 逐片可播放地址。 */
    public record PlayUrlView(Long id, String orderNo, String deviceId, Integer serialNum,
                              Integer videoQuantity, Instant reportedAt, List<PlayUrlItem> items) {}

    /**
     * 单片的可播放地址。
     *
     * <ul>
     *   <li>{@code signed=true}：本桶对象，换成短时效预签名 URL；</li>
     *   <li>{@code signed=false, playable=true}：非本桶地址（设备上报外部 URL），原样给出；</li>
     *   <li>{@code playable=false}：该片生成/上传失败，或签名服务不可用（fail-closed，不给坏链接）。</li>
     * </ul>
     */
    public record PlayUrlItem(int index, String url, boolean signed, boolean playable, String reason) {}

    /**
     * 取某条视频上报记录的可播放地址（CB-029 读路径）。
     *
     * <p>🔴 桶是私有的、直传角色只有 PutObject（实测匿名 GET 403），所以设备上报的原始 URL
     * 直接播放会 403 —— 必须逐片换签名 URL。空串分片是文档明示的「该片失败」语义，如实回
     * {@code playable=false}，不静默丢弃（复核要看得见失败片）。</p>
     *
     * @throws IllegalArgumentException 记录不存在（404/400 由全局异常处理器落定为 400）
     */
    public PlayUrlView playUrls(long id, Long operatorId) {
        JiangyiOrderVideo row = jiangyiOrderVideoMapper.selectById(id);
        if (row == null) {
            throw new IllegalArgumentException("视频记录不存在: " + id);
        }
        // 对象级授权：id 是自增主键，可枚举 ⇒ 必须先按行上柜机判范围，再签发短时效地址。
        merchantScopeService.requireDeviceAccess(operatorId, row.getDeviceId());
        return toPlayUrlView(row);
    }

    /**
     * 一批视频行的柜机范围校验（by-order / by-task 入口）。
     * <p>空行不判（无数据可观，回空表不泄露「该单存在」之外的信息）；有行则逐柜 fail-closed，
     * 任一柜超范围即整体 403——不静默过滤，避免运营把「看不见」误读成「没有」。</p>
     */
    private void requireDeviceAccessForRows(List<JiangyiOrderVideo> rows, Long operatorId) {
        rows.stream()
                .map(JiangyiOrderVideo::getDeviceId)
                .filter(Objects::nonNull)
                .distinct()
                .forEach(deviceId -> merchantScopeService.requireDeviceAccess(operatorId, deviceId));
    }

    /**
     * 按订单号取全部分片的播放视图（CB-030 商户端回放）。
     *
     * <p>将邑上报的 {@code orderNo} 就是我方 {@code sessionId}（免映射枢纽约定，见
     * {@code docs/JIANGYI_GATEWAY_DESIGN.md}），故订单侧凭会话号即可直取全部片。</p>
     */
    public List<PlayUrlView> playByOrderNo(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return List.of();
        }
        return jiangyiOrderVideoMapper.findByOrderNo(orderNo).stream()
                .map(this::toPlayUrlView)
                .toList();
    }

    private PlayUrlView toPlayUrlView(JiangyiOrderVideo row) {
        String raw = row.getVideoUrls();
        // '' / null 都是「单片失败」语义（协议 §4.2.14：[] = 视频生成或上传失败）→ 保留一个失败位。
        // 🔴 split 必须带 limit=-1：写侧是 String.join(",", videoUrls)，原样保留末尾空项；
        // 而 String.split(",") 会**丢弃末尾空串**，导致「最后一路摄像头/最后一片失败」在复核
        // 清单里凭空消失（与本类注释承诺的「不静默丢弃失败片」相反）。2026-10-10 商户端 e2e 实测暴露。
        List<String> refs = (raw == null || raw.isBlank())
                ? List.of("")
                : Arrays.stream(raw.split(",", -1)).map(String::trim).toList();
        List<PlayUrlItem> items = new ArrayList<>(refs.size());
        for (int i = 0; i < refs.size(); i++) {
            items.add(playUrlItem(i + 1, refs.get(i)));
        }
        return new PlayUrlView(row.getId(), row.getOrderNo(), row.getDeviceId(), row.getSerialNum(),
                row.getVideoQuantity(), row.getReportedAt(), items);
    }

    private PlayUrlItem playUrlItem(int index, String ref) {
        if (ref == null || ref.isEmpty()) {
            return new PlayUrlItem(index, null, false, false, "该片生成或上传失败");
        }
        Optional<JiangyiGatewayClient.PresignTarget> target = jiangyiGatewayClient.presignGet(ref);
        if (target.isEmpty()) {
            return new PlayUrlItem(index, null, false, false, "播放地址签发失败");
        }
        if (target.get().external()) {
            return new PlayUrlItem(index, ref, false, true, null);
        }
        return new PlayUrlItem(index, target.get().url(), true, true, null);
    }

    /**
     * 播放视图 → 商户端回放清单（CB-030 订单视频 / CB-078 补货视频的<b>唯一</b>展平处）。
     *
     * <p>🔴 {@code channel} 取 {@code item.index()}（上报数组内位置），不做「上/下摄像头」之类语义命名：
     * 同一片多路时前端只凭 serialNum+total 会渲染出两个同名「第 N 段」（2026-10-10 商户端 e2e 暴露）。
     * 该展平此前在 {@code MerchantFinanceService.orderVideos} 里另写一遍，两处各改必然再次分叉，故收在此。</p>
     */
    public static OrderVideoPlaylistDto playlist(List<PlayUrlView> rows) {
        if (rows == null || rows.isEmpty()) {
            return new OrderVideoPlaylistDto(OrderVideoPlaylistDto.SOURCE_NONE, List.of());
        }
        List<OrderVideoPlaylistDto.Clip> clips = new ArrayList<>();
        for (PlayUrlView row : rows) {
            int total = row.videoQuantity() == null ? 0 : row.videoQuantity();
            for (PlayUrlItem item : row.items()) {
                clips.add(new OrderVideoPlaylistDto.Clip(row.serialNum(), total, item.index(),
                        item.url(), item.playable(), item.reason()));
            }
        }
        return new OrderVideoPlaylistDto(OrderVideoPlaylistDto.SOURCE_JIANGYI, clips);
    }
}
