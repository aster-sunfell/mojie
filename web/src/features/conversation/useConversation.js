import { useCallback, useContext, useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { AccountContext } from '../account/AccountBoundary.jsx'
import { useRun } from '../agent/useRun.js'
import { active } from '../agent/status.js'

const emptyDraft = () => ({ input: '', useChapter: true, mentions: [], pending: null })
const latestRun = (current, incoming) => current && ((current.lastEventSeq || 0) > (incoming.lastEventSeq || 0)
  || !active(current.status) && active(incoming.status)) ? current : incoming

export function useConversationStorageKey(projectId) {
  const account = useContext(AccountContext)
  return account && account.user.id !== '00000000-0000-4000-8000-000000000001'
    ? `mojie:${account.user.id}:conversation:${projectId}` : `mojie:conversation:${projectId}`
}

export function useConversationCapabilities(enabled) {
  const [capabilities, setCapabilities] = useState(null)
  useEffect(() => {
    if (!enabled) return
    let alive = true, timer, request = 0
    async function refresh() {
      clearTimeout(timer)
      const current = ++request
      let value
      try { value = await api('/system/capabilities') }
      catch { value = { unavailable: true } }
      if (!alive || current !== request) return
      setCapabilities(value)
      if (!value.agentConfigured || value.modelMetadataAvailable === false) timer = setTimeout(refresh, 5000)
    }
    refresh()
    window.addEventListener('mojie:providers', refresh)
    return () => { alive = false; clearTimeout(timer); window.removeEventListener('mojie:providers', refresh) }
  }, [enabled])
  return capabilities
}

export function useConversation({ projectId, capabilities, initialId, draftKey, storageKey, getContext, projectBusy, onActivityChange, onCreated }) {
  const [id, setId] = useState(initialId)
  const scope = useRef(initialId), mounted = useRef(true)
  const [draft, setDraft] = useState(() => {
    try { return { ...emptyDraft(), ...JSON.parse(sessionStorage.getItem(`${storageKey}:drafts`) || '{}')[initialId || draftKey] } }
    catch { return emptyDraft() }
  })
  const draftRef = useRef(draft)
  const [conversation, setConversation] = useState(null), [messages, setMessages] = useState([])
  const [runs, setRuns] = useState({}), [runId, setRunId] = useState(null)
  const [busy, setBusy] = useState(false), [loading, setLoading] = useState(Boolean(id))
  const [error, setError] = useState(''), [cancelRequested, setCancelRequested] = useState(false)
  const counter = useRef(0), submitting = useRef(false)
  const mutating = useRef(false), retryRequests = useRef(new Map())
  const runCache = useRef({}), terminalSeen = useRef(new Set()), loadRef = useRef(null)
  const options = useRef({ getContext, projectBusy, onActivityChange, onCreated })
  options.current = { getContext, projectBusy, onActivityChange, onCreated }

  function persistDraft(value, previousKey) {
    try {
      const key = `${storageKey}:drafts`
      const drafts = JSON.parse(sessionStorage.getItem(key) || '{}')
      if (previousKey !== undefined) delete drafts[previousKey]
      drafts[scope.current || draftKey] = { ...value, pending: null }
      sessionStorage.setItem(key, JSON.stringify(drafts))
    } catch { /* Keep the draft in memory when storage is unavailable. */ }
  }
  function updateDraft(value, invalidate = true) {
    const next = { ...draftRef.current, ...value }
    if (invalidate) next.pending = null
    draftRef.current = next
    setDraft(next)
    persistDraft(next)
  }
  const load = useCallback(async () => {
    const currentId = scope.current
    if (!currentId) return
    const token = ++counter.current
    const c = await api(`/conversations/${currentId}`)
    if (c.projectId && c.projectId !== projectId) throw new Error('这个对话不属于当前作品。')
    let page, after, all = []
    do {
      page = await api(`/conversations/${currentId}/messages?limit=50${after ? `&cursor=${encodeURIComponent(after)}` : ''}`)
      all.push(...page.items); after = page.nextCursor
    } while (after)
    const ids = [...new Set(all.map(m => m.runId).filter(Boolean))]
    // Refresh failures as well as the active run; immutable completed turns are reused.
    const snapshots = await Promise.allSettled(ids.filter(key => !runCache.current[key] || active(runCache.current[key].status))
      .map(key => api(`/agent/runs/${key}`)))
    if (!mounted.current || scope.current !== currentId || counter.current !== token) return
    for (const result of snapshots) if (result.status === 'fulfilled') {
      runCache.current[result.value.id] = latestRun(runCache.current[result.value.id], result.value)
    }
    const activeId = c.activeRunId && (!runCache.current[c.activeRunId] || active(runCache.current[c.activeRunId].status)) ? c.activeRunId : null
    setRuns({ ...runCache.current }); setConversation({ ...c, activeRunId: activeId, lastSeq: Math.max(c.lastSeq, all.at(-1)?.seq || 0) }); setMessages(all)
    setRunId(activeId); setCancelRequested(Boolean(activeId && runCache.current[activeId]?.cancelRequested)); setLoading(false)
  }, [projectId])
  loadRef.current = load
  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false; counter.current++ }
  }, [])
  useEffect(() => {
    if (!id) return
    load().catch(e => {
      if (mounted.current && scope.current === id) { setLoading(false); setError(readableError(e)) }
    })
  }, [id, load])
  const onRunChange = useCallback(snapshot => {
    snapshot = latestRun(runCache.current[snapshot.id], snapshot)
    runCache.current[snapshot.id] = snapshot
    setRuns(current => ({ ...current, [snapshot.id]: snapshot }))
    if (!active(snapshot.status) && !terminalSeen.current.has(snapshot.id)) {
      terminalSeen.current.add(snapshot.id)
      loadRef.current?.().catch(e => { if (mounted.current) setError(readableError(e)) })
      options.current.onActivityChange?.()
      setCancelRequested(false)
    }
  }, [])
  const live = useRun(runId, onRunChange)
  useEffect(() => {
    if (!conversation?.activeRunId) return
    const timer = window.setInterval(() => load().catch(() => {}), 3000)
    return () => window.clearInterval(timer)
  }, [conversation?.activeRunId, load])
  const taskActive = Boolean(conversation?.activeRunId || runs[runId] && active(runs[runId].status))
  const unavailableReason = !capabilities ? '正在连接写作助手…' : capabilities.unavailable ? '暂时无法连接写作助手，请稍后重试。'
    : !capabilities.agentConfigured ? '请在设置中的「模型供应商」配置默认模型。'
      : capabilities.modelMetadataAvailable === false ? '模型信息暂不可用，请稍后重试；章节和设定仍可编辑。' : ''

  async function action(fn) {
    if (submitting.current || mutating.current || busy) return false
    mutating.current = true
    setBusy(true); setError('')
    const current = scope.current
    try {
      await fn()
      if (mounted.current && scope.current === current) await load()
      return true
    } catch (e) {
      if (mounted.current && scope.current === current) {
        setError(readableError(e))
        if (e.code === 'CONVERSATION_VERSION_CONFLICT') await load().catch(() => {})
      }
      return false
    } finally { mutating.current = false; if (mounted.current) setBusy(false) }
  }
  async function send(skillMentions = draft.mentions) {
    const originalDraft = draftRef.current
    if (submitting.current || mutating.current || busy || loading || id && !conversation || taskActive || unavailableReason || options.current.projectBusy
      || !originalDraft.input.trim() || [...originalDraft.input].length > 8000) return
    const initialContext = options.current.getContext()
    submitting.current = true; setBusy(true); setError('')
    let currentId = scope.current
    // Capture only the selected saved reference; body text is read by tools on demand.
    const target = originalDraft.useChapter !== false ? initialContext.chapter : null
    try {
      let c = conversation
      if (!currentId) {
        c = await api(`/projects/${projectId}/conversations`, 'POST')
        currentId = c.id
        scope.current = currentId
        setId(currentId)
        persistDraft(originalDraft, draftKey)
        options.current.onCreated(c)
        setConversation(c)
        setLoading(false)
      }
      const request = originalDraft.pending || { content: originalDraft.input.trim(), clientRequestId: crypto.randomUUID(),
        expectedConversationSeq: c.lastSeq,
        ...(target ? { contextChapterId: target.id, contextVersion: target.version } : {}),
        skillMentions }
      updateDraft({ pending: request }, false)
      const receipt = await api(`/conversations/${currentId}/messages`, 'POST', request)
      updateDraft({ input: '', mentions: [], pending: null }, false)
      // The accepted receipt gives the real message ID. Render both sides of the turn
      // immediately while the persisted messages and run snapshot are being fetched.
      if (receipt.messageId) {
        const accepted = { id: receipt.messageId, conversationId: currentId, seq: receipt.conversationSeq,
          role: 'USER', content: request.content, skillMentions: request.skillMentions,
          runId: receipt.runId, status: receipt.status || 'QUEUED' }
        setMessages(current => current.some(m => m.id === accepted.id) ? current : [...current, accepted])
        const queued = { id: receipt.runId, status: receipt.status || 'QUEUED', taskType: 'ASSISTANT',
          contextChapterId: request.contextChapterId, contextVersion: request.contextVersion,
          lastEventSeq: 0, activities: [], steps: [], sources: [] }
        runCache.current[receipt.runId] = latestRun(runCache.current[receipt.runId], queued)
        setRuns(current => ({ ...current, [receipt.runId]: runCache.current[receipt.runId] }))
      }
      setRunId(receipt.runId)
      setConversation(current => ({ ...(current || c), activeRunId: receipt.runId, lastSeq: receipt.conversationSeq }))
      options.current.onActivityChange?.()
      await load()
    } catch (e) {
      if (mounted.current && scope.current === currentId) {
        setError(readableError(e))
        if (['CONVERSATION_VERSION_CONFLICT', 'VERSION_CONFLICT', 'SKILL_VERSION_CONFLICT', 'SKILL_UNAVAILABLE'].includes(e.code)) {
          updateDraft({ pending: null }, false)
          await load().catch(() => {})
        }
      }
    } finally { submitting.current = false; if (mounted.current) setBusy(false) }
  }
  async function stop() {
    if (cancelRequested || submitting.current || mutating.current || busy) return
    setCancelRequested(true)
    await action(async () => {
      try { await api(`/agent/runs/${conversation?.activeRunId || runId}/cancel`, 'POST') }
      catch (e) { setCancelRequested(false); throw e }
    })
  }
  async function retry(message) {
    const key = `${scope.current}:${message.id}`
    if (!retryRequests.current.has(key)) retryRequests.current.set(key, { clientRequestId: crypto.randomUUID() })
    await action(async () => {
      const receipt = await api(`/conversations/${scope.current}/messages/${message.id}/retry`, 'POST', retryRequests.current.get(key))
      retryRequests.current.delete(key)
      setRunId(receipt.runId)
      options.current.onActivityChange?.()
    })
  }
  return { id, conversation, messages, runs, draft, unavailableReason, capabilities,
    loading, busy, error: error || live.error, taskActive, cancelRequested,
    connection: live.connection, updateDraft, send, stop, retry }
}
