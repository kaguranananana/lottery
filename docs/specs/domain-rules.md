# 领域规则

## 参与与订单

- [ActivityPartakeImpl.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/partake/impl/ActivityPartakeImpl.java) 校验活动状态为 `RUNNING` 且当前时间在活动区间内。
- [BaseActivityPartake.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/partake/BaseActivityPartake.java) 查询未消费 take，仅允许同 `requestId` 复用（其他请求返回 `D007` + `pendingRequestId`，缺归属返回 `D008`）。TX1 仅在同一本地事务内扣减个人次数并插入 take；唯一键冲突回滚次数扣减并重查归属。系统无活动总抽奖名额限制。
- [AwardOrderImpl.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/order/impl/AwardOrderImpl.java) 使用 `IdGenerator` 生成订单号，委托 `saveDrawOrderWithTakeLock` 同事务消费 take 并写订单；不得将消费 take 与写订单拆分为两次提交。

## 概率模型

- [ActivityPrizeSnapshotFactory.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/snapshot/ActivityPrizeSnapshotFactory.java) 将配置概率乘以 `1,000,000` 向下取整为整数权重，构建奖品数组与前缀和数组；负概率、缺必填项或总权重超过 `1,000,000` 直接抛异常 fail-fast，零权重奖品不入采样数组。
- 概率总和不足 100% 的余量归入末尾一个 `awardId = null` 的 `NO_PRIZE` 槽位，**不得重新归一化给真实奖品**。
- [WeightedRandomSelector.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/WeightedRandomSelector.java) 通过随机整数与前缀和二分采样。快照构建后只读；[DrawExecutor.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/impl/DrawExecutor.java) 命中售罄奖品时告警并视为未中奖，不重抽、不重分配概率。
- 边界行为由 [WeightedRandomSelectorTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/WeightedRandomSelectorTest.java) 守门；无真实需求不引入额外抽样算法。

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

[SnowflakeIdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/SnowflakeIdGenerator.java) 从 `lottery.ids.worker-id`、`lottery.ids.datacenter-id` 读取节点号（环境变量 `LOTTERY_WORKER_ID`、`LOTTERY_DATACENTER_ID`，单机默认 `0`/`1`），范围 `0..31`，越界由构造器拒绝。多实例同数据中心必须分配不同 `worker-id`，不再从 IP 推导。
