import React, { useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'

export function ChapterSidebar({ projectId, chapters, selectedChapterId, busy, cursor, onLeave, onAddChapter, onLoadMore }) {
  const [keyword, setKeyword] = useState('')
  const [result, setResult] = useState(null)
  const request = useRef(0)
  const query = keyword.trim()
  const remote = !!(query && cursor)
  async function search(after) {
    const id = ++request.current
    const params = new URLSearchParams({ keyword: query, limit: 50 })
    if (after) params.set('cursor', after)
    setResult(previous => ({ ...previous, loading: true, error: '' }))
    try {
      const page = await api(`/projects/${projectId}/chapters?${params}`)
      if (id === request.current) setResult(previous => ({
        items: after ? [...previous.items, ...page.items] : page.items, cursor: page.nextCursor,
      }))
    } catch (e) {
      if (id === request.current) setResult(previous => ({ ...previous, loading: false, error: readableError(e) }))
    }
  }
  useEffect(() => {
    setResult(null)
    if (!remote) return
    const timer = setTimeout(() => search(null), 200)
    return () => { clearTimeout(timer); request.current++ }
  }, [projectId, query, remote, chapters])
  const shown = remote ? result?.items || [] : chapters.filter(c => c.title.toLocaleLowerCase().includes(query.toLocaleLowerCase()))
  const loading = remote && (!result || result.loading)
  const next = remote ? result?.cursor : cursor
  return <>
    <header className="toolPanelHeading">
      <h2>章节</h2>
      <button className="assistantIconButton" aria-label="新增章节" title="新增章节" onClick={onAddChapter} disabled={busy}><Icon name="plus" /></button>
    </header>
    <label className="toolSearch"><Icon name="search" size={16} />
      <input type="search" aria-label="搜索章节" placeholder="搜索章节" maxLength={120} value={keyword} onChange={e => setKeyword(e.target.value)} />
    </label>
    <ScrollArea className="sidebar">
      <div className="chapterList">{shown.map(item => <button key={item.id}
        aria-current={selectedChapterId === item.id || undefined} className={selectedChapterId === item.id ? 'selected' : ''} title={item.title}
        onClick={() => onLeave(`/projects/${projectId}/chapters/${item.id}`)}>
        <small>{String(item.chapterOrder).padStart(2, '0')}</small>
        <strong>{item.title}</strong><small>v{item.version}</small>
      </button>)}</div>
      {loading && <p className="toolEmpty" role="status">搜索中…</p>}
      {result?.error && <p role="alert" className="error">{result.error} <button className="link" onClick={() => search(next)}>重试</button></p>}
      {!loading && !result?.error && !shown.length && <p className="toolEmpty">{keyword ? '没有匹配的章节' : '暂无章节'}</p>}
      {next && !result?.error && <button className="secondary" disabled={loading} onClick={remote ? () => search(next) : onLoadMore}>加载更多章节</button>}
    </ScrollArea>
  </>
}
