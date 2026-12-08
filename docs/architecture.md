# Architecture Notes

本文记录当前主线（单库 6 表、热路径 Redis 分片单 Lua 原子决策与 RocketMQ 微批异步落库）的架构决策、组件职责与已知约束。详细契约见 [技术规范索引](./specs/index.md)。

---

## 1. 架构总览

```text
              HTTP
               │
        LotteryController          (interfaces —— 身份、参数、限流与 DTO)
               │
        ActivityProcessImpl        (application —— 热路径编排与回放)
               │
     DrawBatchCoordinator          (application —— 动态攒批 + 微批投递 MQ)
      ┌────────┴────────┐
RedisDrawGateway   RocketMqProducer / Consumers   (infrastructure / application)
(分片单 Lua + WAL)      │
                 OrderRepository   (infrastructure —— JDBC 单事务批写 6 表)
```

分层职责：

* **interfaces**：HTTP adapter 与同源静态演示页，不做业务规则，禁止直接依赖 DAO/PO。
* **application**：热路径用例编排、微批聚合器、RocketMQ 收发与 Spring 定时补偿任务。
* **domain**：活动生命周期、加权随机抽样、微批长度前缀编解码、网关/仓储接口与发奖抽象。
* **infrastructure**：MySQL 6 表持久化、JDBC 批写事务、Redis 分片单 Lua 网关与两级缓存。

MyBatis、JDBC 批写与 `TransactionTemplate` 共用一个 Hikari 数据源，事务在对应仓储内管理。

## 当前业务约束与核心主链路

系统只限制每位用户的个人参与次数与当前活动的奖品库存。活动保存名称、时间、状态和个人次数；独立奖池通过 `activity_id` 关联活动。同一目录奖品可用于多个活动，概率和库存各自独立。

```mermaid
flowchart TD
    H[认证、Semaphore、Redis 全局和用户令牌桶] --> C[两级缓存读活动配置与奖池快照]
    C --> D[内存加权随机采样 + Snowflake 预生成 ID]
    D --> G[DrawBatchCoordinator 动态攒批 <=128]
    G --> L[Redis 分片单 Lua：幂等、额度、聚合扣库存、写 WAL]
    L --> R[立即返回 HTTP 响应]
    L --> MQ[后台攒批 <=1024 / 25ms 发 RocketMQ]
    MQ --> DB[消费端合并 + JDBC 单事务批写 4 表]
    DB --> WAL[事务提交后清理 Redis WAL + 批量触发发奖]
    WAL --> F[单 SQL 批量 CAS 更新发奖终态]
```

启动活动在行锁内检查 `READY` 和时间窗口，以 `SETNX` 预热奖品库存到 Redis 后 CAS 为 `RUNNING`。热路径由 Redis 分片单 Lua 原子决策并写 `lottery_fast_wal`；消费端在 MySQL `READ COMMITTED` 单事务内直连 JDBC 批量写入参与、额度、扣库存与订单，提交成功后再清理 WAL 并批量发奖。

## 2. 组件存在理由

### Redis
接口令牌桶、热路径分片单 Lua 原子决策引擎（32 分片 `lottery_fast_req_*`、16 分片 `lottery_fast_quota_*`、奖品库存 Key 与 `lottery_fast_wal`）及配置 L2 缓存。库存 Key 缺失显式报错，绝不伪装售罄；WAL 在 MySQL 落库提交后才清理，超时由定时任务补发。

### RocketMQ 与发奖 Outbox
`DefaultMQProducer` 按 1,024 条/包或 25ms 投递长度前缀无损编码的微批事件，大幅压缩 Broker 刷盘放大；发奖同样按批投递并在 `draw_order.fulfillment_retry_at` 保留 Outbox 定时补发兜底。

### Caffeine
活动配置（15s，带原子版本戳防关闭后并发旧读回填）与 `ActivityPrizeSnapshot`（60s）均走 Caffeine L1 + Redis L2 两级缓存，配置事务提交后 `afterCommit` 失效。

### MySQL 单库 6 表布局
`activity`、`award`、`activity_prize`、`user_activity_quota`、`draw_participation`、`draw_order` 共用单一 MySQL 库；消费端按 `(activityId, uId)` 与 `(activityId, awardId)` 聚合且升序更新防死锁，通过唯一约束与单事务保证不超卖、不重扣、不重复建单。

## 3. 抽奖概率模型

* 快照构建：`BigDecimal` `award_rate × 1,000,000` 向下取整为整数权重；总和 > 100% 直接抛异常 fail-fast。
* 总和不足 100% 的差额整体划入 `NO_PRIZE`（采样数组尾部 `null` 槽位），不把剩余概率重新分配给真实奖品。
* 采样：`ThreadLocalRandom.nextLong(totalWeight) + 1`，对前缀和数组二分。
* 运行期命中已售罄奖品 → 本次视为未中奖并告警日志，**不做重新归一化**。

## 4. 状态机

```text
DRAFT(1) ──确认就绪──▶ READY(4) ──到开始时间──▶ RUNNING(5) ──到期/关闭──▶ CLOSED(7)
                          │
                          └──人工下线──▶ CLOSED(7)
```

落地为单条 CAS：`UPDATE activity SET state=:target WHERE activity_id=:id AND state=:expected`，影响行数为 0 表示并发冲突或非法前置状态。

## 5. 测试体系

| 层级 | 内容 | 环境 |
| --- | --- | --- |
| 单元测试（默认门禁） | 概率抽样、热路径单 Lua 编排与回放、微批编解码、WAL/Outbox 回调、降级事务回滚、缓存提交后失效、Web 持久化边界与规范链接检查 | 无需外部环境（`mvn clean test`） |
| 真实中间件回归 | `DemoAccountsManualIT`、`DrawAdmissionRedisManualIT`、`FulfillmentEventStatusCasManualIT` 与 SQL 专项 | 专用隔离 Docker Compose，见 [测试与质量门禁](./specs/testing-and-quality.md) |

历史迁移（V5/V6/V7/V8）与历次故障/压测报告归档在 [docs/archive/](./archive/README.md)。
