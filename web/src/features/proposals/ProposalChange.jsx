import React, { useMemo, useState } from 'react'
import { diffChars } from 'diff'
import { InlineText } from './InlineText.jsx'

function highlightEdits(before, after) {
  if (!before || !after || before === after) return null
  // Large rewrites already have a block background. Bound the work for long chapters.
  const parts = diffChars(before, after, { maxEditLength: 192 })
  if (!parts) return null
  const unchanged = parts.reduce((length, part) => length + (part.added || part.removed ? 0 : part.value.length), 0)
  if (unchanged < Math.max(before.length, after.length) / 3) return null
  const side = (skip, accent) => parts.map((part, index) => part[skip] ? null
    : part[accent] ? <mark key={index}>{part.value}</mark> : part.value)
  return { before: side('added', 'removed'), after: side('removed', 'added') }
}

export function ProposalChange({ segment, index, selected, changeRef, onSelect, review, busy, lineAt, onEdit }) {
  const { item, range, original, current, preview, conflict } = segment
  const pending = item.status === 'PENDING', applied = item.status === 'APPLIED'
  const saved = !pending && !item.unsaved
  const [expanded, setExpanded] = useState(false)
  const status = item.unsaved ? review.saveFailed ? '保存失败' : '正在保存'
    : applied ? '已应用并保存' : !pending ? '已忽略' : conflict ? '需要手动确认' : item.preview ? '已调整 · 待应用' : '待处理'
  const label = '修改 ' + (index + 1)
  const suggestion = !pending ? item.editedContent ?? preview : preview
  const marks = useMemo(() => highlightEdits(original, suggestion), [original, suggestion])
  const controlsDisabled = busy || review.loading
  return <div ref={changeRef} className={'inlineChange' + (selected ? ' selectedChange' : '')}
    data-change-id={item.id} data-pending={pending} tabIndex={-1} onFocus={onSelect}>
    {saved ? <button className="savedChangeHeader" onClick={() => setExpanded(!expanded)} aria-expanded={expanded}>
      <span>{expanded ? '▾' : '▸'} {label}</span>
      <span>{status}{item.savedVersion != null && ' · 版本 ' + item.savedVersion}</span>
    </button> : <div className="changeHeader">
      <span>{label} · 原文第 {item.lineNumber} 行</span><span className={conflict ? 'conflictState' : 'changeState'}>{status}</span>
      <div className="changeActions">
        {pending && <><button disabled={controlsDisabled || conflict} onClick={() => review.apply([item.id])}>应用</button>
          <button className="secondary" disabled={controlsDisabled} onClick={() => review.ignore([item.id])}>忽略</button></>}
        {item.preview && <button className="link" disabled={controlsDisabled} onClick={() => review.resetSuggestion(item.id)}>重置建议</button>}
      </div>
    </div>}
    {(!saved || expanded) && <div className="comparePair">
      <div className="diffLine diffBefore" aria-label={label + ' 前（只读）'}>
        <div className="diffCaption">− 原文{review.proposal.baseVersion != null && ' · 基准 v' + review.proposal.baseVersion}</div>
        <InlineText startLine={item.lineNumber} readOnly value={original || '（原无文字）'} highlighted={marks?.before} />
      </div>
      <div className="diffLine diffAfter">
        <div className="diffCaption">+ {pending ? '建议稿 · 可编辑' : applied ? '已采纳的建议' : '未采纳的建议'}</div>
        <InlineText startLine={range ? lineAt(range.start) : item.lineNumber} readOnly={!pending}
          label={label + (pending ? ' 建议（应用前可编辑）' : ' 建议记录')} value={pending ? suggestion : suggestion || '（删除此处文字）'}
          placeholder="（删除此处文字）" highlighted={marks?.after}
          disabled={controlsDisabled} onChange={text => review.editSuggestion(item.id, text, current)} />
      </div>
    </div>}
    {range && (!pending || conflict) && <div className="diffLine diffCurrent" hidden={saved && !expanded}>
      <div className="diffCaption">当前正文</div>
      <InlineText startLine={lineAt(range.start)} label={label + (applied ? ' 后的正文' : ' 当前正文')}
        value={current} onFocus={() => setExpanded(true)} onChange={text => { setExpanded(true); onEdit(range, text) }} />
    </div>}
    {conflict && <div className="changeConflict">
      <span>{range ? '此处已有手动修改，保留当前正文。编辑完成后可标记已手动处理。' : '无法唯一定位此处，请展开上下文核对当前正文，再标记为已手动处理。'}</span>
      <button className="link" disabled={controlsDisabled} onClick={() => review.markHandled(item.id)}>已手动处理</button>
    </div>}
  </div>
}
