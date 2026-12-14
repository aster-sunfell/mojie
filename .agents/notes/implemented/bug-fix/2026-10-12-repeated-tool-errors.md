# 重复工具错误后及时收尾

Status: implemented

## 问题

修改失败后模型可能持续猜测 ID，耗尽本轮预算也没有给出解释。[故障记录](https://github.com/aster-sunfell/mojie/blob/eb5b131d062f04d5b9e8b73876c83381160cfa18/docs/verification/create-multiple-proposals-2026-10-12.md)覆盖部分完成与超时情形。

## 决策

同一工具和错误码连续两次未解决时，下一次模型请求只允许直接回答。未知的 UPDATE 目标不能隐式转为 CREATE。见[错误处理](../../../../docs/subsystems/setting-edit-proposals.md)。

## 备选方案

**只依赖总预算。** 模型有更多机会纠正错误，却可能用完所有请求，无法解释未完成的工作。

## 影响

模型有纠错机会，也有明确的停止条件。有效纠正可能需要新一轮请求，供应商仍可能超时。
