# Lottery 文档导航

本目录将**现行文档**与**历史归档**物理分离：日常开发与 Agent 检索只看顶层活文档和 [specs/](./specs/index.md)；`archive/` 仅保留历史演进与实验证据，不代表当前实现。

## 现行文档（V9 主线）

| 路径 | 用途 |
| --- | --- |
| [specs/index.md](./specs/index.md) | **唯一现行技术规范**：模块边界、HTTP 契约、RocketMQ 事务消息、单库/八桶事务、Redis/缓存、错误日志与测试门禁 |
| [architecture.md](./architecture.md) | 系统架构总览、核心事务链路与组件取舍 |
| [interview-architecture.md](./interview-architecture.md) | 面试视角的设计演进、一致性方案与已知边界 |
| [stock-bucket-rollout.md](./stock-bucket-rollout.md) | V9 库存分桶的部署、核对 SQL 与回退边界 |
| [web-demo.md](./web-demo.md) | 同源幸运转盘本地演示与账户切换指南 |
| [PROJECT_STATUS.md](./PROJECT_STATUS.md) | 当前项目状态精简快照 |
| [DEVLOG.md](./DEVLOG.md) | 近期实质开发与验证记录 |
| [sql/](./sql/) | 当前完整建库脚本 `lottery-schema.sql`、演示种子、V9 迁移及历史迁移脚本 |

## 历史归档（不代表当前实现）

| 路径 | 内容 |
| --- | --- |
| [archive/README.md](./archive/README.md) | 归档说明与索引 |
| [archive/migrations/](./archive/migrations/) | 历史架构演进与迁移文档（取消活动总库存、V3/V5/V6/V7/V8、旧 Kafka Outbox） |
| [archive/reports/](./archive/reports/) | 历史审计、故障评估、Kafka/RocketMQ/库存分桶压测与诊断报告 |
| [archive/validation/](./archive/validation/) | 各阶段回归与验证原始 JSON/记录 |

> 另：仓库根目录下 `doc/` 保留独立压测脚手架（`doc/performance/`）与历史迁移测试依赖的旧 SQL（`doc/sql/`），说明见 [doc/README.md](../doc/README.md)。
