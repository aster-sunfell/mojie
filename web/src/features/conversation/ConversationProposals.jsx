import React, { useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'

export function proposalsForReplyJob(job) {
  if (job?.status !== 'SUCCEEDED') return []
  if (job.proposals?.length) return job.proposals.map(proposal => ({ ...job, ...proposal }))
  return job.proposalId ? [job] : []
}

function proposalTitle(proposal, chapters) {
  return chapters[proposal.targetChapterId] || proposal.targetTitle || (proposal.targetType === 'SETTING' ? '目标设定' : '目标章节')
}

export function ConversationProposals({ proposals, chapterNames, reviewInfo, statuses, onOpen }) {
  const [expanded, setExpanded] = useState(null)
  const [details, setDetails] = useState({})
  const requests = useRef(new Map())
  const ids = proposals.map(proposal => proposal.proposalId).join(',')
  useEffect(() => {
    let active = true
    for (const id of ids.split(',')) {
      if (!requests.current.has(id)) requests.current.set(id, api(`/edit-proposals/${id}`).then(value => ({
        status: value.status, remaining: value.items?.filter(item => item.status === 'PENDING').length,
      })).catch(() => null))
      requests.current.get(id).then(value => {
        if (active && value) setDetails(old => old[id] === value ? old : { ...old, [id]: value })
      })
    }
    return () => { active = false }
  }, [ids])
  const pending = proposals.filter(proposal => ['PENDING', 'PARTIALLY_APPLIED', 'CONFLICTED'].includes(
    statuses?.[proposal.proposalId] || details[proposal.proposalId]?.status || proposal.proposalStatus))
  if (!pending.length) return null
  const open = expanded ?? pending.length === 1
  return <section className="composerProposals" aria-label="本对话待审阅修改">
    <div className="composerProposalHeader">
      <button type="button" aria-expanded={open} onClick={() => setExpanded(!open)}>
        <Icon name={open ? 'chevronUp' : 'chevronDown'} size={14} />
        <Icon name="edit" size={14} />待审阅修改 · {pending.length} 项
      </button>
      <button type="button" onClick={() => pending.length === 1 ? onOpen(pending[0]) : setExpanded(true)}>审阅</button>
    </div>
    {open && <div className="composerProposalList">{pending.map(proposal => {
      const kind = proposal.targetType === 'SETTING' ? '设定' : '章节'
      const title = proposalTitle(proposal, chapterNames)
      const remaining = reviewInfo?.[proposal.proposalId]?.remaining ?? details[proposal.proposalId]?.remaining
      const repeatedTitle = pending.some(other => other.proposalId !== proposal.proposalId && proposalTitle(other, chapterNames) === title)
      return <button type="button" key={proposal.proposalId} onClick={() => onOpen(proposal)}>
        <Icon name="book" size={15} /><span>{title}{repeatedTitle && ` · 第 ${proposal.turnNumber} 轮`}</span>
        <small>{proposal.operation === 'CREATE' ? '新建' + kind : kind + '修改'}{remaining > 0 && ' · 剩余 ' + remaining + ' 处'}</small>
      </button>
    })}</div>}
  </section>
}
