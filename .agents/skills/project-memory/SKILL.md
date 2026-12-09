---
name: project-memory
description: "PerkFlow: read the current project state when resuming or switching agents, and record substantive development, debugging, or evaluation progress with verified results. No coding workflow gates."
---

# PerkFlow 项目记忆

恢复工作或切换 Agent 时：

- 阅读 `docs/PROJECT_STATUS.md`，再查看 `docs/DEVLOG.md` 最近的相关记录。
- 按当前改动范围阅读源码、测试及 `docs/specs/`；文档可能滞后，当前现状以代码、测试和 Git 状态为准。
- `docs/archive/` 仅作历史追溯，不作为当前实现依据。

完成有实质内容的开发、调试或评估后：

- 更新 `docs/PROJECT_STATUS.md`（保持精简现状快照，不堆砌历史日志或个人本机运维流水账）。
- 向 `docs/DEVLOG.md` 追加一条简短日期记录，写明实际改动、相关文件、真实执行的检查及结果、重要决定和后续事项。
- 只有长期有效的约定、决定或故障预防经验才写入 `docs/specs/`。
- 不为普通问答或无实质内容的小改动新增记录；不虚构未执行的检查结果。
