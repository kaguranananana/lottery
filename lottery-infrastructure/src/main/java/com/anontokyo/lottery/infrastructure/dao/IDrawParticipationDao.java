package com.anontokyo.lottery.infrastructure.dao;

import com.anontokyo.lottery.infrastructure.po.DrawParticipation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * User take-activity DAO.
 */
@Mapper
public interface IDrawParticipationDao {
    void insert(DrawParticipation drawParticipation);
    int insertBatchIgnore(@Param("rows") List<DrawParticipation> rows);
    List<Long> queryExistingTakeIds(@Param("takeIds") List<Long> takeIds);
    DrawParticipation queryUnfinishedParticipation(DrawParticipation drawParticipation);
    DrawParticipation queryParticipationByRequestId(DrawParticipation drawParticipation);

    long databaseTimeMillis();

    Long lockTakeNowait(long takeId);

    int consumeParticipation(DrawParticipation drawParticipation);
}
