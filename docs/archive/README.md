# 历史文档归档

> **注意**：本目录下的文档记录的是项目演进过程中的历史架构（如 Dubbo、分库分表、XXL-Job、Kafka Outbox、活动总库存等）以及各阶段的迁移、故障复盘与压测证据，**不代表当前主线实现**。
>
> 查阅当前技术契约与架构，请阅读 [docs/specs/index.md](../specs/index.md) 与 [docs/architecture.md](../architecture.md)。

## 目录结构

- `migrations/`：历次结构与协议变更记录
  - [activity-stock-removal.md](./migrations/activity-stock-removal.md) — 取消活动总库存（2026-11-02）
  - [draw-request-idempotency.md](./migrations/draw-request-idempotency.md) — V3 抽奖请求幂等与归属演进
  - [draw-schema-refactor.md](./migrations/draw-schema-refactor.md) — V5 抽奖配置与订单结构重构
  - [single-database.md](./migrations/single-database.md) — V6/V7 旁路合库迁移
  - [outbox-delivery.md](./migrations/outbox-delivery.md) — 历史 Kafka 订单 Outbox 投递协议
  - [activity-prize-pool.md](./migrations/activity-prize-pool.md) — V8 活动独立奖池切换
- `reports/`：审计、故障复盘与压测诊断报告
  - [refactor-audit.md](./reports/refactor-audit.md) — 初始重构逐类审计（Dubbo / 分库 / 规则树基线）
  - [kafka-mq-state-cas.md](./reports/kafka-mq-state-cas.md)、[kafka-middleware-e2e.md](./reports/kafka-middleware-e2e.md) — 历史 Kafka 状态 CAS 与 E2E
  - [final-correctness-e2e.md](./reports/final-correctness-e2e.md)、[failure-review-20261024.md](./reports/failure-review-20261024.md) — 早期正确性与故障评估修复
  - [single-db-load-test.md](./reports/single-db-load-test.md) — V7 单库与实时 Outbox 压测
  - [performance-optimization-legacy.md](./reports/performance-optimization-legacy.md) — V5 以前的分片与补偿索引优化备忘
  - [rocketmq-transactional-report.md](./reports/rocketmq-transactional-report.md)、[rocketmq-capacity-diagnosis-20261115.md](./reports/rocketmq-capacity-diagnosis-20261115.md)、[rocketmq-rootcause-experiments-20261115.md](./reports/rocketmq-rootcause-experiments-20261115.md) — RocketMQ 事务消息重构、容量诊断与反事实对照
  - [stock-bucket-ab-20261115.md](./reports/stock-bucket-ab-20261115.md)、[stock-bucket-closure-evidence-20261115.md](./reports/stock-bucket-closure-evidence-20261115.md) — 库存分桶 A/B 对照与收尾证据
- `validation/`：阶段性自动化回归与实验输出记录
