# 性能压测契约

## 范围与工具位置

修改或运行压测脚本时阅读。脚本位于 `doc/performance/`，直接驱动生产 HTTP、Redis、MySQL 本地事务、RocketMQ 事务消息与 Spring 定时补偿，不以 Mock 代替实测。最新 RocketMQ 与八桶对照证据见 [RocketMQ 重构报告](../archive/reports/rocketmq-transactional-report.md) 与 [库存分桶收尾对照](../archive/reports/stock-bucket-closure-evidence-20261115.md)。

## 隔离环境与常用入口

- 专用端口：MySQL `13349`、Redis `17579`、RocketMQ NameServer `29876`、Broker `20911`、压测应用 `18190`（绑定 `127.0.0.1`）。
- 常用命令：`environment.py up|init|stop|clean` 管理隔离栈；`run.py` 执行单轮压测；`analyze.py` 逐 ID 对账；`diagnostics.py` 汇总资源与 SQL 增量；`check_stability.py` 判定稳定性门槛；`semantics.py` 验证幂等；`stop.py <结果目录>` 校验 `PerfHarness` 进程身份后停止应用；`preflight.py` 与 `mysql_diagnosis.py` 均为只读采集，不自动启停实例。
- 测试控制面 `/__perf/*` 仅在独立 `PerfHarness` 启动器装配，严禁进入生产 Controller。

## 数据准备与口径硬约束

- `init` 仅接受空 Schema 并加载 [lottery-schema.sql](../sql/lottery-schema.sql)；通过生产生命周期 `READY → RUNNING` 预热 Redis，严禁直接写库状态或运行期回填 Redis。
- 到达速率、完成速率、HTTP 状态与业务码分开统计；不得把 `HTTP 200/s` 或未中奖 RPS 当作中奖主链路稳定容量。
- 逐 ID 核对 `HTTP → take → order → ledger`，验证个人次数消耗、Redis/MySQL 奖品消耗、重复订单/账本、负库存、`BLOCKED`、发奖终态与 RocketMQ 消费组 Lag。
- 稳定性标准须在持续测试前固定；失败或未收敛轮次须原样保留证据并非零退出，禁止放宽门槛或抹去失败场次。
- 宿主机存在明显主动换页或共享负载干扰时，标记环境不可比并停止容量/A-B 结论认定。
