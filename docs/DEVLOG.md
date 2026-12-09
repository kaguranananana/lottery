# PerkFlow 开发记录

记录有实质内容的开发、调试和评估进展。每条写明实际改动、相关文件、实际执行的检查及结果、重要决定和后续事项；不记录普通问答或个人本机运维流水账。

## 2026-10-24 · 精简 Trellis 开发入口

- 将日常开发指引改为轻量方式，保留项目规范、历史任务和旧 journal；新增 `project-memory`，后续实质进展记录在 `docs/PROJECT_STATUS.md` 与本文件。
- 保留 `trellis-session-insight`、`trellis-spec-bootstrap`、`trellis-update-spec` 三个有明确用途的 Trellis 技能；移除强制阶段、重复入口及多代理流程技能，并停用自动注入阶段提示的 Codex hooks。
- 调整后端规范中关于 PRD 和纯 Trellis 配置验证的旧要求，使其符合轻量流程。
- 检查技能清单、活动指引与保留的历史资料引用；`git diff --check` 通过。未运行业务测试，因为本次仅调整开发文档、规范与本地 Agent 配置。

## 2026-10-24 · 故障评估后直接修复库存与事务链路

- 先阅读当前状态、近期记录及相关规范，保留工作区既有流程文档/配置改动。按用户授权直接修复确认的问题，未创建 Trellis 任务、未自动派发代理、未提交或推送。
- RedisUtil 增加单 Key Lua 条件扣减及仅现存 Key 回补；StrategyRepository 缺失库存不再返回售罄，ActivityRepository/StrategyRepository 回补异常继续传播。缺失奖品库存时保留原 take 与请求归属。
- StockReservationTransactions 观察 Spring afterCompletion，参与/订单异常仅在事务未开始或确认回滚时回补；回补失败附加到原异常，提交/回滚结果未知明确记录对账日志。BaseActivityPartake 将 ID 生成移到预扣前，业务拒绝回补保持原入口。
- SnowflakeIdGenerator 改为显式 worker/datacenter 配置，application.yml 暴露对应环境变量；TwoLevelCacheService 将事务内配置失效移到 afterCommit。更新相关规范、README、架构说明和本轮评估报告。
- 修复前实际运行：真实 Redis 6 项中 5 失败；真实 HTTP 新增 2 项均失败（缺失库存返回 D001、订单回滚后库存 9 而非 10）；节点配置 1 项失败；缓存事务时序 3 项均失败。活动名称筛选经真实 SQL 证实正常，撤回疑点且未修改 Mapper。
- 修复后实际运行：Java 8 `mvn clean package` 通过（45 项单元）；独立测试栈上的 MqStateCasManualIT 13、DrawRequestOwnershipManualIT 9、FinalBusinessE2eManualIT 17、MqMiddlewareE2eManualIT 9、RedisStockFailureManualIT 6 全部通过；合计 99 项，0 失败/错误/跳过。保留旧断言，SQL 专项补齐新仓储依赖并新增一次回补断言。
- 尚未解决：预扣后 JVM 崩溃的持久恢复、事务未知/回补失败的自动对账、真实外部发奖与高可用部署。不能把当前回补日志或本地 CAS 描述成跨存储恰好一次。报告及脱敏测试摘要见 `docs/failure-review-20261024.md`、`docs/validation/failure-review-20261024.json`。
- 收尾检查：`git diff --check`、本轮相关文档的本地链接检查通过；实际 Surefire 运行 JDK 为 1.8.0_482。已停止本轮 E2E 四项服务及 SQL 专项容器，未删除容器/数据卷，`docker ps` 无遗留运行容器。

## 2026-11-01 · 按优化后源码更新交互图解

- 保留四章与原入口，更新14幅Archify图及生成器，新增15-stock-recovery，解释参与/订单异常按Spring实际完成状态决定回补。修正奖品Key缺失被画成D001的旧结论，改为抛出并保留原take/requestId；同步Lua预扣/现存Key回补、takeId生成顺序、缓存afterCommit及Snowflake显式节点配置。
- 更新guide-data.js、sources.html、reference.html、README、验证记录和资源版本；共41个路径步骤、40个源码文件摘录。prepare_source_evidence.py将当前工作区复制到独立临时Git仓库冻结，覆盖尚未提交的优化，不修改项目Git历史或远端。
- 实际检查：15幅图完整finalize均通过，每幅9/9、0错误/警告且浏览器门禁通过；validate_resources.py为15幅/41步/2061链接通过；guide.js语法、Python脚本语法、15份候选再生成一致及30个图内引用文件与工作区逐字节一致通过。CUA核对导航、三条路径、Lua关系聚焦、深链、主题与新增源码锚点；02/08/15截图抽查通过，非全部图人工视觉审阅。
- 仅调整图解和文档，未改业务实现、SQL、配置或测试，未运行业务测试。保留预扣后JVM退出、事务结果未知、人工对账和模拟渠道边界；匿名浏览器宿主观察器日志与图解验证分开记录，细节见docs/visual-guide/verification.md。
- 收尾：guide-data.js语法通过；全量git diff --check仅报告Lifecycle生成的08/09 HTML各一行缩进空白，其余改动通过。已定位为模板无初始装饰时的空行，保留生成字节与回执一致，未手改产物、未放宽检查配置。

## 2026-11-02 · 取消活动总库存，保留奖品主链路

