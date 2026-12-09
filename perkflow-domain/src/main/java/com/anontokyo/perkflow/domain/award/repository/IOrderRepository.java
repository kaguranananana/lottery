package com.anontokyo.perkflow.domain.award.repository;

import com.anontokyo.perkflow.domain.award.model.vo.AwardFulfillmentEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.perkflow.domain.award.model.vo.DrawOrderVO;

import java.util.List;

/**
 * 中奖订单与抽奖事件的批量持久化、发奖推进及 Outbox 补偿仓储。
 */
public interface IOrderRepository {

    /**
     * 单事务批量持久化原子抽奖事件（参与记录、额度聚合扣减、库存聚合扣减、订单落库）。
     * @return 本次实际完成结算并需要触发发奖的中奖事件列表
     */
    List<AwardFulfillmentEvent> persistDrawBatch(List<DrawBatchEvent> events);

    /**
     * 单条 SQL 批量 CAS 推进订单发奖终态。
     */
    int markUserAwardGrantedBatch(List<Long> orderIds);

    /**
     * CAS 标记单笔订单发奖完成（用于发奖 Outbox 补偿单条消费）。
     * @return true 表示本次完成首次标记；false 表示此前已完成（幂等短路）
     */
    boolean markUserAwardGranted(String uId, Long orderId, String awardId);

    /**
     * 条件推进发奖事件状态：仅当实际发奖已完成时写 COMPLETE。
     */
    void updateFulfillmentEventStatus(String uId, Long orderId, Integer fulfillmentEventStatus);

    /** 扫描到期未完成的发奖 Outbox 候选订单。 */
    List<DrawOrderVO> scanFulfillmentOutbox(int limit);

    /** 条件领取到期发奖 Outbox 租约，推迟下次补偿时间。 */
    boolean claimFulfillmentOutbox(long orderId, int leaseSeconds);

    DrawOrderVO findOrder(String uId, Long orderId);

    boolean isAwardCompleted(String uId, Long orderId);

    /**
     * 按 takeId 查询中奖订单，用于 requestId 幂等回放；无订单返回 null。
     */
    DrawOrderVO queryOrderByTakeId(String uId, Long takeId);
}
