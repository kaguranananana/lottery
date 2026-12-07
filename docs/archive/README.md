# V9 实验报告与验证记录

> 本目录保留当前 **V9 主线（RocketMQ 事务消息 + 默认八桶库存）** 的压测、故障恢复、容量诊断与对照实验证据。
>
> 查阅当前技术契约与架构，请阅读 [docs/specs/index.md](../specs/index.md) 与 [docs/architecture.md](../architecture.md)。

## 目录结构

- `reports/`：V9 实验与诊断报告
  - [rocketmq-transactional-report.md](./reports/rocketmq-transactional-report.md) — RocketMQ 事务消息重构、SIGKILL 恢复与四档 JMeter 负载验证
  - [rocketmq-capacity-diagnosis-20261115.md](./reports/rocketmq-capacity-diagnosis-20261115.md)、[rocketmq-rootcause-experiments-20261115.md](./reports/rocketmq-rootcause-experiments-20261115.md) — RocketMQ 容量诊断与反事实对照实验
  - [stock-bucket-ab-20261115.md](./reports/stock-bucket-ab-20261115.md)、[stock-bucket-closure-evidence-20261115.md](./reports/stock-bucket-closure-evidence-20261115.md) — 八桶库存 A/B 对照与收尾证据
- `validation/`：V9 验证记录与原始汇总
  - [engineering-quality-20261115.md](./validation/engineering-quality-20261115.md) — 2026-11-15 默认八桶与库存一致性全量验证记录
  - `rocketmq-20261114/` — RocketMQ 事务版测试汇总、进程退出记录与四档压测对账数据
