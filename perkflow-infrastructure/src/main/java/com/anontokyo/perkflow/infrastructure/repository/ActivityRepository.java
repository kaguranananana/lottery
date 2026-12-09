package com.anontokyo.perkflow.infrastructure.repository;

import com.anontokyo.perkflow.common.Constants;
import com.anontokyo.perkflow.domain.activity.model.req.PartakeReq;
import com.anontokyo.perkflow.domain.activity.model.vo.ActivityBillVO;
import com.anontokyo.perkflow.domain.activity.model.vo.ActivityPrizeVO;
import com.anontokyo.perkflow.domain.activity.model.vo.ActivityQuotaVO;
import com.anontokyo.perkflow.domain.activity.model.vo.ActivityVO;
import com.anontokyo.perkflow.domain.activity.model.vo.AlterStateVO;
import com.anontokyo.perkflow.domain.activity.model.vo.AwardVO;
import com.anontokyo.perkflow.domain.activity.model.vo.PublicActivityPrizeVO;
import com.anontokyo.perkflow.domain.activity.repository.IActivityRepository;
import com.anontokyo.perkflow.domain.draw.repository.IFastDrawGateway;
import com.anontokyo.perkflow.infrastructure.cache.CacheConfigProperties;
import com.anontokyo.perkflow.infrastructure.cache.TwoLevelCacheService;
import com.anontokyo.perkflow.infrastructure.dao.IActivityDao;
import com.anontokyo.perkflow.infrastructure.dao.IActivityPrizeDao;
import com.anontokyo.perkflow.infrastructure.dao.IAwardDao;
import com.anontokyo.perkflow.infrastructure.dao.IUserActivityQuotaDao;
import com.anontokyo.perkflow.infrastructure.po.Activity;
import com.anontokyo.perkflow.infrastructure.po.ActivityPrize;
import com.anontokyo.perkflow.infrastructure.po.Award;
import com.anontokyo.perkflow.infrastructure.po.UserActivityQuota;
import com.anontokyo.perkflow.infrastructure.utils.RedisUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Repository
public class ActivityRepository implements IActivityRepository {

    private final Logger logger = LoggerFactory.getLogger(ActivityRepository.class);

    @Resource
    private IActivityDao activityDao;

    @Resource
    private TransactionTemplate transactionTemplate;

    @Resource
    private IAwardDao awardDao;

    @Resource
    private IActivityPrizeDao activityPrizeDao;

    @Resource
    private IUserActivityQuotaDao userActivityQuotaDao;

    @Resource
    private RedisUtil redisUtil;

    @Resource
    private TwoLevelCacheService twoLevelCacheService;

    @Resource
    private CacheConfigProperties cacheConfigProperties;

    @Resource
    private IFastDrawGateway fastDrawGateway;

    @Override
    public void addActivity(ActivityVO activity) {
        Activity req = new Activity();
        BeanUtils.copyProperties(activity, req);
        activityDao.insert(req);
        twoLevelCacheService.evictActivityCache(Constants.RedisKey.KEY_PERKFLOW_CACHE_ACTIVITY(activity.getActivityId()));
    }

