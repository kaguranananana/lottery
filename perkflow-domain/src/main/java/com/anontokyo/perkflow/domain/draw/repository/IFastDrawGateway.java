package com.anontokyo.perkflow.domain.draw.repository;

import com.anontokyo.perkflow.domain.award.model.vo.DrawBatchEvent;

import java.util.List;

/**
 * 热路径 Redis 单 Lua 批量原子决策网关：
 * 在单次 Redis 网络往返内完成整批请求的幂等判断、库存键检查、用户额度扣减、库存扣减与 WAL 登记。
 */
public interface IFastDrawGateway {

    List<FastDrawOutcome> executeBatch(List<FastDrawCommand> commands);

    void ackDispatchedWal(List<Long> takeIds);

    List<DrawBatchEvent> scanExpiredWal(long olderThanMs, int limit);

    Integer queryRemainingQuota(Long activityId, String uId);

    /** 只读查询已记录的请求结果，用于活动关闭/过期后恢复已受理的逻辑请求。 */
    FastDrawOutcome queryRecordedOutcome(Long activityId, String uId, String requestId);

    /** 只读查询尚未落库清理的 WAL 冻结快照，供订单落库前的中奖回放使用。 */
    DrawBatchEvent queryWalEvent(long takeId);

    enum OutcomeStatus {
        NEW_WIN,
        NEW_LOSE,
        REPLAY_WIN,
        REPLAY_LOSE,
        NO_QUOTA,
        MISSING_STOCK
    }

    final class FastDrawCommand {
        private final Long activityId;
        private final String uId;
        private final String requestId;
        private final int takeCount;
        private final long takeId;
        private final long orderId;
        private final long participatedAtMs;
        private final String candidateAwardId;
        private final Integer candidateAwardType;
        private final String candidateAwardName;
        private final String candidateAwardContent;

        public FastDrawCommand(Long activityId, String uId, String requestId, int takeCount,
                               long takeId, long orderId, long participatedAtMs,
                               String candidateAwardId, Integer candidateAwardType,
                               String candidateAwardName, String candidateAwardContent) {
            this.activityId = activityId;
            this.uId = uId;
            this.requestId = requestId;
            this.takeCount = takeCount;
            this.takeId = takeId;
            this.orderId = orderId;
            this.participatedAtMs = participatedAtMs;
            this.candidateAwardId = candidateAwardId;
            this.candidateAwardType = candidateAwardType;
            this.candidateAwardName = candidateAwardName;
            this.candidateAwardContent = candidateAwardContent;
        }

        public Long getActivityId() { return activityId; }
        public String getuId() { return uId; }
        public String getRequestId() { return requestId; }
        public int getTakeCount() { return takeCount; }
        public long getTakeId() { return takeId; }
        public long getOrderId() { return orderId; }
        public long getParticipatedAtMs() { return participatedAtMs; }
        public String getCandidateAwardId() { return candidateAwardId; }
        public Integer getCandidateAwardType() { return candidateAwardType; }
        public String getCandidateAwardName() { return candidateAwardName; }
        public String getCandidateAwardContent() { return candidateAwardContent; }
    }

    final class FastDrawOutcome {
        private final OutcomeStatus status;
        private final long takeId;
        private final long orderId;
        private final String awardId;

        public FastDrawOutcome(OutcomeStatus status, long takeId, long orderId, String awardId) {
            this.status = status;
            this.takeId = takeId;
            this.orderId = orderId;
            this.awardId = awardId;
        }

        public OutcomeStatus getStatus() { return status; }
        public long getTakeId() { return takeId; }
        public long getOrderId() { return orderId; }
        public String getAwardId() { return awardId; }
    }
}
