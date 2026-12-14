# 按需加载固定版本的 Skill 指导

Status: implemented

## 问题

作者可以在请求之间更新 Skill 库。即使后来改名，助手仍须遵循显式引用。

## 决策

受理时固定启用目录和显式引用的版本。按需读取指导，并要求指定的指导正文实际送达模型。见[消息引用](../../../../docs/subsystems/conversation-skills.md)。

## 备选方案

**在对话上固定选择。** 连续使用很方便，但会把旧选择带入无关轮次。[V13](../../../../backend/src/main/resources/db/migration/V13__skill_mentions.sql)移除了固定配置。

## 影响

首次请求保持精简。缺少必需的指导读取会阻止发布。[脚本限制](../simplification/2026-10-19-context-only-skills.md)适用于所有版本。
