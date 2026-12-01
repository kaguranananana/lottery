# HTTP 契约

## 现有端点

[LotteryController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/LotteryController.java) 暴露 `POST /api/v1/draw`、`GET /api/v1/draw/identity`、`PUT /api/v1/draw/identity` 与 `GET /api/v1/activities`；[ActivityDetailsController.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/ActivityDetailsController.java) 暴露 `GET /api/v1/activities/{activityId}/quota` 与 `GET /api/v1/activities/{activityId}/prizes`。本仓库没有创建活动的 HTTP 管理入口。

[DrawRequest.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawRequest.java) 约束：`requestId` 非空且最长 64，`userId` 非空且最长 32，`activityId` 非 null（通过 `@Validated @RequestBody` 校验）。Controller 读取 Servlet Principal，核对请求体 `userId` 与认证身份一致后再构造 `DrawProcessReq`；内部字段为 `uId`，边界转换不得丢失 `requestId`。

## 响应语义与请求幂等恢复

[DrawResponse.java](../../lottery-interfaces/src/main/java/com/anontokyo/lottery/interfaces/web/dto/DrawResponse.java) 返回业务 `code`/`info`、`requestId`、可用的 `takeId`/`orderId`、`pendingRequestId`、`win` 与奖品详情：
- `win` 仅在业务成功且存在奖品详情时为 `true`。
- 未中奖返回 `LOSING_DRAW`（`D001`），不是系统异常；`SUCCESS`（`0000`）仅表示同步抽奖下单成功，不代表异步发奖已完成。
- 中奖响应保留订单快照和原请求/参与/订单身份；`award.grantDate` 仅表示实际发奖完成时间，完成前为 `null`。
- **请求幂等与恢复**：
  - 客户端每次新逻辑抽奖生成唯一 `requestId`，超时或结果未知必须复用原 `requestId` 重试，已消费记录回放原中奖或未中奖结果，未消费记录复用原 `takeId` 继续。
  - 若同用户同活动存在其他未完成请求，返回 `D007` 并携带 `pendingRequestId`（`requestId` 仍回显本次 ID），客户端使用 `pendingRequestId` 恢复原抽奖。
  - 若存在无归属的未完成记录，返回 `D008` 并保留原机会。

## HTTP 状态码、业务码与限流准入

业务异常记录请求标识与堆栈后按既有契约返回 HTTP 200 和业务码 `0001`；Bean Validation 失败返回 400。

| HTTP | 业务码 | 触发条件 |
| --- | --- | --- |
| 200 | `D007` | 同用户活动存在其他未完成请求（响应带 `pendingRequestId`） |
| 200 | `D008` | 未完成参与缺少请求归属，保留原机会 |
| 200 | `D010` | 新抽奖请求对应的活动不存在，不写额度、参与或订单 |
| 401 | `A001` | 请求无已认证身份 |
| 403 | `A002` | 请求体 `userId` 与认证身份不一致 |
| 429 | `L001` | 全局令牌桶耗尽 |
| 429 | `L002` | 用户活动令牌桶耗尽 |
| 429 | `L003` | 本机并发许可（Semaphore）耗尽 |
| 503 | `L004` | Redis 准入检查失败 |

- 生产部署由上游认证建立可信 Servlet Principal；本地演示身份仅在显式开关生效时解析。
- 认证通过后依次检查本机 Semaphore 与单次 Redis Lua 双桶；任一桶耗尽时两桶均不扣令牌，拒绝在 MySQL 查询之前返回，本机许可在 `finally` 归还。
- 限流开关、速率与并发数由 `lottery.draw.admission` 配置，关闭限流仍强制校验身份。
- `429` / `503` 回显原 `requestId`，客户端等待后应继续使用原 `requestId` 重试，不得推断该逻辑抽奖从未发生。

## 演示会话与只读活动接口

- `lottery.draw.local-demo-enabled=true` 要求绑定 `server.address=127.0.0.1` 且仅允许 loopback 访问。`GET /api/v1/draw/identity` 返回会话用户与白名单 `demoAccounts`；`PUT /api/v1/draw/identity` 接收 `{"userId":"demo-b"}`，非法账户返回 400，模式关闭或存在可信 Principal 返回 404。客户端自定义身份头不参与解析。仅配置 `lottery.draw.local-demo-user` 时沿用固定账户模式。
- `GET /api/v1/activities/{activityId}/quota` 返回当前身份的 `userId`、`totalCount`、`usedCount`、`remainingCount`（无身份 401，活动不存在 404）；尚无额度行时返回活动初始次数且不写库。身份与额度接口设置 `Cache-Control: no-store`。
- `GET /api/v1/activities/{activityId}/prizes` 返回指定活动奖池的 `awardId`、`awardName`、`awardType`、`description`；仅文字奖品（类型 1）可公开 `award_content` 作为描述，避免泄露券码/兑换码。
- 前端按账号与活动隔离待恢复请求，账户切换与抽奖提交互斥，额度/奖品异步响应仅允许最新请求更新界面。

测试边界：[DrawRequestIdempotencyTest.java](../../lottery-interfaces/src/test/java/com/anontokyo/lottery/test/domain/DrawRequestIdempotencyTest.java) 只测编排层幂等，不覆盖 HTTP 校验、序列化或状态码；HTTP 端到端验证见 [测试与质量门禁](./testing-and-quality.md)。
