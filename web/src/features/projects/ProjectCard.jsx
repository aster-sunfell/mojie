import React from 'react'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { timeAgo } from '../../shared/utils/text.js'
import styles from './ProjectCard.module.css'

export function ProjectCard({ project, open, onRemove }) {
  const tone = [...String(project.id)].reduce((hash, character) => hash + character.codePointAt(0), 0) % 5
  const { pendingProposalCount = 0, conflictedProposalCount = 0 } = project
  const count = pendingProposalCount + conflictedProposalCount
  const breakdown = [
    pendingProposalCount > 0 && `${pendingProposalCount} 份待处理`,
    conflictedProposalCount > 0 && `${conflictedProposalCount} 份需核对`,
  ].filter(Boolean).join('，')

  return <article className={styles.card} data-tone={tone} aria-label={`作品：${project.title}`}>
    <button type="button" className={styles.open} onClick={() => open(project.id)}
      aria-label={`打开作品《${project.title}》`}>
      <span className={styles.cover}>
        <span className={styles.imprint} aria-hidden="true">MOJIE</span>
        <strong>{project.title}</strong>
        <span className={styles.seal} aria-hidden="true">墨</span>
      </span>
      <small className={styles.updated}>最近编辑 · {timeAgo(project.updatedAt)}</small>
    </button>
    {count > 0 && <Tooltip className={styles.badgeAnchor} label={breakdown}>
      <button type="button" className={styles.inboxButton} onClick={() => open(project.id, true)}
        aria-label={`查看《${project.title}》的建议：${breakdown}`}>
        <span><Icon name="message" size={13} />{count > 99 ? '99+' : count}</span>
      </button>
    </Tooltip>}
    <div className={styles.actions}>
      <Tooltip label="删除">
        <button type="button" className={styles.delete} aria-label="删除" onClick={() => onRemove(project)}>
          <Icon name="trash" size={16} />
        </button>
      </Tooltip>
    </div>
  </article>
}
