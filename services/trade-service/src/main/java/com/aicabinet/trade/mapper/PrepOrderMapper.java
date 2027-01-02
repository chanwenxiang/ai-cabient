package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PrepOrder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.Optional;

@Mapper
public interface PrepOrderMapper extends BaseTradeMapper<PrepOrder> {

    /**
     * 行锁读（FOR UPDATE）：保存 / 锁定 / 撤销都必须先锁住单据行再读状态与明细。
     *
     * <p>🔴 2026-12-15（审查修复）：这三处原先只做普通读，与并发的保存/锁定之间没有互斥——
     * 在途的保存可以在单据已锁定之后继续改写或删除明细，使备货单明细与已生成的补货任务、
     * 出库不一致；锁定的读明细与改状态之间也没有屏障。锁行后同单据的写操作串行化。</p>
     */
    default Optional<PrepOrder> findByIdForUpdate(Long prepOrderId) {
        return Optional.ofNullable(selectOne(Wrappers.<PrepOrder>lambdaQuery()
                .eq(PrepOrder::getPrepOrderId, prepOrderId)
                .last("FOR UPDATE")));
    }

    /**
     * 「同柜只允许一张待锁定单据」的写入：撞部分唯一索引时什么都不做（不报错）。
     *
     * <p>🔴 为什么不用普通 insert + catch：PostgreSQL 里唯一键冲突会把整个事务打成 aborted
     * （25P02），同一事务内随后的回读查询必然失败——原实现「撞键后回读已落的那张」在并发下
     * 永远走不通，商户看到的是服务端错误。改成冲突即静默跳过（DO NOTHING）后事务仍可查询，
     * 调用方按「有没有拿到主键」决定是继续写明细还是回读并发方落下的那张。</p>
     *
     * @return 1=本次插入成功（主键已回填到入参）；0=已有待锁定单据，未插入
     */
    @Insert("""
            INSERT INTO prep_order (device_id, merchant_id, status, generated_by, generated_at)
            VALUES (#{deviceId}, #{merchantId}, #{status}, #{generatedBy}, #{generatedAt})
            ON CONFLICT (device_id) WHERE status = 'DRAFT' DO NOTHING
            RETURNING prep_order_id
            """)
    @Options(useGeneratedKeys = true, keyProperty = "prepOrderId", keyColumn = "prep_order_id")
    int insertDraftIfAbsent(PrepOrder order);

    /**
     * 终态补偿（V568/V569，2026-12-15 第二轮审查）：把「关联补货任务已完成但单据仍 LOCKED」的单
     * 一次性收口为 COMPLETED。
     *
     * <p>为什么需要它：完成链路里的回写失败只 WARN（不能让「任务已完成」判成失败），事务照样提交，
     * 于是单据停在 LOCKED 继续进汇总/拣货清单。这里用一条 UPDATE…FROM 兜底，不做逐单回查。
     * 走了 {@code idx_prep_order_task} 部分索引（V569）。
     *
     * @return 本次补偿收口的行数（0 = 没有漂移）
     */
    @Update("""
            UPDATE prep_order o
               SET status = 'COMPLETED',
                   completed_at = COALESCE(t.completed_at, now())
              FROM replenishment_task t
             WHERE o.task_id = t.task_id
               AND t.status = 'COMPLETED'
               AND o.status = 'LOCKED'
            """)
    int markCompletedByFinishedTasks();

    /**
     * 运营后台备货单分页查询（关键词真筛选下推 SQL）：匹配单号 / 柜机编号·名称 /
     * 商户编号·名称 / 备注 / 关联任务号；allowedDeviceIds=null 全局不限，空集由调用方短路。
     * page 为 MyBatis-Plus 1-based（调用方 page+1）。
     */
    @Select("""
            <script>
            SELECT o.prep_order_id,
                   o.device_id,
                   COALESCE(NULLIF(TRIM(d.device_name), ''), o.device_id) AS device_name,
                   COALESCE(o.merchant_id, d.merchant_id) AS merchant_id,
                   m.merchant_name,
                   o.status,
                   o.generated_at,
                   o.locked_at,
                   o.cancelled_at,
                   o.completed_at,
                   o.task_id,
                   o.outbound_id,
                   o.remark,
                   COALESCE(agg.item_count, 0) AS item_count,
                   COALESCE(agg.suggest_units, 0) AS suggest_units,
                   COALESCE(agg.confirm_units, 0) AS confirm_units
            FROM prep_order o
            LEFT JOIN device_info d ON d.device_id = o.device_id
            LEFT JOIN merchant m ON m.merchant_id = COALESCE(o.merchant_id, d.merchant_id)
            LEFT JOIN (
                SELECT prep_order_id,
                       COUNT(*) AS item_count,
                       COALESCE(SUM(suggest_qty), 0) AS suggest_units,
                       COALESCE(SUM(confirm_qty), 0) AS confirm_units
                FROM prep_order_item
                GROUP BY prep_order_id
            ) agg ON agg.prep_order_id = o.prep_order_id
            WHERE 1 = 1
            <if test="status != null and status != ''">
              AND o.status = #{status}
            </if>
            <if test="keywordPattern != null and keywordPattern != ''">
              AND (CAST(o.prep_order_id AS TEXT) ILIKE #{keywordPattern} ESCAPE '\\'
                   OR o.device_id ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(d.device_name, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(o.merchant_id, d.merchant_id, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(m.merchant_name, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR COALESCE(o.remark, '') ILIKE #{keywordPattern} ESCAPE '\\'
                   OR CAST(o.task_id AS TEXT) ILIKE #{keywordPattern} ESCAPE '\\')
            </if>
            <if test="allowedDeviceIds != null">
              AND o.device_id IN
              <foreach collection="allowedDeviceIds" item="did" open="(" separator="," close=")">#{did}</foreach>
            </if>
            ORDER BY o.generated_at DESC, o.prep_order_id DESC
            </script>
            """)
    Page<OpsPrepOrderRow> searchOpsPage(Page<OpsPrepOrderRow> page,
                                        @Param("allowedDeviceIds") Collection<String> allowedDeviceIds,
                                        @Param("status") String status,
                                        @Param("keywordPattern") String keywordPattern);
}
