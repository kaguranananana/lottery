# 应用编排与消息

## 同步抽奖编排

[ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) 的 `doDrawProcess` 为主入口：
1. 获取用户与活动维度的 Redis 短锁，在 `finally` 中凭原 token 原子释放。
2. 按 `requestId` 查询参与记录：已消费则回放原中奖订单或未中奖结果；未消费则复用原 `takeId` 继续；不存在才进入参与服务创建 TX1。
3. 请求归属查询失败直接中断，不得把查询异常当作无记录。其他未完成请求返回 `D007` + `pendingRequestId`，无归属返回 `D008`。短锁过期导致唯一键或消费 CAS 竞争时，按已提交 take 或订单回放。
4. 未中奖直接消费 take；命中奖品先同步发送 RocketMQ 库存 Half Message，确认后进入独立 TX2（锁 take、登记 Redis 预扣、写订单）。真实售罄提交消费 take 并回滚消息；基础设施异常保留未消费 take 供原 `requestId` 重试。

## RocketMQ 事务消息、结算与补偿

- **库存事务消息**：[RocketMqProducer.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/producer/RocketMqProducer.java) 启动时主动向 Broker 注册稳定生产者组。事务回查依据已提交订单判定：存在订单返回 `COMMIT`；无订单且在 30 秒执行窗口内、参与行锁被占用或 DB 不可确认时返回 `UNKNOWN`；到期后持参与行锁复查仍无订单才 `ROLLBACK`。TX2 获锁后检查数据库时间，防止迟到回调在回滚决定后建单。
- **库存结算消费**：[StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) 先执行 TX3（写唯一账本 + 条件扣减库存），再用订单 CAS 校验匹配账本，同时推进库存完成并登记发奖义务，随后投递普通发奖消息。库存不足标记 `BLOCKED`，等待人工对账后显式释放。
- **发奖消费**：[AwardFulfillmentListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/AwardFulfillmentListener.java) 按订单重读快照并路由处理器；当前模拟渠道在单条 SQL 内同步更新实际发奖状态与发奖事件终态。
- **Spring 定时任务**：[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) 负责推进到期活动状态、对账孤立 Redis 预扣、核对超时未结算库存与重投未完成发奖义务。预扣对账单条失败时延后一分钟复查，不阻塞后续条目并保留原请求恢复能力；订单领取按 `retry_at` 索引及到期 CAS，业务终态由消费者持久化。

协议演进与进程崩溃验证记录见 [RocketMQ 事务消息重构报告](../archive/reports/rocketmq-transactional-report.md)。
