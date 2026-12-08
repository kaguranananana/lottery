package com.anontokyo.lottery.common;

public class Constants {

    public enum ResponseCode {
        SUCCESS("0000", "成功"),
        UN_ERROR("0001", "未知失败"),
        ILLEGAL_PARAMETER("0002", "非法参数"),
        INDEX_DUP("0003", "主键冲突"),
        NO_UPDATE("0004", "SQL操作无更新"),
        AWARD_SOLD_OUT("D009", "命中奖品已售罄"),
        LOSING_DRAW("D001", "未中奖"),
        NOT_CONSUMED_TAKE("D003", "未消费活动领取记录"),
        DRAW_IN_PROGRESS("D006", "抽奖处理中，请使用原请求号重试"),
        UNFINISHED_DRAW("D007", "存在未完成抽奖，请恢复原请求"),
        TAKE_STATE_ERROR("D008", "参与记录归属或状态异常，请联系服务端核查"),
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

    /** 抽奖结果状态：0 未中奖、1 已中奖 */
    public enum DrawState {
        FAIL(0, "未中奖"),
        SUCCESS(1, "已中奖");

        private final Integer code;
        private final String info;

        DrawState(Integer code, String info) {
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

    /** 活动单使用状态：0 未使用、1 已使用 */
    public enum TaskState {
        NO_USED(0, "未使用"),
        USED(1, "已使用");

        private final Integer code;
        private final String info;

        TaskState(Integer code, String info) {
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

    /** 库存消息投递、结算事实与人工对账状态：0 待结算、1 结算完成、4 需人工核对 */
    public enum StockSettlementEventStatus {
        INIT(0), COMPLETE(1), BLOCKED(4);

        private final Integer code;

        StockSettlementEventStatus(int code) {
            this.code = code;
        }

        public Integer getCode() {
            return code;
        }
    }

    public static final class RedisKey {
        private static final String LOTTERY_ACTIVITY_PRIZE_STOCK_COUNT = "lottery_activity_prize_stock_count_";
        private static final String LOTTERY_CACHE_ACTIVITY = "lottery_cache_activity_v3_";
        private static final String LOTTERY_CACHE_ACTIVITY_PRIZE_SNAPSHOT = "lottery_cache_activity_prize_snapshot_";
        private static final String LOTTERY_DRAW_IN_FLIGHT = "lottery_draw_inflight_";
        private static final String LOTTERY_FAST_REQ = "lottery_fast_req_";
        private static final String LOTTERY_FAST_QUOTA = "lottery_fast_quota_";
        public static final String LOTTERY_FAST_WAL = "lottery_fast_wal";

        public static String KEY_LOTTERY_ACTIVITY_PRIZE_STOCK_COUNT(Long activityId, String awardId) {
            return LOTTERY_ACTIVITY_PRIZE_STOCK_COUNT + activityId + "_" + awardId;
        }

        public static String KEY_LOTTERY_CACHE_ACTIVITY(Long activityId) {
            return LOTTERY_CACHE_ACTIVITY + activityId;
        }

        public static String KEY_LOTTERY_CACHE_ACTIVITY_PRIZE_SNAPSHOT(Long activityId) {
            return LOTTERY_CACHE_ACTIVITY_PRIZE_SNAPSHOT + activityId;
        }

        public static String KEY_LOTTERY_DRAW_IN_FLIGHT(Long activityId, String uId) {
            return LOTTERY_DRAW_IN_FLIGHT + activityId + "_" + uId;
        }

        public static String KEY_LOTTERY_FAST_REQ(Long activityId) {
            return LOTTERY_FAST_REQ + activityId;
        }

        public static String KEY_LOTTERY_FAST_QUOTA(Long activityId) {
            return LOTTERY_FAST_QUOTA + activityId;
        }
    }
}
