# Interview Architecture — 面试叙事

> 这份文档用面试语言回答四个问题：为什么这样设计、原设计哪里有问题、为什么做架构减法、每类一致性与并发问题如何解决。内容已同步至当前 **V9 主线（单库 + 活动独立奖池 + RocketMQ 事务消息 + 八桶库存）**，重点讲工程因果而非技术名词堆砌。

---

## 1. 一句话定位

这是一个单体部署、分层清晰的高并发抽奖系统。当前只保留**用户个人参与次数**和**活动独立奖品库存**两种约束；活动直接持有奖品概率与库存，不再经过中间策略实体。重构前的问题是“复杂度放错了位置”——大量代码花在无实际业务差异的 Factory/State/Dubbo RPC/规则树样板上，而决定系统正确性的库存幂等、请求幂等和消息状态收敛反而存在真实缺陷。

## 2. 原设计哪里有问题（先做逐类审计）

历史逐文件审计见 [refactor-audit.md](./archive/reports/refactor-audit.md)，最关键的四个缺陷：

1. **同一订单可能扣两次 MySQL 库存（严重）**：原消费者先累加式 `surplus - 1`，再改订单状态，最后写 Redis DONE 标记。中间任意一步崩溃重投都会重复扣减，且 Redis 标记带 TTL、丢失即失效。
2. **历史活动库存同步链路会漂移（已移除）**：原设计把 Redis 剩余量绝对值发 MQ 覆盖 MySQL，乱序/丢消息必然导致双边永久偏差。后续取消全场总名额限制并彻底删除该链路。
3. **库存 Key 缺失时从 MySQL 回填导致“库存复活”**：异步结算存在滞后窗口，MySQL 余量偏大，Key 丢失时直接回填会凭空多出库存。
4. **锁与幂等语义混淆**：防重锁 value 固定 `"1"`、finally 直接 `DEL` 可能误删他人锁；只有防重没有持久化请求幂等，超时重试多扣次数；概率 `rate*100→int` 截断小概率，售罄后动态归一化会悄悄抬高其他奖品中奖率。

## 3. 为什么做架构减法

判断标准：**每个抽象或中间件必须对应真实失败场景或业务差异，否则删除。**

| 删除项 | 理由 |
| --- | --- |
| `lottery-rpc` + Dubbo + Nacos | 单体部署无外部 RPC 消费者，多层 DTO 转换不构成边界，收敛为 HTTP Controller |
| 规则树引擎（30+ 类 + 3 张表） | 主链路不经过树，仅服务演示接口，与抽奖核心复杂度无关 |
| 7 个 State 类 + Map 注册 | 生产只有有限状态转换，DB 层本就是 CAS，收敛为带转换矩阵的 `ActivityLifecycleService` |
| 两套概率算法与中间 `draw_config` 实体 | 统一为快照整数权重 + 二分采样，活动直接拥有独立奖池 |
| 分库分表路由 + XXL-Job | 单库 + 索引与分桶足以应对当前规模；移除跨库协调成本，改为 Spring 原生定时任务 |
| Kafka 订单 Outbox 首发链路 | 切换为 RocketMQ 事务消息，消除高频首发领取/发送回写 SQL 开销 |
| DONE Redis Guard / 全量实体 L1 | 幂等事实回归 MySQL 唯一约束；L1 仅保留高频只读的 `ActivityPrizeSnapshot` |

## 4. 核心一致性与高并发设计

### 4.1 入口准入与请求幂等（重复点击 ≠ 幂等）
- **入口保护**：Servlet Principal 认证 + 本机 Semaphore 并发控制 + 单条 Redis Lua 原子检查全局与用户活动令牌桶；429/503 回显原 `requestId` 供重试。
- **持久化幂等**：API 必带 `requestId`，由 `UNIQUE(u_id, activity_id, request_id)` 与生成列 `UNIQUE(u_id, unfinished_activity_id)` 兜底：
  - 已消费：回放原中奖订单或未中奖结果；
  - 未消费：复用原 `takeId` 继续，绝不重复扣次；
  - 其他未完成请求：返回 `D007` + `pendingRequestId` 引导客户端恢复。
