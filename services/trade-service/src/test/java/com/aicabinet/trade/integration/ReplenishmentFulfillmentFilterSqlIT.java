package com.aicabinet.trade.integration;

import com.aicabinet.trade.domain.ReplenishmentTask;
import com.aicabinet.trade.mapper.ReplenishmentTaskMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 履约记录「关键词 / 仅含待分配行」的<b>真库实证</b>（2026-12-10）。
 *
 * <p>这两项原先是运营端拉回一页再客户端过滤：{@code total} 仍是全量 ⇒ 翻页即空表
 * （MA-007 / MA-011 同族）。改成服务端筛选后，条件是 MyBatis-Plus 的 {@code apply} 片段，
 * 单测里 mapper 是 mock ⇒ 这段 SQL 从未被任何数据库执行过（同
 * {@link PullOffTaskDeviceFilterSqlIT} 的口径），必须用真 PostgreSQL 钉住：</p>
 *
 * <ul>
 *   <li>关键词命中<b>柜机名</b>（{@code device_info.device_name}，用 EXISTS 关联）；</li>
 *   <li>「仅含待分配行」与徽章同源，且<b>排除开门柜</b>（铁律 78：将邑绑定柜的补货行恒无货道，
 *       不排除就会命中全部开门柜）；</li>
 *   <li>records 与 total 同步收窄、翻页落在过滤集内。</li>
 * </ul>
 *
 * <p>用例一律把设备范围收窄到本用例播种的两台柜，避免库里其它行干扰计数。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@ActiveProfiles("test")
class ReplenishmentFulfillmentFilterSqlIT {

    private static final String SKU = "SKU-IT-FULFILL";

