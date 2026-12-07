# Lottery 实际性能压测复现

> 压测口径与硬约束见 [性能压测契约](../../docs/specs/performance-testing.md)；V9 RocketMQ 事务消息与八桶库存实验结论见 [RocketMQ 事务与故障验证报告](../../docs/archive/reports/rocketmq-transactional-report.md) 与 [库存分桶对照实验](../../docs/archive/reports/stock-bucket-closure-evidence-20261115.md)。

## 隔离环境与端口

使用 MySQL `13349`、Redis `17579`、RocketMQ NameServer `29876` / Broker `20911` 和压测应用 `18190`（均绑定 `127.0.0.1`）。压测启动器使用 JDK 17，应用仍以 Java 8 为编译目标；JMeter 5.6.3 可直接执行仓库内置的 `draw.jmx` / `paced.jmx`。

```bash
python3 doc/performance/environment.py up
bash lottery-interfaces/src/test/resources/mq-e2e/create-topics.sh lottery-rocketmq-perf-broker-1 20911
python3 doc/performance/environment.py init
bash doc/performance/build.sh
bash doc/performance/start.sh doc/performance/results/rocketmq-run --lottery.draw.admission.enabled=false
```

> `environment.py init` 仅接受空 Schema 并加载 [lottery-schema.sql](../../docs/sql/lottery-schema.sql)，不会覆盖已有数据；`PerfHarness` 只额外装配本地控制面 `/__perf/*`，抽奖、事务、Redis、RocketMQ 与模拟发奖均执行生产代码。

## 运行压测与对账

在另一个终端执行，每轮使用新的活动号（如 40 / 80 / 120 RPS 使用 `--duration 205`，150 RPS 使用 `--duration 315`）：

```bash
python3 doc/performance/run.py --session rocketmq-run --name rate40 --id 810140 --target-rps 40 --threads 72 --duration 205 --warmup 15 --ramp 5 --users 65000 --jmeter /path/to/jmeter
python3 doc/performance/check_stability.py doc/performance/results/rocketmq-run/rate40
python3 doc/performance/diagnostics.py doc/performance/results/rocketmq-run/rate40
```

常用专项脚本：

```bash
# 幂等与未完成请求归属验证（需在关闭限流的压测进程下运行）
python3 doc/performance/semantics.py --session rocketmq-run

# 压测前宿主机资源与 SQL 执行计划只读诊断（不启停容器）
python3 doc/performance/preflight.py doc/performance/results/rocketmq-run/preflight-1
python3 doc/performance/mysql_diagnosis.py doc/performance/results/rocketmq-run/mysql

# RocketMQ 进程 SIGKILL 故障恢复演练
python3 doc/performance/rocketmq_process_crash.py /tmp/lottery-crash-check 810013 810014

# 独立库验证 V9 库存分桶前向迁移
python3 doc/performance/verify_stock_migration.py
```

采集项包括 JTL、MySQL digest、库存和发奖完成时间、RocketMQ 两组实际队列位点、Redis 与数据库终态逐 ID 对账。`0000` 为中奖下单成功，`D001` 为未中奖，`D006/D007` 为处理中/原请求未完成；HTTP 200 不等于业务成功。

## 停止与安全清理

```bash
python3 doc/performance/stop.py doc/performance/results/rocketmq-run
python3 doc/performance/environment.py stop
# 需要从空库重跑时再清理专用 Docker 项目（仅操作 lottery-rocketmq-perf）
python3 doc/performance/environment.py clean
```

本地生成的 `doc/performance/results/` 原始压测产物与 `.classes/` 默认由 `doc/performance/.gitignore` 忽略，不提交入库。