- 在既有未提交故障修复和图解改动上继续，保留原成果；没有重置、提交、推送或修改其它仓库。全局审计区分活动与奖品库存后，删除活动PO/VO/结果/Mapper字段、StockResult、Key、扣减/回补及专用响应码；BaseActivityPartake直达用户TX1，参与仓储解除活动库存异常回补耦合。
- ActivityRepository启动只预热奖品；活动行锁内校验状态/时间，再锁共享策略，SETNX保留实时余额；已有DOING/CLOSE共享池缺Key不自动回填，明确抛出并保持PASS。DrawExecutor、订单/策略仓储、Lua、MQ及关键Mapper等14文件与任务开始时逐字节一致，TX2/TX3、Outbox、账本与CAS保留。
- 新库基线四条活动种子改显式列并从PASS启动，压测种子/入口/JMeter/审计移除活动库存；V4仅删除旧库activity两列，不涉及用户分片、订单或账本。更新README、architecture、interview-architecture、请求幂等和长期规范；旧报告与11月1日图解保留为历史。未对业务库执行迁移。
- 实际执行：Corretto1.8.0_482下mvn compile及clean package，48项默认单元通过；ActivitySchemaMigrationManualIT 1、DrawRequestOwnershipManualIT 10、FinalBusinessE2eManualIT 22、MqStateCasManualIT 13、MqMiddlewareE2eManualIT 9、RedisStockFailureManualIT 6全通过，共109项，0失败/错误/跳过。真实MySQL/Redis/Kafka覆盖两库八表、个人次数竞争/回滚、幂等/归属、奖品售罄仍扣次数、共享池、账本/Outbox/迟到通知与故障恢复。活动种子最后调整为PASS后又定向执行迁移1项通过，不重复累计。首轮testCompile发现两处过期活动Key断言，按新语义改为奖品Key后完整构建通过；没有禁用或放宽测试。
- 另验证压测Java入口/计时类的Java8编译、7个Python文件语法、3个JMX及2个Mapper解析、guide-data.js语法、163处本地文档链接与本任务新增行空白。全量git diff --check保留任务前已有08/09生成HTML各一处尾随空白，其它路径通过；未手改产物破坏原回执。完整命令、摘要及剩余边界见docs/activity-stock-removal.md和验证JSON。
- 后续：JVM预扣崩溃、事务未知/回补失败与BLOCKED仍需持久预留或人工对账；外部渠道/调度/高可用和当前版本容量未验证。旧图解未重绘。测试栈使用专用13309/16379/19092及SQL13319；收尾停止本轮启动的容器，不删除容器或数据卷。

## 2026-11-02 · 用户授权自动提交与推送

- 用户在真实链路验证后明确授权本次及后续已验证业务链路默认提交、推送，已在AGENTS.md持久记录；无需重复确认，不强推，仍保留无关本地修改。
- 提交范围包含本次活动总库存重构及109项验证依赖的业务前置修复/测试，保留当前远端历史。原有Agent配置清理和图解重绘不纳入；图解只发布历史版本提示，远端保留原有快照，本地15幅优化版仍待单独交付。
- 本阶段只变更交付偏好、说明和Git提交范围，未新增业务行为，未重复启动中间件或重跑已通过的109项测试。
- 交付结果：相关业务提交已通过HTTPS推送GitHub origin/main，未强推；已验证业务源码、配置、测试和SQL与提交一致。SSH通道超时后改用同仓库HTTPS，未修改origin配置。

## 2026-11-11 · 可点击的抽奖网页

- `static/index.html` 与 `static/draw/` 随 Spring Boot WAR 提供首页。转盘只负责揭晓，活动和结果来自现有 API；页面在发送前保存请求号，支持丢失响应、D007 和活动退出列表后的原请求恢复。中奖显示奖品名称和订单已生成状态。
- `PerfHarness.java` 的隔离活动创建入口可接收演示文案和单奖品概率，原压测默认值保持不变。用生产活动服务创建、预热并启动「好运体验场」；新增 `docs/web-demo.md` 启动步骤和 README 实拍预览。未操作现有业务数据库。
- 实际执行 Java 8 `mvn clean package` 和更新静态样式后的 `mvn package`，各 48 项默认测试通过；检查 WAR 资源并实际启动 WAR 访问首页与活动列表。JS 和两个 SVG 语法检查通过。
- Chrome 对真实 MySQL/Redis/Kafka 测试栈验证了活动空态/加载失败/刷新、中奖、未中奖、机会用完、响应丢失后刷新回放、D007 和已退出列表活动恢复；三笔中奖订单的账本各一条，库存、消息与模拟发奖状态已完成。验证 390×844 手机首屏按钮、键盘触发及减少动态效果设置。临时核验活动已到期，本机演示服务继续运行。

## 2026-11-11 · 统一抽奖语义及三库结构

- 重命名抽奖配置、参与、额度和两库八张订单表及对应 Java/Mapper；拆分三个状态枚举，保留 CAS、补偿和分片。发奖只写 fulfilled_at，订单回放读取快照并维持 HTTP 字段；Kafka 原消息协议和实时 Redis Key 保持。
- 新增完整 Schema、演示种子和 V5，删除规则树和无消费者的历史列。教程数据的 UUID 与订单号可不同，V5 保留历史唯一值，并在全部八张表通过冲突检查后才建立订单号唯一键。真实参与时间和额度快照保留。
- 验证结果：Java 8 Maven 49 项默认测试、70 项集成测试均通过。MySQL 8.0.46 比较新建与升级后的 17 张表，验证历史数据、末张分表冲突阻断和八表唯一性；两套现有库的只读导出在临时实例分别升级成功。生产业务库没有执行 DDL，完整步骤见 draw-schema-refactor.md。

## 2026-11-11 · 合并并执行本机 V5 升级

- GitHub `main` 快进合入重构。停止旧演示应用后对本地开发库与演示库各备份三个库，在临时 MySQL 还原两份备份并演练。开发库补 V2、V3、V4 后执行 V5，演示库直接执行 V5。两套实际库均为 17 张业务表，保留字段逐行一致，演示库原 4 笔订单完整保留。
- 恢复因 ZooKeeper 旧会话冲突退出的演示 Kafka，原 topic 可访问。新版演示应用接回 `18090`，首页与活动列表正常。对现有演示活动实测未中奖、中奖和同请求回放，次数只扣两次，中奖订单恰有一条结算账本，三个状态完成，MySQL 与 Redis 库存均从 30 降到 29，两个消费组积压为 0。
- 迁移与验证操作仅涉及两套本地实例。备份及本地核验结果保留在工作区外，未纳入 Git。

## 2026-11-11 · 复验已部署 V5 的网页与异步链路

- Chrome 连接现有演示环境，中奖响应在浏览器侧模拟丢失后刷新恢复。复用同一请求号、参与号及订单号，实际数据库仅扣一次机会、仅写一条库存账本。三个异步状态完成，五种奖品的 Redis、MySQL 与账本核对一致，两个 Kafka 消费组积压为 0。
- Java 8 `mvn clean package` 通过 49 项默认测试。独立 MySQL、Redis、Kafka 回归 70 项通过，覆盖活动创建与预热、八表路由、并发、Redis 和 SQL 故障恢复、Kafka 停机及乱序、库存 BLOCKED 和历史回放。两套已部署库只读确认各有 17 张业务表。
- `verify_draw_schema.py` 首次复验在初始化 DDL 收到 MySQL 2013。镜像入口先启动仅提供 socket 的临时 MySQL，旧就绪探测可在该进程退出前成功。以容器内 TCP 等待正式进程后，冷启动迁移验证连续两次通过，包括结构比对、历史数据和末张分表冲突阻断。

## 2026-11-12 · 单库、抽奖准入及实时消息闭环

