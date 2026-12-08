# Redis 与缓存

## Key 管理

业务 Key 统一复用 [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) 的 `RedisKey` 工厂方法，底层操作通过 [RedisUtil.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisUtil.java) 与 [RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java) 封装；禁止业务层另行拼接等价 Key。

## 热路径分片单 Lua 与 WAL

- **原子批量决策**：[RedisDrawGateway.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisDrawGateway.java) 在单次 `BATCH_DRAW_LUA` 执行内为整批请求原子完成：
  1. 幂等判定：`lottery_fast_req_{activityId}_{0..31}`（32 分片 Hash，field 为长度前缀 `uIdLen:uId+requestId` 防拼接碰撞）；
  2. 库存键校验：批内缓存每个奖品库存 Key 的 `GET` 结果，Key 缺失返回 `MISSING_STOCK` 显式报错（绝不伪装售罄）；
  3. 个人额度扣减：`lottery_fast_quota_{activityId}_{0..15}`（16 分片 Hash），首次参与按活动 `takeCount` 初始化；
  4. 批内聚合库存扣减：循环结束后对每个被命中的奖品统一执行 1 次 `DECRBY`；
  5. 批量写 WAL：整批新事件通过单条 `HSET lottery_fast_wal` 写入冻结奖品快照（`DrawBatchCodec` 长度前缀编码）。
- **WAL 生命周期**：仅在消费端 MySQL 批事务 COMMIT 成功后批量 `HDEL` 清理；超过 30 秒未清理的 WAL 由定时任务扫描补投 RocketMQ。
- **预热**：`warmupAwardStockForActivity` 仅允许 `READY` 活动，与启动共用活动行锁；在锁内校验时间窗口后以本活动 `activity_prize.award_surplus_count` 执行 `SETNX`（保留现存余额）。`RUNNING`/`CLOSED` 禁止再次预热，**严禁在运行期用滞后的 MySQL 余额直接回填 Redis 库存**。

## 配置缓存与事务失效

- [TwoLevelCacheService.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/TwoLevelCacheService.java) 为 `ActivityPrizeSnapshot`（60s L1）与 `Activity`（15s L1）均提供 Caffeine L1 + Redis L2 两级缓存，空结果写短时 `__NULL__` 占位。
- **防并发旧读回填**：活动配置缓存引入原子版本戳 `activityCacheVersion`；`evictActivityCache` 在锁内先删 Redis L2、再递增版本号并失效 L1，并发回源线程回填前校验版本戳，防止活动关闭后旧读回填。
- **事务提交后失效**：配置变更的缓存失效延迟到 `afterCommit` 执行（回滚不删缓存，无事务则即时删），由 `CacheTransactionInvalidationTest` 守门。失效只覆盖当前实例 L1 与共享 Redis，不做跨实例广播，接受短 TTL 内最终一致。
- **错误策略区分**：配置缓存读/反序列化异常会抛出，回写或失效失败记日志后继续；库存 Key 严禁套用配置缓存的 miss 回源策略。