    @Container
    @SuppressWarnings("resource")
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("aicabinet_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> String.valueOf(redis.getMappedPort(6379)));
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ReplenishmentTaskMapper taskMapper;

    @Test
    @DisplayName("关键词命中柜机名：只有该柜的任务，records 与 total 同步收窄")
    void keyword_matchesDeviceName() {
        String devA = seedDevice("A", "张江测试柜");
        String devB = seedDevice("B", "虹桥测试柜");
        long taskA = seedTask(devA, "COMPLETED");
        seedTask(devB, "COMPLETED");

        Page<ReplenishmentTask> page =
                taskMapper.searchPage(List.of(devA, devB), null, "张江", false, 0, 20);

        assertEquals(1L, page.getTotal(),
                "total 没随关键词收窄 ⇒ 条件没进 SQL，运营端拿到的仍是全量分页元数据");
        assertEquals(1, page.getRecords().size());
        assertEquals(taskA, page.getRecords().get(0).getTaskId().longValue());
        assertTrue(page.getRecords().stream().allMatch(t -> devA.equals(t.getDeviceId())),
                "过滤后仍返回了别的柜机的行");
    }

    @Test
    @DisplayName("关键词命中任务号 / 柜号（柜号大小写不敏感，与前端 toLowerCase 口径一致）")
    void keyword_matchesTaskIdAndDeviceId() {
        String devC = seedDevice("C", "柜C");
        String devD = seedDevice("D", "柜D");
        long taskC = seedTask(devC, "COMPLETED");
        long taskD = seedTask(devD, "COMPLETED");

        Page<ReplenishmentTask> byTaskId =
                taskMapper.searchPage(List.of(devC), null, String.valueOf(taskC), false, 0, 20);
        assertEquals(1L, byTaskId.getTotal());
        assertEquals(taskC, byTaskId.getRecords().get(0).getTaskId().longValue());

        Page<ReplenishmentTask> byDeviceId =
                taskMapper.searchPage(List.of(devD), null, devD.toLowerCase(), false, 0, 20);
        assertEquals(1L, byDeviceId.getTotal(),
                "柜号应大小写不敏感：前端把关键词与柜号都转小写后再比");
        assertEquals(taskD, byDeviceId.getRecords().get(0).getTaskId().longValue());
    }

    @Test
    @DisplayName("仅含待分配行：只命中「未上架的 RESTOCK 行」；已绑货道 / 已上架 / 无明细 / 开门柜一律排除")
    void unassignedOnly_matchesBadgePredicate() {
        String shelf = seedDevice("S", "货架柜");
        String door = seedDevice("J", "开门柜");

        long withUnassigned = seedTask(shelf, "PENDING");
        seedLine(withUnassigned, "RESTOCK", null, false);

        long slotBound = seedTask(shelf, "PENDING");
        seedSlot(shelf, "A1");
        seedLine(slotBound, "RESTOCK", "A1", false);

        long alreadyApplied = seedTask(shelf, "PENDING");
        seedLine(alreadyApplied, "RESTOCK", null, true);

        seedTask(shelf, "PENDING"); // 一条明细都没有

        long doorTask = seedTask(door, "PENDING");
        seedLine(doorTask, "RESTOCK", null, false);
        seedJiangyi(door, "BOUND");

        Page<ReplenishmentTask> page =
                taskMapper.searchPage(List.of(shelf, door), null, null, true, 0, 20);

        assertEquals(1L, page.getTotal(),
                "「仅含待分配行」必须与徽章同源：命中 " + page.getTotal() + " 条，应恰为 1 条");
        assertEquals(withUnassigned, page.getRecords().get(0).getTaskId().longValue());
    }

    @Test
    @DisplayName("关键词 + 仅待分配 + 分页：total 是过滤后的行数，翻页落在过滤集内")
    void keywordAndUnassignedOnly_paginateWithinFilteredRows() {
        String dev = seedDevice("P", "分页测试柜");
        String other = seedDevice("Q", "别的柜");
        for (int i = 0; i < 3; i++) {
            long t = seedTask(dev, "PENDING");
            seedLine(t, "RESTOCK", null, false);
        }
        long noise = seedTask(dev, "PENDING");
        seedSlot(dev, "A1");
        seedLine(noise, "RESTOCK", "A1", false);
        long otherTask = seedTask(other, "PENDING");
        seedLine(otherTask, "RESTOCK", null, false);

        // 不过滤时两台柜共 5 条（关键词/待分配都不参与）
        assertEquals(5L, taskMapper.searchPage(List.of(dev, other), null, null, false, 0, 20).getTotal());

        Page<ReplenishmentTask> first =
                taskMapper.searchPage(List.of(dev, other), null, "分页测试", true, 0, 2);
        assertEquals(3L, first.getTotal(), "total 必须是过滤后的行数");
        assertEquals(2, first.getRecords().size());

        Page<ReplenishmentTask> second =
                taskMapper.searchPage(List.of(dev, other), null, "分页测试", true, 1, 2);
        assertEquals(3L, second.getTotal());
        assertEquals(1, second.getRecords().size(),
                "第二页应恰有过滤集里的最后 1 条；0 条 ⇒ 分页仍按全量算偏移");
        assertTrue(second.getRecords().stream().allMatch(t -> dev.equals(t.getDeviceId())));
    }

    private String seedDevice(String tag, String deviceName) {
        String deviceId = "IT-FULFILL-" + tag + "-" + System.nanoTime();
        jdbc.update("INSERT INTO device_info (device_id, device_name) VALUES (?, ?)", deviceId, deviceName);
        return deviceId;
    }

    private long seedTask(String deviceId, String status) {
        Long taskId = jdbc.queryForObject(
                "INSERT INTO replenishment_task (device_id, status) VALUES (?, ?) RETURNING task_id",
                Long.class, deviceId, status);
        return taskId == null ? -1L : taskId;
    }

    private void seedSlot(String deviceId, String slotCode) {
        // trg_replenishment_task_line_slot：明细带 slot_id 时，该货道必须真存在于任务所属柜机
        jdbc.update("INSERT INTO device_slot (device_id, slot_code) VALUES (?, ?)"
                + " ON CONFLICT (device_id, slot_code) DO NOTHING", deviceId, slotCode);
    }

    private void seedLine(long taskId, String lineType, String slotId, boolean applied) {
        // replenishment_task_line.sku_id 有 FK → sku_catalog（后续迁移加的，建表语句里看不到）
        jdbc.update("INSERT INTO sku_catalog (sku_id, sku_name, price_cents) VALUES (?, ?, 100)"
                + " ON CONFLICT (sku_id) DO NOTHING", SKU, "履约筛选 IT 商品");
        jdbc.update("INSERT INTO replenishment_task_line (task_id, line_type, sku_id, quantity, slot_id, applied)"
                + " VALUES (?, ?, ?, 1, ?, ?)", taskId, lineType, SKU, slotId, applied);
    }

    private void seedJiangyi(String deviceId, String status) {
        // identifier 只有 VARCHAR(32)，别把 33 位的 deviceId 拼进去
        String suffix = String.valueOf(System.nanoTime());
        jdbc.update("INSERT INTO jiangyi_device (device_id, device_sn, identifier, status) VALUES (?, ?, ?, ?)",
                deviceId, "SN-" + deviceId, "ID-" + suffix, status);
    }
}