- 移除分库分表路由与 XXL-JOB。新增 V6 旁路合库和 V7 Outbox 迁移。抽奖边界验证 Servlet Principal，经 Semaphore 和 Redis Lua 准入后进入原事务链路。活动补偿使用到期时间索引，库存与发奖补偿使用独立重试索引。
- TX2 提交后用有界工作池投递。补偿按重试时间有界扫描，回调按代数更新，TX3 账本与状态原子提交。修复 Redis 固定值处理标记导致的所有权竞争及模拟发奖状态分步写入。保留 BLOCKED 数据用于人工对账。
- 真实 MySQL 验证迁移冲突回滚和 V7 保留 159,917 笔隔离历史订单。Java 8 默认 52 项、独立中间件全量 77 项、补充定向 32 项及最终定向 41 项全部通过。故障演练中进程在提交后发送前被终止，Spring 原生补偿在重启就绪后约 2.66 秒完成库存、发奖和事件状态，复用原订单，账本一条。
- 最终 JMeter 测试覆盖正常、升压、350 突发、单用户、慢 SQL、限流开关及异步排空。初版 350 突发复现补偿占用实时投递配额，限制补偿许可至四分之一并将工作线程从 4 调至 6。复测库存 P99 上界为 498 ms，原为 10,097 ms。不限流 150 RPS 短测仍有明显积压，120 RPS 持续 195 秒通过。最终隔离库共 236,328 笔订单与账本对齐，Redis/MySQL 奖品库存一致。原始证据、命令、对照边界与待部署事项见历史 `single-db-load-test.md`（已于 2026-12-07 清理）。


## 2026-11-12 · 复现并优化实时 Outbox 退化

- 复用项目隔离压测栈，核对旧分片、中间单库、初版与最终 Outbox 历史数据。未改版 150 RPS 在零换页下复现末段积压，原检查的积压增长和排空两项失败。保留真实 MySQL 执行计划、逐轮 SQL Digest、锁等待及宿主与容器资源样本。
- 修改 OutboxDispatcher、StockSettlementListener、订单仓储和 DrawOrder Mapper。首发代数由已有订单 INSERT 和库存完成 CAS 持久化，扫描候选继续领取，迟到回调沿用代数与终态保护。覆盖并发补偿、到期前资格、重复消费与提交后实时发送。
- 150 RPS 301 秒两次同负载测量中，首发领取由 92,228 次减至 0，库存 P99 上界由 18,894 降至 937 ms，停压排空由 15.28 降至 0.29 秒，优化版通过全部原门槛。另验证 40 RPS、120 RPS 195 秒和默认限流的 350 RPS 突发。
- Java 8 53 项默认测试通过，80 项真实中间件与 SQL 集成通过。首轮合集成的归属用例因 V4 创建同名库失败，使用独立空实例复跑通过。第一次进程演练恢复成功但脚本等待已退出的子进程超时，改由启动它的父进程回收后在新活动复演通过，约 2.15 秒达到终态并重放原订单。原始结果、审计与可比性见历史 `single-db-load-test.md`（已于 2026-12-07 清理）。

## 2026-11-13 · 从独立抽奖配置切到活动奖池

- 在独立工作树重构活动、抽样、库存和订单模型；七表由 `lottery-schema.sql` 创建，`V8__activity_prize.py` 停写审计后复制，`copy_v8_stock.py` 核对并复制旧实时余额。V5/V6 历史迁移工具固定使用旧版 Schema 与种子。
- Java 8 默认测试通过 53 项；真实 MySQL SQL 专项 34 项、HTTP E2E 28 项、Redis 10 项、Kafka 9 项通过。后段复跑 Kafka 启动探针超时，通过对齐 Compose 健康检查窗口后定向复跑通过。旧消息携带碰撞策略号的真实 Kafka 回归、独立库存/概率、回滚回补、缺键、BLOCKED、丢失响应和原请求恢复已验证。V8 fixture 比对新建/升级七表，验证共享池、重复奖品、待对账订单阻断；迁移后 HTTP 保留历史回放、未完成参与和独立库存。TX2 提交后终止应用，重启后 Outbox 自动补发。
- JMeter 40/80/120/150 RPS 前后对照的每轮业务对账通过。两版 120/150 RPS 未过持续门槛；V8 150 RPS 的入口 P99 下降，但停压库存待结算 8,523 → 13,037，库存 P95 上界 74.9 → 93.8 s。默认准入 350 RPS 突发下约 100 RPS 实际抽奖、2.54 s 排空。测量换页、SQL、连接池、热行、Kafka 和限制见历史 `activity-prize-pool.md`（已于 2026-12-07 清理）。现有业务库未迁移。
- 低换页 150 RPS 短测复核同样对账通过，库存 P95 上界 29.11 → 33.30 秒，排空 15.89 → 20.32 秒。按正确 schema 补采 COMMIT 和库存 UPDATE 摘要；仍未通过性能无退化验收。交付独立分支供复核，未合入主分支。

## 2026-11-14 · V8 订单回写合批与持续容量复核

- 从实际 SQL 影响行数验证早到回调的 SENT 与消费超时作用。双路径合批约减少 18%～26% 回写 SQL，发奖回写与发奖 CAS 出现双向锁等待，220 RPS 两轮失稳。仅合批库存成功回写的两轮都超过窗口积压增长门槛，两个业务方案均恢复或仅保留实验补丁。未改 MySQL 持久化。
- Java 8 原版构建 53 项、真实 MySQL/Redis/Kafka 回归 40 项通过。两个合批实验各 54 项默认测试通过，双路径另有 42 项 E2E 和 1 项并发补测通过。保留发送确认先到、回调丢失、库存提交后 CAS 异常重放用例。提交后 SIGKILL 重启约 1.58 秒补齐终态，提交前孤立 Redis 预扣在隔离活动复现并人工对账。
- 22 轮 980,640 单全部最终对账。后段 150 RPS 约 190 秒重复通过，175 RPS 有一轮排空超时，200 RPS 的两轮 300 秒测试均失败，220 RPS 的四轮原版只有一轮通过。另保留 Kafka OOM 的 45,102 单失效轮并完成恢复审计。详见历史 `v8-outbox-write-report.md`（已于 2026-12-07 清理）。

## 2026-11-14 · 合并 V8 精简架构并连接 DBX

