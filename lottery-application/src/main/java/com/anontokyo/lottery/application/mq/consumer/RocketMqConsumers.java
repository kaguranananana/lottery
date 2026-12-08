package com.anontokyo.lottery.application.mq.consumer;

import com.alibaba.fastjson.JSON;
import com.anontokyo.lottery.application.mq.producer.RocketMqProducer;
import com.anontokyo.lottery.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.lottery.domain.award.model.vo.AwardStockSettlementVO;
import com.anontokyo.lottery.domain.award.model.vo.DrawBatchCodec;
import com.anontokyo.lottery.domain.award.model.vo.DrawBatchEvent;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;

@Component
public class RocketMqConsumers {
    private static final Logger log = LoggerFactory.getLogger(RocketMqConsumers.class);

    private final String nameserver;
    private final String stockGroup;
    private final String awardGroup;
    private final int threads;
    private final int consumeBatchMaxSize;
    private final boolean autoStart;
    private final StockSettlementListener stock;
    private final AwardFulfillmentListener award;
    private DefaultMQPushConsumer stockClient;
    private DefaultMQPushConsumer awardClient;

    public RocketMqConsumers(StockSettlementListener stock, AwardFulfillmentListener award,
            @Value("${lottery.rocketmq.nameserver}") String nameserver,
            @Value("${lottery.rocketmq.stock-group:lottery-stock}") String stockGroup,
            @Value("${lottery.rocketmq.fulfillment-group:lottery-fulfillment}") String awardGroup,
            @Value("${lottery.rocketmq.consumer-threads:2}") int threads,
            @Value("${lottery.rocketmq.consume-batch-max-size:16}") int consumeBatchMaxSize,
            @Value("${lottery.rocketmq.consumers-auto-start:true}") boolean autoStart) {
        this.nameserver = nameserver;
        this.stockGroup = stockGroup;
        this.awardGroup = awardGroup;
        this.threads = threads;
        this.consumeBatchMaxSize = Math.max(1, consumeBatchMaxSize);
        this.autoStart = autoStart;
        this.stock = stock;
        this.award = award;
    }

    @PostConstruct
    public void initialize() throws Exception {
        if (autoStart) {
            start();
        }
    }

    public synchronized void start() throws Exception {
        if (stockClient != null) {
            return;
        }
        stockClient = startStockConsumer();
        try {
            awardClient = startAwardConsumer();
        } catch (Exception e) {
            stop();
            throw e;
        }
    }

    private DefaultMQPushConsumer startStockConsumer() throws Exception {
        DefaultMQPushConsumer client = baseConsumer(stockGroup, RocketMqProducer.STOCK_TOPIC);
        client.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
            List<DrawBatchEvent> mergedBatch = null;
            List<AwardStockSettlementVO> singles = null;
            try {
                for (MessageExt message : messages) {
                    String payloadType = message.getUserProperty(RocketMqProducer.PAYLOAD_TYPE_PROP);
                    if (RocketMqProducer.TYPE_DRAW_BATCH.equals(payloadType)) {
                        List<DrawBatchEvent> parsed = DrawBatchCodec.decodeDrawBatch(message.getBody());
                        if (!parsed.isEmpty()) {
                            if (mergedBatch == null) {
                                mergedBatch = new ArrayList<>(parsed.size() * messages.size());
                            }
                            mergedBatch.addAll(parsed);
                        }
                    } else {
                        if (singles == null) {
                            singles = new ArrayList<>(1);
                        }
                        singles.add(JSON.parseObject(message.getBody(), AwardStockSettlementVO.class));
                    }
                }
                if (mergedBatch != null && !mergedBatch.isEmpty()) {
                    stock.onBatchMessage(mergedBatch);
                }
                if (singles != null) {
                    for (AwardStockSettlementVO single : singles) {
                        stock.onMessage(single);
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            } catch (RuntimeException e) {
                log.error("库存消息消费失败 count:{}", messages.size(), e);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        });
        client.start();
        return client;
    }

    private DefaultMQPushConsumer startAwardConsumer() throws Exception {
        DefaultMQPushConsumer client = baseConsumer(awardGroup, RocketMqProducer.FULFILLMENT_TOPIC);
        client.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
            List<AwardFulfillmentEvent> mergedBatch = null;
            List<AwardFulfillmentEvent> singles = null;
            try {
                for (MessageExt message : messages) {
                    String payloadType = message.getUserProperty(RocketMqProducer.PAYLOAD_TYPE_PROP);
                    if (RocketMqProducer.TYPE_FULFILLMENT_BATCH.equals(payloadType)) {
                        List<AwardFulfillmentEvent> parsed = DrawBatchCodec.decodeFulfillmentBatch(message.getBody());
                        if (!parsed.isEmpty()) {
                            if (mergedBatch == null) {
                                mergedBatch = new ArrayList<>(parsed.size() * messages.size());
                            }
                            mergedBatch.addAll(parsed);
                        }
                    } else {
                        if (singles == null) {
                            singles = new ArrayList<>(1);
                        }
                        singles.add(JSON.parseObject(message.getBody(), AwardFulfillmentEvent.class));
                    }
                }
                if (mergedBatch != null && !mergedBatch.isEmpty()) {
                    award.onBatchMessage(mergedBatch);
                }
                if (singles != null) {
                    for (AwardFulfillmentEvent single : singles) {
                        award.onMessage(single);
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            } catch (RuntimeException e) {
                log.error("发奖消息消费失败 count:{}", messages.size(), e);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        });
        client.start();
        return client;
    }

    private DefaultMQPushConsumer baseConsumer(String group, String topic) throws Exception {
        DefaultMQPushConsumer client = new DefaultMQPushConsumer(group);
        client.setNamesrvAddr(nameserver);
        client.setVipChannelEnabled(false);
        client.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        client.setConsumeThreadMin(threads);
        client.setConsumeThreadMax(threads);
        client.setConsumeMessageBatchMaxSize(consumeBatchMaxSize);
        client.setPullBatchSize(64);
        client.subscribe(topic, "*");
        return client;
    }

    @PreDestroy
    public synchronized void stop() {
        if (awardClient != null) {
            awardClient.shutdown();
            awardClient = null;
        }
        if (stockClient != null) {
            stockClient.shutdown();
            stockClient = null;
        }
    }
}
