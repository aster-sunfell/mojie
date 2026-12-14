# 封存规则

这里只保存已实施且不再指导日常修改、仍有历史价值的决策。已封存文件不得修改、删除、移动或修复出链。更新现行规则请修改活跃笔记。

1. 先将现行说明中的入链改指替代决策。追溯历史的链接可预先指向封存后的路径，脚本将按移动后的路径检查。
2. 在仓库根目录执行 `node scripts/archive-note.mjs <已实施笔记路径>`。脚本保持原类别、文件名和 `Status: implemented`，在状态行下插入 `Archived: YYYY-MM-DD`，向 `manifest.json` 追加 SHA-256。
3. 核对替代关系，修复失效入链并执行 `node scripts/verify-notes.mjs`。随同一变更提交笔记和清单。