- 将 `codex/activity-prize-pool` 快进合入 `main`，保留迁移历史，更新架构文档和当前 Trellis 规范中的已删除类名、分片事务及 XXL-Job 描述。
- Java 8 `mvn clean package` 通过 53 项默认测试。隔离 MySQL 上的 V8 迁移验证通过：共享奖池、重复奖品和未排空订单会阻断目标库创建，新建与升级后的七表定义一致。
- DBX 连接当前本机 V8 MySQL、Redis、Kafka 成功；MySQL 配置为 `lottery` 库只读账号。Kafka 容器恢复健康，DBX 显示七张表、265 个 Redis Key 和两个业务 Topic。


## 2026-11-14 · RocketMQ 事务消息实验分支

- RocketMqProducer 先发送库存 Half Message，再由 OrderRepository 在 TX2 锁参与、登记 Redis Lua 预扣并写订单。回查看订单、截止时间和参与锁。移除 Kafka 运行时依赖、库存应用首发、发送回写和代数；保留库存到期核对、发奖义务、BLOCKED 和账本/CAS。
- Java 8 clean package、45 项默认单测、56 项真实集成通过。首次进程演练发现生产者启动未向 Broker 注册，修复后真实 SIGKILL 两处复演。提交前持锁回查 Unknown，重启约 1.97 秒回滚并回补；提交后重启约 1.83 秒回查 Commit 并完成原订单。
- JMeter 40/80/120/150 RPS 持续窗口分别为 190/190/190/300 秒，全部通过原门槛，96,539 单逐笔对账。150 RPS 实际 149.83/s、HTTP P99 538 ms、库存和发奖 P95 上界 907/926 ms、4.50 秒排空。旧库、其他工作区和 Kafka 历史结果保留。原对照边界与证据曾记录于 `archive/reports/rocketmq-transactional-report.md`（历史 V9 归档已清理）。

## 2026-11-15 · 演示账户、抽奖次数与活动奖品

- `DrawIdentity.java`、`LotteryController.java` 使用 Servlet 会话保存白名单账号，现有 Principal 优先。多账户开关要求绑定 `127.0.0.1`，固定账户参数保留。演示启动时关闭 `PerfHarness.java` 的压测身份头注入。
- `ActivityDetailsController.java` 和两个 Mapper 新增额度与奖品只读查询。首次查询读取活动初始额度。奖品从指定活动关联奖品配置，只公开文字奖品描述，券码和兑换码留在发奖内容字段。页面切换时刷新数据，待恢复请求沿用账号和活动隔离。沿用现有数据库结构。
- Java 8 `mvn clean package` 通过 53 项默认测试。隔离 MySQL、Redis、RocketMQ 上定向运行 `DemoAccountsManualIT`、`DrawAdmissionRedisManualIT` 和 `FinalBusinessE2eManualIT` 的多用户、D007 恢复、并发耗尽用例，共 8 项通过。确认读取额度及奖品不写额度、参与、订单或账本，也不改动 MySQL 和 Redis 存量。
- Chrome 自动实测 1365px 桌面和 390px 手机，覆盖两个独立 Cookie 会话和同一浏览器跨标签换号、非法账户、伪造请求体及压测头、迟到的额度和奖品响应、奖品空态及 HTTP 500、切换响应丢失与抽奖响应实际超时。A 在 2 次额度中用完，B 抽一次后仍剩 1 次，A 原请求回放只计一次。浏览器产生 3 笔参与和中奖订单，3 笔均实际结算并完成本地模拟发奖，库存初始 10、MySQL 和 Redis 各剩 7。
- 打包 WAR 实测默认模式无 Principal 返回 401、演示切换返回 404，固定账户照常可用，非 loopback 绑定开启演示会拒绝启动。验收使用独立测试实例。

## 2026-11-15 · 演示首屏、WAR 启动与 Docker 清理

- `index.html`、`styles.css` 将账户、额度和奖品集中到抽奖按钮上方，窄屏先显示参与面板。版本化静态资源 URL，使刷新后浏览器请求新版样式和脚本。
- 本机 JDK 17 重启 WAR 复现 `NoSuchMethodError: javax.annotation.Resource.lookup()`，实际加载了 RocketMQ 间接引入的 Tomcat 6 注解类。应用依赖排除旧注解，domain 统一使用 Spring Boot 的 1.3.x 注解包。检查 WAR 中 `Resource.class` 只来自一个兼容包，JDK 17 实际启动通过。
- Java 8 `mvn clean package` 通过 53 项默认测试。Chrome 在 390×760、560×720、1280×720 实测首屏同时看到账号、额度、奖品和按钮。真实回放已有中奖请求，页面显示原奖品，额度保持一致。
- 本机启动脚本改用多账户模式，新 WAR 已部署在 8080，沿用原活动和开发库。删除 56 个旧 Lottery 容器及 9 个闲置实验网络，保留当前 MySQL、Redis、RocketMQ NameServer、Broker 和数据卷。

## 2026-11-15 · 八桶回归与库存约束

- `FinalBusinessE2eManualIT` 改为默认八桶，停止消费者后制造 BLOCKED，真实消息恢复后核对只扣一次额度、一个参与和订单、一条账本、Redis/MySQL 都剩 9，以及模拟发奖终态。新增 `mq-e2e/verify.sh`；测试 Broker 改用隔离端口 19911。
- `OrderRepository` 与 `RedisStockReservations` 实测复现并修复预扣扫描饥饿。失败项延后一分钟，原参与仍可立即核对，已清理成员不复活。库存完成 CAS 要求匹配的已提交账本，并原子登记发奖义务；验证 TX3 已提交、CAS 失败后的 Broker 重放。
- 活动不存在返回 D010 且无抽奖状态写入；只读查询复用活动仓储，默认门禁检查 Web 不直接引用 DAO/PO 和现行规范链接。删除无调用的更新空实现和已被生产链路覆盖的手写库存测试。
- 实际通过：Java 8 `mvn clean package` 55 项、隔离中间件 44 项、SQL 专项 31 项；三项快速回归含在 44 项内。首轮整套因 Broker 重启的长轮询跨测试残留超时，保留原阈值并修好测试隔离后通过。原命令和边界曾记录于 `archive/validation/engineering-quality-20261115.md`（历史 V9 归档已清理）。

## 2026-12-01 · 重构项目文档、迁移技术规范并彻底移除 Trellis

