# 错误处理与日志

## 业务结果与异常传播

- [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) 与 [Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) 表达明确业务状态（`DRAW_IN_PROGRESS`、`LOSING_DRAW`、`NO_UPDATE`、`INDEX_DUP`、`D007`/`D008`/`D010` 等），不得统一吞成系统异常，也不能把不确定的系统错误转成中奖或幂等成功。
- 非法概率配置、锁获取失败、库存 Key 缺失、SQL/中间件故障须在责任层保留原 cause 显式抛出；HTTP 边界（[LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java)）记录请求标识与异常堆栈后返回错误 DTO。
- 遵循 [AGENTS.md](../../AGENTS.md)：禁止静默吞错、样例特判和无真实 Failure Case 支撑的 fallback/降级/重试。

## 有依据的补偿与预扣对账

- TX1 失败在 MySQL 内原子回滚，不涉及 Redis 库存。
- TX2 异常、进程崩溃或同请求重试遗留的 Redis 预扣，由 [OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 在参与行锁内依据已提交订单决定清理索引或原子回补；结果不能确认时保留记录，定时任务将单条失败延后一分钟复查（已清理成员不复活）。原事务异常继续抛出，回补/延期失败作为附带异常记录。
- MQ 消费者记 error 并重抛是交还 RocketMQ 重投的正常路径；库存分歧落 `BLOCKED` 告警，持久化失败不 ack，人工对账后显式释放原订单。

## 现存边界（仅作现状说明，不作为新增代码范例）

| 源码 | 现有行为与边界 |
| --- | --- |
| [ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) | `findTakeByRequestId` 异常记 error 并传播；消费 CAS 零更新回读最终结果 |
| [RedisStockReservations.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisStockReservations.java) | 原子检查现存 Key 后回补，缺失不创建；Redis 不可用时仍需对账 |
| [TwoLevelCacheService.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/TwoLevelCacheService.java) | 部分缓存回写/失效异常仅记日志，与事实存储/库存错误区分 |
| [StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) | 库存分歧写 `BLOCKED` 并告警，人工对账后显式释放 |
| [AbstractAwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/impl/AbstractAwardFulfillmentHandler.java) | 本地 CAS 零更新仍返回 `SUCCESS`，仅限当前模拟渠道 |

## 日志规范

- 沿用 SLF4J 参数化日志。抽奖链路关联 `requestId`、`uId`/`userId`、`activityId`；订单与消息链路关联 `orderId`，库存日志补充 `activityId`、`awardId` 或库存 Key；只输出定位所需字段，避免打印完整正文或券码。
- 级别分工：`info` 记状态变更、幂等回放、结算/发奖完成与补偿批次；`warn` 记业务冲突、非法状态流转、售罄命中、锁过期/非属主释放；`error` 记库存不可用/分歧及消息/持久化异常并带 `Throwable`；`debug` 在 `isDebugEnabled()` 保护下按需输出细节。
- 当前无统一 MDC 或分布式 Trace，MyBatis 在 [application.yml](../../lottery-interfaces/src/main/resources/application.yml) 使用 `NoLoggingImpl`；[ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) 仅对耗时超过 3000ms 的调用输出分阶段耗时。
