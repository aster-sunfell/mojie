import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { api } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { draftContent } from './useConversation.js'
import './contextMeter.css'

const labels = {
  system: '系统提示词', skills: 'Skills', tools: '工具定义与调用', resources: '作品资料',
  user: '用户消息', assistant: '助手消息', summary: '历史摘要', overhead: '其他开销',
}
const format = n => n == null ? '—' : n.toLocaleString('zh-CN')
const sum = entries => Object.values(entries).reduce((n, value) => n + value, 0)

// Same approximation as ContextUsage. Unsent drafts and quotes stay in this browser.
function estimate(text) {
  let units = 0
  for (const ch of text) units += ch.codePointAt(0) < 128 ? 1 : 4
  return Math.ceil(units / 4)
}

export function projectUsage(base, draft, mentions) {
  const groups = { ...base.groups }
  groups.user = { ...groups.user, '当前草稿': estimate(draft.input.trim()), '当前引用': estimate(draftContent({ ...draft, input: '' })) }
  groups.skills = { ...groups.skills }
  const explicit = []
  for (const { skillId, name } of mentions) {
    const entry = JSON.stringify({ skillId, name, versionId: '0'.repeat(36) })
    explicit.push(entry)
    groups.skills['引用 · ' + name] = estimate(entry)
  }
  const extra = JSON.stringify(draftContent(draft)).slice(1, -1) + JSON.stringify(explicit.join(',')).slice(1, -1)
  const input = Object.values(groups).reduce((n, items) => n + sum(items), 0)
  const budget = base.windowTokens - base.outputReserve - base.safetyReserve
  const bytes = base.inputBytes + new TextEncoder().encode(extra).length
  const chars = base.inputCharacters + [...extra].length
  const pressure = Math.max(bytes / Math.max(budget, 1), chars / Math.max(base.characterBudget, 1))
  const percent = input / base.windowTokens * 100
  const warning = base.canCompact && pressure > 0.7 ? '下次发送可能触发历史压缩，压缩后用量会更新。'
    : pressure > 1 || input > budget ? '预计超出应用输入限制，请缩短消息或新建对话。'
      : percent >= 80 ? '上下文接近上限，请留意剩余预算。' : ''
  return { ...base, groups, input, percent, warning, pressure, remaining: Math.max(0, budget - input) }
}

