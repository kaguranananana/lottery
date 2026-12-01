# Lottery 技术规范索引

本目录是 Lottery 项目的**唯一现行技术规范**，对应当前单库、活动独立奖池（V8）、RocketMQ 事务消息与八桶库存（V9）主线。所有本地文件链接由默认单测 [ActiveSpecLinksTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/web/ActiveSpecLinksTest.java) 自动校验。

改动前先读 [项目上下文](./project-context.md)，再按涉及范围查阅对应专题；原则约束见 [AGENTS.md](../../AGENTS.md)。

| 规范 | 涉及范围 |
| --- | --- |
| [项目上下文](./project-context.md) | 技术栈、Maven 模块、主链路、运行配置与已知边界 |
| [架构与依赖边界](./architecture-boundaries.md) | 目录职责、依赖方向、跨层字段事实来源与现有能力复用 |
| [HTTP 契约](./http-contract.md) | 端点、参数校验、错误码与限流、请求幂等恢复、本地演示会话 |
| [应用编排与消息](./application-and-mq.md) | 抽奖编排、RocketMQ 事务消息与回查、Spring 定时补偿 |
| [领域规则](./domain-rules.md) | 参与资格、加权随机模型、活动状态机、订单、发奖扩展、Snowflake 节点 |
| [数据库与事务](./database.md) | 持久化链路、单库与 V9 分桶、TX1/TX2/TX3 边界、JDBC 驱动约束 |
| [Redis 与缓存](./redis-and-cache.md) | 库存 Lua 预扣与对账、并发防重锁、两级快照缓存与提交后失效 |
| [错误处理与日志](./error-and-logging.md) | 业务码与异常传播、预扣对账契约、现存边界、日志关联字段 |
| [测试与质量门禁](./testing-and-quality.md) | Java 8 约定、单元/集成测试矩阵、Maven 与 `verify.sh` 命令 |
| [性能压测契约](./performance-testing.md) | `doc/performance/` 隔离压测栈、指标口径、对账与稳定性断言 |

历史重构、旧架构（分库分表 / Kafka / Outbox / XXL-Job）与过往压测报告统一归档在 [docs/archive/](../archive/README.md)，不作为当前实现规范。
