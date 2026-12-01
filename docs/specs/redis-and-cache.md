# Redis 与缓存

## Key 管理

业务 Key 统一复用 [Constants.java](../../lottery-common/src/main/java/com/anontokyo/lottery/common/Constants.java) 的 `RedisKey` 工厂方法，底层操作通过 [RedisUtil.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisUtil.java)、Repository 或 Guard 封装；禁止业务层另行拼接等价 Key。

## 库存预扣、预热与对账

- **预扣与登记**：TX2 持有参与行锁后，[RedisStockReservations.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisStockReservations.java) 在单条 Lua 脚本中原子完成“检查库存存在且 > 0 → 登记参与/订单预扣索引 → 扣减库存”。库存 Key 缺失时显式抛异常并保留未消费 take；仅真实售罄提交未中奖。库存与预扣索引必须位于同一 Redis 实例（且需开启持久化，支持 `ZADD XX GT`，当前使用 Redis 7.2）。
- **对账与回补**：补偿在参与行锁内查已提交订单，有订单只清理预扣索引，无订单才按原标记原子回补一次；库存 Key 缺失时不重建 Key 并记录异常。定时扫描单条失败延后一分钟复查，已清理成员不得被延期命令重建；同参与重试优先核对自身遗留标记。**严禁在运行期用滞后的 MySQL 余额直接回填 Redis 库存**。
- **预热**：`warmupAwardStockForActivity` 仅允许 `READY` 活动，与启动共用活动行锁；在锁内校验时间窗口后以本活动 MySQL 余额执行 `SETNX`（保留现存余额）。`RUNNING`/`CLOSED` 禁止再次预热，缺键必须对账。

## 并发防重锁

- [RedisActivityDrawProcessGuard.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/lock/RedisActivityDrawProcessGuard.java) 采用活动+用户维度 `SETNX + TTL`（默认 3 秒），锁值为随机 UUID token；释放走 [RedisUtil.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/utils/RedisUtil.java) 的 Lua `deleteIfValueEquals`，禁止直接 `DEL`。
- 短锁只用于并发抑制，不承担持久幂等。加锁异常直接中断业务；释放失败记 warn。

## 配置缓存与事务失效

- [TwoLevelCacheService.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/TwoLevelCacheService.java) 仅为 `ActivityPrizeSnapshot` 提供 Caffeine L1 + Redis L2；活动配置为 Redis 单级缓存；空结果写短时 `__NULL__` 标记。快照加载的 `synchronized` 仅限单实例防击穿，非分布式锁。
- 实际 TTL 以 [application.yml](../../lottery-interfaces/src/main/resources/application.yml) 绑定值为准（快照 L1 60s / max 10,000，L2 600s + 0..120s 抖动，空值 60s；活动 300s + 0..60s 抖动，空值 30s），不照抄 [CacheConfigProperties.java](../../lottery-infrastructure/src/main/java/com/anontokyo/lottery/infrastructure/cache/CacheConfigProperties.java) 的类内默认值。
- **事务提交后失效**：配置变更的缓存失效延迟到 `afterCommit` 执行（回滚不删缓存，无事务则即时删），由 `CacheTransactionInvalidationTest` 守门。失效只覆盖当前实例 L1 与共享 Redis，不做跨实例广播，接受短 TTL 内最终一致。
- **错误策略区分**：配置缓存读/反序列化异常会抛出，回写或失效失败记日志后继续；库存 Key 严禁套用配置缓存的 miss 回源策略。
- 未消费 take 不再走 Redis 缓存，归属与未完成判定一律查询 MySQL。
