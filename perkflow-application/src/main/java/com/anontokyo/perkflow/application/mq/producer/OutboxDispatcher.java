package com.anontokyo.perkflow.application.mq.producer;

import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO;
import com.anontokyo.perkflow.domain.award.repository.IOrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** 异步批量投递发奖消息，并定时补偿到期未完成的发奖 Outbox。 */
@Component
public class OutboxDispatcher {
    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);
    private static final int FULFILLMENT_LEASE_SECONDS = 45;

    private final IOrderRepository orders;
    private final RocketMqProducer producer;
    private final ThreadPoolExecutor executor;
    private final int scanBatchSize;
    private final LongAdder rejected = new LongAdder();
    private final LongAdder sendFailures = new LongAdder();

    public OutboxDispatcher(IOrderRepository orders, RocketMqProducer producer,
            @Value("${perkflow.outbox.workers:6}") int workers,
            @Value("${perkflow.outbox.max-in-flight:2048}") int maxQueued,
            @Value("${perkflow.outbox.scan-batch-size:32}") int scanBatchSize) {
        this.orders = orders;
        this.producer = producer;
        this.scanBatchSize = scanBatchSize;
        this.executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(maxQueued), new CustomizableThreadFactory("perkflow-outbox-"));
    }

    public void afterStockSettledBatch(List<AwardFulfillmentEvent> awards) {
        if (awards == null || awards.isEmpty()) {
            return;
        }
        long firstId = awards.get(0).getOrderId();
        offer(firstId, () -> producer.sendAwardFulfillmentBatch(awards));
    }

    public void recoverFulfillment() {
        for (DrawOrderVO order : orders.scanFulfillmentOutbox(scanBatchSize)) {
            if (!offer(order.getOrderId(), () -> recoverOrder(order))) {
                return;
            }
        }
    }

    private void recoverOrder(DrawOrderVO order) {
        if (!orders.claimFulfillmentOutbox(order.getOrderId(), FULFILLMENT_LEASE_SECONDS)) {
            return;
        }
        AwardFulfillmentEvent award = new AwardFulfillmentEvent();
        BeanUtils.copyProperties(order, award);
        producer.sendAwardFulfillment(award);
    }

    private boolean offer(long orderId, Runnable send) {
        try {
            executor.execute(() -> {
                try {
                    send.run();
                } catch (RuntimeException e) {
                    sendFailures.increment();
                    // 未完成发奖义务仍保存在 draw_order 中，后续由定时任务补发。
                    log.warn("发奖消息投递失败 orderId:{}", orderId, e);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            rejected.increment();
            log.warn("发奖投递队列已满 orderId:{}", orderId);
            return false;
        }
    }

    public Map<String, Long> metrics() {
        Map<String, Long> metrics = new LinkedHashMap<>();
        metrics.put("rejected", rejected.sum());
        metrics.put("sendFailures", sendFailures.sum());
        return metrics;
    }

    @PreDestroy
    public void close() {
        executor.shutdown();
    }
}
