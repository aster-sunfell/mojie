import React, { useId, useState } from 'react'
import { Markdown } from '../../shared/ui/Markdown.jsx'
import { ToolActivity } from './ToolActivity.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { active } from '../agent/status.js'

function durationLabel(elapsed) {
  if (!Number.isFinite(elapsed) || elapsed < 0) return null
  const seconds = Math.floor(elapsed / 1000)
  if (seconds === 0) return '用时不足 1秒'
  if (seconds < 60) return `用时 ${seconds}秒`
  const minutes = Math.floor(seconds / 60)
  const remainder = seconds % 60
  return `用时 ${minutes}分${remainder ? `${remainder}秒` : '钟'}`
}

export function ConversationActivity({ job, connection, cancelRequested }) {
  const timelineId = useId()
  const [expanded, setExpanded] = useState(false)
  if (!job) return null
  const completed = job.status === 'SUCCEEDED'
  const timeline = job.activities || []
  const replyDraft = !completed && job.replyDraft?.text && !timeline.some(item => item.id === job.replyDraft.id)
    ? job.replyDraft : null
  const processing = active(job.status)
  const runningTool = timeline.some(item => item.status === 'STARTED')
  const status = job.status === 'RETRY_WAIT' ? '正在等待重试…' : cancelRequested ? '正在停止…' : connection === 'reconnecting' ? '连接中断，正在重连并查询状态…'
    : job.status === 'QUEUED' ? '正在排队…' : '正在分析并组织回复…'
  if (completed && !timeline.length) return null
  const duration = completed && durationLabel(job.processDurationMs)
  const collapsed = completed && !expanded
  return <>
    {completed && <button type="button" className="conversationProcessToggle" aria-expanded={expanded}
      aria-label={duration ? `${duration}，处理过程` : undefined}
      aria-controls={timelineId} onClick={() => setExpanded(value => !value)}>
      {duration || '处理过程'}<Icon name="chevronDown" size={14} />
    </button>}
    <div id={timelineId} className="conversationProcessPanel" inert={collapsed}>
      <div className="conversationActivity">
        {timeline.map(item => item.kind === 'commentary'
          ? <Markdown key={item.id} className="conversationMarkdown assistantCommentary" content={item.text} />
          : <ToolActivity key={item.id} activity={item} />)}
        {replyDraft && <div className="assistantDraft" key={replyDraft.id}>
          <small className="assistantDraftLabel">{processing ? '生成中' : '未完成的回复'}</small>
          <Markdown className="conversationMarkdown assistantCommentary" content={replyDraft.text} />
        </div>}
        {processing && (!runningTool || cancelRequested || connection === 'reconnecting') && <div className="assistantProgress" role="status">
          <Icon name="loading" size={16} />{status}</div>}
      </div>
    </div>
  </>
}
