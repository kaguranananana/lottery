package com.anontokyo.perkflow.domain.award.model.vo;

/**
 * 原子抽奖决策后的持久化事件，用于 RocketMQ 微批投递与单事务批量落库。
 */
public class DrawBatchEvent {

    private String uId;
    private Long activityId;
    private String requestId;
    private Long takeId;
    private Long orderId;
    private Integer takeCount;
    private Long participatedAtMs;
    private boolean win;
    private String awardId;
    private Integer awardType;
    private String awardName;
    private String awardContent;

    public DrawBatchEvent() {
    }

    public String getuId() {
        return uId;
    }

    public void setuId(String uId) {
        this.uId = uId;
    }

    public Long getActivityId() {
        return activityId;
    }

    public void setActivityId(Long activityId) {
        this.activityId = activityId;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public Long getTakeId() {
        return takeId;
    }

    public void setTakeId(Long takeId) {
        this.takeId = takeId;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public Integer getTakeCount() {
        return takeCount;
    }

    public void setTakeCount(Integer takeCount) {
        this.takeCount = takeCount;
    }

    public Long getParticipatedAtMs() {
        return participatedAtMs;
    }

    public void setParticipatedAtMs(Long participatedAtMs) {
        this.participatedAtMs = participatedAtMs;
    }

    public boolean isWin() {
        return win;
    }

    public void setWin(boolean win) {
        this.win = win;
    }

    public String getAwardId() {
        return awardId;
    }

    public void setAwardId(String awardId) {
        this.awardId = awardId;
    }

    public Integer getAwardType() {
        return awardType;
    }

    public void setAwardType(Integer awardType) {
        this.awardType = awardType;
    }

    public String getAwardName() {
        return awardName;
    }

    public void setAwardName(String awardName) {
        this.awardName = awardName;
    }

    public String getAwardContent() {
        return awardContent;
    }

    public void setAwardContent(String awardContent) {
        this.awardContent = awardContent;
    }
}
