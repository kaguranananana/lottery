# 项目上下文

## 技术与运行单元

根 [pom.xml](../../pom.xml) 聚合五个 Maven 模块，编译目标为 Java 8，使用 Spring Boot 2.3.5.RELEASE。持久化使用 MyBatis 2.1.4 与 MySQL 8.0；并发库存、限流和锁使用 Redis；异步库存结算与发奖使用 RocketMQ Client 5.3.4；定时任务使用 Spring Scheduling；活动奖池快照使用 Caffeine L1 + Redis L2。依赖版本以 Maven 文件为准，任务中不顺带升级框架或 JDK。

启动入口为 [LotteryApplication.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/LotteryApplication.java)。[lottery-interfaces/pom.xml](../../lottery-interfaces/pom.xml) 将应用打包为 WAR，同源提供抽奖网页静态资源（`lottery-interfaces/src/main/resources/static/`），无需独立前端构建；其余业务模块打包为 JAR。

| 模块 | 所有权 | Maven 项目内依赖 |
| --- | --- | --- |
| lottery-common | `Result`、枚举、`RedisKey`、分页值对象 | 无 |
| lottery-domain | 参与资格、概率模型、活动状态机、订单与发奖抽象、Repository 和 Guard 接口 | common |
| lottery-application | 用例编排、RocketMQ 收发、Spring 定时任务 | domain |
| lottery-infrastructure | Repository 实现、DAO/PO、本地事务、Redis 与缓存 | domain |
| lottery-interfaces | 启动装配、HTTP Controller/DTO、静态网页、Mapper XML、全部测试 | application、domain、infrastructure |

现状说明：领域模块仍使用 Spring 注解并包含 `RedisConfig`；`TransactionTemplate` 集中在 infrastructure，活动部署使用领域服务的声明式事务。

## 抽奖与异步主链路

1. [LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java) 校验认证身份与参数，执行本机 Semaphore 与 Redis Lua 限流准入，将 `userId` 转为内部 `uId` 调用抽奖用例。
2. [ActivityProcessImpl.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/process/draw/impl/ActivityProcessImpl.java) 获取用户与活动维度短锁，按 `requestId` 查询参与记录；已消费则回放，未消费则继续原 take。
3. [BaseActivityPartake.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/activity/service/partake/BaseActivityPartake.java) 校验活动状态与时间，编排 TX1：同一 MySQL 事务内条件扣减个人次数并创建参与记录。系统无活动总名额限制。
4. [DrawExecutor.java](../../lottery-domain/src/main/java/com/anontokyo/lottery/domain/draw/service/draw/impl/DrawExecutor.java) 读取活动奖池快照并加权采样。未中奖直接消费 take；命中奖品时发送库存 Half Message。
5. [OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 在 Half Message 确认后执行 TX2，锁定 take、登记 Redis 预扣并插入订单。
6. [StockSettlementListener.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/mq/consumer/StockSettlementListener.java) 在 TX3 写唯一账本并条件扣减 MySQL 库存（新活动默认 8 桶，存量兼容单行），终态 CAS 同时登记发奖义务并发送发奖消息；[LotteryScheduledTasks.java](../../lottery-application/src/main/java/com/anontokyo/lottery/application/worker/LotteryScheduledTasks.java) 扫描到期活动、孤立预扣与超时义务。

## 事实来源与运行前提

- MySQL 单库保存参与记录、订单与库存结算事实，V9 增加库存桶与统一余额视图 `v_activity_prize_stock_balance`；Redis 锁仅控制并发，不能证明业务已完成。详见 [数据库与事务](./database.md)。
- [application.yml](../../lottery-interfaces/src/main/resources/application.yml) 本地默认端口：HTTP `8080`、MySQL `13306`、Redis `6379`、RocketMQ NameServer `9876`。
- 构建与回归入口见 [测试与质量门禁](./testing-and-quality.md)；独立压测脚手架位于 `doc/performance/`，详见 [性能压测契约](./performance-testing.md)。

## 已知边界

- 发奖处理器当前为本地模拟实现，未接入真实外部渠道；本地 CAS 不证明外部副作用恰好一次。
- 奖品 Redis 库存 Key 缺失显式报错并保留原 take；运行期缺 Key 须对账，不能用滞后 MySQL 值回填。
- 快照缓存没有跨实例广播失效，TTL 内可能仍读到旧配置。
- RocketMQ 测试栈使用单 Broker 同步刷盘，生产高可用与跨机房容灾未验证。
- 预扣对账、BLOCKED 人工恢复与异常传播边界见 [错误处理与日志](./error-and-logging.md) 与 [应用编排与消息](./application-and-mq.md)。
