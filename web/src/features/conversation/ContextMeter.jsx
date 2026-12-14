import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { api } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { draftContent } from './useConversation.js'
import './contextMeter.css'

const labels = {
  system: '系统提示词', skills: 'Skills', tools: '工具', resources: '作品资料',
  user: '用户消息', assistant: '助手消息', summary: '历史摘要', overhead: '其他开销',
}
const format = n => n == null ? '—' : n.toLocaleString('zh-CN')
const percentage = n => n > 0 && n < 0.1 ? '<0.1%' : Number(n.toFixed(1)) + '%'

// Same approximation as TokenCounter.ESTIMATE. Unsent drafts and quotes stay in this browser.
function estimate(text) {
  let units = 0
  for (const ch of text) units += ch.codePointAt(0) < 128 ? 1 : 4
  return Math.ceil(units / 4)
}

export function projectUsage(base, draft, mentions) {
  const content = draftContent({ ...draft, input: draft.input.trim() })
  const explicit = mentions.map(({ skillId, name }) =>
    JSON.stringify({ skillId, name, versionId: '0'.repeat(36) })).join(',')
  const groups = { ...base.groups,
    user: (base.groups.user ?? 0) + estimate(content),
    skills: (base.groups.skills ?? 0) + estimate(explicit),
  }
  const input = Object.values(groups).reduce((total, n) => total + n, 0)
  const budget = base.inputLimit
  if (budget == null) return { groups, input }

  const extra = JSON.stringify(content).slice(1, -1) + JSON.stringify(explicit).slice(1, -1)
  const bytes = base.inputBytes + new TextEncoder().encode(extra).length
  const chars = base.inputCharacters + [...extra].length
  const pressure = Math.max(bytes / Math.max(budget, 1), chars / Math.max(base.characterBudget, 1))
  const warning = base.canCompact && pressure > 0.7 ? '下次发送可能触发历史压缩。'
    : pressure > 1 || input > budget ? '预计超出输入限制，请缩短消息或新建对话。' : ''
  return { groups, input, budget, percent: budget > 0 ? input / budget * 100 : 100,
    warning, remaining: Math.max(0, budget - input) }
}

function UsagePanel({ anchor, value, message, retry, close }) {
  const panel = useRef(null)
  useLayoutEffect(() => {
    const dialog = panel.current
    function position() {
      const rect = anchor.current.getBoundingClientRect()
      const above = rect.top > innerHeight - rect.bottom
      const room = above ? rect.top : innerHeight - rect.bottom
      dialog.style.setProperty('--panel-right', Math.max(10, innerWidth - rect.right) + 'px')
      dialog.classList.toggle('usageCentered', room < 440)
      dialog.style.setProperty('--panel-height', room - 24 + 'px')
      dialog.style.setProperty('--panel-top', above ? 'auto' : rect.bottom + 8 + 'px')
      dialog.style.setProperty('--panel-bottom', above ? innerHeight - rect.top + 8 + 'px' : 'auto')
    }
    position()
    if (dialog.showModal) dialog.showModal()
    else dialog.setAttribute('open', '')
    const observer = globalThis.ResizeObserver && new ResizeObserver(position)
    observer?.observe(anchor.current)
    window.addEventListener('resize', position)
    return () => { window.removeEventListener('resize', position); observer?.disconnect(); dialog.close?.() }
  }, [anchor])
  return createPortal(<dialog ref={panel} className="usagePanel" aria-label="上下文用量"
    onCancel={close} onClick={event => {
      if (event.target !== panel.current) return
      const r = panel.current.getBoundingClientRect()
      if (event.clientX < r.left || event.clientX > r.right || event.clientY < r.top || event.clientY > r.bottom) close()
    }}>
    <header><h3>上下文用量</h3><button type="button" className="assistantIconButton" aria-label="关闭上下文用量" onClick={close}><Icon name="close" /></button></header>
    {!value ? <p>{message} {retry && <button type="button" className="link" onClick={retry}>重试</button>}</p> : <>
      <div className="usageNumbers usageTotal">
        <span>约 {format(value.input)}{value.budget != null && ' / ' + format(value.budget)} Tokens</span>
        {value.percent != null && <strong>{percentage(value.percent)}</strong>}
      </div>
      {value.percent != null && <div className="usageBar"><i style={{ width: Math.min(100, value.percent) + '%' }} /></div>}
      <dl className="usageGroups">{Object.entries(labels).map(([key, label]) =>
        <div key={key} className="usageNumbers"><dt>{label}</dt><dd>{format(value.groups[key] ?? 0)}</dd></div>
      )}</dl>
      {value.remaining != null && <div className="usageNumbers usageRemaining">剩余输入空间<b>{format(value.remaining)}</b></div>}
      {value.warning && <p className="usageWarning">{value.warning}</p>}
    </>}
  </dialog>, document.body)
}

