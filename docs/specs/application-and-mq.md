# 应用编排与消息

## 热路径编排（零同步 MySQL IO）

[ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) 的 `doDrawProcess` 为主入口：
1. 读取活动配置（Caffeine L1 15s + Redis L2，带原子版本戳防并发旧读回填）并校验状态 `RUNNING` 与时间窗口；活动关闭/过期后不直接拒绝，先按原 `requestId` 尝试回放已受理结果（先查 Redis，再查 MySQL）。
2. 读取奖池快照（Caffeine L1 60s + Redis L2），内存中完成加权随机采样并预生成 `takeId` / `orderId`。
3. 提交至 [DrawBatchCoordinator.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/DrawBatchCoordinator.java) 动态攒批（4 个聚合线程并发 `drainTo` 最多 128 条），经 [RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java) 执行单次分片 `BATCH_DRAW_LUA`：
   - 原子完成幂等判定（32 分片 req Hash）、库存 Key 校验（批内缓存）、用户额度扣减（16 分片 quota Hash）、批内聚合 `DECRBY` 扣库存与批量 `HSET` 写 WAL（冻结奖品快照）。
   - Lua 返回后立即唤醒所有等待中的 HTTP 线程返回响应；中奖回放 `REPLAY_WIN` 先预读 WAL 冻结快照再查已落库订单，优先返回订单冻结快照与真实 `fulfilled_at`。

## RocketMQ 微批投递、落库与补偿

- **微批投递**：`DrawBatchCoordinator` 后台单通道将新决策事件攒满 1,024 条或等待 25ms，通过无反射长度前缀编解码 [DrawBatchCodec.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/model/vo/DrawBatchCodec.java) 经 [RocketMqProducer.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/producer/RocketMqProducer.java)（`DefaultMQProducer`）发送至 `lottery_stock_transaction`（`lotteryPayloadType=DRAW_BATCH`）。
- **批落库消费**：[RocketMqConsumers.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/RocketMqConsumers.java) 合并消费多包事件并交由 [StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) 调用 `persistDrawBatch`；**仅在 MySQL 批事务提交成功后**清理 Redis WAL 并通过 [OutboxDispatcher.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/producer/OutboxDispatcher.java) 投递批量发奖消息（`FULFILLMENT_BATCH`）。
- **发奖消费**：[AwardFulfillmentListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/AwardFulfillmentListener.java) 对批消息校验处理器注册后执行单 SQL 批量 CAS 推终态；对 Outbox 单条补偿消息走单笔 handler 幂等 CAS。
- **Spring 定时任务**：[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) 负责三项定时闭环：推进到期活动状态、扫描超过 30 秒未清理的 `lottery_fast_wal` 重新投递 RocketMQ、扫描 `draw_order.fulfillment_retry_at` 到期的未发奖订单补发。