    @Override
    public void addAward(List<AwardVO> awardList) {
        List<Award> req = new ArrayList<>();
        for (AwardVO awardVO : awardList) {
            Award award = new Award();
            BeanUtils.copyProperties(awardVO, award);
            req.add(award);
        }
        awardDao.insertList(req);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void addActivityPrizeList(List<ActivityPrizeVO> activityPrizeList) {
        List<ActivityPrize> req = new ArrayList<>();
        Set<Long> activityIds = new HashSet<>();
        for (ActivityPrizeVO activityPrizeVO : activityPrizeList) {
            ActivityPrize activityPrize = new ActivityPrize();
            BeanUtils.copyProperties(activityPrizeVO, activityPrize);
            req.add(activityPrize);
            activityIds.add(activityPrizeVO.getActivityId());
        }
        activityPrizeDao.insertList(req);
        for (Long activityId : activityIds) {
            twoLevelCacheService.evictActivityPrizeSnapshotCache(
                    Constants.RedisKey.KEY_PERKFLOW_CACHE_ACTIVITY_PRIZE_SNAPSHOT(activityId));
        }
    }

    @Override
    public boolean alterStatus(Long activityId, Constants.ActivityState beforeState,
            Constants.ActivityState afterState) {
        if (afterState == Constants.ActivityState.RUNNING) {
            return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                Activity activity = activityDao.queryActivityForUpdate(activityId);
                if (activity == null || beforeState != Constants.ActivityState.READY
                        || !beforeState.getCode().equals(activity.getState())) {
                    return false;
                }
                Date now = new Date();
                if (activity.getBeginDateTime().after(now) || !activity.getEndDateTime().after(now)) {
                    return false;
                }
                warmupAwardStock(activity.getActivityId());
                return updateStatus(activityId, beforeState, afterState);
            }));
        }
        return updateStatus(activityId, beforeState, afterState);
    }

    private boolean updateStatus(Long activityId, Constants.ActivityState beforeState,
            Constants.ActivityState afterState) {
        AlterStateVO alterStateVO = new AlterStateVO(
                activityId,
                beforeState.getCode(),
                afterState.getCode());
        int count = activityDao.alterState(alterStateVO);
        if (count == 1) {
            twoLevelCacheService.evictActivityCache(Constants.RedisKey.KEY_PERKFLOW_CACHE_ACTIVITY(activityId));
        }
        return count == 1;
    }

    @Override
    public ActivityBillVO queryActivityBill(PartakeReq req) {
        Activity activity = twoLevelCacheService.getActivityCache(
                Constants.RedisKey.KEY_PERKFLOW_CACHE_ACTIVITY(req.getActivityId()),
                Activity.class,
                cacheConfigProperties.getActivity(),
                () -> activityDao.queryActivityById(req.getActivityId()));

        if (activity == null) {
            return null;
        }
        ActivityBillVO activityBillVO = new ActivityBillVO();
        activityBillVO.setuId(req.getuId());
        activityBillVO.setActivityId(req.getActivityId());
        activityBillVO.setBeginDateTime(activity.getBeginDateTime());
        activityBillVO.setEndDateTime(activity.getEndDateTime());
        activityBillVO.setTakeCount(activity.getTakeCount());
        activityBillVO.setState(activity.getState());
        return activityBillVO;
    }

    @Override
    public ActivityQuotaVO queryEffectiveQuota(String userId, Long activityId) {
        UserActivityQuota scope = new UserActivityQuota();
        scope.setuId(userId);
        scope.setActivityId(activityId);
        UserActivityQuota quota = userActivityQuotaDao.queryEffectiveQuota(scope);
        if (quota == null) {
            return null;
        }
        Integer redisLeft = fastDrawGateway == null ? null : fastDrawGateway.queryRemainingQuota(activityId, userId);
        int leftCount = redisLeft != null ? redisLeft : quota.getLeftCount();
        return new ActivityQuotaVO(userId, quota.getTotalCount(), leftCount);
    }

    @Override
    public List<PublicActivityPrizeVO> queryPublicPrizes(Long activityId) {
        List<Award> awards = activityPrizeDao.queryPublicPrizes(activityId);
        List<PublicActivityPrizeVO> prizes = new ArrayList<>(awards.size());
        for (Award award : awards) {
            prizes.add(new PublicActivityPrizeVO(award.getAwardId(), award.getAwardName(),
                    award.getAwardType(), award.getAwardContent()));
        }
        return prizes;
    }

    @Override
    public List<ActivityVO> scanToDoActivityList(Long id) {
        List<Activity> activityList = activityDao.scanToDoActivityList(id);
        List<ActivityVO> activityVOList = new ArrayList<>(activityList.size());
        for (Activity activity : activityList) {
            ActivityVO activityVO = new ActivityVO();
            activityVO.setId(activity.getId());
            activityVO.setActivityId(activity.getActivityId());
            activityVO.setActivityName(activity.getActivityName());
            activityVO.setBeginDateTime(activity.getBeginDateTime());
            activityVO.setEndDateTime(activity.getEndDateTime());
            activityVO.setState(activity.getState());
            activityVO.setCreator(activity.getCreator());
            activityVOList.add(activityVO);
        }
        return activityVOList;
    }

    /** 仅允许 READY 活动预热奖品；奖池投入使用后，缺失库存必须先对账。 */
    @Override
    public int warmupAwardStockForActivity(Long activityId) {
        return transactionTemplate.execute(status -> {
            Activity activity = activityDao.queryActivityForUpdate(activityId);
            if (activity == null || !Constants.ActivityState.READY.getCode().equals(activity.getState())) {
                throw new IllegalStateException("只有 READY 活动允许预热，activityId=" + activityId);
            }
            return warmupAwardStock(activity.getActivityId());
        });
    }

    private int warmupAwardStock(Long activityId) {
        List<ActivityPrize> prizes = activityPrizeDao.queryActivityPrizeList(activityId);
        if (prizes.isEmpty()) {
            throw new IllegalStateException("活动奖池不能为空，activityId=" + activityId);
        }
        int warmedKeys = 0;
        for (ActivityPrize prize : prizes) {
            String key = Constants.RedisKey.KEY_PERKFLOW_ACTIVITY_PRIZE_STOCK_COUNT(activityId, prize.getAwardId());
            warmedKeys += warmupKey(key, prize.getAwardSurplusCount());
        }
        logger.info("award stock warmup finished activityId:{} keysWarmup:{}", activityId, warmedKeys);
        return warmedKeys;
    }

    private int warmupKey(String key, Integer initialValue) {
        try {
            // SETNX 保留之前成功预热的库存，绝不以数据库值覆盖实时库存。
            return redisUtil.setIfAbsent(key, String.valueOf(initialValue)) ? 1 : 0;
        } catch (RuntimeException e) {
            logger.error("warmup stock key failed, key:{}", key, e);
            throw e;
        }
    }

    @Override
    public List<ActivityVO> queryRunningActivityList() {
        List<Activity> activityList = activityDao.queryRunningActivityList();
        List<ActivityVO> activityVOList = new ArrayList<>(activityList.size());
        for (Activity activity : activityList) {
            ActivityVO activityVO = new ActivityVO();
            activityVO.setActivityId(activity.getActivityId());
            activityVO.setActivityName(activity.getActivityName());
            activityVO.setActivityDesc(activity.getActivityDesc());
            activityVO.setBeginDateTime(activity.getBeginDateTime());
            activityVO.setEndDateTime(activity.getEndDateTime());
            activityVO.setState(activity.getState());
            activityVOList.add(activityVO);
        }
        return activityVOList;
    }
}
