import React, { useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { createPortal } from 'react-dom'
import { ConfirmDialog } from '../../shared/ui/ConfirmDialog.jsx'
import { conversationTitle } from './conversationTitle.js'
import { Icon } from '../../shared/ui/Icon.jsx'

function ConversationButton({ item, selected, onSelect }) {
  const conflicted = item.conflictedProposalCount ?? 0
  const count = (item.pendingProposalCount ?? 0) + conflicted
  const description = count ? `${count} 份待处理建议${conflicted ? `，其中 ${conflicted} 份需核对` : ''}` : undefined
  return <button className="toolItem" data-conversation-id={item.id} aria-current={selected || undefined}
    aria-label={`打开对话：${item.title}`} title={description} onClick={() => onSelect(item)}>
    <span className="conversationIconSlot" aria-hidden="true">
      <Icon name="message" size={17} />
      {count > 0 && <span className="conversationProposalBadge">{count > 99 ? '99+' : count}</span>}
    </span>
    <span className="conversationRowTitle">{item.title}</span>
    {item.activeReplyJobId && <i className="toolRunning" role="img" aria-label="正在回复" title="正在回复"><Icon name="loading" size={14} /></i>}
  </button>
}

export function ConversationHistory({ projectId, selectedId, revision, onSelect, onNew, onRename, onDelete }) {
  const [items, setItems] = useState([]), [keyword, setKeyword] = useState('')
  const [error, setError] = useState(''), [loading, setLoading] = useState(true)
  const [retry, setRetry] = useState(0), [editing, setEditing] = useState(null)
  const [title, setTitle] = useState(''), [saving, setSaving] = useState(false)
  const [menu, setMenu] = useState(null), [removing, setRemoving] = useState(null)
  const menuRow = useRef(null)
  useEffect(() => {
    if (!menu) return
    function closeOutside(event) {
      if (!menuRow.current?.contains(event.target)) setMenu(null)
    }
    document.addEventListener('pointerdown', closeOutside)
    document.addEventListener('focusin', closeOutside)
    return () => {
      document.removeEventListener('pointerdown', closeOutside)
      document.removeEventListener('focusin', closeOutside)
    }
  }, [menu])
  const [cursor, setCursor] = useState(null)
  const [query, setQuery] = useState('')
  const generation = useRef(0)
  const paging = useRef(false)
  useEffect(() => {
    const timer = setTimeout(() => setQuery(keyword.trim()), 180)
    return () => clearTimeout(timer)
  }, [keyword])
  async function fetchPage(after) {
    const params = new URLSearchParams({ limit: '50', recent: 'true' })
    if (query) params.set('keyword', query)
    if (after) params.set('cursor', after)
    const page = await api(`/projects/${projectId}/conversations?${params}`)
    return { ...page, items: page.items.map(item => ({ ...item, title: conversationTitle(item) })) }
  }
  useEffect(() => {
    let alive = true, timer
    ++generation.current
    paging.current = false
    setCursor(null); setLoading(true)
    async function refresh(first) {
      try {
        const page = await fetchPage()
        if (!alive) return
        if (first || !page.nextCursor) {
          setItems(page.items); setCursor(page.nextCursor)
        } else {
          const refreshed = new Set(page.items.map(row => row.id))
          setItems(old => [...page.items, ...old.filter(row => !refreshed.has(row.id))])
        }
        setError('')
      } catch (e) { if (alive) setError(readableError(e)) }
      finally {
        if (alive) {
          setLoading(false)
          timer = setTimeout(() => refresh(false), 5000)
        }
      }
    }
    refresh(true)
    return () => { alive = false; generation.current++; clearTimeout(timer) }
  }, [projectId, query, revision, retry])
  async function more() {
    if (!cursor || paging.current) return
    const token = generation.current
    paging.current = true; setLoading(true)
    try {
      const page = await fetchPage(cursor)
      if (token !== generation.current) return
      setItems(old => [...new Map([...old, ...page.items].map(row => [row.id, row])).values()])
      setCursor(page.nextCursor); setError('')
    } catch (e) { if (token === generation.current) setError(readableError(e)) }
    finally { if (token === generation.current) { paging.current = false; setLoading(false) } }
  }
  async function rename(event) {
    event.preventDefault()
    if (saving || !title.trim()) return
    setSaving(true)
    try {
      await api(`/conversations/${editing.id}`, 'PATCH', { title: title.trim(), expectedVersion: (items.find(item => item.id === editing.id) || editing).version })
      onRename(editing.id, title.trim()); setEditing(null); setRetry(n => n + 1)
    } catch (e) {
      if (e.code === 'CONVERSATION_VERSION_CONFLICT') {
        try {
          const fresh = await api(`/conversations/${editing.id}`)
          setItems(old => old.map(item => item.id === fresh.id ? fresh : item))
        } catch { /* The list will refresh on the next poll. */ }
      }
      setError(readableError(e))
    }
    finally { setSaving(false) }
  }
  async function remove() {
    if (!removing || saving) return
    setSaving(true)
    try {
      await api(`/conversations/${removing.id}?expectedVersion=${removing.version}`, 'DELETE')
    } catch (e) {
      if (e.code !== 'RESOURCE_NOT_FOUND') {
        if (e.code === 'CONVERSATION_VERSION_CONFLICT') {
          try {
            const fresh = await api(`/conversations/${removing.id}`)
            setItems(old => old.map(item => item.id === fresh.id ? { ...fresh, title: conversationTitle(fresh) } : item))
          } catch { /* The list also refreshes automatically. */ }
        }
        setError(e.code === 'CONVERSATION_VERSION_CONFLICT' ? '对话已更新，请重新确认删除。' : readableError(e))
        setRemoving(null); setSaving(false)
        return
      }
    }
    const index = items.findIndex(item => item.id === removing.id)
    let next = items[index + 1] || items[index - 1]
    if (!next && selectedId === removing.id && (query || cursor)) {
      try {
        const page = await api(`/projects/${projectId}/conversations?limit=1&recent=true`)
        if (page.items.length) next = { ...page.items[0], title: conversationTitle(page.items[0]) }
      } catch { /* A fresh draft is available if loading the next conversation fails. */ }
    }
    setItems(old => old.filter(item => item.id !== removing.id))
    setRemoving(null); setSaving(false); setRetry(n => n + 1)
    onDelete(removing.id, next)
  }
  const shown = items.filter(item => item.title.toLocaleLowerCase().includes(keyword.trim().toLocaleLowerCase()))
  return <>
    <header className="toolPanelHeading"><h2>对话</h2>
      <button className="assistantIconButton" aria-label="新对话" title="新对话" onClick={onNew}><Icon name="plus" /></button>
    </header>
    <label className="toolSearch"><Icon name="search" size={16} /><input type="search" aria-label="搜索对话" placeholder="搜索对话" value={keyword} onChange={e => setKeyword(e.target.value)} /></label>
    {error && <p className="error" role="alert">{error} <button className="link" onClick={() => setRetry(n => n + 1)}>重试加载</button></p>}
    <div className="toolRows" aria-label="对话列表">
      {shown.map(item => <div className="toolRow" key={item.id} ref={menu?.id === item.id ? menuRow : undefined}
        onKeyDown={e => {
          if (menu?.id === item.id && e.key === 'Escape') {
            e.preventDefault()
            e.currentTarget.querySelector('.rowMore').focus()
            setMenu(null)
          }
        }}>
        {editing?.id === item.id ? <form onSubmit={rename} className="toolRename">
          <input autoFocus aria-label="对话标题" maxLength={100} value={title} onChange={e => setTitle(e.target.value)} />
          <button disabled={saving || !title.trim()}>保存</button><button className="link" type="button" disabled={saving} onClick={() => setEditing(null)}>取消</button>
        </form> : <>
          <ConversationButton item={item} selected={item.id === selectedId} onSelect={onSelect} />
          <button className="rowMore assistantIconButton" disabled={saving} aria-label={`更多操作：${item.title}`}
            aria-expanded={menu?.id === item.id} onClick={e => {
              const spaceBelow = e.currentTarget.closest('.toolRows').getBoundingClientRect().bottom - e.currentTarget.getBoundingClientRect().bottom
              setMenu(menu?.id === item.id ? null : { id: item.id, above: spaceBelow < 90 })
            }}><Icon name="more" size={17} /></button>
          {menu?.id === item.id && <div className="rowActions" role="group" aria-label="对话操作" data-above={menu.above}>
            <button autoFocus onClick={() => { setMenu(null); setEditing(item); setTitle(item.title) }}>重命名</button>
            <button className="deleteConversation" disabled={!!item.activeReplyJobId} title={item.activeReplyJobId ? '停止回复后可删除' : undefined}
              onClick={() => { setMenu(null); setRemoving(item) }}>删除对话</button>
          </div>}
        </>}
      </div>)}
      {cursor && <button className="secondary" disabled={loading} onClick={more}>加载更多对话</button>}
      {!shown.length && !error && <p className="toolEmpty">{loading ? '正在加载对话…' : keyword ? '没有匹配的对话。' : '暂无对话。'}</p>}
    </div>
    {removing && createPortal(<ConfirmDialog title="删除对话" busy={saving} onCancel={() => setRemoving(null)}
      confirmLabel="确认删除" onConfirm={remove}>
      <p>确定删除「{removing.title}」及其消息记录吗？</p>
      {(removing.pendingProposalCount || removing.conflictedProposalCount) > 0 && <p>
        此对话还有 {(removing.pendingProposalCount ?? 0) + (removing.conflictedProposalCount ?? 0)} 份待处理建议，删除后将一并丢弃。已保存的修改会保留。
      </p>}
    </ConfirmDialog>, document.body)}
  </>
}
