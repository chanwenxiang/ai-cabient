package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PrepOrder;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;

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
}