- 重写 `AGENTS.md`，对齐根因优先、避免过度设计、工程约束与自解释代码注释四项开发原则，移除与自解释原则冲突的逐行注释要求及 Trellis 流程引导。
- 将原 `.trellis/spec/` 下的现行技术契约去芜存菁并迁至 `docs/specs/`（共 11 篇扁平规范，含 `index.md`），彻底删除 `.trellis/` 目录与三个 `trellis-*` 技能，同步精简 `.agents/skills/project-memory/SKILL.md`。
- 重组 `docs/` 目录：新增 `docs/README.md` 与 `docs/archive/README.md`，将 18 篇历史迁移、故障评估、旧架构审计与压测报告及 `validation/` 归档至 `docs/archive/`；删除停留在 2026-11-01 的旧图解 `docs/visual-guide/`；同步 `docs/interview-architecture.md` 至 V9 主线（RocketMQ 事务消息 + 八桶库存），将 `stock-bucket-rollout-20261115.md` 规范命名为 `docs/stock-bucket-rollout.md`。
- 精简 `docs/PROJECT_STATUS.md` 为当前主线快照，清理个人本机运维记录；新增 `doc/README.md` 标明压测脚手架与历史 SQL 边界，删除残留的 `D:/`、`lottery-interfaces/D:/`、`jmeter.log`、空 `.codex/skills/` 与本地缓存目录。
- 升级 `ActiveSpecLinksTest.java` 校验 `docs/specs/`、顶层 `docs/*.md`、`README.md`、`AGENTS.md`、`doc/README.md` 与 `docs/archive/README.md` 的全部本地链接。
- 实际验证：Corretto Java 8 (`1.8.0_482`) 执行 `mvn clean test` 通过 55/55 项（含 `ActiveSpecLinksTest` 与 `WebPersistenceBoundaryTest`），0 失败/错误/跳过；`git diff --check` 通过。本轮仅改动文档、Agent 配置与链接门禁测试，未改业务源码与 SQL，未重跑外部中间件集成测试。

## 2026-12-07 · 清理无实际价值的历史产物、废弃脚本与死代码

- 按用户确认的范围清理仓库历史包袱：
  - 清理本地未追踪大体积产物与系统垃圾（约 2.8 GB）：`doc/performance/results/` 原始压测日志与压缩包、`doc/performance/raw-results-*.zip`、`doc/performance/.classes/`、`.classpath`、`.DS_Store`。
  - 删除 Git 追踪的 853 个 2026-10 早期分库/Kafka 压测结果文件与一次性实验脚本/旧报告（`doc/performance/results/`、`compose.yml`、`make_plan.py`、`v8_outbox_*`、`optimization-report.md`、`report.md`、`stability.md`、`ab_repeat.sh` 等）；保留 V9 演示与压测依赖的 `environment.py`、`compose-rocketmq.yml`、`build.sh`、`start.sh`、`stop.py`、`run.py`、`analyze.py`、`diagnostics.py`、`check_stability.py`、`semantics.py`、`preflight.py`、`mysql_diagnosis.py`、`rocketmq_process_crash.py`、`verify_stock_migration.py` 与 `PerfHarness`。
  - 删除早期分库分表 `doc/sql/`、`doc/jmeter/`、`ActivitySchemaMigrationManualIT.java` 以及 `docs/sql/` 下 V2～V8 历史迁移与旧版 Schema（共 15 个文件），`docs/sql/` 仅保留 V9 主线必需的 `lottery-schema.sql`、`lottery-demo-seed.sql`、`V9__stock_buckets.sql`。
  - 删除 `docs/archive/` 中早于 V9 的迁移记录、旧审计/Kafka 报告与旧验证快照（共 20 个文件）；保留 `README.md` 引用的 V9 RocketMQ 事务消息与八桶库存实验报告及对应验证汇总（`rocketmq-*.md`、`stock-bucket-*.md`、`engineering-quality-20261115.md`、`validation/rocketmq-20261114/`）。
  - 删除 3 个零引用 Java 死代码类：`RuleQuantificationCrowdResult.java`、`GoodsReq.java`、`DistributionRes.java`。
- 同步更新 `README.md`、`doc/README.md`、`doc/performance/README.md`、`docs/README.md`、`docs/archive/README.md`、`docs/architecture.md`、`docs/interview-architecture.md`、`docs/specs/index.md`、`docs/archive/reports/rocketmq-transactional-report.md`、`docs/archive/validation/engineering-quality-20261115.md` 与 `docs/PROJECT_STATUS.md`，修正全部相对链接。
- 实际验证：Corretto Java 8（`1.8.0_482`）执行 `mvn clean test` 通过 55/55 项（含 `ActiveSpecLinksTest` 与 `WebPersistenceBoundaryTest`），0 失败/错误/跳过；全仓 Markdown 本地链接扫描 0 断链；`git diff --check` 通过。本轮删除仅涉及历史归档、脚本与零引用死代码，未改动任何在用生产链路，未重跑外部中间件集成测试。

## 2026-12-07 · Java 代码库与 Maven 依赖大瘦身

- 删除 100% 零调用的“活动分页查询”完整链路（跨 4 模块）：删除 `IActivityDeployProcess`、`ActivityDeployProcessImpl`、`PageRequest`、`ActivityInfoLimitPageReq`、`ActivityInfoLimitPageRich`，移除 `IActivityDeploy`/`ActivityDeployImpl`/`IActivityRepository`/`ActivityRepository` 的 `queryActivityInfoLimitPage` 与 `IActivityDao`/`Activity_Mapper.xml` 的 `queryActivityInfoList`、`queryActivityInfoCount`。
- 删除未使用的 `RedisConfig.java`（115 行，全仓统一走 Spring Boot 自动配置的 `StringRedisTemplate`），清理 `RedisUtil.java` 中未使用的 `redisTemplate` 字段及 `incr`/`decr`/`setNx`/`del(String...)` 死方法，并将 Lua 释放脚本提取为静态常量。
- 清理 `CacheConfigProperties.java` 中 3 个零引用旧字段，顺手修复 `activityPrizeSnapshot` 默认构造参数 `localMaxSize`/`nullRedisExpireSeconds` 错位；删除 `application.yml` 中失效的 `no-consumed-order-redis-ttl-seconds` 与无 Jedis 依赖的 `spring.redis.jedis.pool.*`。
- 删除零引用的 `ShippingAddress.java` 及 `AwardFulfillmentEvent.shippingAddress`/`extInfo`、`ActivityBillVO.userTakeLeftCount`；清理 `Constants.java` 中零引用的 `KEY_LOTTERY_USER_TAKE_NO_CONSUMED`、`DrawState.Cover`、`AwardState.WAIT`/`FAILURE`、`AwardFulfillmentStatus.FAIL`、枚举上的可变 setter 与过时注释。
- 删除 8 个零断言早期教程手跑测试（`test/dao/` 3 个及 `SupportManualIT`、`ApiManualIT`、`ActivityDomainManualIT`、`ActivityProcessManualIT`、`DrawExecManualIT`）和仅被其调用的 `IDrawOrderDao.queryDrawOrderByUId` / 对应 Mapper SQL；精简根 `pom.xml` Surefire 排除列表。
- 拍平 `ActivityPartakeSupport` → `BaseActivityPartake` → `ActivityPartakeImpl` 三层继承为单一 `ActivityPartakeImpl`（保留 `IActivityPartake` 接口与全部行为契约）；移除 3 个 `pom.xml` 中仅为单行判空引入的 `commons-lang3`，移除 `lottery-domain/pom.xml` 多余的 `spring-boot-starter-data-redis` 与 `jackson-databind`，并将 `hutool-all` 替换为轻量 `hutool-core`。
- 同步更新 `docs/specs/project-context.md`、`docs/specs/domain-rules.md`、`docs/specs/testing-and-quality.md`。
- 实际验证：Corretto Java 8（`1.8.0_482`）执行 `mvn clean package` 通过 55/55 默认单测（0 失败/错误/跳过，含所有 `*ManualIT` 测试编译与 `ActiveSpecLinksTest`）、`git diff --check` 通过。本轮不涉及数据库结构变更，未重跑外部中间件集成测试。

