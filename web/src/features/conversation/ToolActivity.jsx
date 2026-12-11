import React from 'react'
import { Icon } from '../../shared/ui/Icon.jsx'

const icons = { readProject: 'book', readChapter: 'book', readSettings: 'book',
  listChapters: 'list', listSettings: 'list', searchChapters: 'search', searchSettings: 'search',
  chapterSuggestion: 'edit', settingSuggestion: 'edit', skill: 'skill' }

export function ToolActivity({ activity }) {
  const { status, kind, text, details } = activity
  const style = 'conversationToolActivity' + (['FAILED', 'ABORTED'].includes(status) ? ' interrupted' : '')
  const row = <><Icon name={icons[kind] || 'server'} size={15} />
    <span role={status === 'STARTED' ? 'status' : undefined}>{text}</span></>
  if (!details?.length) return <div className={style}><div className="activityRow">{row}</div></div>
  return <details className={style}>
    <summary className="activityRow">{row}<span className="activityToggle"><Icon name="chevronDown" size={13} /></span></summary>
    <ul className="activityToolDetail">{details.map((line, i) => <li key={i}>{line}</li>)}</ul>
  </details>
}
