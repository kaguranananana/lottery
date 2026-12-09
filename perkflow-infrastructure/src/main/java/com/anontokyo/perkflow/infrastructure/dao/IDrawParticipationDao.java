package com.anontokyo.perkflow.infrastructure.dao;

import com.anontokyo.perkflow.infrastructure.po.DrawParticipation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface IDrawParticipationDao {

    int insertBatchIgnore(@Param("rows") List<DrawParticipation> rows);

    List<Long> queryExistingTakeIds(@Param("takeIds") List<Long> takeIds);

    DrawParticipation queryParticipationByRequestId(DrawParticipation drawParticipation);
}
