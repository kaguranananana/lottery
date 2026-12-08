# Lottery 项目状态

更新时间：2026-12-08

## 当前分支快照（`perf/redis-lua-async-batch`）

- **架构版本**：在 V9 主线基础上实现**热路径 Redis 分片单 Lua 原子决策 + RocketMQ 大微批异步落库 MySQL**（无数据库 Schema DDL 变更）：
  - 入口热路径：活动配置与奖池快照均走 Caffeine L1 + Redis L2（带活动失效版本戳防并发旧读回填）；并发 HTTP 请求经 `DrawBatchCoordinator` 动态聚合成批，1 次分片 Redis Lua 原子完成幂等判定、库存键校验、用户额度扣减、库存扣减与持久化 WAL 登记后即刻返回 HTTP 响应；
  - 异步持久化：后台按 1,024 条/包通过长度前缀无损编码发往 RocketMQ；库存消费者在 `READ COMMITTED` 单事务内直连 JDBC 批量写入参与、额度、账本、库存桶与订单，仅在 MySQL 批事务提交后再清理 Redis WAL 并批量触发发奖；
  - 活动关闭/过期后仍允许已受理请求按原 `requestId` 恢复，中奖回放优先读取已落库订单冻结快照与真实 `fulfilled_at`。
- **最近验证（2026-12-08）**：Java 8 `mvn clean test` 64/64 通过；隔离 Docker（MySQL 8.0.46 2CPU 双 1 刷盘 + RocketMQ 5.3.4 2CPU `SYNC_FLUSH` + Redis 7.2.16）上 6 项语义边界 E2E 与同条件空库对照实测全部通过并逐笔对账 PASS（V9 64t `698 RPS` / E2E `372/s` → 优化后 64t `11,163 RPS` / 256t `20,693 RPS` / E2E `6,099/s` / 纯入口峰值 `36,013 RPS`）。

## 已知边界与待办

- **Redis 持久化窗口（路线 B 架构权衡）**：HTTP 成功响应依赖于 Redis Lua 原子写入（含 WAL）而非同步 MySQL/Broker 刷盘；生产部署须开启 Redis AOF（`everysec`）与主从持久化（亚秒级 RPO 窗口）；强零 RPO 场景请沿用 `main` 分支 V9 同步链路。
- **存量活动切换与回滚要求**：本方案默认适用于新活动或停写切换窗口。存量已运行活动切换前须在停写窗口同步既有 `user_activity_quota` 与已完成 `request_id` 至 Redis；回滚至 `main` 前须先停写抽奖入口，待本分支消费完两类批消息、排空 WAL 与 Broker Lag 并核对 Redis/MySQL 库存与账本一致后再切回旧版（旧版消费者仅解码单条 JSON，不可直接消费紧凑批消息）。
- **旧版同步 E2E 用例差异**：`FinalBusinessE2eManualIT` 中依赖“消费者停机时 MySQL 已同步建单”的断言属于 V9 同步建单契约，在异步落库分支下需按最终落库时序适配。
- 发奖处理器当前为本地模拟实现，尚未接入真实第三方渠道。

> 历史演进与每次改动详情见 [DEVLOG.md](./DEVLOG.md)；更新本文件时只维护精简现状，不堆砌历史日志或个人本机运维记录。
