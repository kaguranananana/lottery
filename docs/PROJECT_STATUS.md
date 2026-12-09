# PerkFlow 项目状态

更新时间：2026-12-09

## 当前主线快照（`main`）

- **项目定位与归档**：项目已定名为 **PerkFlow（高并发营销权益发放与异步履约引擎）**，全仓 Maven 模块（`perkflow-*`）、包名（`com.anontokyo.perkflow`）、配置前缀（`perkflow.*`）、Redis Key、RocketMQ Topic 与 Schema 均已统一；原早期 V9 同步分桶架构已通过 Git Tag `archive/legacy-v9-buckets` 归档保留。
- **架构现状（纯 6 表 + 热路径分片单 Lua + RocketMQ 微批异步落库）**：
  - **MySQL 单库 6 表**：`activity`、`award`、`activity_prize`、`user_activity_quota`、`draw_participation`、`draw_order`。
  - **入口热路径（零同步 MySQL IO）**：活动配置（15s，带版本戳防关闭后旧读回填）与权益池快照（60s）走 Caffeine L1 + Redis L2；并发 HTTP 请求经 `DrawBatchCoordinator` 动态聚合成批（≤128），1 次分片 Redis Lua 原子完成幂等判定（32 分片）、库存键校验、用户配额扣减（16 分片）、批内聚合库存扣减与持久化 WAL 登记后即刻返回 HTTP 响应。
  - **异步微批落库与批量履约**：后台按 1,024 条/包（≤25ms）经 `DrawBatchCodec` 无反射长度前缀编码，由 `DefaultMQProducer` 发往 RocketMQ；库存消费者合并多包在 `READ COMMITTED` 单事务内直连 JDBC 批量写入参与、聚合更新额度、聚合条件扣减 `activity_prize.award_surplus_count` 并写入订单，仅在 MySQL 批事务提交后再清理 Redis WAL 并批量触发履约；履约消费者单 SQL 批量 CAS 更新终态；超时 WAL（>30s）与到期未履约 Outbox 由 `PerkFlowScheduledTasks` 定时补偿。
  - **回放语义**：活动关闭/过期后仍允许已受理请求按原 `requestId` 恢复，命中回放先预读 WAL 冻结快照再查已落库订单（优先返回订单冻结快照与真实 `fulfilled_at`）。
- **基准压测与高可用实测快照（2026-12-08）**：
  - 单 Redis 隔离 Docker 基线（MySQL 8.0.46 2CPU 双 1 刷盘 + RocketMQ 5.3.4 2CPU `SYNC_FLUSH` + Redis 7.2.16）纯 6 表空库实测全部 PASS：JMeter 64t HTTP `6,973 RPS`（末段 `8,399 RPS`，P50 `8ms` / P99 `20ms`，端到端履约 `6,449/s`，152,488 单 `4.77s` 排空）、256t HTTP `9,753 RPS`（末段 `11,362 RPS`，P50 `23ms` / P99 `58ms`，端到端履约 `6,225/s`，258,987 单 `10.35s` 排空，注：JMeter 客户端固定限 2 核）；`semantics.py` PASS；`mysql_diagnosis.py` 411,527 笔全量对账 0 偏差、0 死锁、履约 Outbox 扫描 `0` 行（`0.011ms`）。
  - **Redis 1 主 2 从 + 3 哨兵高可用实测（生产代码零改动）**：隔离 Docker 部署 [compose-redis-sentinel.yml](../doc/performance/compose-redis-sentinel.yml)（3 节点 AOF `everysec` + `min-replicas-to-write 1` + 3 Sentinel `quorum=2`），`redis_failover_test.py` 强停主节点 `redis-1` 后 `5.07s` 选出新主 `redis-2`、应用 `1.9ms` 内自动切主恢复、期间 1,233 笔实时请求 100% HTTP 200（`0000`）、旧主重启自动降级为从节点追平、1,274 笔全量对账 0 偏差 PASS；切主后单机同 VM 压测 64t `2,591 RPS`（无 AOF 对照 `2,651 RPS`）、256t `3,494 RPS`（无 AOF 对照 `3,144 RPS`），`semantics.py` 与累计 292,463 笔 `mysql_diagnosis.py` 全部 PASS（单机 10 容器共享 Docker VM CPU/盘争用致整体延迟约 2.3x，生产须跨宿主机/可用区部署）。

## 已知边界与待办

- **Redis 持久化窗口（核心架构取舍）**：HTTP 成功响应依赖于 Redis Lua 原子写入（含 WAL）而非同步 MySQL/Broker 刷盘；生产部署须开启 Redis AOF（`everysec`）与主从持久化（亚秒级 RPO 窗口）。
- **新库初始化与切换/回滚边界**：6 表精简 Schema 直接用于全新 `perkflow` 库初始化（[perkflow-schema.sql](./sql/perkflow-schema.sql)）。因全量更名变更了库名（`lottery` → `perkflow`）、Redis Key（含 `perkflow_fast_wal`）与 RocketMQ Topic，不支持热切换或直接 `git revert` 带流量回退；任何双向切换或回退至 `archive/legacy-v9-buckets` 均须先停写入口、等待旧版消费者排空 WAL 与两类 MQ 队列并完成全量对账。直接清理 Redis 状态并重建目标库仅适用于可丢弃且使用全新活动的测试栈；若需保留已有库中的 `RUNNING` 活动，恢复流量前必须按目标版本前缀同步恢复库存、用户剩余额度与请求幂等快照，防止 Lua 将缺失额度视为初始额度导致超发。
- 履约处理器当前为本地模拟实现，尚未接入真实第三方渠道。

> 历史演进与每次改动详情见 [DEVLOG.md](./DEVLOG.md)；更新本文件时只维护精简现状，不堆砌历史日志或个人本机运维记录。
