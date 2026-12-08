# Lottery

> **一个可运行、可验证的高并发营销抽奖系统。**

Lottery 基于 **Java / Spring Boot** 实现活动奖池、概率抽奖、中奖订单和异步发奖的完整业务链路，采用**单库 6 表 + 热路径 Redis 分片单 Lua 原子决策 + RocketMQ 微批异步落库**架构。

这是一个**后端工程实践与参考实现**，并非已投入生产的商业抽奖平台。当前发奖渠道使用本地模拟适配器。

**Java 8 · Spring Boot 2.3.5 · MyBatis · MySQL · Redis · Caffeine · RocketMQ · Maven · JMeter**

[体验演示](#体验演示) · [快速开始](#快速开始) · [系统架构](#系统架构) · [性能与测试](#性能与测试) · [文档入口](#文档入口)

## 体验演示

项目提供一个与后端一起发布的幸运转盘页面，无需单独构建前端。选择活动和测试账户后，可以抽奖、查看剩余次数及中奖结果。

![Lottery 幸运转盘和活动选择界面](docs/assets/draw-preview.webp)

抽奖结果由真实后端业务流程决定，前端只负责展示；中奖订单在后台完成微批落库与模拟发奖，请求结果未知时支持使用原 `requestId` 回放恢复。

## 核心能力

| 能力 | 具体做什么 |
| --- | --- |
| **活动与奖池** | 配置活动时间、个人参与次数、独立奖品库存与中奖概率 |
| **概率抽奖** | 基于整数权重进行随机抽样，支持不中奖结果；售罄不重分配其他奖品概率 |
| **热路径零同步 DB IO** | Caffeine L1 + Redis L2 缓存配置与奖池快照；动态攒批 + Redis 分片单 Lua 原子完成幂等、额度、扣库存与 WAL 登记 |
| **微批异步落库** | RocketMQ 微批投递 + MySQL `READ COMMITTED` 单事务 JDBC 批写 4 表，提交后再清理 Redis WAL 并批量触发发奖 |
| **失败补偿** | 超时 WAL（>30s）与到期未发奖 Outbox 由定时任务补偿；发奖消费者单 SQL 批量 CAS 更新终态 |

## 快速开始

### 环境要求

- 项目按 **Java 8** 目标构建，使用 **Maven 3.x**。
- 本地完整演示与压测脚本需要 **JDK 17、Python 3、Docker Compose**。
- 依赖 **MySQL 8.0、Redis 7.2、RocketMQ 5.3.4**；演示环境由仓库脚本启动独立容器。

### 1. 构建与基础测试

```bash
git clone https://github.com/kaguranananana/lottery.git
cd lottery

mvn clean test
mvn clean package
```

### 2. 准备一套独立演示环境

以下步骤面向**全新测试环境**；会启动容器并初始化专用数据库，请勿对已有业务库执行初始化。

```bash
python3 doc/performance/environment.py up
bash lottery-interfaces/src/test/resources/mq-e2e/create-topics.sh lottery-rocketmq-perf-broker-1 20911
python3 doc/performance/environment.py init
bash doc/performance/build.sh
bash doc/performance/start.sh /tmp/lottery-web-demo --lottery.draw.local-demo-enabled=true
```

保持应用运行。在另一个终端创建演示活动：

```bash
curl --fail-with-body http://127.0.0.1:18190/__perf/setup \
  --data 'id=720101&stock=30&quota=2&users=0&prefix=demo-&awardRate=0.14' \
  --data-urlencode 'name=好运体验场'
```

打开 **http://127.0.0.1:18190/**，使用 `demo-a` 抽奖，再切换 `demo-b` 查看独立的参与次数。结束时在应用终端按 `Ctrl+C`，并运行 `python3 doc/performance/environment.py stop` 清理演示容器。

## 系统架构

项目采用**单体部署、Maven 多模块分层**：`interfaces` 负责 HTTP，`application` 编排热路径与微批消息，`domain` 承载业务规则，`infrastructure` 实现 MySQL 6 表持久化、两级缓存与 Redis 分片 Lua 网关。

```mermaid
flowchart TD
    H["HTTP 入口：认证、Semaphore、Redis 令牌桶"] --> C["Caffeine L1 + Redis L2 读活动与奖池快照"]
    C --> D["内存加权随机采样 + Snowflake 预生成 ID"]
    D --> G["DrawBatchCoordinator 动态攒批 <=128"]
    G --> L["Redis 分片单 Lua：幂等、额度、扣库存、写 WAL"]
    L --> R["立即返回 HTTP 响应"]
    L --> MQ["后台攒批 <=1024 / 25ms 发 RocketMQ"]
    MQ --> DB["消费端合并 + JDBC 单事务批写 4 表"]
    DB --> WAL["提交后清理 Redis WAL + 批量触发发奖"]
    WAL --> F["单 SQL 批量 CAS 更新发奖终态"]
```

详细架构与组件职责见 [docs/architecture.md](docs/architecture.md)。

## 性能与测试

```bash
# 不需要启动外部中间件的默认单元测试
mvn clean test
```

最新隔离 Docker 基线与 Redis Sentinel 故障转移实测数据见 [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md)，压测复现步骤见 [doc/performance/README.md](doc/performance/README.md)。

## 文档入口

| 主题 | 文档 |
| --- | --- |
| 当前项目状态与实测快照 | [docs/PROJECT_STATUS.md](docs/PROJECT_STATUS.md) |
| 近期开发与验证记录 | [docs/DEVLOG.md](docs/DEVLOG.md) |
| 架构总览 | [docs/architecture.md](docs/architecture.md) |
| 压测与演示环境 | [doc/performance/README.md](doc/performance/README.md) |
| 6 表建库与演示种子 | [lottery-schema.sql](docs/sql/lottery-schema.sql) · [lottery-demo-seed.sql](docs/sql/lottery-demo-seed.sql) |

## 当前边界

- **Redis 持久化窗口**：HTTP 成功响应依赖于 Redis Lua 原子写入（含 WAL）而非同步 MySQL/Broker 刷盘；生产部署须开启 Redis AOF（`everysec`）与主从持久化。
- **模拟发奖**：尚未对接真实优惠券、物流或第三方渠道；外部渠道还需要独立设计幂等和查单能力。
- **开源授权**：仓库当前没有根目录 `LICENSE` 文件。
