# 数据库与事务

## 持久化布局与 6 表 Schema

- 活动配置、奖品配置、活动奖池、用户额度、参与记录与中奖订单共用**单一 MySQL 库**（6 张核心表）与单个 Hikari 数据源：
  - `activity`：活动配置与状态机（`DRAFT(1)` / `READY(4)` / `RUNNING(5)` / `CLOSED(7)`）。
  - `award`：奖品基础元数据（类型、名称、内容）。
  - `activity_prize`：活动独立奖池、中奖概率 `award_rate`、总库存 `award_count` 与剩余库存 `award_surplus_count`（`CHECK` 约束保证 `0 <= award_surplus_count <= award_count`）。
  - `user_activity_quota`：用户活动次数额度（`UNIQUE(u_id, activity_id)`）。
  - `draw_participation`：抽奖参与流水与 `requestId` 持久化幂等源（`UNIQUE(take_id)`、`UNIQUE(u_id, activity_id, request_id)`）。
  - `draw_order`：中奖订单、冻结奖品快照与发奖 Outbox（`UNIQUE(order_id)`、`UNIQUE(take_id)`、`KEY idx_fulfillment_retry(fulfillment_retry_at, order_id)`）。
- 完整建库脚本为 [lottery-schema.sql](../sql/lottery-schema.sql)，演示数据为 [lottery-demo-seed.sql](../sql/lottery-demo-seed.sql)。
- MyBatis XML 位于 `lottery-interfaces/src/main/resources/mybatis/mapper/`；批量热写直连 JDBC `PreparedStatement.addBatch()` 并启用 `rewriteBatchedStatements=true`。

## 异步微批持久化事务边界

1. **单事务批量落库（`READ COMMITTED`）**：[OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 的 `persistDrawBatch` 在单个事务内按固定升序顺序完成全部写入：
   - 批内按 `takeId` 去重后，JDBC 批插 `draw_participation`；
   - 按 `(activityId, uId)` 聚合消耗并字典序排序，纯行锁批更新 `user_activity_quota`（仅缺失行 `INSERT IGNORE` 初始行后补扣，避免 Gap Lock 死锁）；
   - 按 `(activityId, awardId)` 聚合中奖数量并升序执行条件扣减 `UPDATE activity_prize SET award_surplus_count = award_surplus_count - delta WHERE award_surplus_count >= delta`；
   - JDBC 批插 `draw_order`（直接写入 `stock_settlement_event_status = COMPLETE(1)` 并设置 `fulfillment_retry_at = NOW(3) + 5s`）。
2. **幂等冲突与库存分歧降级**：
   - 遇唯一键冲突（MySQL `1062` / `DuplicateKeyException`）回滚整批，按 `draw_participation.take_id` 精准过滤已落库记录后重试批事务，极端并发碰撞再降级逐条 `INSERT IGNORE`；
   - 遇聚合扣库存不足回滚整批，自动降级逐条落库：库存充足的单正常结算发奖，库存分歧的单单独记参与与 `stock_settlement_event_status = BLOCKED(4)` 订单等待人工对账。
3. **批量发奖 CAS**：`markUserAwardGrantedBatch` 按 `orderId` 升序去重后执行单条 `UPDATE draw_order ... WHERE order_id IN (...) AND stock_settlement_event_status = 1 AND COALESCE(award_fulfillment_status, 0) != 1`，一步推进 `award_fulfillment_status = 1`、`fulfilled_at` 与 `fulfillment_event_status = 1`。

## 活动创建与 JDBC 驱动约束

- 活动创建以 `ActivityVO.activityId` 绑定奖池明细，初始 `award_surplus_count = award_count`；`awardCount` 在 VO/PO/快照中统一为 `Integer`（与 MySQL `INT` 一致）。
- **Connector/J 版本约束**：根 Maven 固定使用 `mysql-connector-java:8.0.29` 及以上（修复官方 #106435：`useLocalSessionState=true` 下新连接首次事务漏发 `SET autocommit=0` 导致回滚失效）。`application.yml` 与 `application-perf.yml` 保持一致的 `useLocalSessionState=true&rewriteBatchedStatements=true` 配置。
