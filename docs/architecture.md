# Architecture Notes

本文记录当前主线（V9：单库、活动独立奖池、RocketMQ 事务消息与八桶库存）的架构决策、组件职责与已知约束。详细契约见 [技术规范索引](./specs/index.md)；历史逐类审计见 [refactor-audit.md](./archive/reports/refactor-audit.md)。

---

## 1. 架构总览

```text
              HTTP
               │
        LotteryController          (interfaces —— 身份、参数、限流与 DTO)
               │
        ActivityProcessImpl        (application —— use case 编排 / MQ 触发)
     ┌─────┴──────────┐
ActivityPartakeImpl   DrawExecutor ── AwardOrderImpl   (domain —— 业务规则)
               │
       Repository 接口（domain 定义）
               │
  ActivityRepository / ActivityPrizeRepository / DrawParticipationRepository /
  OrderRepository                       (infrastructure —— MyBatis+Redis+本地事务)
```

分层职责：

* **interfaces**：HTTP adapter 与同源静态演示页，不做业务规则，禁止直接依赖 DAO/PO。
* **application**：use case 编排（draw 幂等回放、RocketMQ 收发、Spring 定时任务）。
* **domain**：参与资格检查、状态机转换矩阵、加权随机抽样、订单创建语义、发奖抽象。
* **infrastructure**：MyBatis、Redis（库存/锁/缓存）、本地事务边界。

MyBatis 与 `TransactionTemplate` 共用一个 Hikari 数据源，事务在对应仓储内管理。

## 当前业务约束与事务主链路

系统只限制每位用户的个人参与次数与当前活动的奖品库存。活动保存名称、时间、状态和个人次数；独立奖池通过 `activity_id` 关联活动。同一目录奖品可用于多个活动，概率和库存各自独立。运维与分桶升级见 [V9 库存分桶上线说明](./stock-bucket-rollout.md)；历史 V8 迁移见 [V8 活动奖池切换](./archive/migrations/activity-prize-pool.md)。

```mermaid
flowchart TD
    H[认证、Semaphore、Redis 全局和用户令牌桶] --> R[请求号幂等检查与未完成参与归属]
    R --> A[校验活动状态和时间]
    A --> T1[TX1：条件扣个人次数 + 创建 take]
    T1 --> D[加权随机抽奖]
    D -->|NO_PRIZE| N[消费 take，消耗一次机会]
    D -->|命中奖品| HMSG[RocketMQ Half Message]
    HMSG --> T2[TX2：参与 CAS、Redis 预扣、插入订单]
    T2 -->|提交或回查| K[事务消息可投递]
    T2 -->|售罄| N
    T2 -->|异常| E[保留原请求与未消费参与]
    K --> T3[TX3：唯一结算账本与条件扣库存]
    T3 --> I[库存终态 CAS 登记发奖义务]
    I --> F[RocketMQ 普通消息与本地发奖 CAS]
```

TX1 原子扣次并创建参与。TX2 的 Redis Lua 同时登记预扣，崩溃后使用参与行锁和已提交订单回收或清除。Broker 回查同样以订单、截止时间和参与行锁判定事务状态。TX3 结算失败回滚新账本，再由订单 CAS 写 `BLOCKED`。已存在的唯一账本证明同订单已结算。

启动在活动行锁内检查 `READY` 和活动时间，以 `SETNX` 建立奖品库存后 CAS 为 `RUNNING`。重复预热保留已有余额；`RUNNING` 和 `CLOSED` 的缺键必须对账。预热失败仍为 `READY`。

## 2. 组件存在理由

### Redis
接口令牌桶、活动奖品库存原子预扣、抽奖并发防重入锁、`ActivityPrizeSnapshot` L2 和活动配置缓存。Redis 不承担“最终是否处理过”的事实判定，幂等事实在 MySQL 唯一约束中。

库存 Lua 原子检查余量、登记预扣并扣减。回补须在持有参与锁且不存在对应订单时执行，归还后删除标记。库存 Key 缺失显式报错并保留原参与，恢复余额需要对账。

### RocketMQ 与订单对账
库存事务消息连接 TX2 提交与库存首发；发奖走普通消息。库存完成 CAS 校验匹配的已提交账本，同时登记发奖义务。Spring 定时扫描承担发奖首发失败、孤立预扣对账与库存超过回查窗口后的恢复。协议与实测见 [RocketMQ 事务消息重构报告](./archive/reports/rocketmq-transactional-report.md)。

### 库存账本与分桶
结算账本 `INSERT` 与库存条件 `UPDATE` 在 TX3 同事务提交，重复消息通过 `UNIQUE(order_id)` 去重。新建奖品默认拆为 8 个 MySQL 库存桶分散热点行锁竞争，存量单行奖品保持兼容。

### Caffeine
`ActivityPrizeSnapshot` 是每次抽奖必需、活动运行期基本不变的热点读：Caffeine L1（60s, max 10000）+ Redis L2（600s + 0..120s 抖动）。一致性边界明确为**短 TTL 最终一致**，不做跨实例广播失效。配置事务的缓存失效延迟到 `afterCommit`，回滚不删除。

### MySQL 单库布局
`draw_participation`、`user_activity_quota`、`draw_order`、`activity_prize`、`award_stock_bucket` 与 `award_stock_settlement` 共用单一 MySQL 库，由各表唯一约束守住业务不变量。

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
| 单元测试（默认门禁） | 概率抽样、请求幂等、并发锁、缓存提交后失效、Snowflake 节点、Web 持久化边界与规范链接检查 | 无需外部环境（`mvn clean test`） |
| 真实中间件回归 | `FinalBusinessE2eManualIT`、`DemoAccountsManualIT`、`RedisStockFailureManualIT` 与 SQL 专项 | 专用隔离 Docker Compose，见 [测试与质量门禁](./specs/testing-and-quality.md) |

历史迁移（V5/V6/V7/V8）与历次故障/压测报告归档在 [docs/archive/](./archive/README.md)。
