package com.anontokyo.perkflow.common;

public class Constants {

    public enum ResponseCode {
        SUCCESS("0000", "成功"),
        UN_ERROR("0001", "未知失败"),
        ILLEGAL_PARAMETER("0002", "非法参数"),
        NO_UPDATE("0004", "无可用次数"),
        LOSING_DRAW("D001", "未中奖"),
        ACTIVITY_NOT_FOUND("D010", "活动不存在");

        private final String code;
        private final String info;

        ResponseCode(String code, String info) {
            this.code = code;
            this.info = info;
        }

        public String getCode() {
            return code;
        }

        public String getInfo() {
            return info;
        }
    }

    /** 发奖处理结果状态 */
    public enum AwardState {
        SUCCESS(1, "发奖成功");

        private final Integer code;
        private final String info;

        AwardState(Integer code, String info) {
            this.code = code;
            this.info = info;
        }

        public Integer getCode() {
            return code;
        }

        public String getInfo() {
            return info;
        }
    }

    /** 奖品类型：1 文字描述、2 兑换码、3 优惠券、4 实物奖品 */
    public enum AwardType {
        DESC(1, "文字描述"),
        RedeemCodeGoods(2, "兑换码"),
        CouponGoods(3, "优惠券"),
        PhysicalGoods(4, "实物奖品");

        private final Integer code;
        private final String info;

        AwardType(Integer code, String info) {
            this.code = code;
            this.info = info;
        }

        public Integer getCode() {
            return code;
        }

        public String getInfo() {
            return info;
        }
    }

    /** 活动状态：1 草稿(DRAFT)、4 就绪(READY)、5 运行(RUNNING)、7 关闭(CLOSED) */
    public enum ActivityState {
        DRAFT(1, "草稿"),
        READY(4, "就绪"),
        RUNNING(5, "运行"),
        CLOSED(7, "关闭");

        private final Integer code;
        private final String info;

        ActivityState(Integer code, String info) {
            this.code = code;
            this.info = info;
        }

        public Integer getCode() {
            return code;
        }

        public String getInfo() {
            return info;
        }
    }

    /** 订单发奖状态：0 初始、1 完成 */
    public enum AwardFulfillmentStatus {
        INIT(0, "初始"),
        COMPLETE(1, "完成");

        private final Integer code;
        private final String info;

        AwardFulfillmentStatus(Integer code, String info) {
            this.code = code;
            this.info = info;
        }

        public Integer getCode() {
            return code;
        }

        public String getInfo() {
            return info;
        }
    }

    /** 发奖消息投递状态：0 待投递/待完成、1 消费完成 */
    public enum FulfillmentEventStatus {
        INIT(0), COMPLETE(1);

        private final Integer code;

        FulfillmentEventStatus(int code) {
            this.code = code;
        }

        public Integer getCode() {
            return code;
        }
    }

    /** 库存结算状态：1 结算完成、4 库存分歧需人工对账 */
    public enum StockSettlementEventStatus {
        COMPLETE(1), BLOCKED(4);

        private final Integer code;

        StockSettlementEventStatus(int code) {
            this.code = code;
        }

        public Integer getCode() {
            return code;
        }
    }

    public static final class RedisKey {
        private static final String PERKFLOW_ACTIVITY_PRIZE_STOCK_COUNT = "perkflow_activity_prize_stock_count_";
        private static final String PERKFLOW_CACHE_ACTIVITY = "perkflow_cache_activity_v3_";
        private static final String PERKFLOW_CACHE_ACTIVITY_PRIZE_SNAPSHOT = "perkflow_cache_activity_prize_snapshot_";
        private static final String PERKFLOW_FAST_REQ = "perkflow_fast_req_";
        private static final String PERKFLOW_FAST_QUOTA = "perkflow_fast_quota_";
        public static final String PERKFLOW_FAST_WAL = "perkflow_fast_wal";

        public static String KEY_PERKFLOW_ACTIVITY_PRIZE_STOCK_COUNT(Long activityId, String awardId) {
            return PERKFLOW_ACTIVITY_PRIZE_STOCK_COUNT + activityId + "_" + awardId;
        }

        public static String KEY_PERKFLOW_CACHE_ACTIVITY(Long activityId) {
            return PERKFLOW_CACHE_ACTIVITY + activityId;
        }

        public static String KEY_PERKFLOW_CACHE_ACTIVITY_PRIZE_SNAPSHOT(Long activityId) {
            return PERKFLOW_CACHE_ACTIVITY_PRIZE_SNAPSHOT + activityId;
        }

        public static String KEY_PERKFLOW_FAST_REQ(Long activityId) {
            return PERKFLOW_FAST_REQ + activityId;
        }

        public static String KEY_PERKFLOW_FAST_QUOTA(Long activityId) {
            return PERKFLOW_FAST_QUOTA + activityId;
        }
    }
}
