# Lottery 文档导航

日常开发与 Agent 检索优先看顶层活文档与 [specs/](./specs/index.md)；`archive/` 保留当前 V9 主线（RocketMQ 事务消息 + 八桶库存）的实测报告与验证记录。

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
| [sql/](./sql/) | 当前 V9 完整建库脚本 `lottery-schema.sql`、演示种子与 `V9__stock_buckets.sql` |

## V9 实验报告与验证记录

| 路径 | 内容 |
| --- | --- |
| [archive/README.md](./archive/README.md) | 实验报告与验证证据索引 |
| [archive/reports/](./archive/reports/) | RocketMQ 事务消息、容量诊断与八桶库存对照实验报告 |
| [archive/validation/](./archive/validation/) | V9 自动化回归汇总与 RocketMQ 压测/故障恢复原始汇总 |

> 另：仓库根目录下 `doc/performance/` 保留独立压测与演示脚手架，说明见 [doc/README.md](../doc/README.md)。
