# 数据库与事务

## 持久化布局与 Schema

- 活动、奖品、活动奖品、库存桶、用户额度、参与记录、抽奖订单与结算账本共用**单一 MySQL 库**与单个 Hikari 数据源。
- 完整建库脚本为 [lottery-schema.sql](../sql/lottery-schema.sql)，演示数据为 [lottery-demo-seed.sql](../sql/lottery-demo-seed.sql)，V8 升级 V9 脚本为 [V9__stock_buckets.sql](../sql/V9__stock_buckets.sql)。
- MyBatis XML 位于 `lottery-interfaces/src/main/resources/mybatis/mapper/`；DAO 方法名对应 XML `id`，`namespace` 对应 DAO 全限定名，参数使用 PO 或 `@Param`。新增字段须同步核对表结构、PO、XML、Repository 映射与上层返回对象。

## 核心约束与库存分桶（V9）

- `draw_participation`：`request_id` 按字节比较，`UNIQUE(u_id, activity_id, request_id)` 保护请求身份；生成列 `UNIQUE(u_id, unfinished_activity_id)` 保证同用户同活动最多一条 `state=0` 未完成记录。
- `user_activity_quota`：`UNIQUE(u_id, activity_id)` 保护个人参与次数。
- `draw_order` 与 `award_stock_settlement`：各自保留 `UNIQUE(order_id)`，订单非空 `take_id` 全库唯一；实际发奖完成时间写入 `fulfilled_at`。
- **V9 库存分桶**：新建奖品默认启用 8 桶（`LOTTERY_STOCK_BUCKET_COUNT=8`，配置范围 `0..64`），结算扣减 `award_stock_bucket.remaining_count > 0`（桶耗尽时探测其他桶），**分桶模式下 `activity_prize.award_surplus_count` 不再逐笔更新**；存量单行奖品（`stock_mode=0`）仍扣减父行。统一库存余额查询使用视图 `v_activity_prize_stock_balance`。运维与回退边界见 [库存分桶上线说明](../stock-bucket-rollout.md)。

## 三个本地事务边界

1. **TX1（参与）**：[DrawParticipationRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/DrawParticipationRepository.java) 的 `takeParticipation` 在本地事务内扣个人次数并建 take。先普通读取判断次数行是否存在，仅不存在时 `initializeCount`，再执行 `left_count > 0` 条件 UPDATE（避免已有用户每次无变化 upsert 在 MySQL RR 下争抢主键 supremum 锁）。普通读仅判断存在性，不用于覆盖写回；零影响行数或唯一冲突回滚。
2. **TX2（下单）**：[OrderRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/OrderRepository.java) 的 `saveDrawOrderWithTakeLock` 在 RocketMQ Half Message 确认后执行：通过 `state=0` 条件消费并锁住 take、登记 Redis 预扣、插入订单。预扣对账在参与行锁内以已提交订单为事实，禁止凭异常类型猜测事务回滚。
3. **TX3（结算）**：[ActivityPrizeRepository.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/repository/ActivityPrizeRepository.java) 的 `settleAwardStock` 同事务插入 `UNIQUE(order_id)` 账本并条件扣减库存；重复账本返回已处理，库存不足回滚账本插入。后续订单完成 CAS 校验匹配账本并同条 SQL 登记发奖义务。

`DuplicateKeyException` 只在既定唯一约束分支处理，禁止将所有 SQL 异常吞为重复成功。

## 活动创建与 JDBC 驱动约束

- 活动创建以 `ActivityVO.activityId` 绑定奖池明细，初始余额等于配置库存；`awardCount` 在 VO/PO/快照中统一为 `Integer`（与 MySQL `INT` 一致），避免隐式类型转换。
- **Connector/J 版本约束**：根 Maven 固定使用 `mysql-connector-java:8.0.29` 及以上（修复官方 #106435：8.0.28 在 `useLocalSessionState=true` 时新 Hikari 连接首次事务漏发 `SET autocommit=0` 导致回滚失效）。`application.yml` 与 `application-perf.yml` 保持一致的 `useLocalSessionState=true` 配置，禁止直接执行 SQL `SET` 绕过 JDBC 会话状态管理；改动驱动版本或连接池参数须先通过 `JdbcLocalSessionStateManualIT` 真实提交/回滚回归。
