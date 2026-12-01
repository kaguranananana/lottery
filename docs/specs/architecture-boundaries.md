# 架构与依赖边界

## 目录放置与模块职责

| 位置 | 职责与代表实现 |
| --- | --- |
| `lottery-interfaces` (`interfaces/web`, `dto`, `static`) | HTTP Adapter 与同源网页：[LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java)、[DrawRequest.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawRequest.java) |
| `lottery-application` (`process`, `mq`, `worker`) | 用例编排、RocketMQ 收发、Spring 定时任务：[ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java)、[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) |
| `lottery-domain` (`activity`, `draw`, `award`, `support`) | 领域模型、业务规则、Repository 与 Guard 接口：[IActivityPrizeRepository.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/repository/IActivityPrizeRepository.java)、[DrawExecutor.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/impl/DrawExecutor.java) |
| `lottery-infrastructure` (`repository`, `dao`, `po`, `cache`, `lock`, `utils`) | 持久化、本地事务、Redis 与缓存实现：[ActivityPrizeRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/ActivityPrizeRepository.java)、[RedisActivityDrawProcessGuard.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/lock/RedisActivityDrawProcessGuard.java) |
| `lottery-interfaces` (`resources/mybatis/mapper`) | DAO 对应 SQL：[DrawOrder_Mapper.xml](../../lottery-interfaces/src/main/resources/mybatis/mapper/DrawOrder_Mapper.xml) |
| `lottery-common` | 跨模块业务码、枚举与 RedisKey：[Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java)、[Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) |
| `lottery-interfaces` (`src/test`) | 单元测试、架构门禁与手工集成测试，见 [测试与质量门禁](./testing-and-quality.md) |

所有 Java 源码位于 `com.anontokyo.lottery` 根包下。保留既有 `uId`、`getuId()`、大写 `deploy/Impl` 等签名，不为统一命名顺带重构。

## 依赖方向硬约束

- 业务判定放在 domain，用例编排与消息/定时任务放在 application；domain 定义 Repository / Guard 接口，infrastructure 提供实现。
- Controller 只负责鉴权、准入、DTO 转换与用例调用，**禁止直接依赖 DAO 或 PO**（由默认单测 [WebPersistenceBoundaryTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/WebPersistenceBoundaryTest.java) 自动守门）。
- 新业务逻辑通过领域接口访问存储，避免 application / domain 直接导入 infrastructure 的 PO 或 DAO。
- Mapper XML 虽位于 interfaces，持久化职责仍属于 infrastructure；新增表字段须同步核对表结构、PO、XML、Repository 映射与返回 DTO。

## 跨层字段流转与事实来源

以 `requestId` 为例的完整路径：[DrawRequest.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawRequest.java) → [LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java) → [DrawProcessReq.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/req/DrawProcessReq.java) → [ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) → [PartakeReq.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/model/req/PartakeReq.java) → [DrawParticipationRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/DrawParticipationRepository.java) → [DrawParticipation_Mapper.xml](../../lottery-interfaces/src/main/resources/mybatis/mapper/DrawParticipation_Mapper.xml) → 数据库唯一约束。

| 标识或状态 | 真实语义 | 不能据此误推 |
| --- | --- | --- |
| `requestId` | 同一逻辑抽奖的 take 查询与唯一约束 | 仅靠 Redis 短锁就能永久幂等 |
| `takeId` / `take state` | 一次参与及是否已消费 | 未中奖也会生成订单 |
| `orderId` | 订单、结算账本与发奖消息关联键 | RocketMQ 发送成功即发奖成功 |
| `stock_settlement_event_status` | 库存事件推进状态 | 发送成功等同于结算完成 |
| `fulfillment_event_status` | 发奖事件状态，新 COMPLETE 要求 `award_fulfillment_status=1` | 历史 COMPLETE 必然已发奖 |
| `award_fulfillment_status` | 当前本地模拟发奖状态 | 模拟渠道 CAS 等同外部恰好一次 |

单库本地事务边界固定为 TX1（扣次+建 take）、TX2（消费 take+登记预扣+建订单）、TX3（唯一账本+条件扣库存）；Redis 与 MySQL、RocketMQ 与 MySQL 之间无跨组件分布式本地事务。

## 现有能力复用索引

新增能力前先确认是否已有对应抽象，保持抽象与真实职责相称：

| 需求 | 现有入口 |
| --- | --- |
| 业务码与 RedisKey | [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) / [Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java) |
| 订单与参与 ID | [IdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/IdGenerator.java) / [SnowflakeIdGenerator.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/ids/SnowflakeIdGenerator.java) |
| 活动奖池抽样 | [ActivityPrizeSnapshotFactory.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/snapshot/ActivityPrizeSnapshotFactory.java) / [WeightedRandomSelector.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/WeightedRandomSelector.java) |
| 活动状态转换 | [ActivityLifecycleService.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/lifecycle/ActivityLifecycleService.java) |
| 抽奖并发锁 | [IActivityDrawProcessGuard.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/support/lock/IActivityDrawProcessGuard.java) / [RedisActivityDrawProcessGuard.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/lock/RedisActivityDrawProcessGuard.java) |
| 库存结算幂等 | [IActivityPrizeRepository.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/repository/IActivityPrizeRepository.java) 的 `settleAwardStock` |
| 发奖类型扩展 | [AwardFulfillmentHandler.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/award/service/fulfillment/AwardFulfillmentHandler.java) |
| 定时补偿与扫描 | [LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) |
