package com.anontokyo.perkflow.domain.draw.repository;

import com.anontokyo.perkflow.domain.draw.model.snapshot.ActivityPrizeSnapshot;

/**
 * 活动奖池快照仓储（Caffeine L1 + Redis L2 两级缓存由 infrastructure 实现）。
 */
public interface IActivityPrizeRepository {

    ActivityPrizeSnapshot queryActivityPrizeSnapshot(Long activityId);
}
