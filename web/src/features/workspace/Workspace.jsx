import React, { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { BackLink } from '../../shared/ui/BackLink.jsx'
import { Drawer } from '../../shared/ui/Drawer.jsx'
import { useMediaQuery } from '../../shared/useMediaQuery.js'
import { ChapterSidebar } from './ChapterSidebar.jsx'
import { ChapterTab } from './ChapterTab.jsx'
import { ConversationPanel } from '../conversation/ConversationPanel.jsx'
import { ConversationHistory } from '../conversation/ConversationHistory.jsx'
import { useConversationCapabilities, useConversationStorageKey } from '../conversation/useConversation.js'
import { active } from '../agent/status.js'
import { Settings } from '../settings/Settings.jsx'
import { SettingList } from '../settings/SettingList.jsx'
import { NewChapterProposal } from '../proposals/NewChapterProposal.jsx'
import { ProposalCountIcon } from '../proposals/ProposalCountIcon.jsx'
import './tabs.css'

const icons = { chapterReviews: 'columns', chapters: 'book', conversations: 'message', drafts: 'message', settings: 'book', settingReviews: 'edit', newSettings: 'book' }
const names = { chapterReviews: '修改审阅', chapters: '章节', conversations: '历史对话', drafts: '新对话', settings: '作品设定', settingReviews: '审阅设定', newSettings: '新增设定' }
const isChapterView = tab => tab.type === 'chapters' || tab.type === 'chapterReviews'

function tabFor(type, id = '', title = names[type]) {
  const key = type + '/' + id
  return { key, mountKey: key, type, id, title }
}
function routeTab(path, restored) {
  const url = new URL(path, window.location.origin)
  if (url.searchParams.has('draft')) return tabFor('drafts')
  if (url.searchParams.has('empty')) return null
  const [, , , type, id] = url.pathname.split('/')
  if (type === 'chapters' && id && url.searchParams.get('review'))
    return { ...tabFor('chapterReviews', url.searchParams.get('review')), chapterId: decodeURIComponent(id) }
  if (id && type !== 'chapterReviews' && Object.hasOwn(icons, type)) return tabFor(type, decodeURIComponent(id))
  return restored ? tabFor('conversations', restored) : tabFor('drafts')
}

export function Workspace({ projectId, path, navigate, leaveGuard, applicationSettingsOpen, skillRevision }) {
  const base = '/projects/' + projectId
  const storageKey = useConversationStorageKey(projectId)
  const [restored, setRestored] = useState(() => localStorage.getItem(storageKey))
  const route = routeTab(path, restored)
  const activeKey = route?.key
  const [tabs, setTabs] = useState(() => route ? [route] : [])
  if (route && !tabs.some(t => t.key === activeKey)) setTabs([...tabs, route])
  const capabilities = useConversationCapabilities(tabs.some(t => t.type === 'conversations' || t.type === 'drafts'))
  const [project, setProject] = useState(null), [chapters, setChapters] = useState([])
  const [cursor, setCursor] = useState(null), [error, setError] = useState('')
  const [tool, setTool] = useState(null), [showChapters, setShowChapters] = useState(false)
  const [renderedTool, setRenderedTool] = useState(null)
  const toolSlot = useRef(null)
  if (tool && tool !== renderedTool) setRenderedTool(tool)

  useLayoutEffect(() => {
    if (tool || !renderedTool) return
    // Keep the outgoing list visible until it fades, then stop its subscriptions.
    const transitions = toolSlot.current.getAnimations?.() || []
    if (!transitions.length) { setRenderedTool(null); return }
    let cancelled = false
    Promise.allSettled(transitions.map(t => t.finished)).then(() => {
      if (!cancelled) setRenderedTool(null)
    })
    return () => { cancelled = true }
  }, [tool, renderedTool])

  const [replyJobBusy, setReplyJobBusy] = useState(false), [activityRevision, setActivityRevision] = useState(0)
  const [proposalSummary, setProposalSummary] = useState(null)
  useEffect(() => {
    let disposed = false, timer
    async function refresh() {
      try {
        const summary = await api(base + '/edit-proposals/summary')
        if (!disposed) setProposalSummary(summary)
      } catch { /* Keep the last confirmed counts until the next refresh. */ }
      if (!disposed) timer = setTimeout(refresh, 5000)
    }
    refresh()
    return () => { disposed = true; clearTimeout(timer) }
  }, [base, activityRevision])
  const projectCount = (proposalSummary?.pendingCount ?? 0) + (proposalSummary?.conflictedCount ?? 0)
  const [settingsRevision, setSettingsRevision] = useState(0), [proposalStatuses, setProposalStatuses] = useState({})
  const [reviewInfo, setReviewInfo] = useState({})
  const onReviewInfo = useCallback((id, total, remaining) => {
    setReviewInfo(old => old[id]?.total === total && old[id]?.remaining === remaining ? old : { ...old, [id]: { total, remaining } })
  }, [])
  const [newChapterProposal, setNewChapterProposal] = useState(null)
  const [chapterRecords, setChapterRecords] = useState({})
  const [dirtyPages, setDirtyPages] = useState({})
  const guards = useRef(new Map()), leaving = useRef(false), currentKey = useRef(activeKey)
  currentKey.current = activeKey
  const mobile = useMediaQuery('(max-width: 640px)')
  const overlay = useMediaQuery('(max-width: 960px)')
  useEffect(() => { if (overlay) setTool(null) }, [overlay])
  function tabUrl(tab) {
    if (!tab) return base + '?empty=1'
    if (tab.type === 'chapterReviews') return base + '/chapters/' + encodeURIComponent(tab.chapterId) + '?review=' + encodeURIComponent(tab.id)
    if (tab.type === 'drafts' && !tab.id) return base + '?draft=1'
    return base + '/' + tab.type + '/' + encodeURIComponent(tab.id)
  }
  function activate(tab) {
    setTabs(list => list.some(t => t.key === tab.key) ? list : [...list, tab])
    navigate(tabUrl(tab))
    setShowChapters(false)
    if (overlay) setTool(null)
  }
  useLayoutEffect(() => {
    const tab = tabs.find(item => item.key === activeKey)
    if (tab) document.getElementById('tab-' + tab.mountKey)?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' })
  }, [activeKey])
  const chapterId = route?.type === 'chapters' ? route.id : null
  const conversationId = route?.type === 'conversations' ? route.id : null
  useEffect(() => {
    if (conversationId) localStorage.setItem(storageKey, conversationId)
    else if (route?.type === 'drafts') localStorage.removeItem(storageKey)
  }, [storageKey, conversationId, route?.type])

  const loadChapters = useCallback(async (after = null) => {
    const page = await api(`/projects/${projectId}/chapters?limit=50${after ? '&cursor=' + encodeURIComponent(after) : ''}`)
    setChapters(items => after ? [...new Map([...items, ...page.items].map(c => [c.id, c])).values()] : page.items)
    setCursor(page.nextCursor)
  }, [projectId])
  useEffect(() => {
    api(base).then(setProject).catch(e => setError(readableError(e)))
    loadChapters().catch(e => setError(readableError(e)))
  }, [base, loadChapters])
  const onChapter = useCallback(value => {
    setChapterRecords(records => ({ ...records, [value.id]: value }))
    setChapters(items => items.map(c => c.id === value.id ? { ...c, title: value.title, version: value.version } : c))
  }, [])
  const onDirty = useCallback((key, dirty) => setDirtyPages(old => !!old[key] === dirty ? old : { ...old, [key]: dirty }), [])
  const busyRequest = useRef(0)
  const refreshBusy = useCallback(async () => {
    const token = ++busyRequest.current
    try {
      const page = await api(`/conversation-reply-jobs?projectId=${projectId}&limit=20`)
      if (token === busyRequest.current) setReplyJobBusy(page.items.some(r => active(r.status)))
    } catch { /* Keep the last known status. */ }
  }, [projectId])
  useEffect(() => {
    refreshBusy()
    const timer = setInterval(refreshBusy, 5000)
    return () => { clearInterval(timer); busyRequest.current++ }
  }, [refreshBusy])
  const onActivity = useCallback(() => {
    refreshBusy(); setActivityRevision(n => n + 1)
  }, [refreshBusy])
  const onProposalChange = useCallback((id, status) => {
    setProposalStatuses(old => ({ ...old, [id]: status })); setActivityRevision(n => n + 1)
  }, [])
  const hasDirty = tabs.some(t => t.dirty) || Object.values(dirtyPages).some(Boolean)
  const hasBusy = tabs.some(t => t.busy)
  useEffect(() => {
    if (!hasDirty && !hasBusy) return
    const warn = e => { e.preventDefault(); e.returnValue = '' }
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [hasDirty, hasBusy])
  useLayoutEffect(() => {
    if (applicationSettingsOpen) return
    leaveGuard.current = next => leaving.current || next === base || next.startsWith(base + '/') || next.startsWith(base + '?')
      || next.startsWith('/settings') || (!hasBusy && (!hasDirty || window.confirm('离开作品并放弃未保存的修改？')))
    return () => { leaveGuard.current = null }
  }, [base, leaveGuard, applicationSettingsOpen, hasDirty, hasBusy])
  const chapterViews = new Map()
  for (const tab of tabs) {
    if (!isChapterView(tab)) continue
    const id = tab.chapterId || tab.id
    if (!chapterViews.has(id)) chapterViews.set(id, [])
    chapterViews.get(id).push(tab)
  }
  async function canClose(tab, leavingProject = false) {
    if (tab.busy) return false
    if (isChapterView(tab)) {
      const id = tab.chapterId || tab.id
      return await guards.current.get(id)?.(tab, leavingProject || chapterViews.get(id).length === 1) !== false
    }
    return !tab.dirty || window.confirm('放弃未保存的修改？')
  }
  async function closeTab(tab, force = false) {
    if (!force && !(await canClose(tab))) return
    const others = tabs.filter(t => t.key !== tab.key)
    if (currentKey.current === tab.key) {
      const next = others[Math.min(tabs.findIndex(t => t.key === tab.key), others.length - 1)]
      navigate(tabUrl(next), { replace: true })
    }
    setTabs(list => list.filter(t => t.key !== tab.key))
    const owner = tab.chapterId || tab.id
    onDirty(tab.key, false)
    if (chapterViews.get(owner)?.length === 1) onDirty('chapters/' + owner, false)
  }
  async function leave(url) {
    if (url === '/') {
      // Each chapter and its review tabs share one draft and one leave guard.
      const owners = [...chapterViews.values()].map(views => views[0])
      for (const tab of [...owners, ...tabs.filter(tab => !isChapterView(tab))]) {
        if (!(await canClose(tab, true))) return
      }
      leaving.current = true; navigate('/'); leaving.current = false
    } else activate(tabFor('chapters', url.split('/').at(-1)))
  }
  async function addChapter() {
    const title = window.prompt('新章节标题')
    if (!title) return
    try {
      const value = await api(base + '/chapters', 'POST', { title })
      setChapters(list => [...list, value]); activate(tabFor('chapters', value.id, value.title))
    } catch (e) { setError(readableError(e)) }
  }
  function adopt(tab, next) {
    setTabs(list => list.map(t => t.mountKey === tab.mountKey ? { ...t, ...next, mountKey: t.mountKey } : t))
    if (currentKey.current === tab.key) navigate(tabUrl(next), { replace: true })
  }
  const updateInfo = useCallback((mountKey, title, busy, dirty = false) => {
    setTabs(list => {
      const tab = list.find(t => t.mountKey === mountKey)
      if (!tab || (!title || title === tab.title) && !!tab.busy === busy && !!tab.dirty === dirty) return list
      return list.map(t => t === tab ? { ...t, title: title || t.title, busy, dirty } : t)
    })
  }, [])
  async function openProposal(job) {
    if (job?.status !== 'SUCCEEDED' || !job.proposalId) return false
    if (job.targetType === 'SETTING') activate(tabFor('settingReviews', job.proposalId, job.targetTitle || '作品设定'))
    else if (job.operation === 'CREATE') setNewChapterProposal(job.proposalId)
    else if (job.targetChapterId) {
      setTool(null)
      activate({ ...tabFor('chapterReviews', job.proposalId, job.targetTitle || '章节'), chapterId: job.targetChapterId, queuedAt: job.queuedAt || job.createdAt })
    } else return false
    return true
  }
  function openConversation(item) {
    activate(tabFor('conversations', item.id, item.title))
  }
  function deleteConversation(id, neighbor) {
    setActivityRevision(n => n + 1)
    const key = tabFor('conversations', id).key
    const next = neighbor ? tabFor('conversations', neighbor.id, neighbor.title) : tabFor('drafts')
    const wasCurrent = currentKey.current === key
    setTabs(list => {
      const others = list.filter(tab => tab.key !== key)
      return wasCurrent && !others.some(tab => tab.key === next.key) ? [...others, next] : others
    })
    if (localStorage.getItem(storageKey) === id) localStorage.removeItem(storageKey)
    setRestored(previous => previous === id ? null : previous)
    try {
      const drafts = JSON.parse(sessionStorage.getItem(storageKey + ':drafts') || '{}')
      delete drafts[id]
      sessionStorage.setItem(storageKey + ':drafts', JSON.stringify(drafts))
    } catch { /* Session storage may be unavailable. */ }
    if (wasCurrent) navigate(tabUrl(next), { replace: true })
  }
  function toggleTool(name) {
    setShowChapters(false)
    setTool(current => current === name ? null : name)
  }
  const directory = <ChapterSidebar projectId={projectId} project={project} chapters={chapters} selectedChapterId={chapterId}
    busy={replyJobBusy} cursor={cursor} onLeave={leave} onAddChapter={addChapter} onLoadMore={() => loadChapters(cursor).catch(e => setError(readableError(e)))} />
  function titleOf(tab) {
    if (tab.type === 'settingReviews') return '审阅 · ' + tab.title
    if (!isChapterView(tab)) return tab.title
    const id = tab.chapterId || tab.id
    const chapterTitle = chapterRecords[id]?.title || chapters.find(c => c.id === id)?.title || tab.title
    if (tab.type === 'chapters') return chapterTitle
    const siblings = chapterViews.get(id).filter(t => t.type === 'chapterReviews')
    if (siblings.length === 1) return '审阅 · ' + chapterTitle
    const source = tab.queuedAt ? ' · ' + new Date(tab.queuedAt).toLocaleString() : ''
    return '审阅 ' + (siblings.indexOf(tab) + 1) + ' · ' + chapterTitle + source
  }

  return <div className="workspace tabWorkspace" data-tool-open={Boolean(tool)}>
    {!mobile && directory}
    <div className="writingColumn">
      <div className="workTabBar">
        {mobile && <><BackLink href="/" onNavigate={leave} aria-label="返回作品列表" title="返回作品列表">作品列表</BackLink><button className="railButton" aria-label="章节目录" aria-expanded={showChapters} aria-controls="chapter-drawer" onClick={() => { setTool(null); setShowChapters(true) }}><Icon name="menu" /></button></>}
        <div className="workTabs" role="tablist" aria-label="已打开的内容">
          {tabs.map(t => {
            const current = t.key === activeKey
            const title = titleOf(t)
            const count = t.type === 'conversations' && (!current || tool !== 'assistant')
              ? proposalSummary?.conversationCounts?.[t.id] ?? 0 : 0
            const description = count ? `此对话有 ${count} 份待处理建议` : undefined
            return <div className="workTab" key={t.mountKey} data-current={current}>
              <Tooltip className="workTabHint" label={description ? title + ' · ' + description : title}>
                <button role="tab" tabIndex={current ? 0 : -1} aria-selected={current} id={'tab-' + t.mountKey} aria-controls={'panel-' + t.mountKey}
                  aria-description={description} onClick={() => activate(t)} onKeyDown={event => {
                    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
                    event.preventDefault()
                    const index = tabs.indexOf(t)
                    const next = event.key === 'Home' ? tabs[0] : event.key === 'End' ? tabs.at(-1) : tabs[(index + (event.key === 'ArrowLeft' ? -1 : 1) + tabs.length) % tabs.length]
                    activate(next); document.getElementById('tab-' + next.mountKey)?.focus()
                  }}>
                  {t.type === 'conversations' ? <ProposalCountIcon size={15} count={count} /> : <Icon name={icons[t.type]} size={15} />}
                  <span className="workTabTitle">{title}</span>{(t.dirty || dirtyPages[t.key]) && <i aria-label="未保存">•</i>}
                </button>
              </Tooltip>
              <button className="tabClose" disabled={t.busy} aria-label={'关闭：' + title} onClick={() => closeTab(t)}><Icon name="close" size={12} /></button>
            </div>
          })}
        </div>
      </div>
      {error && <p role="alert" className="error">{error}</p>}
      {!activeKey && <div className="emptyEditor">选择章节或打开写作助手</div>}
      {[...chapterViews].map(([id, views]) => <ChapterTab key={id} projectId={projectId} id={id} views={views}
        activeKey={activeKey} interactive={!applicationSettingsOpen && !newChapterProposal}
        onChapter={onChapter} onDirty={onDirty} onReviewInfo={onReviewInfo} guards={guards} onStatusChange={onProposalChange} />)}
      {tabs.filter(t => !isChapterView(t)).map(t => {
        const visible = t.key === activeKey
        return <div role="tabpanel" key={t.mountKey} hidden={!visible} className="workTabPanel" id={'panel-' + t.mountKey} aria-labelledby={'tab-' + t.mountKey}>
          {['conversations', 'drafts'].includes(t.type) && <ConversationPanel projectId={projectId} chapters={chapters} title={t.title} capabilities={capabilities} initialId={t.type === 'drafts' ? '' : t.id}
            draftKey={t.id ? t.mountKey : ''} storageKey={storageKey} visible={visible}
            projectBusy={replyJobBusy} skillRevision={skillRevision} navigate={navigate} reviewInfo={reviewInfo} proposalStatuses={proposalStatuses}
            onOpenProposal={openProposal} onActivityChange={onActivity}
            onCreated={c => adopt(t, tabFor('conversations', c.id, c.title))} mountKey={t.mountKey} onInfo={updateInfo} />}
          {['settings', 'settingReviews', 'newSettings'].includes(t.type) && <Settings tab projectId={projectId} active={visible && !applicationSettingsOpen}
            itemId={t.type === 'settings' ? t.id : null} creatingNew={t.type === 'newSettings'} proposalId={t.type === 'settingReviews' ? t.id : null}
            mountKey={t.mountKey} onInfo={updateInfo} onClose={() => closeTab(t, true)} onProposalChange={onProposalChange} disabled={replyJobBusy}
            onChanged={item => { setSettingsRevision(n => n + 1); if (item && t.type === 'newSettings') adopt(t, tabFor('settings', item.id, item.title)) }} />}
        </div>
      })}
    </div>
    <div id="workspace-tool-panel" className="workToolSlot" ref={toolSlot} inert={!tool} aria-hidden={!tool}>
      {renderedTool && <aside key={renderedTool} className="workToolPanel" aria-label={renderedTool === 'assistant' ? '对话导航' : '作品设定导航'} onKeyDown={e => {
      if (e.key === 'Escape' && !e.defaultPrevented && !e.target.closest('[role=dialog]')) { setTool(null); document.getElementById('work-tool-' + tool)?.focus() }
    }}>
      {renderedTool === 'assistant' ? <ConversationHistory projectId={projectId} selectedId={conversationId} revision={activityRevision}
        onSelect={openConversation} onDelete={deleteConversation} onNew={() => activate(tabFor('drafts', crypto.randomUUID()))}
        onRename={(id, title) => setTabs(list => list.map(t => t.type === 'conversations' && t.id === id ? { ...t, title } : t))} />
        : <><header className="toolPanelHeading"><h2>作品设定</h2></header><SettingList projectId={projectId} selectedId={route?.type === 'settings' && route.id}
          revision={settingsRevision} disabled={replyJobBusy} onSelect={item => activate(tabFor('settings', item.id, item.title))}
          onAdd={() => activate(tabFor('newSettings', crypto.randomUUID()))} /></>}
      </aside>}
    </div>
    <nav className="workRail" aria-label="作品工具">
      {[['assistant', '写作助手', 'message'], ['settings', '作品设定', 'book']].map(([id, label, icon]) => {
        const count = id === 'assistant' && tool !== id ? projectCount : 0
        const description = count ? `本作品有 ${count} 份待处理建议` : undefined
        return <Tooltip key={id} label={description || label}>
          <button id={'work-tool-' + id} className="railButton" aria-label={label} aria-description={description} aria-expanded={tool === id} aria-controls="workspace-tool-panel" onClick={() => toggleTool(id)}>
            {id === 'assistant' ? <ProposalCountIcon count={count} /> : <Icon name={icon} />}
          </button>
        </Tooltip>
      })}
    </nav>
    {mobile && <Drawer id="chapter-drawer" open={showChapters} title="章节导航" onClose={() => setShowChapters(false)}>{directory}</Drawer>}
    {newChapterProposal && <NewChapterProposal key={newChapterProposal} proposalId={newChapterProposal} disabled={replyJobBusy}
      onClose={() => setNewChapterProposal(null)} onStatusChange={onProposalChange}
      onSaved={async id => { await loadChapters(); setNewChapterProposal(null); activate(tabFor('chapters', id)) }} />}
  </div>
}
