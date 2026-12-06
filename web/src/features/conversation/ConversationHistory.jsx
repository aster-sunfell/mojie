import React, { useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'

function activityTime(value) {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const today = new Date(), yesterday = new Date()
  yesterday.setDate(today.getDate() - 1)
  if (date.toDateString() === today.toDateString()) return date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
  if (date.toDateString() === yesterday.toDateString()) return '昨天'
  return date.toLocaleDateString('zh-CN')
}

export function ConversationHistory({ projectId, selectedId, revision, onSelect, onNew, onRename }) {
  const [items, setItems] = useState([]), [keyword, setKeyword] = useState('')
  const [error, setError] = useState(''), [loading, setLoading] = useState(true)
  const [retry, setRetry] = useState(0), [editing, setEditing] = useState(null)
  const [title, setTitle] = useState(''), [saving, setSaving] = useState(false)
  const [cursor, setCursor] = useState(null)
  const [query, setQuery] = useState('')
  const generation = useRef(0)
  const paging = useRef(false)
  useEffect(() => {
    const timer = setTimeout(() => setQuery(keyword.trim()), 180)
    return () => clearTimeout(timer)
  }, [keyword])
  function fetchPage(after) {
    const params = new URLSearchParams({ limit: '50', recent: 'true' })
    if (query) params.set('keyword', query)
    if (after) params.set('cursor', after)
    return api(`/projects/${projectId}/conversations?${params}`)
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
        if (first) {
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
  const shown = items.filter(item => item.title.toLocaleLowerCase().includes(keyword.trim().toLocaleLowerCase()))
  return <>
    <header className="toolPanelHeading"><h2>写作助手</h2><button className="assistantIconButton" aria-label="新对话" title="新对话" onClick={onNew}><Icon name="plus" /></button></header>
    <label className="toolSearch"><Icon name="search" size={16} /><input type="search" aria-label="搜索对话" placeholder="搜索对话" value={keyword} onChange={e => setKeyword(e.target.value)} /></label>
    {error && <p className="error" role="alert">{error} <button className="link" onClick={() => setRetry(n => n + 1)}>重试加载</button></p>}
    <div className="toolRows" aria-label="对话列表">
      {shown.map(item => <div className="toolRow" key={item.id}>
        {editing?.id === item.id ? <form onSubmit={rename} className="toolRename">
          <input autoFocus aria-label="对话标题" maxLength={100} value={title} onChange={e => setTitle(e.target.value)} />
          <button disabled={saving || !title.trim()}>保存</button><button className="link" type="button" disabled={saving} onClick={() => setEditing(null)}>取消</button>
        </form> : <>
          <button className="toolItem" data-conversation-id={item.id} aria-current={item.id === selectedId || undefined}
            aria-label={`打开对话：${item.title}`} onClick={() => onSelect(item)}>
            <Icon name="message" size={15} /><span>{item.title}</span>
            {item.activeRunId ? <i className="toolRunning" role="img" aria-label="正在回复" title="正在回复"><Icon name="loading" size={14} /></i>
              : <time dateTime={item.updatedAt || item.createdAt} title={item.updatedAt ? new Date(item.updatedAt).toLocaleString() : ''}>{activityTime(item.updatedAt || item.createdAt)}</time>}
          </button>
          <button className="rowRename assistantIconButton" disabled={!!item.activeRunId} aria-label={`重命名：${item.title}`}
            onClick={() => { setEditing(item); setTitle(item.title) }}><Icon name="edit" size={14} /></button>
        </>}
      </div>)}
      {cursor && <button className="secondary" disabled={loading} onClick={more}>加载更多对话</button>}
      {!shown.length && !error && <p className="toolEmpty">{loading ? '正在加载对话…' : keyword ? '没有匹配的对话。' : '暂无对话。'}</p>}
    </div>
  </>
}
