# 测试与质量门禁

## 编码约束

- 编译目标为 Java 8，沿用 Spring Boot 2.3 与 `javax.*` API（不使用 `record`、`var` 或 Java 9+ 集合工厂）。
- 局部沿用现有显式 getter/setter、`@Resource` 和 `@Service`/`@Repository`/`@Component`，不顺带引入 Lombok 或大规模注入改造。
- 遵循 [AGENTS.md](../../AGENTS.md)：优先编写自解释代码，避免多余或逐行解释型注释；仅在非显然的事务边界、账本前置条件或补偿约束处写简短说明，并及时清理过时注释。
- `lottery-common` 只放真实跨模块共享契约（[Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java)、[Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java)、[PageRequest.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/PageRequest.java)），不提升单域 DTO 或算法。

## 测试矩阵

| 测试类 | 验证范围 | 环境 |
| --- | --- | --- |
| [WeightedRandomSelectorTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/WeightedRandomSelectorTest.java) | 微精度概率、边界采样、`NO_PRIZE`、非法配置拒绝 | 默认单元门禁（无外部依赖） |
| [DrawRequestIdempotencyTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/DrawRequestIdempotencyTest.java) | 首次编排、已消费回放、未完成 take 复用、异常释放锁 | 默认单元门禁 |
| [RedisActivityDrawProcessGuardTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/infrastructure/lock/RedisActivityDrawProcessGuardTest.java) | 锁冲突、token 与 Lua compare-delete 释放 | 默认单元门禁 |
| `CacheTransactionInvalidationTest`、`SnowflakeNodeConfigurationTest` | 配置缓存 `afterCommit` 失效、同宿主机显式节点配置 | 默认单元门禁 |
| [WebPersistenceBoundaryTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/WebPersistenceBoundaryTest.java)、[ActiveSpecLinksTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/ActiveSpecLinksTest.java) | Web 层不直接依赖 DAO/PO；`docs/specs/` 全部本地链接有效 | 默认单元门禁 |
| `RedisStockFailureManualIT` | 真实 Lua 并发预扣、缺 Key、原子回补、延期不复活 | 专用 Redis（`-Dlottery.it.redis.port=16379`） |
| `PerformanceSqlManualIT`、`FulfillmentEventStatusCasManualIT` | V9 分桶与单行共存、并发扣减、账本匹配 CAS、BLOCKED | 专用 MySQL（13319 / 13339） |
| `FinalBusinessE2eManualIT`、`DemoAccountsManualIT`、`DrawAdmissionRedisManualIT` | 完整 HTTP、八桶库存、真实 RocketMQ、幂等回放与演示会话 | 独立 Docker Compose（`mq-e2e`） |

## 验证命令

根 [pom.xml](../../pom.xml) 的 Surefire 默认排除 `*ManualIT`、`test/dao`、`test/interfaces` 与 `test/infrastructure/cache`。

```bash
# 1. 默认单元测试与架构/规范链接门禁（无外部服务依赖）
mvn clean test

# 2. 默认八桶中间件快速回归（自动拉起隔离 Compose、建 Topic 并执行核心回归）
bash lottery-interfaces/src/test/resources/mq-e2e/verify.sh
```

隔离回归端口：MySQL `13309`、Redis `16379`、RocketMQ NameServer `19876`、Broker `19911`。初始化器在 `DROP` 前核验专用 Docker 标签和端口，严禁对业务库批量运行 `*ManualIT`。

```bash
# 3. 同一隔离栈上的完整 HTTP / 中间件回归
mvn -pl lottery-interfaces -am \
  -Dtest=FinalBusinessE2eManualIT,DemoAccountsManualIT,DrawAdmissionRedisManualIT,RedisStockFailureManualIT \
  -Dlottery.it.redis.port=16379 -Dsurefire.failIfNoSpecifiedTests=false test
```

## 验证边界原则

- 库存或消息改动须验证真实订单、库存、账本与发奖终态；单测、直接调消费者、Broker 停机与进程崩溃演练分别记录，不互相替代。
- 压测验证须使用独立压测栈（见 [性能压测契约](./performance-testing.md)），历史吞吐结果仅对应当时版本。
