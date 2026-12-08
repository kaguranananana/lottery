# 项目上下文

## 技术与运行单元

根 [pom.xml](../../pom.xml) 聚合五个 Maven 模块，编译目标为 Java 8，使用 Spring Boot 2.3.5.RELEASE。持久化使用 MyBatis 2.1.4 + JDBC 批写与 MySQL 8.0（6 张核心表）；热路径决策、幂等、额度与限流使用 Redis 7.2（分片单 Lua + WAL）；异步微批落库与发奖使用 RocketMQ Client 5.3.4；定时任务使用 Spring Scheduling；活动配置与奖池快照均使用 Caffeine L1 + Redis L2。

启动入口为 [LotteryApplication.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/LotteryApplication.java)。[lottery-interfaces/pom.xml](../../lottery-interfaces/pom.xml) 将应用打包为 WAR，同源提供抽奖网页静态资源（`lottery-interfaces/src/main/resources/static/`），无需独立前端构建；其余业务模块打包为 JAR。

| 模块 | 所有权 | Maven 项目内依赖 |
| --- | --- | --- |
| lottery-common | `Result`、枚举、`RedisKey` | 无 |
| lottery-domain | 活动生命周期、概率模型、微批编解码、网关与仓储接口、发奖抽象 | common |
| lottery-application | 热路径编排、微批聚合器、RocketMQ 收发、Spring 定时任务 | domain |
| lottery-infrastructure | Repository 实现、JDBC 批写、Redis 分片单 Lua 网关、两级缓存 | domain |
| lottery-interfaces | 启动装配、HTTP Controller/DTO、静态网页、Mapper XML、全部测试 | application、domain、infrastructure |

## 抽奖与异步主链路

1. [LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java) 校验认证身份与参数，执行本机 Semaphore 与 Redis Lua 限流准入，将 `userId` 转为内部 `uId` 调用抽奖用例。
2. [ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) 通过两级缓存读取活动配置与奖池快照（零同步 MySQL IO），内存中加权随机采样并预生成 `takeId` / `orderId`；活动关闭/过期时先尝试按原 `requestId` 回放已受理结果。
3. [DrawBatchCoordinator.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/DrawBatchCoordinator.java) 将并发请求动态聚合成批（最多 128 条），经 [RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java) 执行单次分片 Lua 原子完成幂等、库存键校验、额度扣减、库存聚合扣减与 WAL 写入，随后立刻唤醒 HTTP 线程返回。
4. 后台单通道按最多 1,024 条或 25ms 打包微批事件发往 RocketMQ；[StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) 调用 [OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 在 `READ COMMITTED` 单事务内直连 JDBC 批量写入参与、额度、扣库存与订单，提交成功后再清理 Redis WAL 并触发批量发奖。
5. [AwardFulfillmentListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/AwardFulfillmentListener.java) 单 SQL 批量 CAS 更新发奖终态；[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) 定时推进到期活动、补投超时 WAL 与补偿未发奖 Outbox。

## 事实来源与运行前提

- MySQL 单库 6 表持久化活动、奖品、活动奖池、用户额度、参与记录与中奖订单（详见 [数据库与事务](./database.md)）；Redis 承担热路径原子决策与 WAL 暂存（生产须开启 AOF `everysec` + 主从持久化，亚秒级 RPO 窗口）。
- [application.yml](../../lottery-interfaces/src/main/resources/application.yml) 本地默认端口：HTTP `8080`、MySQL `13306`、Redis `6379`、RocketMQ NameServer `9876`。
- 构建与回归入口见 [测试与质量门禁](./testing-and-quality.md)；独立压测脚手架位于 `doc/performance/`，详见 [性能压测契约](./performance-testing.md)。

## 已知边界

- 发奖处理器当前为本地模拟实现，未接入真实外部渠道；本地 CAS 不证明外部副作用恰好一次。
- 奖品 Redis 库存 Key 缺失显式报错；运行期缺 Key 须对账，不能用滞后 MySQL 值回填。
- 配置缓存没有跨实例广播失效，TTL 内可能读到旧配置。
- RocketMQ 测试栈使用单 Broker 同步刷盘，生产高可用与跨机房容灾未验证。
