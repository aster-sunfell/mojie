import React, { useEffect, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { Markdown } from '../../shared/ui/Markdown.jsx'
import { ConversationActivity } from './ConversationActivity.jsx'

const clock = { hour: '2-digit', minute: '2-digit' }
const dayAndTime = { month: 'short', day: 'numeric', ...clock }
const timeFormats = {
  today: new Intl.DateTimeFormat('zh-CN', clock),
  thisYear: new Intl.DateTimeFormat('zh-CN', dayAndTime),
  earlier: new Intl.DateTimeFormat('zh-CN', { year: 'numeric', ...dayAndTime }),
}

function MessageTime({ value }) {
  if (!value) return null
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return null
  const today = new Date()
  const format = date.toDateString() === today.toDateString() ? timeFormats.today
    : date.getFullYear() === today.getFullYear() ? timeFormats.thisYear : timeFormats.earlier
  return <time className="messageTime" dateTime={value}>{format.format(date)}</time>
}

export function ConversationTurn({ message, reply, job, chapterNames, onRetry, canRetry, connection, cancelRequested }) {
  const [resources, setResources] = useState(null), [resourceError, setResourceError] = useState('')
  const [retryResources, setRetryResources] = useState(0)
  const resourceVersion = job?.steps?.map(step => `${step.toolExecutionId}:${step.status}`).join(',')
  useEffect(() => { setResources(null); setResourceError('') }, [job?.id])
  useEffect(() => {
    if (!job) return
    let disposed = false
    api(`/conversation-reply-jobs/${job.id}/resources`).then(value => {
      if (!disposed) { setResources(value); setResourceError('') }
    }).catch(e => { if (!disposed) setResourceError(readableError(e)) })
    return () => { disposed = true }
  }, [job?.id, job?.status, resourceVersion, retryResources])
  const user = message.role === 'USER'
  const assistant = reply || (!user ? message : null)
  const status = job?.status || message.status
  const failed = ['FAILED', 'CANCELLED'].includes(status)
  const answer = assistant?.content || (status === 'SUCCEEDED' ? job?.analysis : '')
  return <>
    {user && <article className="conversationMessage user" aria-label="你的消息" tabIndex={0}>
      <div className="userBubble">
        {message.skillMentions?.length > 0 && <div className="messageMeta">{message.skillMentions.map(s => <span key={s.skillId}>引用：{s.name}</span>)}</div>}
        <p className="userContent">{message.content}</p>
      </div>
      <MessageTime value={message.createdAt} />
    </article>}
    {(job || assistant || user && message.replyJobId) && <article className="conversationMessage assistant" aria-label="助手回复" tabIndex={0} data-reply-job-id={job?.id || message.replyJobId}>
    <ConversationActivity key={job?.id} job={job} chapterNames={chapterNames} resources={resources} connection={connection} cancelRequested={cancelRequested} />
    {!job && !assistant && <p className="muted">正在恢复助手回复…</p>}
    {answer && <Markdown className="conversationMarkdown assistantAnswer" content={answer} />}
    {failed && <div className="turnFailure" role="status"><span>本轮{status === 'FAILED' ? '失败' : '已停止'}，未完成回答。</span>
      {canRetry && <button className="link" onClick={() => onRetry(message)}>重试本轮</button>}
      {job?.errorDetail && <p className="error">{readableError({ code: job.errorCode, message: job.errorDetail })}</p>}</div>}
    {resources?.artifacts?.length > 0 && <div className="messageAttachments">{resources.artifacts.map(a =>
      <a key={a.id} href={`/api/v1/artifacts/${a.id}/download`} download>{a.name}{failed ? ' · 未完成任务产物' : ''} · 到期 {new Date(a.expiresAt).toLocaleDateString()}</a>)}</div>}
    {resourceError && <p className="error messageResourceError">附件与 Skill 信息暂不可用：{resourceError}<button className="link" onClick={() => setRetryResources(v => v + 1)}>重试加载</button></p>}
    <MessageTime value={assistant?.createdAt || job?.finishedAt} />
    </article>}
  </>
}
