package com.anontokyo.perkflow.infrastructure.repository;

import com.anontokyo.perkflow.common.Constants;
import com.anontokyo.perkflow.domain.draw.model.snapshot.ActivityPrizeSnapshot;
import com.anontokyo.perkflow.domain.draw.model.vo.ActivityPrizeBriefVO;
import com.anontokyo.perkflow.domain.draw.model.vo.AwardBriefVO;
import com.anontokyo.perkflow.domain.draw.repository.IActivityPrizeRepository;
import com.anontokyo.perkflow.domain.draw.service.snapshot.ActivityPrizeSnapshotFactory;
import com.anontokyo.perkflow.infrastructure.cache.TwoLevelCacheService;
import com.anontokyo.perkflow.infrastructure.dao.IActivityPrizeDao;
import com.anontokyo.perkflow.infrastructure.dao.IAwardDao;
import com.anontokyo.perkflow.infrastructure.po.ActivityPrize;
import com.anontokyo.perkflow.infrastructure.po.Award;
import org.springframework.stereotype.Repository;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;

@Repository
public class ActivityPrizeRepository implements IActivityPrizeRepository {

    @Resource
    private IActivityPrizeDao activityPrizeDao;

    @Resource
    private IAwardDao awardDao;

    @Resource
    private TwoLevelCacheService twoLevelCacheService;

    private final ActivityPrizeSnapshotFactory snapshotFactory = new ActivityPrizeSnapshotFactory();

    @Override
    public ActivityPrizeSnapshot queryActivityPrizeSnapshot(Long activityId) {
        return twoLevelCacheService.getActivityPrizeSnapshotCache(
                Constants.RedisKey.KEY_PERKFLOW_CACHE_ACTIVITY_PRIZE_SNAPSHOT(activityId),
                ActivityPrizeSnapshot.class,
                () -> buildSnapshotFromDb(activityId));
    }

    private ActivityPrizeSnapshot buildSnapshotFromDb(Long activityId) {
        List<ActivityPrize> details = activityPrizeDao.queryActivityPrizeList(activityId);
        return snapshotFactory.build(activityId, toActivityPrizeVOList(details), this::queryAwardInfoFromDb);
    }

    private AwardBriefVO queryAwardInfoFromDb(String awardId) {
        return toAwardVO(awardDao.queryAwardInfo(awardId));
    }

    private List<ActivityPrizeBriefVO> toActivityPrizeVOList(List<ActivityPrize> list) {
        if (list == null || list.isEmpty()) {
            return new ArrayList<>();
        }
        List<ActivityPrizeBriefVO> voList = new ArrayList<>(list.size());
        for (ActivityPrize detail : list) {
            ActivityPrizeBriefVO vo = new ActivityPrizeBriefVO();
            vo.setId(detail.getId());
            vo.setActivityId(detail.getActivityId());
            vo.setAwardId(detail.getAwardId());
            vo.setAwardCount(detail.getAwardCount());
            vo.setAwardRate(detail.getAwardRate());
            voList.add(vo);
        }
        return voList;
    }

    private AwardBriefVO toAwardVO(Award award) {
        if (award == null) {
            return null;
        }
        AwardBriefVO vo = new AwardBriefVO();
        vo.setId(award.getId());
        vo.setAwardId(award.getAwardId());
        vo.setAwardType(award.getAwardType());
        vo.setAwardName(award.getAwardName());
        vo.setAwardContent(award.getAwardContent());
        return vo;
    }
}
