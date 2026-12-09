package com.anontokyo.perkflow.application.mq.producer;

import com.alibaba.fastjson.JSON;
import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchCodec;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * RocketMQ 生产者：负责投递批量抽奖落库事件、批量发奖事件及单条发奖补偿事件。
 */
@Component
public class RocketMqProducer {
    public static final String STOCK_TOPIC = "perkflow_stock_transaction";
    public static final String FULFILLMENT_TOPIC = "perkflow_award_fulfillment";
    public static final String PAYLOAD_TYPE_PROP = "perkflowPayloadType";
    public static final String TYPE_DRAW_BATCH = "DRAW_BATCH";
    public static final String TYPE_FULFILLMENT_BATCH = "FULFILLMENT_BATCH";

    private final DefaultMQProducer client;

    public RocketMqProducer(
            @Value("${perkflow.rocketmq.nameserver}") String nameserver,
            @Value("${perkflow.rocketmq.producer-group:perkflow-order-tx}") String group,
            @Value("${perkflow.rocketmq.send-timeout-ms:1500}") int sendTimeout) {
        this.client = new DefaultMQProducer(group);
        client.setNamesrvAddr(nameserver);
        client.setTopics(Arrays.asList(STOCK_TOPIC, FULFILLMENT_TOPIC));
        client.setSendMsgTimeout(sendTimeout);
        client.setVipChannelEnabled(false);
        client.setRetryTimesWhenSendFailed(0);
    }

    @PostConstruct
    public void start() throws Exception {
        client.start();
    }

    @PreDestroy
    public void stop() {
        client.shutdown();
    }

    /** 批量投递原子抽奖落库事件，整批共享一次 Broker 刷盘确认。 */
    public void sendDrawBatch(List<DrawBatchEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        String key = Long.toString(events.get(0).getTakeId());
        Message message = new Message(STOCK_TOPIC, null, key, DrawBatchCodec.encodeDrawBatch(events));
        message.putUserProperty(PAYLOAD_TYPE_PROP, TYPE_DRAW_BATCH);
        try {
            requireStored(client.send(message));
        } catch (Exception e) {
            throw new IllegalStateException("批量抽奖消息发送失败，size=" + events.size() + " firstTakeId=" + key, e);
        }
    }

    /** 批量投递发奖事件，单条消息承载整批中奖订单。 */
    public void sendAwardFulfillmentBatch(List<AwardFulfillmentEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        String key = Long.toString(events.get(0).getOrderId());
        Message message = new Message(FULFILLMENT_TOPIC, null, key, DrawBatchCodec.encodeFulfillmentBatch(events));
        message.putUserProperty(PAYLOAD_TYPE_PROP, TYPE_FULFILLMENT_BATCH);
        try {
            requireStored(client.send(message));
        } catch (Exception e) {
            throw new IllegalStateException("批量发奖消息发送失败，size=" + events.size() + " firstOrderId=" + key, e);
        }
    }

    /** 单条发奖事件投递（用于发奖 Outbox 定时补偿）。 */
    public void sendAwardFulfillment(AwardFulfillmentEvent event) {
        try {
            byte[] body = JSON.toJSONString(event).getBytes(StandardCharsets.UTF_8);
            requireStored(client.send(new Message(FULFILLMENT_TOPIC, null, event.getOrderId().toString(), body)));
        } catch (Exception e) {
            throw new IllegalStateException("发奖消息发送失败，orderId=" + event.getOrderId(), e);
        }
    }

    private static void requireStored(SendResult result) {
        if (result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Broker 未确认持久化，状态=" + result.getSendStatus());
        }
    }
}