## 2026-12-08 · 新分支路线 B 性能优化（Redis 单 Lua + RocketMQ 微批 + JDBC 批量落库）

- 在独立分支 `perf/redis-lua-async-batch` 实施热路径与异步持久化重构（无 Schema DDL 变更）：
  - **两级缓存与 HTTP 入口瘦身**：`TwoLevelCacheService` 为活动配置新增 Caffeine L1 缓存并以原子版本号防止活动关闭后并发旧读回填；`ActivityPrizeRepository`/`OrderRepository` 缓存不可变的 `stock_bucket_count`；`LotteryController` 移除类级冗余 `@Validated`（保留入参 `@Validated`），`application.yml` 解除 Tomcat `max-keep-alive-requests` 100 次断连上限并开启 `rewriteBatchedStatements=true`。
  - **热路径 Redis 分片单 Lua + WAL**：新增 `IFastDrawGateway` / `RedisDrawGateway`、`DrawBatchCoordinator` 与长度前缀无损编解码 `DrawBatchCodec`；将 `lottery_fast_req_*` 拆 32 分片、`lottery_fast_quota_*` 拆 16 分片消除大 Hash rehash 卡顿；批内库存聚合 `DECRBY` 并单条 `HSET` 写 WAL（冻结奖品快照）；4 路并发聚合器执行 Lua 后立刻返回 HTTP，后台单通道按 1,024 条/包投递 RocketMQ。
  - **消费端直连 JDBC 单事务批量落库**：`RocketMqConsumers` 兼容批/单消息并支持合并消费；`OrderRepository.persistDrawBatch` 在 `READ COMMITTED` 下直连 JDBC `PreparedStatement.addBatch()` 批量写入 `draw_participation`、`user_activity_quota`、`award_stock_settlement`、聚合扣减 `award_stock_bucket` 与 `draw_order`（遇唯一键冲突回滚过滤重试，库存不足降级逐条并标 `BLOCKED`）；`StockSettlementListener` 仅在 MySQL 批事务提交后再清理 Redis WAL 并批量触发发奖；`AwardFulfillmentListener` 单 SQL 批量更新发奖终态。
  - **回放与恢复闭环**：`ActivityProcessImpl` 支持活动关闭/过期后按原 `requestId` 恢复已受理请求，`REPLAY_WIN` 先预读 WAL 冻结快照再查已落库订单（优先返回订单冻结快照与真实 `fulfilled_at`，消除消费提交并清理 WAL 间隙的竞态）；`TwoLevelCacheService.evictActivityCache` 先删 Redis L2 再递增版本戳并失效 L1，防止并发旧读回填；`LotteryScheduledTasks` 定时扫描超时 WAL 补投 RocketMQ。
- **真实隔离栈前后对照（Apple M4，MySQL 8.0.46 2CPU 双 1 刷盘 + RocketMQ 5.3.4 2CPU `SYNC_FLUSH` + Redis 7.2.16，5 奖品 100% 中奖，逐笔全量对账）**：
  - V9 基线（64t，空库，`start.sh` 4 核）：HTTP `698.1 RPS`（P50 `89.8ms` / P99 `146.6ms`），16,402 单排空 `19.07s`，端到端 `372.2/s`，对账 PASS。
  - 优化后同条件空库（消费全开，`start.sh` 4 核，0 死锁 0 错误）：64t 达 **`11,163.6 RPS`（16.0x）**（P50 `5.3ms` / P99 `13.3ms`，201,019 单排空 `13.52s`，端到端 `5,997/s` = **16.1x**）；256t 达 **`20,693.3 RPS`（29.6x vs HTTP / 55.6x vs E2E）**（P50 `11.8ms` / P99 `23.1ms`，386,774 单排空 `43.41s`，端到端 `6,099/s` = **16.4x**）；587,793 笔全量对账 PASS。
  - 入口峰值（256t，放开 `-XX:ActiveProcessorCount`，仅入口+Redis+MQ 投递）：**`36,013.5 RPS`**（P50 `6.8ms` / P99 `13.2ms`，**96.8x** vs V9 E2E 基线）。
  - 边界观察：连续多轮累积 428MB 表数据超出 MySQL 默认 128MiB Buffer Pool 后，因容器换页拖慢至 64t `3,721 RPS` / 256t `5,128 RPS`（仍 0 死锁、全量对账 PASS）。
  - 真实中间件 6 项语义边界 E2E（同 `requestId` 5 次重放、售罄 `D001`、额度耗尽 `0004`、新用户自动建行、缺库存键报错 `0001`、不存在活动 `D010`）全部 PASS。
- **验证与审查**：Java 8 `mvn clean test` 64/64 通过（含 `DrawBatchCodecTest`、`DrawRequestIdempotencyTest`、`CacheTransactionInvalidationTest`、`MqCallbackStateTest` 新增回归用例）；`git diff --check` 通过；经 Codex `--deep` 深度审查多轮收敛修复全部代码级 `[Important]`。
- **回滚与切换边界**：无 Schema DDL，但切回 `main` 前必须先停写抽奖入口，待本分支消费者排空两类批消息、WAL 归零并完成 Redis/MySQL 库存与账本对账后再切回旧版（旧版仅解析单条 JSON）；生产部署须开启 Redis AOF + 主从持久化，存量运行中活动切入需停写导入历史额度与请求快照。

## 2026-12-08 · 精简 6 表 Schema 并彻底清理 V9 退役代码

