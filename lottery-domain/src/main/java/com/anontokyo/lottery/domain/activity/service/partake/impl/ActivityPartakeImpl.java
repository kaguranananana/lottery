package com.anontokyo.lottery.domain.activity.service.partake.impl;

import com.anontokyo.lottery.common.Constants;
import com.anontokyo.lottery.common.Result;
import com.anontokyo.lottery.domain.activity.model.req.PartakeReq;
import com.anontokyo.lottery.domain.activity.model.res.PartakeResult;
import com.anontokyo.lottery.domain.activity.model.vo.ActivityBillVO;
import com.anontokyo.lottery.domain.activity.model.vo.DrawParticipationVO;
import com.anontokyo.lottery.domain.activity.repository.IActivityRepository;
import com.anontokyo.lottery.domain.activity.repository.IDrawParticipationRepository;
import com.anontokyo.lottery.domain.activity.service.partake.IActivityPartake;
import com.anontokyo.lottery.domain.support.ids.IdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

/**
 * 活动参与服务：校验活动状态与有效期，在 TX1 本地事务中扣减个人次数并创建参与记录。
 */
@Service
public class ActivityPartakeImpl implements IActivityPartake {

    private final Logger logger = LoggerFactory.getLogger(ActivityPartakeImpl.class);

    @Resource
    private IActivityRepository activityRepository;

    @Resource
    private IDrawParticipationRepository drawParticipationRepository;

    @Resource
    private IdGenerator idGenerator;

    @Override
    public PartakeResult doPartake(PartakeReq req) {
        if (req.getRequestId() == null || req.getRequestId().trim().isEmpty()) {
            return new PartakeResult(Constants.ResponseCode.ILLEGAL_PARAMETER.getCode(),
                    Constants.ResponseCode.ILLEGAL_PARAMETER.getInfo());
        }
        // 每次创建前查询数据库，缓存失效不等于没有未完成记录。
        DrawParticipationVO unfinished = drawParticipationRepository.queryUnfinishedParticipation(
                req.getActivityId(), req.getuId());
        if (unfinished != null) {
            return resolveUnfinishedTake(req, unfinished);
        }

        ActivityBillVO bill = activityRepository.queryActivityBill(req);
        if (bill == null) {
            return buildPartakeResult(null, Constants.ResponseCode.ACTIVITY_NOT_FOUND);
        }
        Result checkResult = checkActivityBill(req, bill);
        if (!Constants.ResponseCode.SUCCESS.getCode().equals(checkResult.getCode())) {
            return new PartakeResult(checkResult.getCode(), checkResult.getInfo());
        }

        Long takeId = idGenerator.nextId();
        // TX1 同时扣减次数并创建参与记录；失败由同一数据库事务回滚。
        Constants.ResponseCode grabCode = drawParticipationRepository.takeParticipation(
                bill, req.getParticipatedAt(), takeId, req.getRequestId());
        if (grabCode != Constants.ResponseCode.SUCCESS) {
            if (grabCode == Constants.ResponseCode.INDEX_DUP || grabCode == Constants.ResponseCode.NO_UPDATE) {
                DrawParticipationVO concurrent = drawParticipationRepository.queryUnfinishedParticipation(
                        req.getActivityId(), req.getuId());
                if (concurrent != null) {
                    // 唯一约束竞争失败后也必须核对归属，不能把 A 交给 B。
                    return resolveUnfinishedTake(req, concurrent);
                }
            }
            return new PartakeResult(grabCode.getCode(), grabCode.getInfo());
        }

        return buildPartakeResult(takeId, Constants.ResponseCode.SUCCESS);
    }

    @Override
    public Result consumeTakeActivity(String uId, Long activityId, Long takeId) {
        Constants.ResponseCode code = drawParticipationRepository.consumeTake(uId, activityId, takeId);
        if (code != Constants.ResponseCode.SUCCESS) {
            logger.error("consume take activity failed activityId:{} uId:{} takeId:{}", activityId, uId, takeId);
            return Result.buildResult(code);
        }
        return Result.buildSuccessResult();
    }

    private Result checkActivityBill(PartakeReq partake, ActivityBillVO bill) {
        if (!Constants.ActivityState.RUNNING.getCode().equals(bill.getState())) {
            logger.warn("activity unavailable state:{}", bill.getState());
            return Result.buildResult(Constants.ResponseCode.UN_ERROR, "activity unavailable");
        }
        if (bill.getBeginDateTime().after(partake.getParticipatedAt())
                || bill.getEndDateTime().before(partake.getParticipatedAt())) {
            logger.warn("activity not in valid time range begin:{} end:{}", bill.getBeginDateTime(), bill.getEndDateTime());
            return Result.buildResult(Constants.ResponseCode.UN_ERROR, "activity not in valid time range");
        }
        return Result.buildSuccessResult();
    }

    private PartakeResult resolveUnfinishedTake(PartakeReq req, DrawParticipationVO take) {
        // 无归属历史记录不能自动绑定到新请求，保留机会并显式要求核查。
        if (take.getRequestId() == null || take.getRequestId().trim().isEmpty()
                || !Constants.TaskState.NO_USED.getCode().equals(take.getState())) {
            return new PartakeResult(Constants.ResponseCode.TAKE_STATE_ERROR.getCode(),
                    Constants.ResponseCode.TAKE_STATE_ERROR.getInfo());
        }
        if (req.getRequestId().equals(take.getRequestId())) {
            return buildPartakeResult(take.getTakeId(), Constants.ResponseCode.NOT_CONSUMED_TAKE);
        }
        // 新请求只取得原请求号用于恢复，不取得 take 的消费资格。
        PartakeResult result = new PartakeResult(Constants.ResponseCode.UNFINISHED_DRAW.getCode(),
                Constants.ResponseCode.UNFINISHED_DRAW.getInfo());
        result.setPendingRequestId(take.getRequestId());
        return result;
    }

    private PartakeResult buildPartakeResult(Long takeId, Constants.ResponseCode code) {
        PartakeResult partakeResult = new PartakeResult(code.getCode(), code.getInfo());
        partakeResult.setTakeId(takeId);
        return partakeResult;
    }
}