export function ContextMeter({ projectId, chat, capabilities, visible, skillRevision, mentions }) {
  const [base, setBase] = useState(null), [failed, setFailed] = useState(false)
  const [open, setOpen] = useState(false), [reload, setReload] = useState(0)
  const anchor = useRef(null)
  const { id, loading, replyJobActive, conversation, draft } = chat
  // Unavailable capabilities are polled every five seconds. Only refresh the
  // projection when the selection changes or the application has a new budget.
  const model = capabilities?.agentConfigured && capabilities.modelMetadataAvailable !== false
    ? capabilities : capabilities?.modelId
  const ready = !!capabilities && !loading
  useEffect(() => {
    if (!visible) { setOpen(false); return }
    if (!ready) { setBase(null); return }
    let alive = true, timer
    async function refresh() {
      try {
        const data = await api('/projects/' + projectId + '/context-usage' + (id ? '?conversationId=' + encodeURIComponent(id) : ''))
        if (!data?.groups) throw new Error()
        if (alive) { setBase(data); setFailed(false) }
      } catch {
        if (alive) { setBase(null); setFailed(true) }
      }
      if (alive && replyJobActive) timer = setTimeout(refresh, 5000)
    }
    refresh()
    return () => { alive = false; clearTimeout(timer) }
  }, [visible, ready, model, projectId, id, conversation?.lastSeq, replyJobActive, skillRevision, reload])
  const value = base ? projectUsage(base, draft, mentions) : null
  const text = failed ? '上下文用量暂不可用。' : '正在估算上下文…'
  const percent = value?.percent
  const color = percent >= 95 ? '#b34336' : percent >= 80 ? '#c56420' : percent >= 60 ? '#a47a1d' : 'var(--color-primary)'
  const hint = !value ? text : percent == null ? `约 ${format(value.input)} Tokens`
    : `${format(value.input)} / ${format(value.budget)} · ${percentage(percent)}`
  return <>
    <Tooltip compact label={hint}><button type="button" ref={anchor} className="contextMeter" aria-label="上下文用量" aria-haspopup="dialog"
      aria-description={hint}
      aria-expanded={open} onClick={() => setOpen(true)} style={{ '--meter-color': color }}>
      <svg viewBox="0 0 24 24" width="21" height="21" aria-hidden="true" fill="none" strokeWidth="3">
        <circle cx="12" cy="12" r="10" stroke="#dbe5de" />
        {percent != null && <circle cx="12" cy="12" r="10" pathLength="100" stroke={color} strokeDasharray={Math.min(percent, 100) + ' 100'} transform="rotate(-90 12 12)" />}
      </svg>
      {percent != null && <span>{percentage(percent)}</span>}
    </button></Tooltip>
    {open && visible && <UsagePanel anchor={anchor} value={value} message={text} close={() => setOpen(false)}
      retry={failed ? () => { setFailed(false); setReload(n => n + 1) } : null} />}
  </>
}
