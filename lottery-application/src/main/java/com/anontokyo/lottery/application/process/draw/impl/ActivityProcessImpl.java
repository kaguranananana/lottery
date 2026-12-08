package com.anontokyo.lottery.application.process.draw.impl;

import com.anontokyo.lottery.application.process.draw.IActivityDrawProcess;
import com.anontokyo.lottery.application.process.draw.req.DrawProcessReq;
import com.anontokyo.lottery.application.process.draw.res.DrawProcessResult;
import com.anontokyo.lottery.common.Constants;
import com.anontokyo.lottery.domain.activity.model.req.PartakeReq;
import com.anontokyo.lottery.domain.activity.model.vo.ActivityBillVO;
import com.anontokyo.lottery.domain.activity.model.vo.ActivityVO;
import com.anontokyo.lottery.domain.activity.model.vo.DrawParticipationVO;
import com.anontokyo.lottery.domain.activity.repository.IActivityRepository;
import com.anontokyo.lottery.domain.activity.repository.IDrawParticipationRepository;
import com.anontokyo.lottery.domain.award.model.vo.DrawBatchEvent;
import com.anontokyo.lottery.domain.award.model.vo.DrawOrderVO;
import com.anontokyo.lottery.domain.award.repository.IOrderRepository;
import com.anontokyo.lottery.domain.draw.model.snapshot.ActivityPrizeSnapshot;
import com.anontokyo.lottery.domain.draw.model.vo.AwardBriefVO;
import com.anontokyo.lottery.domain.draw.model.vo.DrawAwardInfo;
import com.anontokyo.lottery.domain.draw.repository.IActivityPrizeRepository;
import com.anontokyo.lottery.domain.draw.repository.IFastDrawGateway;
import com.anontokyo.lottery.domain.draw.repository.IFastDrawGateway.FastDrawCommand;
import com.anontokyo.lottery.domain.draw.repository.IFastDrawGateway.FastDrawOutcome;
import com.anontokyo.lottery.domain.draw.repository.IFastDrawGateway.OutcomeStatus;
import com.anontokyo.lottery.domain.draw.service.draw.WeightedRandomSelector;
import com.anontokyo.lottery.domain.support.ids.IdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CompletionException;

/**
 * 抽奖主流程编排（热路径零同步 MySQL IO）：
 * 内存读活动与奖池快照 -> 内存加权随机采样 -> Group Commit 批量单 Lua 原子决策与异步微批持久化。
 * 活动结束/关闭后的原 requestId 重试仍可回放已受理结果；已落库中奖回放返回冻结订单快照与真实发奖时间。
 */
@Service
public class ActivityProcessImpl implements IActivityDrawProcess {

    private final Logger logger = LoggerFactory.getLogger(ActivityProcessImpl.class);

    @Resource
    private IActivityRepository activityRepository;

    @Resource
    private IActivityPrizeRepository activityPrizeRepository;

    @Resource
    private IDrawParticipationRepository drawParticipationRepository;

    @Resource
    private IOrderRepository orderRepository;

    @Resource
    private IFastDrawGateway fastDrawGateway;

    @Resource
    private IdGenerator idGenerator;

    @Resource
    private DrawBatchCoordinator drawBatchCoordinator;

    @Override
    public DrawProcessResult doDrawProcess(DrawProcessReq req) {
        if (req.getRequestId() == null || req.getRequestId().trim().isEmpty()) {
            return new DrawProcessResult(Constants.ResponseCode.ILLEGAL_PARAMETER.getCode(),
                    Constants.ResponseCode.ILLEGAL_PARAMETER.getInfo());
        }

        long nowMs = System.currentTimeMillis();
        Date now = new Date(nowMs);

        ActivityBillVO bill = activityRepository.queryActivityBill(
                new PartakeReq(req.getuId(), req.getActivityId(), req.getRequestId()));
        if (bill == null) {
            return new DrawProcessResult(Constants.ResponseCode.ACTIVITY_NOT_FOUND.getCode(),
                    Constants.ResponseCode.ACTIVITY_NOT_FOUND.getInfo());
        }
        if (!Constants.ActivityState.RUNNING.getCode().equals(bill.getState())
                || bill.getBeginDateTime().after(now)
                || bill.getEndDateTime().before(now)) {
            // 活动有效期仅约束新抽奖；已受理的逻辑请求在活动关闭/结束后仍允许按原 requestId 恢复结果。
            DrawProcessResult replayed = tryReplayExistingRequest(req);
            if (replayed != null) {
                return replayed;
            }
            logger.warn("activity unavailable activityId:{} state:{}", req.getActivityId(), bill.getState());
            return new DrawProcessResult(Constants.ResponseCode.UN_ERROR.getCode(), "activity unavailable");
        }

        ActivityPrizeSnapshot snapshot = activityPrizeRepository.queryActivityPrizeSnapshot(req.getActivityId());
        String candidateAwardId = WeightedRandomSelector.select(snapshot);
        AwardBriefVO candidateAward = candidateAwardId == null ? null : snapshot.getAwardInfos().get(candidateAwardId);

        long takeId = idGenerator.nextId();
        long orderId = candidateAward == null ? 0L : idGenerator.nextId();

        FastDrawCommand command = new FastDrawCommand(
                req.getActivityId(),
                req.getuId(),
                req.getRequestId(),
                bill.getTakeCount(),
                takeId,
                orderId,
                nowMs,
                candidateAward == null ? null : candidateAwardId,
                candidateAward == null ? null : candidateAward.getAwardType(),
                candidateAward == null ? null : candidateAward.getAwardName(),
                candidateAward == null ? null : candidateAward.getAwardContent());

        FastDrawOutcome outcome;
        try {
            outcome = drawBatchCoordinator.submit(command).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException) {
                throw (RuntimeException) e.getCause();
            }
            throw new IllegalStateException("抽奖批处理执行失败", e.getCause());
        }

