package com.anontokyo.lottery.infrastructure.dao;

import com.anontokyo.lottery.infrastructure.po.UserActivityQuota;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * @description:
 * @author：anontokyo
 * @date: 2026/1/17
 */
@Mapper
public interface IUserActivityQuotaDao {
    /**
     * 查询用户领奖次数信息
     * @param userActivityQuotaReq
     * @return
     */
    UserActivityQuota queryUserActivityQuota(UserActivityQuota userActivityQuotaReq);

    /** 读取已有额度或活动初始额度，不写入额度行。 */
    UserActivityQuota queryEffectiveQuota(UserActivityQuota scope);

    /** 在参与事务中初始化或锁定用户活动次数行。 */
    void initializeCount(UserActivityQuota userActivityQuota);

    int subtractionLeftCount(UserActivityQuota userActivityQuota);

    /** 批量聚合扣减已有用户的活动次数（纯行锁 UPDATE，无 Gap Lock）。 */
    int batchUpdateQuotaByCase(@Param("activityId") Long activityId,
                               @Param("rows") List<UserActivityQuota> rows);

    /** 仅当存在首次参与用户时初始化缺失的额度行（总次数 = 剩余次数）。 */
    int insertIgnoreInitialQuota(@Param("rows") List<UserActivityQuota> rows);

    /** 查询本批已存在的用户 ID，用于精准补扣首次参与的新建行。 */
    List<String> queryExistingUserIds(@Param("activityId") Long activityId,
                                      @Param("uIds") List<String> uIds);
}
