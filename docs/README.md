# Lottery 文档导航

日常开发与 Agent 检索优先看顶层活文档与 [specs/](./specs/index.md)；`archive/` 保留历史阶段实测报告与验证记录。

## 现行文档

| 路径 | 用途 |
| --- | --- |
| [specs/index.md](./specs/index.md) | **唯一现行技术规范**：模块边界、HTTP 契约、热路径单 Lua 与微批消息、6 表事务、Redis/缓存、错误日志与测试门禁 |
| [architecture.md](./architecture.md) | 系统架构总览、核心链路与组件取舍 |
| [interview-architecture.md](./interview-architecture.md) | 面试视角的设计取舍、一致性方案与已知边界 |
| [web-demo.md](./web-demo.md) | 同源幸运转盘本地演示与账户切换指南 |
| [PROJECT_STATUS.md](./PROJECT_STATUS.md) | 当前项目状态精简快照 |
| [DEVLOG.md](./DEVLOG.md) | 近期实质开发与验证记录 |
| [sql/](./sql/) | 6 表完整建库脚本 `lottery-schema.sql` 与演示种子 `lottery-demo-seed.sql` |

## 历史实验报告与验证记录

| 路径 | 内容 |
| --- | --- |
| [archive/README.md](./archive/README.md) | 历史实验报告与验证证据索引 |
| [archive/reports/](./archive/reports/) | 历史阶段 RocketMQ 与分桶对照实验报告 |
| [archive/validation/](./archive/validation/) | 历史阶段自动化回归汇总与压测原始汇总 |

> 另：仓库根目录下 `doc/performance/` 保留独立压测与演示脚手架，说明见 [doc/README.md](../doc/README.md)。