        return buildOutcomeResult(req, snapshot, candidateAwardId, outcome);
    }

    private DrawProcessResult buildOutcomeResult(DrawProcessReq req, ActivityPrizeSnapshot snapshot,
                                                 String candidateAwardId, FastDrawOutcome outcome) {
        OutcomeStatus status = outcome.getStatus();
        if (status == OutcomeStatus.MISSING_STOCK) {
            throw new IllegalStateException("库存 Key 不存在，activityId=" + req.getActivityId()
                    + " awardId=" + candidateAwardId);
        }
        if (status == OutcomeStatus.NO_QUOTA) {
            return new DrawProcessResult(Constants.ResponseCode.NO_UPDATE.getCode(),
                    Constants.ResponseCode.NO_UPDATE.getInfo());
        }
        if (status == OutcomeStatus.NEW_LOSE || status == OutcomeStatus.REPLAY_LOSE) {
            DrawProcessResult result = new DrawProcessResult(Constants.ResponseCode.LOSING_DRAW.getCode(),
                    Constants.ResponseCode.LOSING_DRAW.getInfo());
            result.setTakeId(outcome.getTakeId());
            return result;
        }

        // NEW_WIN 走零 DB 热路径；REPLAY_WIN 优先读取已落库订单的冻结快照与真实发奖时间。
        DrawAwardInfo awardInfo = status == OutcomeStatus.REPLAY_WIN
                ? resolveReplayAwardInfo(req, snapshot, outcome)
                : resolveSnapshotAwardInfo(snapshot, outcome.getAwardId());
        DrawProcessResult result = new DrawProcessResult(Constants.ResponseCode.SUCCESS.getCode(),
                Constants.ResponseCode.SUCCESS.getInfo(), awardInfo);
        result.setTakeId(outcome.getTakeId());
        result.setOrderId(outcome.getOrderId());
        return result;
    }

    private DrawProcessResult tryReplayExistingRequest(DrawProcessReq req) {
        if (fastDrawGateway != null) {
            FastDrawOutcome recorded = fastDrawGateway.queryRecordedOutcome(
                    req.getActivityId(), req.getuId(), req.getRequestId());
            if (recorded != null) {
                ActivityPrizeSnapshot snapshot =
                        activityPrizeRepository.queryActivityPrizeSnapshot(req.getActivityId());
                return buildOutcomeResult(req, snapshot, recorded.getAwardId(), recorded);
            }
        }
        if (drawParticipationRepository != null) {
            DrawParticipationVO existing = drawParticipationRepository.queryParticipationByRequestId(
                    req.getActivityId(), req.getuId(), req.getRequestId());
            if (existing != null && Constants.TaskState.USED.getCode().equals(existing.getState())) {
                DrawOrderVO order = orderRepository.queryOrderByTakeId(req.getuId(), existing.getTakeId());
                if (order == null) {
                    DrawProcessResult result = new DrawProcessResult(Constants.ResponseCode.LOSING_DRAW.getCode(),
                            Constants.ResponseCode.LOSING_DRAW.getInfo());
                    result.setTakeId(existing.getTakeId());
                    return result;
                }
                DrawAwardInfo info = new DrawAwardInfo(order.getAwardId(), order.getAwardType(),
                        order.getAwardName(), order.getAwardContent());
                info.setFulfilledAt(order.getFulfilledAt());
                DrawProcessResult result = new DrawProcessResult(Constants.ResponseCode.SUCCESS.getCode(),
                        Constants.ResponseCode.SUCCESS.getInfo(), info);
                result.setTakeId(existing.getTakeId());
                result.setOrderId(order.getOrderId());
                return result;
            }
        }
        return null;
    }

    private DrawAwardInfo resolveReplayAwardInfo(DrawProcessReq req, ActivityPrizeSnapshot snapshot,
                                                 FastDrawOutcome outcome) {
        // 先预读 WAL 冻结快照再查 MySQL，避免消费者在两次读取间隙提交并删除 WAL 时丢失冻结快照。
        DrawBatchEvent wal = fastDrawGateway == null ? null : fastDrawGateway.queryWalEvent(outcome.getTakeId());
        DrawOrderVO order = orderRepository.queryOrderByTakeId(req.getuId(), outcome.getTakeId());
        if (order != null) {
            DrawAwardInfo info = new DrawAwardInfo(order.getAwardId(), order.getAwardType(),
                    order.getAwardName(), order.getAwardContent());
            info.setFulfilledAt(order.getFulfilledAt());
            return info;
        }
        if (wal != null && wal.isWin()) {
            return new DrawAwardInfo(wal.getAwardId(), wal.getAwardType(),
                    wal.getAwardName(), wal.getAwardContent());
        }
        return resolveSnapshotAwardInfo(snapshot, outcome.getAwardId());
    }

    private DrawAwardInfo resolveSnapshotAwardInfo(ActivityPrizeSnapshot snapshot, String awardId) {
        if (snapshot != null && snapshot.getAwardInfos() != null && awardId != null) {
            AwardBriefVO brief = snapshot.getAwardInfos().get(awardId);
            if (brief != null) {
                return new DrawAwardInfo(awardId, brief.getAwardType(),
                        brief.getAwardName(), brief.getAwardContent());
            }
        }
        return new DrawAwardInfo(awardId, null, null, null);
    }

    @Override
    public List<ActivityVO> queryRunningActivityList() {
        return activityRepository.queryRunningActivityList();
    }
}
