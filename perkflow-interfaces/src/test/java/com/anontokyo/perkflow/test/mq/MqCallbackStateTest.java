package com.anontokyo.perkflow.test.mq;

import com.alibaba.fastjson.JSON;
import com.anontokyo.perkflow.application.mq.consumer.AwardFulfillmentListener;
import com.anontokyo.perkflow.application.mq.consumer.StockSettlementListener;
import com.anontokyo.perkflow.application.mq.producer.OutboxDispatcher;
import com.anontokyo.perkflow.application.mq.producer.RocketMqProducer;
import com.anontokyo.perkflow.application.worker.PerkFlowScheduledTasks;
import com.anontokyo.perkflow.common.Constants.AwardState;
import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO;
import com.anontokyo.perkflow.domain.award.repository.IOrderRepository;
import com.anontokyo.perkflow.domain.award.service.fulfillment.AwardFulfillmentHandler;
import com.anontokyo.perkflow.domain.award.service.fulfillment.AwardFulfillmentResult;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import org.junit.After;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class MqCallbackStateTest {
    private final IOrderRepository orders = mock(IOrderRepository.class);
    private final RocketMqProducer producer = mock(RocketMqProducer.class);
    private final OutboxDispatcher outbox = new OutboxDispatcher(orders, producer, 1, 4, 4);

    @After
    public void shutdown() {
        outbox.close();
    }

    @Test
    public void fulfillmentPayloadDropsUnknownLegacyFields() {
        AwardFulfillmentEvent award = JSON.parseObject(
                "{\"uId\":\"mq-test\",\"orderId\":7,\"grantDate\":1893456000000}", AwardFulfillmentEvent.class);
        assertEquals(Long.valueOf(7L), award.getOrderId());
        assertEquals("mq-test", award.getuId());
        assertFalse(JSON.parseObject(JSON.toJSONString(award)).containsKey("grantDate"));
    }

    @Test
    public void fulfillmentCompensationSendsOnlyAfterClaim() {
        DrawOrderVO candidate = order(1, 0, 0);
        when(orders.scanFulfillmentOutbox(4)).thenReturn(Collections.singletonList(candidate));
        when(orders.claimFulfillmentOutbox(1L, 45)).thenReturn(true);
        outbox.recoverFulfillment();
        verify(producer, timeout(2000)).sendAwardFulfillment(any());
    }

    @Test
    public void fulfillmentConsumerWritesBeforeReturning() {
        when(orders.findOrder("mq-test", 1L)).thenReturn(order(1, 0, 0));
        AwardFulfillmentHandler handler = mock(AwardFulfillmentHandler.class);
        when(handler.supportType()).thenReturn(3);
        when(handler.fulfill(any())).thenReturn(new AwardFulfillmentResult("mq-test", AwardState.SUCCESS, "成功", true));
        awardListener(handler).onMessage(fulfillmentRecord(1L, 3));
        verify(handler).fulfill(any());
    }

    @Test
    public void batchFulfillmentConsumerValidatesTypesAndUpdatesInOneSql() {
        AwardFulfillmentHandler handler = mock(AwardFulfillmentHandler.class);
        when(handler.supportType()).thenReturn(3);
        AwardFulfillmentListener listener = awardListener(handler);

        listener.onBatchMessage(Arrays.asList(fulfillmentRecord(10L, 3), fulfillmentRecord(20L, 3)));
        verify(orders).markUserAwardGrantedBatch(Arrays.asList(10L, 20L));

        assertThrows(IllegalStateException.class,
                () -> listener.onBatchMessage(Collections.singletonList(fulfillmentRecord(30L, 99))));
    }

    @Test
    public void duplicateGrantedInvoiceRepairsHistoricalMqBeforeReturning() {
        when(orders.findOrder("mq-test", 1L)).thenReturn(order(1, 1, 0));
        AwardFulfillmentHandler handler = mock(AwardFulfillmentHandler.class);
        awardListener(handler).onMessage(fulfillmentRecord(1L, 3));
        verify(orders).updateFulfillmentEventStatus("mq-test", 1L, 1);
        verify(handler, never()).fulfill(any());
    }

    @Test
    public void grantSqlErrorPropagates() {
        when(orders.findOrder("mq-test", 1L)).thenReturn(order(1, 0, 0));
        AwardFulfillmentHandler handler = mock(AwardFulfillmentHandler.class);
        when(handler.supportType()).thenReturn(3);
        when(handler.fulfill(any())).thenThrow(new IllegalStateException("DB unavailable"));
        assertThrows(IllegalStateException.class,
                () -> awardListener(handler).onMessage(fulfillmentRecord(1L, 3)));
    }

    @Test
    public void batchStockListenerAcksWalOnlyAfterDbCommit() {
        IFastDrawGateway walGateway = mock(IFastDrawGateway.class);
        StockSettlementListener listener = stockListener(walGateway);

        DrawBatchEvent event = new DrawBatchEvent();
        event.setTakeId(88L);
        event.setOrderId(99L);
        event.setWin(true);

        when(orders.persistDrawBatch(anyList())).thenThrow(new IllegalStateException("MySQL down"));
        assertThrows(IllegalStateException.class, () -> listener.onBatchMessage(Collections.singletonList(event)));
        verify(walGateway, never()).ackDispatchedWal(anyList());

        reset(orders);
        when(orders.persistDrawBatch(anyList())).thenReturn(Collections.singletonList(fulfillmentRecord(99L, 3)));
        listener.onBatchMessage(Collections.singletonList(event));
        verify(walGateway, times(1)).ackDispatchedWal(Collections.singletonList(88L));
        verify(producer, timeout(2000)).sendAwardFulfillmentBatch(anyList());
    }

    @Test
    public void scheduledWalRecoveryReDispatchesExpiredEventsWithoutPreDeletingWal() {
        IFastDrawGateway walGateway = mock(IFastDrawGateway.class);
        DrawBatchEvent expired = new DrawBatchEvent();
        expired.setTakeId(55L);
        expired.setWin(true);
        when(walGateway.scanExpiredWal(anyLong(), eq(256))).thenReturn(Collections.singletonList(expired));

        PerkFlowScheduledTasks tasks = new PerkFlowScheduledTasks(null, null, outbox, walGateway, producer);
        tasks.recoverFastDrawWal();

        verify(producer).sendDrawBatch(Collections.singletonList(expired));
        verify(walGateway, never()).ackDispatchedWal(anyList());
    }

    private AwardFulfillmentListener awardListener(AwardFulfillmentHandler handler) {
        AwardFulfillmentListener listener = new AwardFulfillmentListener();
        ReflectionTestUtils.setField(listener, "orderRepository", orders);
        ReflectionTestUtils.setField(listener, "fulfillmentHandlers", Collections.singletonList(handler));
        listener.initRegistry();
        return listener;
    }

    private StockSettlementListener stockListener(IFastDrawGateway walGateway) {
        StockSettlementListener listener = new StockSettlementListener();
        ReflectionTestUtils.setField(listener, "orderRepository", orders);
        ReflectionTestUtils.setField(listener, "outbox", outbox);
        ReflectionTestUtils.setField(listener, "fastDrawGateway", walGateway);
        return listener;
    }

    private AwardFulfillmentEvent fulfillmentRecord(long orderId, int awardType) {
        AwardFulfillmentEvent event = new AwardFulfillmentEvent();
        event.setuId("mq-test");
        event.setOrderId(orderId);
        event.setAwardType(awardType);
        return event;
    }

    private DrawOrderVO order(int stock, int award, int fulfillment) {
        DrawOrderVO order = new DrawOrderVO();
        order.setOrderId(1L);
        order.setuId("mq-test");
        order.setAwardType(3);
        order.setStockSettlementEventStatus(stock);
        order.setAwardFulfillmentStatus(award);
        order.setFulfillmentEventStatus(fulfillment);
        return order;
    }
}
