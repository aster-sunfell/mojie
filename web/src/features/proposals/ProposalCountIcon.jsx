import React from 'react'
import { Icon } from '../../shared/ui/Icon.jsx'
import './proposalCountIcon.css'

export function proposalCount(item) {
  return (item.pendingProposalCount ?? 0) + (item.conflictedProposalCount ?? 0)
}

export function ProposalCountIcon({ count, size, className }) {
  return <span className={['proposalCountIcon', className].filter(Boolean).join(' ')} aria-hidden="true">
    <Icon name="message" size={size} />
    {count > 0 && <span className="conversationProposalBadge">{count > 99 ? '99+' : count}</span>}
  </span>
}
