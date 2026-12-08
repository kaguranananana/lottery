# 领域规则

## 参与、额度与订单语义

- 活动仅在 `RUNNING` 且当前时间处于 `[beginDateTime, endDateTime]` 区间内受理新抽奖；活动关闭/过期后，已受理的逻辑请求仍允许按原 `requestId` 恢复结果。
- 系统无活动总名额限制，仅约束用户个人活动参与次数（`take_count`）与各奖品独立库存（`award_count`）。
- 命中已售罄奖品按未中奖（`D001`）结算并扣减一次用户额度，**不重抽、不重新归一化概率**。
- `takeId` 与 `orderId` 均由 `IdGenerator` 生成；未中奖只写参与与扣额度，不创建 `draw_order`。

## 概率模型

- [ActivityPrizeSnapshotFactory.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/snapshot/ActivityPrizeSnapshotFactory.java) 将配置概率乘以 `1,000,000` 向下取整为整数权重，构建奖品数组与前缀和数组；负概率、缺必填项或总权重超过 `1,000,000` 直接抛异常 fail-fast，零权重奖品不入采样数组。
- 概率总和不足 100% 的余量归入末尾一个 `awardId = null` 的 `NO_PRIZE` 槽位，**不得重新归一化给真实奖品**。
- [WeightedRandomSelector.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/WeightedRandomSelector.java) 通过随机整数与前缀和二分采样，快照构建后只读。
- 边界行为由 [WeightedRandomSelectorTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/WeightedRandomSelectorTest.java) 守门。

## 活动生命周期

[ActivityLifecycleService.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/lifecycle/ActivityLifecycleService.java) 合法状态转换：
- `DRAFT(1) → READY(4)`
- `READY(4) → RUNNING(5)`
- `READY(4) → CLOSED(7)`
- `RUNNING(5) → CLOSED(7)`

持久化落地为带 `expected state` 的单条 CAS。`READY → RUNNING` 在活动行锁内校验时间并用 Redis `SETNX` 预热本活动奖品库存（保留已有余额）；预热失败保持 `READY`。`RUNNING`/`CLOSED` 禁止再次预热，缺键必须对账；活动创建入口仅允许 `DRAFT`/`READY`。

## 发奖扩展

- [AwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/AwardFulfillmentHandler.java) 通过 `supportType()` 与 `fulfill(AwardFulfillmentEvent)` 扩展，注册表拒绝重复类型与缺失处理器。
- [AbstractAwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/impl/AbstractAwardFulfillmentHandler.java) 当前仅本地模拟发奖并写 CAS 状态，不能推导为真实外部渠道恰好一次。接入真实外部渠道须在独立任务中定义 `orderId` 幂等键及外成内败对账协议。

## Snowflake ID 节点配置

[SnowflakeIdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/SnowflakeIdGenerator.java) 从 `lottery.ids.worker-id`、`lottery.ids.datacenter-id` 读取节点号（环境变量 `LOTTERY_WORKER_ID`、`LOTTERY_DATACENTER_ID`，单机默认 `0`/`1`），范围 `0..31`，越界由构造器拒绝。多实例同数据中心必须分配不同 `worker-id`。