function UsagePanel({ anchor, value, message, retry, close, active }) {
  const panel = useRef(null)
  useLayoutEffect(() => {
    const dialog = panel.current
    function position() {
      const rect = anchor.current.getBoundingClientRect()
      const above = rect.top > innerHeight - rect.bottom
      const room = above ? rect.top : innerHeight - rect.bottom
      dialog.style.setProperty('--panel-right', Math.max(10, innerWidth - rect.right) + 'px')
      dialog.classList.toggle('usageCentered', room < 540)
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
  const usage = value?.usage
  return createPortal(<dialog ref={panel} className="usagePanel" aria-label="上下文用量"
    onCancel={close} onClick={event => {
      if (event.target !== panel.current) return
      const r = panel.current.getBoundingClientRect()
      if (event.clientX < r.left || event.clientX > r.right || event.clientY < r.top || event.clientY > r.bottom) close()
    }}>
    <header><h3>上下文用量</h3><button type="button" className="assistantIconButton" aria-label="关闭上下文用量" onClick={close}><Icon name="close" /></button></header>
    {!value ? <p>{message} {retry && <button type="button" className="link" onClick={retry}>重试</button>}</p> : <>
      <small>{active ? '任务进行中 · 已保存内容和当前草稿' : '下一次请求 · 含当前草稿'} · 估算</small>
      <div className="usageNumbers"><strong>{value.percent.toFixed(1)}%</strong>
        <span>{format(value.input)} / {format(value.windowTokens)} Token</span></div>
      <div className="usageBar"><i style={{ width: value.percent + '%' }} /><i style={{ width: value.outputReserve / value.windowTokens * 100 + '%' }} />
        <i style={{ width: value.safetyReserve / value.windowTokens * 100 + '%' }} /></div>
      <div className="usageNumbers">窗口剩余输入预算 <b>约 {format(value.remaining)}</b></div>
      <small>回复预留 {format(value.outputReserve)}　安全余量 {format(value.safetyReserve)}</small>
      {value.warning && <p className="usageWarning">{value.warning}</p>}
      <div className="usageGroups">{Object.entries(labels).map(([key, label]) => {
        const items = Object.entries(value.groups[key] || {}).filter(([, n]) => n)
        const total = sum(value.groups[key] || {})
        return items.length ? <details key={key}><summary>{label}<span>{format(total)}</span></summary>
          {items.map(([name, count]) => <div key={name} className="usageNumbers"><span>{name}</span>{format(count)}</div>)}
        </details> : <div key={key} className="usageZero">{label}<span>0</span></div>
      })}</div>
      {!!usage?.compactions && <p>历史已压缩 {usage.compactions} 次，摘要覆盖前 {usage.summarizedTurns} 轮对话。</p>}
      {!!usage?.calls && <details className="taskUsage"><summary>最近任务 · 供应商用量</summary>
        <div>最近一次调用　输入 {format(usage.lastInput)}　输出 {format(usage.lastOutput)}</div>
        <div>累计 {usage.calls} 次调用　输入 {format(usage.taskInput)}　输出 {format(usage.taskOutput)}</div>
        {usage.reported < usage.calls && <small>仅 {usage.reported} 次调用返回了输入用量。</small>}
      </details>}
      <small>按中英文字符估算，可能与模型分词有差异。实际发送还受应用字节数和字符数限制。</small>
    </>}
  </dialog>, document.body)
}

export function ContextMeter({ projectId, chat, capabilities, visible, skillRevision, mentions }) {
  const [base, setBase] = useState(null), [failed, setFailed] = useState(false)
  const [open, setOpen] = useState(false), [reload, setReload] = useState(0)
  const anchor = useRef(null)
  const available = capabilities?.agentConfigured && capabilities.modelMetadataAvailable !== false
  const { id, loading, taskActive, conversation, draft } = chat
  useEffect(() => {
    if (!visible) { setOpen(false); return }
    if (!available || loading) { setBase(null); return }
    let alive = true, timer
    async function refresh() {
      try {
        const data = await api('/projects/' + projectId + '/context-usage' + (id ? '?conversationId=' + encodeURIComponent(id) : ''))
        if (!data?.windowTokens) throw new Error()
        if (alive) { setBase(data); setFailed(false) }
      } catch {
        if (alive) { setBase(null); setFailed(true) }
      }
      if (alive && taskActive) timer = setTimeout(refresh, 5000)
    }
    refresh()
    return () => { alive = false; clearTimeout(timer) }
  }, [visible, available, capabilities, loading, projectId, id, conversation?.lastSeq, taskActive, skillRevision, reload])
  const value = base && available ? projectUsage(base, draft, mentions) : null
  const text = capabilities?.agentConfigured === false ? '配置默认模型后可查看上下文用量。'
    : failed || capabilities?.unavailable || capabilities?.modelMetadataAvailable === false ? '上下文用量暂不可用。' : '正在估算上下文…'
  const percent = value?.percent || 0
  const color = percent >= 95 || value?.pressure > 1 ? '#b34336' : percent >= 80 ? '#c56420' : percent >= 60 ? '#a47a1d' : 'var(--color-primary)'
  const hint = value ? <>预计输入 {format(value.input)} / {format(value.windowTokens)} Token<br />窗口剩余预算约 {format(value.remaining)} Token
    <br />{value.warning || '点击查看详细占用'}</> : text
  return <>
    <Tooltip label={hint}><button type="button" ref={anchor} className="contextMeter" aria-label="上下文用量" aria-haspopup="dialog"
      aria-description={value ? `预计占用 ${percent.toFixed(1)}%，剩余输入预算约 ${format(value.remaining)} Token` : text}
      aria-expanded={open} onClick={() => setOpen(true)} style={{ '--meter-color': color }}>
      <svg viewBox="0 0 24 24" width="21" height="21" aria-hidden="true" fill="none" strokeWidth="3">
        <circle cx="12" cy="12" r="10" stroke="#dbe5de" />
        {value && <circle cx="12" cy="12" r="10" pathLength="100" stroke={color} strokeDasharray={Math.min(percent, 100) + ' 100'} transform="rotate(-90 12 12)" />}
      </svg>
      {value && <span>{percent < 0.1 ? '<0.1' : Number(percent.toFixed(1))}%</span>}
    </button></Tooltip>
    {open && visible && <UsagePanel anchor={anchor} value={value} message={text} active={taskActive} close={() => setOpen(false)}
      retry={failed && available ? () => { setFailed(false); setReload(n => n + 1) } : null} />}
  </>
}
