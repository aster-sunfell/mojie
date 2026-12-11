import React, { useId, useState } from 'react'
import { Markdown } from '../../shared/ui/Markdown.jsx'
import { ToolActivity } from './ToolActivity.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { active } from '../agent/status.js'

function durationLabel(startedAt, finalAnswerStartedAt) {
  const elapsed = Date.parse(finalAnswerStartedAt) - Date.parse(startedAt)
  if (!Number.isFinite(elapsed) || elapsed < 0) return null
  const seconds = Math.floor(elapsed / 1000)
  if (seconds === 0) return '用时不足 1秒'
  if (seconds < 60) return `用时 ${seconds}秒`
  const minutes = Math.floor(seconds / 60)
  const remainder = seconds % 60
  return `用时 ${minutes}分${remainder ? `${remainder}秒` : '钟'}`
}

export function ConversationActivity({ job, chapterNames, resources, connection, cancelRequested }) {
  const timelineId = useId()
  const [expanded, setExpanded] = useState(false)
  if (!job) return null
  const draft = job.output?.text && job.status !== 'SUCCEEDED'
    && !(job.activities || []).some(item => item.modelCallIndex === job.output.modelCallIndex)
      ? job.output : null
  // A model response's public text precedes its sequential tool calls. Stable IDs keep
  // expanded activities in place when snapshots refresh or the final answer arrives.
  const timeline = [
    ...(job.activities || []).map(item => ({ ...item, kind: 'commentary' })),
    ...(draft ? [{ id: `draft-${draft.modelCallIndex}`, modelCallIndex: draft.modelCallIndex,
      kind: 'draft', text: draft.text }] : []),
    ...(job.steps || []).map((step, order) => ({ id: step.toolExecutionId, modelCallIndex: step.modelCallIndex,
      kind: 'tool', step, order })),
  ].sort((a, b) => (a.modelCallIndex || 0) - (b.modelCallIndex || 0)
    || Number(a.kind === 'tool') - Number(b.kind === 'tool')
    || (a.order || 0) - (b.order || 0))
  const processing = active(job.status)
  const runningTool = job.steps?.some(step => step.status === 'STARTED')
  const status = job.status === 'RETRY_WAIT' ? '正在等待重试…' : cancelRequested ? '正在停止…' : connection === 'reconnecting' ? '连接中断，正在重连并查询状态…'
    : job.status === 'QUEUED' ? '正在排队…' : '正在分析并组织回复…'
  const completed = job.status === 'SUCCEEDED'
  if (completed && !timeline.length) return null
  const duration = completed && durationLabel(job.startedAt, job.finalAnswerStartedAt)
  const collapsed = completed && !expanded
  return <>
    {completed && <button type="button" className="conversationProcessToggle" aria-expanded={expanded}
      aria-label={duration ? `${duration}，处理过程` : undefined}
      aria-controls={timelineId} onClick={() => setExpanded(value => !value)}>
      {duration || '处理过程'}<Icon name="chevronDown" size={14} />
    </button>}
    <div id={timelineId} className="conversationProcessPanel" inert={collapsed}>
      <div className="conversationActivity">
        {timeline.map(item => item.kind !== 'tool'
          ? <div key={`commentary-${item.id}`} className={item.kind === 'draft' ? 'assistantDraft' : undefined}>
            {item.kind === 'draft' && <small className="assistantDraftLabel">{processing ? '生成中' : '未完成的回复'}</small>}
            <Markdown className="conversationMarkdown assistantCommentary" content={item.text} />
          </div>
          : <ToolActivity key={`tool-${item.id}`} step={item.step} chapterNames={chapterNames} skills={resources?.skills} />)}
        {processing && (!runningTool || cancelRequested || connection === 'reconnecting') && <div className="assistantProgress" role="status">
          <Icon name="loading" size={16} />{status}</div>}
      </div>
    </div>
  </>
}
