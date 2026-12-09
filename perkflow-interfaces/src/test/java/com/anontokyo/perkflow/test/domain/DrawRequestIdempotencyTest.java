package com.anontokyo.perkflow.test.domain;

import com.anontokyo.perkflow.application.mq.producer.RocketMqProducer;
import com.anontokyo.perkflow.application.process.draw.impl.ActivityProcessImpl;
import com.anontokyo.perkflow.application.process.draw.impl.DrawBatchCoordinator;
import com.anontokyo.perkflow.application.process.draw.req.DrawProcessReq;
import com.anontokyo.perkflow.application.process.draw.res.DrawProcessResult;
import com.anontokyo.perkflow.common.Constants;
import com.anontokyo.perkflow.domain.activity.model.vo.ActivityBillVO;
import com.anontokyo.perkflow.domain.activity.repository.IActivityRepository;
import com.anontokyo.perkflow.domain.award.repository.IOrderRepository;
import com.anontokyo.perkflow.domain.draw.model.snapshot.ActivityPrizeSnapshot;
import com.anontokyo.perkflow.domain.draw.model.vo.ActivityPrizeBriefVO;
import com.anontokyo.perkflow.domain.draw.model.vo.AwardBriefVO;
import com.anontokyo.perkflow.domain.draw.repository.IActivityPrizeRepository;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway.FastDrawOutcome;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway.OutcomeStatus;
import com.anontokyo.perkflow.domain.draw.service.snapshot.ActivityPrizeSnapshotFactory;
import com.anontokyo.perkflow.domain.support.ids.IdGenerator;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 热路径原子抽奖与幂等编排单测（不依赖外部环境）。
 */
public class DrawRequestIdempotencyTest {

    private IActivityRepository activityRepository;
    private IActivityPrizeRepository activityPrizeRepository;
    private IOrderRepository orderRepository;
    private IdGenerator idGenerator;
    private IFastDrawGateway fastDrawGateway;
    private RocketMqProducer producer;
    private DrawBatchCoordinator coordinator;
    private ActivityProcessImpl process;

    @Before
    public void setUp() {
        activityRepository = mock(IActivityRepository.class);
        activityPrizeRepository = mock(IActivityPrizeRepository.class);
        orderRepository = mock(IOrderRepository.class);
        idGenerator = mock(IdGenerator.class);
        fastDrawGateway = mock(IFastDrawGateway.class);
        producer = mock(RocketMqProducer.class);

        coordinator = new DrawBatchCoordinator(fastDrawGateway, producer, 2, 16, 1, 16, 1, 256);
        coordinator.start();

        process = new ActivityProcessImpl();
        ReflectionTestUtils.setField(process, "activityRepository", activityRepository);
        ReflectionTestUtils.setField(process, "activityPrizeRepository", activityPrizeRepository);
        ReflectionTestUtils.setField(process, "orderRepository", orderRepository);
        ReflectionTestUtils.setField(process, "fastDrawGateway", fastDrawGateway);
        ReflectionTestUtils.setField(process, "idGenerator", idGenerator);
        ReflectionTestUtils.setField(process, "drawBatchCoordinator", coordinator);

        when(activityRepository.queryActivityBill(any())).thenReturn(runningBill());
        when(activityPrizeRepository.queryActivityPrizeSnapshot(100001L)).thenReturn(guaranteedWinSnapshot());
        when(idGenerator.nextId()).thenReturn(777L, 999L, 778L, 1000L);
    }

    @After
    public void tearDown() {
        coordinator.stop();
    }

