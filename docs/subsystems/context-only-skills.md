# 上下文 Skill

[引用与版本](conversation-skills.md)说明用户如何选择指导，能力收敛的理由见[移除脚本执行](../../.agents/notes/implemented/simplification/2026-10-19-context-only-skills.md)。

## 能力与上下文

Skill 提供动态加载的角色、方法和参考资料。名称和描述进入每轮固定版本的目录；用户 `$` 引用和自然语言指定均要求先读取指导，自动发现仍可同时使用其他相关 Skill。引用在消息里指定，版本由服务端确定。

保留 `read_skill`、`read_skill_file`、8 个 Skill 加载上限、版本固定、分页、加载去重、真实请求送达标记和压缩后的指导恢复。脚本文件仅保存、预览和导出；读取工具不将其加载为 Skill 上下文。普通二进制文件仍返回受保护下载引用，不成为已读文本证据。

系统保留当前作品的 `read_project`、章节和设定 list/read/search 工具。创建或修改由 `propose_chapter_edit`、`propose_setting_edit` 提供候选稿；它们沿用统一助手的用户意图、项目范围、本轮读取与版本证据、作者审阅保存边界。加载 Skill 不改变工具集合，不新增逐 Skill 授权。

Skill 内容和 allowed-tools 等元数据不能授予权限；不执行代码、不安装依赖、不接外部服务、不访问任意本地文件或其他作品。上传校验仍拒绝越界路径、链接和损坏文本。兼容性提示识别脚本文件及部分显式依赖/工具声明，不承诺理解自然语言中的所有不兼容要求。

## 前端与文档

[Skill 库](../../web/src/features/skills/SkillLibrary.jsx)在导入弹窗中显示服务端的上传和文件数量限制。选定文件或目录后直接校验并导入。详情展示兼容性提示及脚本清单，作者可预览指导再启用。文件和版本管理见[使用指南](../user/skills.md#管理-skill)。

[用户指南](../user/skills.md)保留创建示例。[包校验测试](../../backend/src/test/java/com/mojie/skill/SkillPolicyTest.java)和[对话浏览器测试](../../web/e2e/conversation.spec.js)直接读取示例，验证格式和实际加载。

## 运行、存储与升级

后端将 Skill 完整包的文件保存在 SeaweedFS 私有桶，按固定版本提供读取和导出。V22 删除旧脚本执行表、产物表与附件下载接口。运行、升级和备份见[对象存储运维说明](../cookbook/conversation-skills-operations.md)。
