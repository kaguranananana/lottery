# 架构与依赖边界

## 目录放置与模块职责

| 位置 | 职责与代表实现 |
| --- | --- |
| `lottery-interfaces` (`interfaces/web`, `dto`, `static`) | HTTP Adapter 与同源网页：[LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java)、[DrawRequest.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawRequest.java) |
| `lottery-application` (`process`, `mq`, `worker`) | 热路径编排、微批聚合、RocketMQ 收发、定时任务：[ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java)、[DrawBatchCoordinator.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/DrawBatchCoordinator.java)、[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) |
| `lottery-domain` (`activity`, `draw`, `award`, `support`) | 领域模型、业务规则、网关与仓储接口：[IFastDrawGateway.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/repository/IFastDrawGateway.java)、[WeightedRandomSelector.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/WeightedRandomSelector.java)、[DrawBatchCodec.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/model/vo/DrawBatchCodec.java) |
| `lottery-infrastructure` (`repository`, `dao`, `po`, `cache`, `utils`) | 持久化、JDBC 批写、Redis 分片单 Lua 与两级缓存：[OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java)、[RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java)、[TwoLevelCacheService.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/TwoLevelCacheService.java) |
| `lottery-interfaces` (`resources/mybatis/mapper`) | DAO 对应 SQL：[DrawOrder_Mapper.xml](../../lottery-interfaces/src/main/resources/mybatis/mapper/DrawOrder_Mapper.xml) |
| `lottery-common` | 跨模块业务码、枚举与 RedisKey：[Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java)、[Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) |
| `lottery-interfaces` (`src/test`) | 单元测试、架构门禁与手工集成测试，见 [测试与质量门禁](./testing-and-quality.md) |

所有 Java 源码位于 `com.anontokyo.lottery` 根包下。

## 依赖方向硬约束

- 业务判定放在 domain，用例编排与消息/定时任务放在 application；domain 定义 Repository / Gateway 接口，infrastructure 提供实现。
- Controller 只负责鉴权、准入、DTO 转换与用例调用，**禁止直接依赖 DAO 或 PO**（由默认单测 [WebPersistenceBoundaryTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/WebPersistenceBoundaryTest.java) 自动守门）。
- 新业务逻辑通过领域接口访问存储，避免 application / domain 直接导入 infrastructure 的 PO 或 DAO。
- Mapper XML 虽位于 interfaces，持久化职责仍属于 infrastructure；新增表字段须同步核对表结构、PO、XML、Repository 映射与返回 DTO。

## 跨层字段流转与事实来源

以 `requestId` 为例的完整路径：[DrawRequest.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawRequest.java) → [LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java) → [DrawProcessReq.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/req/DrawProcessReq.java) → [ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) → [RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java)（热路径 32 分片幂等 Hash + WAL）→ [OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) → `draw_participation` 唯一约束。

| 标识或状态 | 真实语义 | 不能据此误推 |
| --- | --- | --- |
| `requestId` | 逻辑抽奖幂等键（Redis 分片 Hash + MySQL 唯一约束） | 仅靠内存态就能跨机长期持久化 |
| `takeId` | 一次有效参与的唯一标识 | 未中奖也会生成订单 |
| `orderId` | 中奖订单与发奖消息关联键 | RocketMQ 发送成功即发奖成功 |
| `stock_settlement_event_status` | `1=COMPLETE`（同事务扣库存完成）、`4=BLOCKED`（库存分歧待人工对账） | `BLOCKED` 订单允许继续自动发奖 |
| `fulfillment_event_status` | 发奖事件状态，COMPLETE 要求 `award_fulfillment_status=1` | 批消息投递成功等同已发奖 |
| `award_fulfillment_status` | 当前本地模拟发奖状态 | 模拟渠道 CAS 等同外部恰好一次 |

## 现有能力复用索引

| 需求 | 现有入口 |
| --- | --- |
| 业务码与 RedisKey | [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) / [Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) |
| 订单与参与 ID | [IdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/IdGenerator.java) / [SnowflakeIdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/SnowflakeIdGenerator.java) |
| 活动奖池抽样 | [ActivityPrizeSnapshotFactory.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/snapshot/ActivityPrizeSnapshotFactory.java) / [WeightedRandomSelector.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/WeightedRandomSelector.java) |
| 活动状态转换 | [ActivityLifecycleService.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/lifecycle/ActivityLifecycleService.java) |
| 热路径原子决策与 WAL | [IFastDrawGateway.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/repository/IFastDrawGateway.java) / [RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java) |
| 微批落库与批量发奖 | [IOrderRepository.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/repository/IOrderRepository.java) / [OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) |
| 发奖类型扩展 | [AwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/AwardFulfillmentHandler.java) |
| 定时补偿与扫描 | [LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) |
