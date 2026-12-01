# `doc/` 目录说明（压测脚手架与历史 SQL）

> 项目架构与现行技术规范已统一维护在 [docs/README.md](../docs/README.md) 与 [docs/specs/index.md](../docs/specs/index.md)。

本目录保留与路径强绑定的工程脚本和历史基线资源，不作为项目规范文档入口：

- `performance/`：独立 Docker 栈压测脚手架（`environment.py`、`run.py`、`analyze.py`、`PerfHarness` 等）与历史压测摘要；原始压缩包与大体积运行产物默认由 `performance/.gitignore` 忽略。压测口径见 [性能压测契约](../docs/specs/performance-testing.md)。
- `sql/`：早期分库分表基线与历史索引 SQL，供历史迁移测试（`ActivitySchemaMigrationManualIT`、`verify_draw_schema.py`）引用；当前主线建库脚本请使用 [docs/sql/lottery-schema.sql](../docs/sql/lottery-schema.sql)。
- `jmeter/`：早期 JMeter 压测模板与样本 CSV。
