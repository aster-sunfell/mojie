import React, { useCallback, useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'

export const types = { CHARACTER: '人物', WORLD: '世界观', RULE: '写作约束' }
export function SettingList({ projectId, revision, selectedId, onSelect, onAdd, onLoaded, disabled, busy }) {
  const [items, setItems] = useState([]), [cursor, setCursor] = useState(null)
  const [keyword, setKeyword] = useState(''), [type, setType] = useState('')
  const [loading, setLoading] = useState(true), [listError, setListError] = useState('')
  const requestNumber = useRef(0), query = useRef(null)
  query.current = { keyword, type }
  const load = useCallback(async (after = null) => {
    const request = ++requestNumber.current
    const params = new URLSearchParams({ limit: '50' })
    if (query.current.keyword) params.set('keyword', query.current.keyword)
    if (query.current.type) params.set('type', query.current.type)
    if (after) params.set('cursor', after)
    setLoading(true)
    try {
      const page = await api(`/projects/${projectId}/settings?${params}`)
      if (request !== requestNumber.current) return
      setItems(current => after
        ? [...new Map([...current, ...page.items].map(item => [item.id, item])).values()]
        : page.items)
      setCursor(page.nextCursor)
      setListError('')
    } catch (failure) {
      if (request === requestNumber.current) setListError(readableError(failure))
    } finally {
      if (request === requestNumber.current) setLoading(false)
    }
  }, [projectId])

  useEffect(() => {
    setItems([]); setCursor(null)
    load()
    return () => { requestNumber.current++ }
  }, [load, keyword, type, revision])
  useEffect(() => { if (items.length) onLoaded?.(items[0]) }, [items, onLoaded])
  return <section className="settingsNavigation" aria-label="设定导航">
        <div className="settingsFilters">
          <label className="settingsSearch">
            <Icon name="search" size={17} />
            <input data-autofocus aria-label="搜索设定" value={keyword}
              onChange={event => setKeyword(event.target.value)} placeholder="筛选标题或正文" />
          </label>
          <select aria-label="设定类型筛选" value={type} onChange={event => setType(event.target.value)}>
            <option value="">全部类型</option>
            {Object.entries(types).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </div>
        <ScrollArea className="settingList" orientation="vertical" aria-label="设定列表" aria-busy={loading}>
          {listError && <p className="error" role="alert">{listError}<button className="link" onClick={() => load()}>重试</button></p>}
          {items.map(item => <button type="button" key={item.id} className="settingListItem"
            aria-label={`${types[item.type]}：${item.title}`}
            aria-current={selectedId === item.id ? 'true' : undefined} disabled={busy} onClick={() => onSelect(item)}>
            <small>{types[item.type]}</small><strong>{item.title}</strong><span>{item.content}</span>
          </button>)}
          {loading && <p className="settingsListHint" role="status">加载设定中…</p>}
          {!loading && !listError && items.length === 0 && <p className="settingsListHint">
            {keyword || type ? '没有匹配的设定' : '暂无设定，添加人物、世界观或写作约束。'}
          </p>}
          {cursor && <button className="secondary settingsLoadMore" disabled={loading || busy} onClick={() => load(cursor)}>加载更多设定</button>}
        </ScrollArea>
        {onAdd && <div className="settingsNavigationFooter">
          <button className="settingsAdd" disabled={disabled || busy} onClick={onAdd}><Icon name="plus" size={17} />新增设定</button>
        </div>}
      </section>
}
