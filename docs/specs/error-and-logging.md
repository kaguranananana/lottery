# 错误处理与日志

## 业务结果与异常传播

- [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) 与 [Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) 表达明确业务状态（`SUCCESS`、`LOSING_DRAW`、`NO_UPDATE`、`ACTIVITY_NOT_FOUND`、`ILLEGAL_PARAMETER`、`UN_ERROR`），不得把不确定的系统错误转成中奖、售罄或幂等成功。
- 非法概率配置、库存 Key 缺失、SQL/中间件故障须在责任层保留原 cause 显式抛出；HTTP 边界（[LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java)）记录请求标识与异常堆栈后返回错误 DTO。
- 遵循 [AGENTS.md](../../AGENTS.md)：禁止静默吞错、样例特判和无真实 Failure Case 支撑的 fallback/降级/重试。

## 故障恢复与对账闭环

- **MQ 投递失败 / 进程崩溃**：热路径决策在 Redis Lua 内同步写入 `lottery_fast_wal`，消费端仅在 MySQL 批事务 COMMIT 成功后删除 WAL；超时 30 秒未清理的 WAL 由 [LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) 自动补投 RocketMQ。
- **消费重放去重**：[OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 批插遇唯一键冲突时回滚整批，按 `draw_participation.take_id` 精准过滤已落库项后重试，极端碰撞降级逐条 `INSERT IGNORE`。
- **库存分歧隔离**：聚合扣减返回不足时回滚整批并降级逐条落库，库存充足的单正常结算发奖，库存分歧的单单独落 `stock_settlement_event_status = BLOCKED(4)` 并记 error 告警等待人工对账，不阻塞同批其他用户。
- **发奖消息丢失兜底**：`draw_order` 落库时写入 `fulfillment_retry_at = NOW(3) + 5s`，[OutboxDispatcher.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/producer/OutboxDispatcher.java) 定时扫描并条件领取租约后补发单条发奖消息。

## 现存边界（仅作现状说明，不作为新增代码范例）

| 源码 | 现有行为与边界 |
| --- | --- |
| [TwoLevelCacheService.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/TwoLevelCacheService.java) | 缓存回写/失效异常仅记日志，与事实存储/库存错误区分 |
| [StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) | MySQL 提交后清理 WAL 失败仅记 warn，后续重放由 MySQL 唯一键幂等去重 |
| [AbstractAwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/impl/AbstractAwardFulfillmentHandler.java) | 本地 CAS 零更新仍返回 `SUCCESS`，仅限当前模拟渠道 |

## 日志规范

- 沿用 SLF4J 参数化日志。抽奖链路关联 `requestId`、`uId`/`userId`、`activityId`；订单与消息链路关联 `orderId`、`takeId`，库存日志补充 `activityId`、`awardId` 或库存 Key；只输出定位所需字段，避免打印完整正文或券码。
- 级别分工：`info` 记状态变更、预热与 WAL 补投批次；`warn` 记业务拒绝、缓存失效失败与库存分歧降级；`error` 记库存不可用/分歧、批处理异常与消息/持久化异常并带 `Throwable`。
- MyBatis 在 [application.yml](../../lottery-interfaces/src/main/resources/application.yml) 使用 `NoLoggingImpl`。