- **防重短锁**：仅作并发优化，value 为随机 UUID token，释放走 Lua compare-and-delete。

### 4.2 Redis 预扣与事务消息（TX1 / TX2）
- **TX1**：同一 MySQL 事务内条件扣个人次数并建 take（先普通读判断存在性再条件 UPDATE，避免已有用户无变化 upsert 争抢主键 supremum 锁）。
- **Half Message + TX2**：命中奖品先发 RocketMQ 库存 Half Message；Broker 确认后进入 TX2，用参与 CAS 锁住 take，在单条 Redis Lua 内原子检查库存、登记预扣索引并扣减，最后写订单。
- **崩溃恢复与回查**：Broker 事务回查以已提交订单、30 秒执行窗口和参与行锁为依据（有订单 `COMMIT`，到期获锁仍无订单才 `ROLLBACK`）；孤立 Redis 预扣由定时扫描与同请求重试在参与行锁内按订单事实决定清理或原子回补。
- **缺 Key 保护**：运行期 Redis 库存 Key 缺失显式抛错并保留未消费 take，**严禁从滞后 MySQL 回填**；只有真实售罄才视为未中奖并消耗本次机会。

### 4.3 消费幂等与八桶库存热点优化（TX3）
消费库存事务消息在单个 MySQL 本地事务内完成：
```sql
BEGIN;
INSERT INTO award_stock_settlement(order_id, ...) ...; -- UNIQUE(order_id)
-- 若主键/唯一键冲突，说明早已结算，直接按幂等已处理返回
UPDATE award_stock_bucket SET remaining_count = remaining_count - 1
WHERE activity_id = ? AND award_id = ? AND bucket_id = ? AND remaining_count > 0;
COMMIT;
```
- **扣减幂等**：崩溃重投撞上 `UNIQUE(order_id)` 账本，保证同订单最多扣减一次 MySQL 库存；库存不足则回滚新账本并将订单 CAS 置为 `BLOCKED` 告警待对账。
- **库存分桶（V9）**：高频中奖场景下，单活动 5 种奖品直接更新 5 行 `activity_prize` 会造成严重 InnoDB 行锁等待。新建奖品默认拆为 **8 个库存桶**（`award_stock_bucket`），按订单离散命中桶并在桶耗尽时探测其他桶，统一读视图为 `v_activity_prize_stock_balance`，同时兼容存量单行模式。在单机 300 RPS 交错顺序对照实验中，8 桶方案将 MySQL 行锁等待次数分别降低了 **86.61%** 和 **86.07%**（详见 [库存分桶收尾对照](./archive/reports/stock-bucket-closure-evidence-20261115.md)）。
- **库存完成与发奖登记**：订单库存完成 CAS 校验匹配账本，并在同一条 SQL 登记发奖义务，随后发送普通发奖消息；模拟发奖处理器以 `orderId` 为幂等键，在单条 SQL 内写入实际发奖与事件终态。

## 5. 主动交代的工程边界

- **本地模拟发奖**：四种发奖处理器当前只写本地模拟状态，未接真实外部渠道；不能把本地 CAS 吹成外部副作用恰好一次。
- **单机中间件边界**：压测与回归均在单机隔离 Docker 栈（单 RocketMQ Broker 同步刷盘、单 MySQL、单 Redis）完成，未验证生产级多副本高可用与跨机房容灾；300 RPS 分桶对照存在部分场次积压，不能宣称已长期稳定支撑 300 RPS（完整四档 40/80/120/150 RPS 实测见 [RocketMQ 事务消息重构报告](./archive/reports/rocketmq-transactional-report.md)）。
- **人工对账边界**：运行期 Redis 缺 Key、库存结算 `BLOCKED` 仍走告警 + 人工核对账本后显式释放，尚未构建自动化跨存储对账平台。