- 按用户确认（选方案 A）彻底移除旧 V9 同步两阶段与补偿遗留包袱，使全仓代码与库表 100% 对齐当前热路径分片单 Lua + 微批异步落库架构：
  - **数据库 Schema 精简为 6 张核心表**：更新 `docs/sql/lottery-schema.sql`，删除 `award_stock_settlement`（落库与扣库存已同事务，幂等由 `draw_participation` / `draw_order` 唯一键保证）、`award_stock_bucket` 与 `v_activity_prize_stock_balance`（批内聚合扣减后热点行更新已压缩三个数量级）；移除 `activity_prize.stock_bucket_count`、`draw_participation` 的 `state`/`unfinished_activity_id` 及两阶段索引、`draw_order` 的 `stock_retry_at`/`stock_settled_at`/`legacy_uuid` 与对应索引；删除 `docs/sql/V9__stock_buckets.sql` 与 `docs/stock-bucket-rollout.md`。
  - **清理 23 个退役 V9 生产类与 Mapper**：删除 `IActivityPartake`/`ActivityPartakeImpl`/`PartakeResult`、`IAwardOrder`/`AwardOrderImpl`/`IStockOrderTransaction`/`AwardOrderReq`/`AwardOrderResult`/`AwardStockSettlementVO`、`IDrawExec`/`DrawExecutor`/`DrawReq`/`DrawResult`、`IActivityDrawProcessGuard`/`RedisActivityDrawProcessGuard`、`RedisStockReservations`、`StockBucketLayout`、`IAwardStockBucketDao`/`IAwardStockSettlementDao`、对应 PO 及两个 XML Mapper。
  - **精简核心组件**：`RocketMqProducer` 改为纯 `DefaultMQProducer`；`OutboxDispatcher` 收敛为纯发奖 Outbox 投递与补偿；`LotteryScheduledTasks` 仅保留活动推进、超时 WAL 补投和发奖 Outbox 补偿；`OrderRepository` 在单事务内改为直接按 `(activityId, awardId)` 聚合升序扣减 `activity_prize.award_surplus_count`，并修复逐条降级时重复 `takeId` 误触发 `BLOCKED` 日志的隐患；精简 `Constants`、`RedisUtil`、`ActivityRepository`、`ActivityPrizeRepository`、`DrawParticipationRepository`、4 个 Mapper XML 与 `application.yml`。
  - **同步更新测试、压测脚手架与现行规范**：移除 8 个仅覆盖退役 V9 类的测试与 2 个旧验证脚本；更新 `DrawHttpOwnershipTest`、`MqCallbackStateTest`、`DemoAccountsManualIT`、`FulfillmentEventStatusCasManualIT`、`DrawAdmissionRedisManualIT`、`verify.sh`、`PerfHarness`、`PerfTiming`、`run.py`/`analyze.py`/`mysql_diagnosis.py`/`semantics.py` 及 `docs/specs/` 全部现行规范与 `docs/architecture.md`。
- **验证结果**：
  - 单元与构建：Corretto Java 8 (`1.8.0_482`) 执行 `mvn clean test` 通过 49/49（0 失败/错误/跳过，含 `OrderRepositoryFallbackTest`、`ActiveSpecLinksTest` 与 `WebPersistenceBoundaryTest`）；`bash doc/performance/build.sh` 编译压测控制面通过；9 个压测/审计 Python 脚本 `py_compile` 及 `git diff --check` 通过。
  - 纯 6 表隔离 Docker 真实压测与全量对账（MySQL 8.0.46 2CPU 双 1 + RocketMQ 5.3.4 2CPU `SYNC_FLUSH` + Redis 7.2.16，`start.sh` 4 核，5 奖品 100% 中奖，JMeter 5.6.3 客户端限 2 核）：
    - `t64`（64 线程，25s）：HTTP **`6,973.4 RPS`**（末段 **`8,398.9 RPS`**，P50 `8ms` / P95 `14ms` / P99 `20ms`，0 错误），152,488 笔订单停压 **`4.77s`** 排空，端到端 `fulfillmentRps` **`6,449.1/s`**（`Innodb_rows_inserted=304,974` = 恰好 2 行/单），逐笔对账 PASS；
    - `t256`（256 线程，30s）：HTTP **`9,753.1 RPS`**（末段 **`11,361.9 RPS`**，P50 `23ms` / P95 `42ms` / P99 `58ms`，0 错误），258,987 笔订单停压 **`10.35s`** 排空，端到端 `fulfillmentRps` **`6,224.7/s`**，逐笔对账 PASS；
    - `semantics.py`：50 并发异请求 50/50 建单、50 并发同 `requestId` 全部 `0000` 返回同一参与/订单且仅扣 1 次额度与库存、1ms 客户端超时重放 PASS；
    - `mysql_diagnosis.py`：累计 **411,527 笔**参与/订单/额度全量核对 0 偏差、0 负库存、0 死锁，发奖 Outbox 扫描命中 `idx_fulfillment_retry` 扫描 **0 行（0.011ms）**；收尾已停止应用并 `environment.py clean` 清空测试容器。
- **回滚说明**：本改动仅针对实验分支测试库（无生产数据）；回退代码可 `git revert` 或切回 `5a1cde6` / `main`，若已启用 6 表库则需同时以目标版本 Schema 重建测试库（或恢复切换前备份）并清理/隔离 Redis 状态与 RocketMQ 批消息。

## 2026-12-08 · 搭建 Redis 1 主 2 从 + 3 哨兵高可用压测栈、故障转移演练与对照压测

- **零生产代码改动落地 Redis Sentinel 高可用验证栈**：
  - 新增 `doc/performance/compose-redis-sentinel.yml`（共享 `redis-net` loopback 命名空间避免 macOS Docker Sentinel 内网 IP 不可达，3 个 Redis 7.2.16 实例 `17581-17583` 各配独立卷、AOF `everysec`、`min-replicas-to-write 1`、`min-replicas-max-lag 10`，3 个 Sentinel `27581-27583` 配 `quorum=2` / `down-after-milliseconds 3000` / `failover-timeout 10000`）与 `doc/performance/application-perf-sentinel.yml`（仅将 Spring Redis 配置切换为 `spring.redis.sentinel.master/nodes`）。
  - 扩展 `doc/performance/environment.py`、`start.sh`、`run.py`、`diagnostics.py` 支持 `PERF_REDIS_MODE=sentinel` 与 `PERF_CONFIG` 覆盖（不改变既有单实例模式），修复 `diagnostics.py` 窗口内仅采到 1 条 broker 样本时的除零异常；新增 `doc/performance/redis_failover_test.py` 自动化主节点强停演练脚本并更新 `doc/performance/README.md`。
