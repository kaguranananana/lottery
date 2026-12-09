package com.anontokyo.perkflow.application.mq.consumer;

import com.anontokyo.perkflow.application.mq.producer.OutboxDispatcher;
import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.award.repository.IOrderRepository;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;

/** 微批落库消费者：单事务批量持久化参与、额度、库存与订单后，再清理 Redis WAL 并触发批量发奖。 */
@Component
public class StockSettlementListener {
    private final Logger logger = LoggerFactory.getLogger(StockSettlementListener.class);

    @Resource
    private IOrderRepository orderRepository;

    @Resource
    private OutboxDispatcher outbox;

    @Resource
    private IFastDrawGateway fastDrawGateway;

    public void onBatchMessage(List<DrawBatchEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        List<AwardFulfillmentEvent> settledWinners = orderRepository.persistDrawBatch(events);
        // 仅在 MySQL 批事务提交成功后再删除 Redis WAL，覆盖 Broker 失败、MySQL 宕机与死信重试耗尽窗口。
        if (fastDrawGateway != null) {
            List<Long> takeIds = new ArrayList<>(events.size());
            for (DrawBatchEvent event : events) {
                takeIds.add(event.getTakeId());
            }
            try {
                fastDrawGateway.ackDispatchedWal(takeIds);
            } catch (RuntimeException e) {
                logger.warn("MySQL 落库后清理 Redis WAL 失败（后续重放由 MySQL 幂等去重）size={}", takeIds.size(), e);
            }
        }
        if (!settledWinners.isEmpty()) {
            outbox.afterStockSettledBatch(settledWinners);
        }
    }
}
