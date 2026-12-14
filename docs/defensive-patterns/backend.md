# 后端审查

## 换账号后还能访问原资源吗

检查按 ID 读取、修改和删除的入口。只验证登录状态会放过跨账号操作。用第二个账号提交第一个账号的资源 ID，确认读不到内容、写入无效，原账号仍能访问。见[账号隔离测试](../../backend/src/test/java/com/mojie/config/AccountIsolationIT.java)。

## 过期的执行尝试还能写入吗

检查异步回调、进度写入和任务结束事务。旧线程持有正确的任务 ID，单靠任务 ID 无法区分重试前后的执行者。在任务锁内校验当前尝试和租约，令旧回调晚于新尝试到达，检查事件、消息和活动槽都未被旧线程修改。见[任务服务测试](../../backend/src/test/java/com/mojie/agent/service/ReplyJobServicesIT.java)和[进程恢复测试](../../backend/src/test/java/com/mojie/config/ReplyJobProcessIT.java)。

## 工具成功后是否提前修改正文

检查建议生成与发布。生成草稿时就创建空章节，会在取消后留下正式数据。验证取消或失败后没有新章节，任务成功但未采纳时正文仍保持原版本，保存旧基准的修改时返回冲突。见[建议契约](../subsystems/setting-edit-proposals.md)。
