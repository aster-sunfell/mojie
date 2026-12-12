import React from 'react'
import { active, statusName } from './status.js'
import { proposalStatusName } from '../proposals/Proposal.jsx'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'
import { Markdown } from '../../shared/ui/Markdown.jsx'

export function ReplyJobResult({ task, review, compact = false }) {
  const { job, connection } = task
  return <div className="replyJobDetail">
    {!compact && <div className="sectionTitle"><h3>{statusName(job.status)}</h3></div>}
    {!compact && job.instruction && <section className="requestMessage">
      <h3>本次要求</h3><ScrollArea as="p" tabIndex={0} aria-label="本次要求">{job.instruction}</ScrollArea>
    </section>}
    {active(job.status) && <p className="hint">{connection === 'reconnecting'
      ? '事件连接中断，正在重连并查询状态…'
      : task.cancelRequested ? '正在停止…' : '正在处理，页面关闭后任务继续运行。'}</p>}
    {job.status === 'FAILED' && <p className="error">{job.failureMessage}</p>}
    {!compact && job.analysis && <section className="analysis"><h3>最终分析</h3><Markdown content={job.analysis} /></section>}
    {!compact && job.status === 'SUCCEEDED' && job.proposals?.length > 0 && <section className="proposal">
      <h3>修改建议 {review?.proposal && <span className="badge">{proposalStatusName(review.proposal.status)}</span>}</h3>
      {review?.proposal && <><Markdown className="proposalReason" content={review.proposal.reason} />
        <p className="muted">共 {review.items.length} 处修改 · {review.items.filter(item => item.status === 'PENDING').length} 处待处理</p>
      </>}
      {review?.loading && <p className="muted">正在加载修改建议…</p>}
      {review?.error && <><p className="error" role="alert">{review.error}</p><button className="secondary" onClick={review.retry}>重试加载建议</button></>}
    </section>}
  </div>
}
