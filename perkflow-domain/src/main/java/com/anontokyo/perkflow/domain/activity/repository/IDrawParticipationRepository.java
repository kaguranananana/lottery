package com.anontokyo.perkflow.domain.activity.repository;

import com.anontokyo.perkflow.domain.activity.model.vo.DrawParticipationVO;

/**
 * 抽奖参与记录只读仓储（用于活动关闭或 Redis 过期后的 requestId 持久化回放）。
 */
public interface IDrawParticipationRepository {

    DrawParticipationVO queryParticipationByRequestId(Long activityId, String uId, String requestId);
}
