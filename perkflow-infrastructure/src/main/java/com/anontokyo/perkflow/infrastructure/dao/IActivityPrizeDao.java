package com.anontokyo.perkflow.infrastructure.dao;

import com.anontokyo.perkflow.infrastructure.po.ActivityPrize;
import com.anontokyo.perkflow.infrastructure.po.Award;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IActivityPrizeDao {

    List<ActivityPrize> queryActivityPrizeList(Long activityId);

    /** 读取活动对应的公开奖品信息。 */
    List<Award> queryPublicPrizes(Long activityId);

    /** 按批次聚合数量条件扣减奖品剩余库存。 */
    int deductStockCount(@Param("activityId") Long activityId,
                         @Param("awardId") String awardId,
                         @Param("delta") int delta);

    void insertList(List<ActivityPrize> activityPrizeList);
}
