# 测试与质量门禁

## 编码约束

- 编译目标为 Java 8，沿用 Spring Boot 2.3 与 `javax.*` API（不使用 `record`、`var` 或 Java 9+ 集合工厂）。
- 局部沿用现有显式 getter/setter、`@Resource` 和 `@Service`/`@Repository`/`@Component`，不顺带引入 Lombok 或大规模注入改造。
- 遵循 [AGENTS.md](../../AGENTS.md)：优先编写自解释代码，避免多余或逐行解释型注释；仅在非显然的事务边界、防死锁排序或补偿约束处写简短说明，并及时清理过时注释。
- `lottery-common` 只放真实跨模块共享契约（[Result.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Result.java)、[Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java)），不提升单域 DTO 或算法。

## 测试矩阵

| 测试类 | 验证范围 | 环境 |
| --- | --- | --- |
| [WeightedRandomSelectorTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/WeightedRandomSelectorTest.java) | 微精度概率、边界采样、`NO_PRIZE`、非法配置拒绝 | 默认单元门禁（无外部依赖） |
| [DrawRequestIdempotencyTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/DrawRequestIdempotencyTest.java) | 热路径单 Lua 编排、已落库/WAL 冻结快照回放、关停活动回放、缺键报错、发 MQ 失败保 WAL | 默认单元门禁 |
| [DrawBatchCodecTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/DrawBatchCodecTest.java) | 无反射长度前缀编解码（含分隔符/控制符/Unicode/空值） | 默认单元门禁 |
| [MqCallbackStateTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/mq/MqCallbackStateTest.java) | MySQL 提交后删 WAL、批量发奖 CAS、发奖 Outbox 补偿与 WAL 定时补投 | 默认单元门禁 |
| `CacheTransactionInvalidationTest`、`SnowflakeNodeConfigurationTest`、`DrawHttpOwnershipTest`、`DemoIdentityHttpTest` | 缓存 `afterCommit` 失效与版本戳防旧读、显式节点配置、HTTP 准入与身份校验 | 默认单元门禁 |
| [WebPersistenceBoundaryTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/WebPersistenceBoundaryTest.java)、[ActiveSpecLinksTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/ActiveSpecLinksTest.java) | Web 层不直接依赖 DAO/PO；`docs/specs/` 与顶层文档本地链接全部有效 | 默认单元门禁 |
| `FulfillmentEventStatusCasManualIT`、`InvoiceCompensationIndexManualIT`、`JdbcLocalSessionStateManualIT` | 真实 MySQL 下的发奖 CAS/批量更新、Outbox 租约、索引执行计划与事务回滚 | 专用隔离 MySQL |
| `DemoAccountsManualIT`、`DrawAdmissionRedisManualIT` | 真实 MySQL + Redis + RocketMQ 端到端抽奖、异步落库、发奖与限流 | 独立 Docker Compose（`mq-e2e`） |

## 验证命令

根 [pom.xml](../../pom.xml) 的 Surefire 默认排除 `*ManualIT`。

```bash
# 1. 默认单元测试与架构/规范链接门禁（无外部服务依赖）
mvn clean test

# 2. 隔离中间件端到端快速回归（自动拉起隔离 Compose、建 Topic 并执行 DemoAccountsManualIT）
bash lottery-interfaces/src/test/resources/mq-e2e/verify.sh
```

隔离回归端口：MySQL `13309`、Redis `16379`、RocketMQ NameServer `19876`、Broker `19911`。初始化器在 `DROP` 前核验专用 Docker 标签和端口，严禁对业务库批量运行 `*ManualIT`。
