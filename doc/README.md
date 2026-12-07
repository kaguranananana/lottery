# `doc/` 目录说明（独立压测脚手架）

> 项目架构与现行技术规范已统一维护在 [docs/README.md](../docs/README.md) 与 [docs/specs/index.md](../docs/specs/index.md)。

本目录仅保留与路径强绑定的独立压测及本地演示脚手架，不作为项目规范文档入口：

- `performance/`：独立 Docker 栈（MySQL / Redis / RocketMQ）压测与本地演示脚手架（`environment.py`、`run.py`、`analyze.py`、`PerfHarness` 等）；原始压测产物默认由 `performance/.gitignore` 忽略。压测口径见 [性能压测契约](../docs/specs/performance-testing.md)，建库脚本见 [docs/sql/lottery-schema.sql](../docs/sql/lottery-schema.sql)。
