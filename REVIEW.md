# PerkFlow Code Review 准则

本文件供独立上下文的 Reviewer（如 Codex）及人类自审使用。审查目标是在不制造噪音的前提下，拦截并发、资金/库存一致性、消息可靠性与架构退化等真实缺陷。

## 1. 本仓库中“故障长什么样”

优先狩猎以下高价值问题：
- **库存与并发一致性破坏**：超卖、少扣、非原子扣减、分布式锁作用域错误/提前释放/未防误删、缓存与数据库双写不一致。
- **事务与异步链路失真**：事务边界错误（长事务、嵌套传播异常、事务内调外部 IO）、RocketMQ / 本地消息表（Outbox）发奖漏发或重复消费未做幂等、Worker 补偿死循环或状态机非法跳转。
- **静默吞错、过度防御与违规降级**：违反 `AGENTS.md` 的 root-cause-first 原则，新增无依据的 fallback、给必填配置/环境变量加隐式默认值、重复校验上游已保证的不变量、静默 `catch` 或特例补丁掩盖主链路错误。
- **重复造轮子、过度抽象与自明性退化**：新增通用逻辑未复用项目已有公共能力（审查时主动检索同类工具/仓储方法）；仅为单一场景硬套接口、工厂或无意义多层包装、残留死代码，或把直线业务主线切碎导致难以顺读。
- **数据语义与兼容性破坏**：分库分表路由键缺失、SQL 语义变更、破坏既有业务接口或破坏 MySQL 连接/自动提交行为（注意 `pom.xml` 中 `mysql-connector-java` 8.0.29 约束）。
- **规范过时**：改动违反 `AGENTS.md` 约定，或使 `.trellis/spec/` / `docs/PROJECT_STATUS.md` 关键事实失效。

## 2. 风险分级与审查路径

当一次变更跨越多个路径时，**按最高风险级别执行**。

| 风险等级 | 典型路径 / 改动范围 | 门禁要求 |
| --- | --- | --- |
| **Low（低风险）** | `docs/`、`doc/`、`README.md`、注释/文案修正、纯单测补充（不改生产代码） | 跑通对应构建与测试后，可直接提交推送 |
| **Medium（中风险）** | `perkflow-common/`、`perkflow-interfaces/`、`perkflow-domain/` 中非并发/非状态机常规逻辑（如 `support/`、纯算法策略） | 构建测试全绿 + **Codex 独立上下文 review（`0 Important`）** 后自动提交推送并附主线摘要（超 3 轮未收敛时升级人工） |
| **High（高风险）** | `perkflow-domain/.../activity/`、`perkflow-domain/.../award/`、`perkflow-application/mq/`、`perkflow-application/process/`、`perkflow-application/worker/`、`perkflow-infrastructure/lock/`、`perkflow-infrastructure/cache/`、`perkflow-infrastructure/dao/`、`perkflow-infrastructure/repository/`、`pom.xml`、SQL/Schema 文件、`.github/workflows/`、`AGENTS.md`、`REVIEW.md`、`.codex/`、`.agents/` | 构建测试全绿 + **Codex 深度 review（`--deep`，并发/幂等/事务/回滚检查）** + **人类按 VS Code 重点文件导览审阅核心改动** 后确认提交 |

## 3. 跳过路径（无需审查）

- `.trellis/workspace/`、`.trellis/tasks/archive/`、`.idea/`、`target/`

## 4. 审查输出规范

1. **首行计数总结**：第一行直接给出统计，例如 `Found 1 Important, 1 Nit, 0 Pre-existing.`；若无问题，直接写 `No issues found.`。
2. **证据优先**：每条意见必须给出具体 `file:line` 与复现/并发时序推理，禁止凭类名或方法名猜测。
3. **严重度分级**：
   - `[Important]`：并发安全、幂等/事务缺陷、消息丢失、违反 `AGENTS.md` 的静默吞错或无依据降级、接口/SQL 契约破坏。**必须修复或说明合理理由关闭后才能提交。**
   - `[Nit]`：可读性或局部结构建议。**每次 review 最多 2 条**；纯格式/命名风格问题直接忽略。
   - `[Pre-existing]`：diff 之外的存量问题（含源码现状中的历史降级/吞错）。仅记录，不阻塞当前提交。
4. **验证与回滚检查（Medium / High）**：检查是否给出真实 `mvn test` / 定向测试命令与结果，以及出问题时的回滚方式（代码 `git revert` 与 SQL/数据影响评估）。
5. **禁止制造过度防御**：只对真实可触发的业务、并发或开发路径报 `[Important]`；不得为几乎不可能出现的极端输入要求堆砌额外防御分支或校验逻辑。

## 5. 收敛规则与演进闭环

- **最多 3 轮上限**：AI 写码与 AI 审查之间最多来回 3 轮。第 2 轮起只审增量 diff，不重复已解决或已说明关闭的意见；按“问题类型”一次性修全同类问题。超过 3 轮仍未收敛时停止自动修复，交由人类重新评估设计方案。
- **缺陷沉淀**：凡是压测、排障或回滚暴露的真实缺陷，必须补充对应测试，并在本文件第 1 节追加 1 行故障模式，防止同类问题复发。
