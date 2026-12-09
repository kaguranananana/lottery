package com.anontokyo.perkflow.test.infrastructure;

import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.infrastructure.dao.IActivityPrizeDao;
import com.anontokyo.perkflow.infrastructure.dao.IDrawOrderDao;
import com.anontokyo.perkflow.infrastructure.dao.IDrawParticipationDao;
import com.anontokyo.perkflow.infrastructure.dao.IUserActivityQuotaDao;
import com.anontokyo.perkflow.infrastructure.repository.OrderRepository;
import org.junit.Before;
import org.junit.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 验证逐条降级落库时订单冲突必须回滚并抛出，且重复参与不误落 BLOCKED。 */
public class OrderRepositoryFallbackTest {

    private IDrawOrderDao drawOrderDao;
    private IDrawParticipationDao drawParticipationDao;
    private IUserActivityQuotaDao userActivityQuotaDao;
    private IActivityPrizeDao activityPrizeDao;
    private PlatformTransactionManager txManager;
    private OrderRepository repository;

    @Before
    public void setUp() {
        drawOrderDao = mock(IDrawOrderDao.class);
        drawParticipationDao = mock(IDrawParticipationDao.class);
        userActivityQuotaDao = mock(IUserActivityQuotaDao.class);
        activityPrizeDao = mock(IActivityPrizeDao.class);
        txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());

        repository = new OrderRepository();
        ReflectionTestUtils.setField(repository, "drawOrderDao", drawOrderDao);
        ReflectionTestUtils.setField(repository, "drawParticipationDao", drawParticipationDao);
        ReflectionTestUtils.setField(repository, "userActivityQuotaDao", userActivityQuotaDao);
        ReflectionTestUtils.setField(repository, "activityPrizeDao", activityPrizeDao);
        ReflectionTestUtils.setField(repository, "transactionTemplate", new TransactionTemplate(txManager));
    }

    @Test
    public void orderIdCollisionInPerEventFallbackRollsBackInsteadOfCommittingStockDeduction() {
        DrawBatchEvent win = winEvent(101L, 9001L);
        when(drawParticipationDao.insertBatchIgnore(anyList())).thenReturn(1);
        when(userActivityQuotaDao.batchUpdateQuotaByCase(eq(100001L), anyList())).thenReturn(1);
        when(activityPrizeDao.deductStockCount(100001L, "award-1", 1)).thenReturn(1);
        when(drawOrderDao.insertSettled(any())).thenThrow(new DuplicateKeyException("uk_order_id collision"));

        assertThrows(DuplicateKeyException.class, () ->
                ReflectionTestUtils.invokeMethod(repository, "persistDrawEventsIndividually",
                        Collections.singletonList(win)));

        verify(txManager, times(1)).rollback(any(TransactionStatus.class));
        verify(txManager, never()).commit(any(TransactionStatus.class));
    }

    @Test
    public void duplicateParticipationInPerEventFallbackDoesNotWriteBlockedOrder() {
        DrawBatchEvent duplicateWin = winEvent(102L, 9002L);
        when(drawParticipationDao.insertBatchIgnore(anyList())).thenReturn(0);

        @SuppressWarnings("unchecked")
        List<AwardFulfillmentEvent> result = (List<AwardFulfillmentEvent>) ReflectionTestUtils.invokeMethod(
                repository, "persistDrawEventsIndividually", Collections.singletonList(duplicateWin));

        assertTrue(result.isEmpty());
        verify(activityPrizeDao, never()).deductStockCount(anyLong(), anyString(), anyInt());
        verify(drawOrderDao, never()).insertSettled(any());
    }

    @Test
    public void duplicateBlockedFallbackSkipsOrderWriteWhenTakeAlreadyExists() {
        DrawBatchEvent duplicateBlocked = winEvent(103L, 9003L);
        when(drawParticipationDao.insertBatchIgnore(anyList())).thenReturn(0);

        ReflectionTestUtils.invokeMethod(repository, "persistBlockedOrderIfMissing", duplicateBlocked);

        verify(userActivityQuotaDao, never()).batchUpdateQuotaByCase(anyLong(), anyList());
        verify(drawOrderDao, never()).insertSettled(any());
    }

    private static DrawBatchEvent winEvent(long takeId, long orderId) {
        DrawBatchEvent e = new DrawBatchEvent();
        e.setActivityId(100001L);
        e.setuId("u1");
        e.setRequestId("req-" + takeId);
        e.setTakeCount(10);
        e.setTakeId(takeId);
        e.setOrderId(orderId);
        e.setParticipatedAtMs(1700000000000L);
        e.setWin(true);
        e.setAwardId("award-1");
        e.setAwardType(3);
        e.setAwardName("优惠券");
        e.setAwardContent("CODE-1");
        return e;
    }
}
