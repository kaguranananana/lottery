# Lottery 项目状态

更新时间：2026-12-01

## 当前主线快照

- **架构版本**：V9 主线 — 5 个 Maven 模块单体部署（Java 8 / Spring Boot 2.3.5）、单一 MySQL 库、活动独立奖池（V8）、RocketMQ 事务库存消息 + 普通发奖消息、新建奖品默认 8 个 MySQL 库存桶（存量单行兼容）、Spring 原生定时补偿、同源抽奖演示页（支持 `demo-a` / `demo-b` / `demo-c` 会话切换）。
- **文档与规范体系**：已彻底卸载 Trellis 工作流与技能，现行技术规范统一收口在 [docs/specs/index.md](./specs/index.md)（由 `ActiveSpecLinksTest` 自动守门），历史重构与压测报告统一归档在 [docs/archive/README.md](./archive/README.md)。
- **最近一次完整业务验证（2026-11-15）**：Java 8 默认单测 55 项、隔离中间件回归 44 项（含默认八桶 `mq-e2e/verify.sh`）、SQL 专项 31 项全部通过；详见 [engineering-quality-20261115.md](./archive/validation/engineering-quality-20261115.md)。

## 已知边界与待办

- 发奖处理器当前为本地模拟实现，尚未接入真实第三方渠道。
- 中间件验证基于单机隔离栈（单 RocketMQ Broker、单 MySQL、单 Redis），未验收生产级高可用与多实例部署（多实例须显式分配不同 `LOTTERY_WORKER_ID`）。
- 运行期 Redis 缺 Key 与库存 `BLOCKED` 仍需人工核对账本后显式释放，暂无自动化跨存储对账闭环。

> 历史演进与每次改动详情见 [DEVLOG.md](./DEVLOG.md)；更新本文件时只维护精简现状，不堆砌历史日志或个人本机运维记录。
