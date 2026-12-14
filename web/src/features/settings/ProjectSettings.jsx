import React, { useCallback, useEffect, useId, useRef, useState } from 'react'
import { Icon } from '../../shared/ui/Icon.jsx'
import { api, readableError } from '../../shared/api/client.js'
import { Dialog } from '../../shared/ui/Dialog.jsx'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'
import { SettingList, types } from './SettingList.jsx'
import { SettingProposalFields } from './SettingProposalFields.jsx'

const emptyForm = () => ({ type: 'CHARACTER', title: '', content: '' })
const fields = item => ({ type: item.type, title: item.title, content: item.content })

export function ProjectSettings({ projectId, disabled = false, proposalId = null, onProposalChange, onClose, tab = false, itemId, creatingNew = false, active = true, onChanged, mountKey, onInfo }) {
  const [selected, setSelected] = useState(null)
  const [mode, setMode] = useState(creatingNew ? 'new' : 'view')
  const [form, setForm] = useState(emptyForm)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [mobileDetail, setMobileDetail] = useState(false)
  const [proposal, setProposal] = useState(null)
  const [choices, setChoices] = useState({})
  const [history, setHistory] = useState(null)
  const [proposalLoading, setProposalLoading] = useState(Boolean(proposalId))
  const [proposalRetry, setProposalRetry] = useState(0)
  const historyRequest = useRef(0)
  const pending = useRef(false)
  const formRef = useRef(null)
  const fieldId = useId()
  const creating = proposal?.operation === 'CREATE'
  const baseline = mode === 'review' && creating
    ? { type: proposal.proposedType, title: proposal.proposedTitle, content: proposal.proposedContent }
    : ['edit', 'review'].includes(mode) && selected ? fields(selected) : emptyForm()
  const dirty = mode !== 'view' && (Object.keys(baseline).some(key => form[key] !== baseline[key]) || mode === 'review' && Object.keys(choices).length > 0)
  const locked = disabled || busy || proposalLoading
  useEffect(() => { onInfo?.(mountKey, selected?.title, busy || proposalLoading, dirty) }, [mountKey, onInfo, selected?.title, busy, proposalLoading, dirty])
  const canSave = dirty || mode === 'review' && creating
  const conflicted = proposal && !creating && (proposal.status === 'CONFLICTED' || proposal.baseVersion !== selected?.version)

  useEffect(() => {
    if (!proposalId) return
    let disposed = false
    setProposalLoading(true); setError('')
    ;(async () => {
      const value = await api(`/edit-proposals/${proposalId}`)
      if (value.targetType !== 'SETTING' || value.projectId !== projectId) throw new Error('这份建议不属于当前作品的设定。')
      const creating = value.operation === 'CREATE'
      const targetId = creating ? value.createdSettingId : value.targetSettingId
      const setting = targetId ? await api(`/settings/${targetId}`) : null
      if (disposed) return
      setProposal(value); setSelected(setting)
      setForm(setting ? fields(setting) : { type: value.proposedType, title: value.proposedTitle, content: value.proposedContent })
      setChoices({}); setHistory(null)
      if (value.status === 'REJECTED' && creating) setSelected(null)
      setMode(value.status === 'PENDING' || value.status === 'CONFLICTED' ? 'review' : 'view'); setMobileDetail(true)
      if (value.status === 'APPLIED') setNotice('这份设定建议已处理并保存。')
      if (value.status === 'REJECTED') setNotice('这份设定建议已忽略。')
    })().catch(failure => { if (!disposed) setError(readableError(failure)) })
      .finally(() => { if (!disposed) setProposalLoading(false) })
    return () => { disposed = true }
  }, [projectId, proposalId, proposalRetry])

  const [revision, setRevision] = useState(0)
  const selectFirst = useCallback(item => {
    if (!selected && mode === 'view') setSelected(item)
  }, [selected, mode])
  useEffect(() => {
    if (!tab || !itemId || proposalId) return
    let alive = true
    api(`/settings/${itemId}`).then(item => {
      if (item.projectId && item.projectId !== projectId) throw new Error('这项设定不属于当前作品。')
      if (alive) setSelected(item)
    })
      .catch(e => { if (alive) setError(readableError(e)) })
    return () => { alive = false }
  }, [tab, itemId, proposalId, projectId])
  useEffect(() => {
    setHistory(null); historyRequest.current++
    return () => { historyRequest.current++ }
  }, [selected?.id, selected?.version])
  useEffect(() => {
    if (mode !== 'view') formRef.current?.querySelector('input')?.focus()
  }, [mode])
  useEffect(() => {
    const check = event => { if (dirty) { event.preventDefault(); event.returnValue = '' } }
    window.addEventListener('beforeunload', check)
    return () => window.removeEventListener('beforeunload', check)
  }, [dirty])
  useEffect(() => {
    if (!active) return
    const key = event => {
      if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== 's') return
      event.preventDefault(); event.stopImmediatePropagation()
      if (mode !== 'view' && !locked && canSave) formRef.current?.requestSubmit()
    }
    window.addEventListener('keydown', key, true)
    return () => window.removeEventListener('keydown', key, true)
  }, [mode, locked, canSave, active])

  function canDiscard() {
    return !pending.current && (!dirty || window.confirm('设定修改尚未保存，确定放弃修改？'))
  }
  function close() {
    if (canDiscard()) onClose()
  }
  function select(item) {
    if (!canDiscard()) return
    setSelected(item); setMode('view'); setMobileDetail(true)
    setError(''); setNotice('')
    setProposal(null); setChoices({}); setHistory(null)
  }
  function add() {
    if (locked || !canDiscard()) return
    setMode('new'); setForm(emptyForm()); setMobileDetail(true)
    setError(''); setNotice('')
    setProposal(null); setChoices({}); setHistory(null)
  }
  function edit() {
    if (locked || !selected) return
    setForm(fields(selected)); setMode('edit'); setError(''); setNotice('')
  }
  function cancelEdit() {
    if (!canDiscard()) return
    if (tab && (creatingNew || proposalId)) { onClose(); return }
    setMode('view'); setError(''); setNotice('')
    setProposal(null); setChoices({})
  }
  function back() {
    if (!canDiscard()) return
    setMode('view'); setMobileDetail(false); setError(''); setNotice('')
    setProposal(null); setChoices({})
  }
  async function save(event) {
    event.preventDefault()
    if (locked || pending.current || !canSave || mode === 'review' && conflicted || !form.title.trim() || !form.content.trim()) return
    pending.current = true; setBusy(true); setError(''); setNotice('')
    try {
      let value
      if (mode === 'review') {
        const result = await api(`/edit-proposals/${proposal.id}/setting`, 'PUT', { ...form,
          ...(!creating ? { expectedVersion: proposal.baseVersion } : {}) })
        value = await api(`/settings/${creating ? result.targetSettingId : selected.id}`)
        onProposalChange?.(proposal.id, 'APPLIED')
      } else value = mode === 'edit'
        ? await api(`/settings/${selected.id}`, 'PATCH', { ...form, expectedVersion: selected.version })
        : await api(`/projects/${projectId}/settings`, 'POST', form)
      setSelected(value); setMode('view'); setNotice('设定已保存')
      setChoices({}); setProposal(null); setHistory(null)
      setRevision(v => v + 1); onChanged?.(value)
    } catch (failure) {
      setError(readableError(failure))
      if (mode === 'review' && failure.status === 409) {
        setProposal(current => ({ ...current, status: 'CONFLICTED' }))
        onProposalChange?.(proposal.id, 'CONFLICTED')
      }
    }
    finally { pending.current = false; setBusy(false) }
  }
  async function rejectProposal() {
    if (locked || pending.current || !proposal || !canDiscard()) return
    pending.current = true; setBusy(true); setError('')
    try {
      await api(`/edit-proposals/${proposal.id}/reject`, 'POST')
      onProposalChange?.(proposal.id, 'REJECTED')
      setProposal(null); setChoices({}); setMode('view'); setNotice('设定建议已忽略')
    } catch (failure) { setError(readableError(failure)) }
    finally { pending.current = false; setBusy(false) }
  }
  async function loadHistory() {
    const request = ++historyRequest.current
    try {
      const value = await api(`/settings/${selected.id}/revisions`)
      if (request === historyRequest.current) setHistory(value)
    } catch (failure) { if (request === historyRequest.current) setError(readableError(failure)) }
  }
  async function remove() {
    if (locked || pending.current || !selected || !window.confirm(`确定删除“${selected.title}”？`)) return
    pending.current = true; setBusy(true); setError(''); setNotice('')
    try {
      await api(`/settings/${selected.id}`, 'DELETE')
      if (tab) { onChanged?.(null); onClose(); return }
      setSelected(null); setMode('view'); setMobileDetail(false)
      setRevision(v => v + 1)
    } catch (failure) { setError(readableError(failure)) }
    finally { pending.current = false; setBusy(false) }
  }

  const body = <>
    {disabled && <p className="settingsReadOnly" role="status">任务运行期间可查看设定，暂不可修改。</p>}
    <div className={`settingsBody${mobileDetail ? ' settingsShowDetail' : ''}`}>
      {!tab && <SettingList projectId={projectId} revision={revision} selectedId={mode !== 'new' && selected?.id}
        onSelect={select} onAdd={add} onLoaded={selectFirst} disabled={locked} busy={busy || proposalLoading} />}
      <section className="settingsDetailPane" aria-label="设定详情">
        {!tab && <button type="button" className="link settingsBack" disabled={busy} onClick={back}>← 返回设定列表</button>}
        {error && <p className="error settingsFeedback" role="alert">{error}</p>}
        {notice && <p className="success settingsFeedback" role="status">{notice}</p>}
        {proposalLoading && <p className="settingsFeedback" role="status">正在加载设定建议…</p>}
        {proposalId && error && !proposal && <button className="link" disabled={locked} onClick={() => { if (canDiscard()) setProposalRetry(value => value + 1) }}>重试加载建议</button>}
        {mode === 'view' ? selected ? <>
          <ScrollArea className="settingDetail" orientation="vertical">
            <span className="settingType">{types[selected.type]}</span>
            <h3>{selected.title}</h3>
            <p className="settingContent">{selected.content}</p>
            <details onToggle={event => { if (event.currentTarget.open && !history) loadHistory() }}>
              <summary>设定历史 · v{selected.version}</summary>
              {history?.map(item => <article className="settingRevision" key={item.version}>
                <strong>v{item.version} · {types[item.type]} · {item.title}</strong>
                <small>{({ CREATE: '初始版本', MANUAL: '手动保存', AGENT: '助手建议' })[item.source]}</small>
                <pre>{item.content}</pre>
              </article>)}
            </details>
          </ScrollArea>
          <div className="settingActions">
            <button className="link danger" disabled={locked} onClick={remove}>删除设定</button>
            <button className="secondary" disabled={locked} onClick={edit}>编辑设定</button>
          </div>
        </> : <div className="settingsEmptyDetail"><Icon name="book" size={32} />
          <h3>选择或新建设定</h3><p>从设定列表选择一项，或新增人物、世界观与写作约束。</p>
        </div> : <form ref={formRef} onSubmit={save} className="settingForm" aria-label={mode === 'review' ? '审阅设定修改' : mode === 'edit' ? '编辑设定' : '新增设定'}>
          <ScrollArea className="settingFields" orientation="vertical">
            {mode === 'review' && proposal && !creating && <SettingProposalFields proposal={proposal} form={form} choices={choices}
              locked={locked} conflicted={conflicted}
              onApply={(key, value) => { setForm(current => ({ ...current, [key]: value })); setChoices(current => ({ ...current, [key]: 'APPLIED' })) }}
              onIgnore={key => { setForm(current => ({ ...current, [key]: fields(selected)[key] })); setChoices(current => ({ ...current, [key]: 'IGNORED' })) }}
              onApplyAll={() => { setForm({ type: proposal.proposedType, title: proposal.proposedTitle, content: proposal.proposedContent }); setChoices({ type: 'APPLIED', title: 'APPLIED', content: 'APPLIED' }) }} />}
            {mode === 'review' && creating && <p className="hint">新建设定建议。可编辑下方草稿，保存后加入作品设定。{proposal.reason}</p>}
            <h3>{mode === 'review' ? creating ? '新建设定草稿' : '设定草稿' : mode === 'edit' ? '编辑设定' : '新增设定'}</h3>
            <label htmlFor={`${fieldId}-type`}>类型</label>
            <select id={`${fieldId}-type`} disabled={locked} value={form.type} onChange={event => setForm({ ...form, type: event.target.value })}>
              {Object.entries(types).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
            <label htmlFor={`${fieldId}-title`}>标题</label>
            <input id={`${fieldId}-title`} disabled={locked} value={form.title} maxLength={80} required placeholder="例如：林舟"
              onChange={event => setForm({ ...form, title: event.target.value })} />
            <label htmlFor={`${fieldId}-content`}>设定内容</label>
            <textarea id={`${fieldId}-content`} disabled={locked} value={form.content} maxLength={2000} required placeholder="记录人物经历、世界规则或写作要求…"
              onChange={event => setForm({ ...form, content: event.target.value })} />
            <small className="settingCharacterCount">{form.content.length} / 2000</small>
          </ScrollArea>
          <div className="settingActions">
            <span className="settingDraftStatus">{dirty ? '未保存' : ''}</span>
            {mode === 'review' && <button type="button" className="link" disabled={locked} onClick={rejectProposal}>忽略建议</button>}
            <button type="button" className="secondary" disabled={busy} onClick={cancelEdit}>取消</button>
            <button type="submit" disabled={locked || !canSave || mode === 'review' && conflicted || !form.title.trim() || !form.content.trim()}>{busy ? '保存中…' : '保存设定'}</button>
          </div>
        </form>}
      </section>
    </div>
  </>
  return tab ? <section className="settingTab">{body}</section> : <Dialog title="作品设定" size="wide" showClose closeLabel="关闭作品设定"
    className="settingsDialog" busy={busy} onCancel={close}>{body}</Dialog>
}