- **实测结果（隔离 Docker 栈，生产 Java/SQL 零修改）**：
  - **实时主节点故障转移演练（`redis_failover_test.py`，活动 `920001`）**：4 线程持续压入真实 `/api/v1/draw` 期间执行 `docker stop -t 1 lottery-rocketmq-perf-redis-1-1`；Sentinel **`5,070.2 ms`** 完成选举切换新主 `redis-2`（`17582`），Spring Boot Lettuce **`5,072.1 ms`** 自动恢复写入（选主后 **`1.9 ms`** 切通），故障切换期间 1,233 笔实时请求 100% HTTP 200（`0000`）；拉起旧主后自动降级为从节点并追平（`connected_slaves=2`，`master_link_status=up`）；全量逐 ID 对账 `1,274 / 1,274`（0 丢失、0 超卖、0 重复订单、0 负额度、WAL 归零）PASS。
  - **切主后 JMeter 压测与单机 AOF 消融对照（对比同机单 Redis 基线 `six-table-bench`）**：
    - `t64`（64 线程，25s）：Sentinel+3xAOF `2,591.1 RPS`（P50 `18ms` / P99 `98ms`，55,539 单 `6.09s` 排空，对账 PASS）；关 AOF 对照 `t64-noaof` `2,651.0 RPS`（P50 `17ms` / P99 `86ms`，58,826 单 `5.53s` 排空，对账 PASS）；对比单 Redis 基线 `6,973.4 RPS`（P50 `8ms` / P99 `20ms`）。
    - `t256`（256 线程，30s）：Sentinel+3xAOF `3,493.8 RPS`（P50 `52ms` / P99 `221ms`，92,500 单 `5.83s` 排空，对账 PASS）；关 AOF 对照 `t256-noaof` `3,143.7 RPS`（P50 `61ms` / P99 `209ms`，84,272 单 `6.16s` 排空，对账 PASS）；对比单 Redis 基线 `9,753.1 RPS`（P50 `23ms` / P99 `58ms`）。
    - **根因证据**：Redis 主节点服务端 `EVALSHA` 平均仅 `0.61 ms`（21,694 次），但主节点累计向 2 个从节点发送 `273 MB` 复制流且 3 节点 AOF 共写入 `323 MB`，与 MySQL 双 1 刷盘（`1.61 GB`）、RocketMQ `SYNC_FLUSH` 及 3 个 Sentinel 共处同一 Mac Docker Desktop 虚拟机导致整体 CPU/IO 调度变慢（不碰 Redis 的 `OrderRepository.persistDrawBatch` 也从 `289 ms` 升至 `541–567 ms`，`RocketMqProducer.sendDrawBatch` 从 `12.2 ms` 升至 `33.9 ms`）；单机 AOF 刷盘约占 Redis 批延迟的 12–15%（`12.28 ms -> 10.74 ms`），其余为单机 10 容器争抢同一 VM 资源。结论：单机多实例适合高可用/故障转移验证，生产部署必须跨物理机/可用区隔离。
  - **幂等、对账与单测**：`semantics.py` PASS；累计 **292,463 笔** `mysql_diagnosis.py` 全量对账 0 偏差、0 负库存；Corretto Java 8 (`1.8.0_482`) `mvn clean test` 49/49 全绿；收尾已停止压测应用与全部测试容器。

## 2026-12-09 · 归档旧主线并全量重塑为 PerkFlow（高并发营销权益发放引擎）

- **主线切换与历史归档**：将原 `main`（`8263ab4`，早期 V9 分桶库存同步架构）打 annotated tag `archive/legacy-v9-buckets` 归档，并将 `main` 快进合并至 `perf/redis-lua-async-batch`（`c3c1b19`），零历史改写、零强推。
- **全仓更名与叙事统一**：将项目定名为 **PerkFlow（高并发营销权益发放与异步履约引擎）**，通过 `git mv` 与一致性替换完成全仓重命名：
  - Maven 坐标与模块：`com.anontokyo.perkflow:perkflow`、`perkflow-common`、`perkflow-domain`、`perkflow-infrastructure`、`perkflow-application`、`perkflow-interfaces`；
  - Java 包名与核心类：`com.anontokyo.perkflow.*`、`PerkFlowApplication`、`PerkDrawController`、`PerkFlowScheduledTasks`、`PerkFlowScheduling`；
  - 配置、中间件与 Schema：配置前缀 `perkflow.*`、环境变量 `PERKFLOW_*`、Redis Key `perkflow_*`、RocketMQ Topic `perkflow_stock_transaction` / `perkflow_award_fulfillment`、建库脚本 `docs/sql/perkflow-schema.sql` 与 `docs/sql/perkflow-demo-seed.sql`（库名 `perkflow`）、Docker Compose 项目 `perkflow-rocketmq-perf` / `perkflow-mq-e2e`；
  - 文档与演示页：重写 `README.md`、`docs/architecture.md`、`docs/PROJECT_STATUS.md`、`doc/performance/README.md`、`AGENTS.md`、`REVIEW.md`、`.agents/skills/project-memory/SKILL.md` 及 `static/index.html`；保留既有 HTTP API 契约（`/api/v1/draw`、`/api/v1/activities`）与 6 表结构语义不变。
- **验证结果**：`mvn clean test` 49/49 通过（0 失败/错误/跳过，含 `ActiveSpecLinksTest` 与 `WebPersistenceBoundaryTest`）；`bash doc/performance/build.sh` 编译压测控制面通过；全部压测 Python/Shell 脚本语法检查与 `git diff --check` 通过；非历史文档中 `lottery` 残留 0 处。
- **切换与回滚说明**：本仓为个人工程实践项目（无在线生产实例），全量更名保持 6 表结构与 HTTP 契约不变，但变更了库名（`lottery` → `perkflow`）、Redis Key（含 `perkflow_fast_wal`）、RocketMQ Topic 与配置前缀，因此不支持带流量热切换或直接 `git revert` 跳过排空。若在已有运行态测试栈上双向切换或回滚至 `archive/legacy-v9-buckets`，须先停写入口、等待旧版消费者排空 WAL 与库存/履约两类 MQ 队列并核对账本无偏差；直接清理 Redis 与 MQ 并重建目标库仅适用于可丢弃且使用全新活动的测试栈，若需保留运行中 `RUNNING` 活动，恢复流量前须按目标版本前缀恢复库存、用户剩余额度与请求幂等快照（避免 Lua 将缺失额度视为初始额度）；前端 `perkflow.draw.session` 按干净切换处理，不保留旧名兼容键。