    @Test
    public void firstRequestRunsAtomicLuaAndDispatchesBatch() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.NEW_WIN, 777L, 999L, "3")));

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-1"));

        assertEquals(Constants.ResponseCode.SUCCESS.getCode(), result.getCode());
        assertEquals(Long.valueOf(777L), result.getTakeId());
        assertEquals(Long.valueOf(999L), result.getOrderId());
        assertEquals("3", result.getDrawAwardInfo().getAwardId());
        verify(producer, org.mockito.Mockito.timeout(2000).times(1)).sendDrawBatch(anyList());
        verify(orderRepository, never()).queryOrderByTakeId(any(), any());
    }

    @Test
    public void replayWithSameRequestIdPrefersPersistedOrderSnapshotAndGrantTime() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.REPLAY_WIN, 777L, 999L, "3")));
        Date fulfilledAt = new Date(1700000123000L);
        com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO persisted =
                new com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO();
        persisted.setOrderId(999L);
        persisted.setAwardId("3");
        persisted.setAwardType(3);
        persisted.setAwardName("冻结旧名称");
        persisted.setAwardContent("冻结旧券码");
        persisted.setFulfilledAt(fulfilledAt);
        when(orderRepository.queryOrderByTakeId("u1", 777L)).thenReturn(persisted);

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-1"));

        assertEquals(Constants.ResponseCode.SUCCESS.getCode(), result.getCode());
        assertEquals(Long.valueOf(777L), result.getTakeId());
        assertEquals(Long.valueOf(999L), result.getOrderId());
        assertEquals("冻结旧名称", result.getDrawAwardInfo().getAwardName());
        assertEquals("冻结旧券码", result.getDrawAwardInfo().getAwardContent());
        assertEquals(fulfilledAt, result.getDrawAwardInfo().getFulfilledAt());
        verify(producer, never()).sendDrawBatch(anyList());
    }

    @Test
    public void closedActivityStillReplaysPreviouslyAcceptedRequest() {
        ActivityBillVO closed = runningBill();
        closed.setState(Constants.ActivityState.CLOSED.getCode());
        when(activityRepository.queryActivityBill(any())).thenReturn(closed);
        when(fastDrawGateway.queryRecordedOutcome(100001L, "u1", "req-accepted"))
                .thenReturn(new FastDrawOutcome(OutcomeStatus.REPLAY_WIN, 777L, 999L, "3"));

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-accepted"));

        assertEquals(Constants.ResponseCode.SUCCESS.getCode(), result.getCode());
        assertEquals(Long.valueOf(777L), result.getTakeId());
        assertEquals(Long.valueOf(999L), result.getOrderId());
        verify(fastDrawGateway, never()).executeBatch(anyList());
    }

    @Test
    public void replayBeforeDbCommitUsesFrozenWalAwardSnapshot() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.REPLAY_WIN, 777L, 999L, "3")));
        when(orderRepository.queryOrderByTakeId("u1", 777L)).thenReturn(null);
        com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent wal =
                new com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent();
        wal.setWin(true);
        wal.setAwardId("3");
        wal.setAwardType(3);
        wal.setAwardName("WAL冻结奖品名");
        wal.setAwardContent("WAL冻结券码");
        when(fastDrawGateway.queryWalEvent(777L)).thenReturn(wal);

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-pre-db"));

        assertEquals(Constants.ResponseCode.SUCCESS.getCode(), result.getCode());
        assertEquals("WAL冻结奖品名", result.getDrawAwardInfo().getAwardName());
        assertEquals("WAL冻结券码", result.getDrawAwardInfo().getAwardContent());
    }

    @Test
    public void soldOutOrLosingReturnsLosingDrawWithTakeId() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.NEW_LOSE, 777L, 0L, null)));

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-lose"));

        assertEquals(Constants.ResponseCode.LOSING_DRAW.getCode(), result.getCode());
        assertEquals(Long.valueOf(777L), result.getTakeId());
        assertNull(result.getOrderId());
        verify(producer, org.mockito.Mockito.timeout(2000).times(1)).sendDrawBatch(anyList());
    }

    @Test
    public void quotaExhaustedReturnsNoUpdateWithoutMq() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.NO_QUOTA, 0L, 0L, null)));

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-empty"));

        assertEquals(Constants.ResponseCode.NO_UPDATE.getCode(), result.getCode());
        verify(producer, never()).sendDrawBatch(anyList());
    }

    @Test
    public void missingStockKeyThrowsInsteadOfFakeSoldOut() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.MISSING_STOCK, 0L, 0L, null)));

        try {
            process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-missing"));
            fail("缺库存键必须显式抛出异常");
        } catch (IllegalStateException expected) {
            // 缺键不发 MQ，也不误判为未中奖
            verify(producer, never()).sendDrawBatch(anyList());
        }
    }

    @Test
    public void missingActivityReturnsD010WithoutTouchingRedis() {
        when(activityRepository.queryActivityBill(any())).thenReturn(null);

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 999999L, "req-404"));

        assertEquals(Constants.ResponseCode.ACTIVITY_NOT_FOUND.getCode(), result.getCode());
        verify(fastDrawGateway, never()).executeBatch(anyList());
    }

    @Test
    public void mqBatchSendFailureRetainsRedisWalForRecovery() {
        when(fastDrawGateway.executeBatch(anyList())).thenReturn(Collections.singletonList(
                new FastDrawOutcome(OutcomeStatus.NEW_WIN, 777L, 999L, "3")));
        doThrow(new IllegalStateException("broker down")).when(producer).sendDrawBatch(anyList());

        DrawProcessResult result = process.doDrawProcess(new DrawProcessReq("u1", 100001L, "req-fail"));
        assertEquals(Constants.ResponseCode.SUCCESS.getCode(), result.getCode());
        verify(producer, org.mockito.Mockito.timeout(2000).times(1)).sendDrawBatch(anyList());
        verify(fastDrawGateway, never()).ackDispatchedWal(anyList());
    }

    private ActivityBillVO runningBill() {
        ActivityBillVO bill = new ActivityBillVO();
        bill.setuId("u1");
        bill.setActivityId(100001L);
        bill.setState(Constants.ActivityState.RUNNING.getCode());
        bill.setTakeCount(10);
        bill.setBeginDateTime(new Date(System.currentTimeMillis() - 60_000));
        bill.setEndDateTime(new Date(System.currentTimeMillis() + 60_000));
        return bill;
    }

    private ActivityPrizeSnapshot guaranteedWinSnapshot() {
        ActivityPrizeBriefVO detail = new ActivityPrizeBriefVO();
        detail.setActivityId(100001L);
        detail.setAwardId("3");
        detail.setAwardCount(100);
        detail.setAwardRate(BigDecimal.ONE);
        AwardBriefVO award = new AwardBriefVO();
        award.setAwardId("3");
        award.setAwardType(3);
        award.setAwardName("优惠券");
        award.setAwardContent("30元");
        return new ActivityPrizeSnapshotFactory().build(100001L, Collections.singletonList(detail), id -> award);
    }
}
