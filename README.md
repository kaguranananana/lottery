# PerkFlow

> **高并发营销权益发放与异步履约引擎（Java / Spring Boot 后端工程实践）**

PerkFlow 面向大促与互动营销场景的瞬时热点流量，实现**活动配置、用户配额控制、奖池概率路由、有限库存原子扣减与异步权益履约**的完整后端链路，采用**单库 6 表 + 热路径动态攒批 / Redis 分片单 Lua（含 WAL）+ RocketMQ 微批异步落库**架构。

这是一个**可运行、可压测、可对账的后端工程参考实现**，并非已投入生产的商业营销平台；当前外部发奖渠道采用本地模拟适配器。

**Java 8 · Spring Boot 2.3.5 · MyBatis · MySQL 8.0 · Redis 7.2 · Caffeine · RocketMQ 5.3.4 · Maven · JMeter**

[交互演示](#交互演示) · [核心能力](#核心能力) · [快速开始](#快速开始) · [系统架构](#系统架构) · [性能与故障演练](#性能与故障演练) · [文档入口](#文档入口)

## 交互演示

项目内置一个与后端同源发布的互动发奖演示页，无需单独构建前端。选择运行中的营销活动与测试账户后，可直接验证实时配额扣减、概率权益路由、订单落库与原 `requestId` 幂等回放。

![PerkFlow 营销权益发放演示界面](docs/assets/draw-preview.webp)

前端转盘仅用于揭晓动效，权益命中与库存扣减完全由后端热路径决定；命中订单经 RocketMQ 微批落库并触发异步履约，客户端响应超时或网络中断时可使用原 `requestId` 安全回放恢复结果。

## 核心能力

| 能力 | 设计与实现 |
| --- | --- |
| **活动与权益池** | 维护活动生命周期（`DRAFT → READY → RUNNING → CLOSED`）、个人参与配额、独立权益库存与权重概率 |
| **概率权益路由** | 整数权重前缀和二分采样，支持未命中结果；单一权益售罄不重分配其余权益概率 |
| **热路径零同步 DB IO** | Caffeine L1 + Redis L2 缓存活动与权益池快照；`DrawBatchCoordinator` 动态攒批（≤128）+ Redis 分片单 Lua 原子完成幂等判定（32 分片）、额度扣减（16 分片）、批内聚合扣库存与 WAL 登记 |
| **微批异步落库** | 后台按 1,024 条/包（≤25ms）无反射长度前缀编码投递 RocketMQ；消费端多包合并后在 MySQL `READ COMMITTED` 单事务内直连 JDBC 批写 4 表，提交后再清理 Redis WAL 并批量触发履约 |
| **履约与补偿闭环** | 履约消费者单 SQL 批量 CAS 更新终态；超时 WAL（>30s）与到期未履约 Outbox 由定时任务自动补偿，全量对账 0 偏差 |

## 快速开始

### 环境要求

- 应用按 **Java 8** 目标编译，使用 **Maven 3.x**。
- 本地完整演示与隔离压测脚本需要 **JDK 17、Python 3、Docker Compose**。
- 运行时依赖 **MySQL 8.0、Redis 7.2、RocketMQ 5.3.4**；演示环境由仓库脚本拉起独立容器。

### 1. 构建与单元测试

```bash
git clone https://github.com/kaguranananana/perkflow.git
cd perkflow

mvn clean test
mvn clean package
```

### 2. 启动独立演示环境

以下步骤面向**全新测试环境**；脚本会启动隔离容器并初始化专用数据库，请勿对已有业务库执行初始化。

```bash
python3 doc/performance/environment.py up
bash perkflow-interfaces/src/test/resources/mq-e2e/create-topics.sh perkflow-rocketmq-perf-broker-1 20911
python3 doc/performance/environment.py init
bash doc/performance/build.sh
bash doc/performance/start.sh /tmp/perkflow-web-demo --perkflow.draw.local-demo-enabled=true
```

保持应用运行，在另一个终端创建演示活动：

```bash
curl --fail-with-body http://127.0.0.1:18190/__perf/setup \
  --data 'id=720101&stock=30&quota=2&users=0&prefix=demo-&awardRate=0.14' \
  --data-urlencode 'name=大促权益体验场'
```

浏览器打开 **http://127.0.0.1:18190/**，使用 `demo-a` 发起权益领取，再切换 `demo-b` 验证独立用户配额。结束后在应用终端按 `Ctrl+C`，并运行 `python3 doc/performance/environment.py stop` 清理演示容器。

## 系统架构

项目采用**单体部署、Maven 多模块分层**：`perkflow-interfaces` 负责 HTTP 适配与准入限流，`perkflow-application` 编排热路径、动态攒批与 RocketMQ 收发，`perkflow-domain` 承载生命周期、概率抽样与契约模型，`perkflow-infrastructure` 实现 MySQL 6 表 JDBC 批写、两级缓存与 Redis 分片 Lua 网关。

```mermaid
flowchart TD
    H["HTTP 入口：身份校验、Semaphore、Redis 令牌桶"] --> C["Caffeine L1 + Redis L2 读活动与权益池快照"]
    C --> D["内存加权随机采样 + Snowflake 预生成 ID"]
    D --> G["DrawBatchCoordinator 动态攒批 <=128"]
    G --> L["Redis 分片单 Lua：幂等、配额、聚合扣库存、写 WAL"]
    L --> R["立即返回 HTTP 响应"]
    L --> MQ["后台攒批 <=1024 / 25ms 投递 RocketMQ"]
    MQ --> DB["消费端合并 + JDBC 单事务批写 4 表"]
    DB --> WAL["提交后清理 Redis WAL + 批量触发履约"]
    WAL --> F["单 SQL 批量 CAS 更新履约终态"]
```

详细架构决策、表结构约束与组件职责见 [docs/architecture.md](docs/architecture.md)。

## 性能与故障演练

```bash
# 不依赖外部中间件的默认单元测试门禁
mvn clean test
```

在隔离 Docker 基线（MySQL 8.0.46 2CPU 双 1 刷盘 + RocketMQ 5.3.4 2CPU `SYNC_FLUSH` + Redis 7.2.16）下的代表性实测结果：

- **单 Redis 基线**：256 并发线程实测 HTTP **9,753 RPS**（稳态末段 **11,362 RPS**，P50 23ms / P99 58ms），端到端发奖 **6,225/s**；411,527 笔全量对账 **0 偏差、0 死锁**。
- **Redis 1 主 2 从 + 3 哨兵高可用演练（业务代码零改动）**：强停主节点 `redis-1` 后 **5.07s** 完成选主、应用 **1.9ms** 自动切主恢复，故障期间 1,233 笔实时请求 100% HTTP 200，旧主重启自动降级追平，全量对账 **0 偏差**。

完整实测数据见 [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md)，复现步骤见 [doc/performance/README.md](doc/performance/README.md)。

## 文档入口

| 主题 | 文档 |
| --- | --- |
| 当前项目状态与实测快照 | [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md) |
| 近期开发与验证记录 | [docs/DEVLOG.md](docs/DEVLOG.md) |
| 架构总览与核心决策 | [docs/architecture.md](docs/architecture.md) |
| 隔离压测与 Sentinel 演练复现 | [doc/performance/README.md](doc/performance/README.md) |
| 6 表建库脚本与演示种子 | [perkflow-schema.sql](docs/sql/perkflow-schema.sql) · [perkflow-demo-seed.sql](docs/sql/perkflow-demo-seed.sql) |

## 当前边界

- **Redis 持久化窗口**：HTTP 成功响应依赖于 Redis Lua 原子写入（含 WAL）而非同步 MySQL/Broker 刷盘；生产部署须开启 Redis AOF（`everysec`）与主从持久化（亚秒级 RPO 窗口）。
- **模拟履约渠道**：尚未对接真实优惠券、物流或第三方发奖渠道；接入外部渠道时需独立设计渠道侧幂等与主动查单能力。
- **历史架构归档**：早期同步分桶库存架构已归档于 Git Tag `archive/legacy-v9-buckets`。
- **开源授权**：仓库当前没有根目录 `LICENSE` 文件。
