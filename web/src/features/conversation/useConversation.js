import { useCallback, useContext, useEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { AccountContext } from '../account/AccountBoundary.jsx'
import { useReplyJob } from '../agent/useReplyJob.js'
import { active } from '../agent/status.js'
import { cp } from '../../shared/utils/text.js'

const emptyDraft = () => ({ input: '', mentions: [], quotes: [], pending: null })
export function draftContent({ input, quotes }) {
  const blocks = quotes.map(({ author, text }) => `引用 · ${author}\n> ${text.replaceAll('\n', '\n> ')}`)
  if (input) blocks.push(input)
  return blocks.join('\n\n')
}
const latestReplyJob = (current, incoming) => current && ((current.lastEventSeq || 0) > (incoming.lastEventSeq || 0)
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

export function useConversation({ projectId, capabilities, initialId, draftKey, storageKey, projectBusy, onActivityChange, onCreated }) {
  const [id, setId] = useState(initialId)
  const scope = useRef(initialId), mounted = useRef(true)
  const [draft, setDraft] = useState(() => {
    try { return { ...emptyDraft(), ...JSON.parse(sessionStorage.getItem(`${storageKey}:drafts`) || '{}')[initialId || draftKey] } }
    catch { return emptyDraft() }
  })
  const draftRef = useRef(draft)
  const [conversation, setConversation] = useState(null), [messages, setMessages] = useState([])
  const [replyJobs, setReplyJobs] = useState({}), [replyJobId, setReplyJobId] = useState(null)
  const [busy, setBusy] = useState(false), [loading, setLoading] = useState(Boolean(id))
  const [error, setError] = useState(''), [cancelRequested, setCancelRequested] = useState(false)
  const counter = useRef(0), submitting = useRef(false)
  const mutating = useRef(false)
  const replyJobCache = useRef({}), terminalSeen = useRef(new Set()), loadRef = useRef(null)
  const options = useRef({ projectBusy, onActivityChange, onCreated })
  options.current = { projectBusy, onActivityChange, onCreated }

  function persistDraft(value, previousKey) {
    try {
      const key = `${storageKey}:drafts`
      const drafts = JSON.parse(sessionStorage.getItem(key) || '{}')
      if (previousKey !== undefined) delete drafts[previousKey]
      drafts[scope.current || draftKey] = value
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
    const ids = [...new Set(all.map(m => m.replyJobId).filter(Boolean))]
    // Published proposals can change after the reply has finished.
    const snapshots = await Promise.allSettled(ids.filter(key => !replyJobCache.current[key] || active(replyJobCache.current[key].status) || replyJobCache.current[key].proposals?.length)
      .map(key => api(`/conversation-reply-jobs/${key}`)))
    if (!mounted.current || scope.current !== currentId || counter.current !== token) return
    const pending = draftRef.current.pending
    if (!submitting.current && pending && all.some(m => m.clientRequestId === pending.clientRequestId))
      updateDraft(emptyDraft(), false)
    for (const result of snapshots) if (result.status === 'fulfilled') {
      replyJobCache.current[result.value.id] = latestReplyJob(replyJobCache.current[result.value.id], result.value)
    }
    const activeId = c.activeReplyJobId && (!replyJobCache.current[c.activeReplyJobId] || active(replyJobCache.current[c.activeReplyJobId].status)) ? c.activeReplyJobId : null
    setReplyJobs({ ...replyJobCache.current }); setConversation({ ...c, activeReplyJobId: activeId, lastSeq: Math.max(c.lastSeq, all.at(-1)?.seq || 0) }); setMessages(all)
    setReplyJobId(activeId); setCancelRequested(Boolean(activeId && replyJobCache.current[activeId]?.cancelRequested)); setLoading(false)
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
  const onReplyJobChange = useCallback(snapshot => {
    snapshot = latestReplyJob(replyJobCache.current[snapshot.id], snapshot)
    replyJobCache.current[snapshot.id] = snapshot
    setReplyJobs(current => ({ ...current, [snapshot.id]: snapshot }))
    if (!active(snapshot.status) && !terminalSeen.current.has(snapshot.id)) {
      terminalSeen.current.add(snapshot.id)
      loadRef.current?.().catch(e => { if (mounted.current) setError(readableError(e)) })
      options.current.onActivityChange?.()
      setCancelRequested(false)
    }
  }, [])
  const live = useReplyJob(replyJobId, onReplyJobChange)
  useEffect(() => {
    if (!conversation?.activeReplyJobId) return
    const timer = window.setInterval(() => load().catch(() => {}), 3000)
    return () => window.clearInterval(timer)
  }, [conversation?.activeReplyJobId, load])
  useEffect(() => {
    if (!id || !['QUEUED', 'RUNNING'].includes(conversation?.titleJobStatus)) return
    let disposed = false
    const timer = window.setInterval(async () => {
      try {
        const c = await api(`/conversations/${id}`)
        if (disposed || scope.current !== id) return
        setConversation(current => current && c.version >= current.version
          ? { ...current, title: c.title, titleSource: c.titleSource, titleJobStatus: c.titleJobStatus, version: c.version } : current)
      } catch { /* Refresh on the next tick. */ }
    }, 3000)
    return () => { disposed = true; window.clearInterval(timer) }
  }, [id, conversation?.titleJobStatus])
  const taskActive = Boolean(conversation?.activeReplyJobId || replyJobs[replyJobId] && active(replyJobs[replyJobId].status))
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
    const content = draftContent(originalDraft)
    if (submitting.current || mutating.current || busy || loading || id && !conversation || taskActive || unavailableReason || options.current.projectBusy
      || !content.trim() || cp(content) > 8000) return
    submitting.current = true; setBusy(true); setError('')
    let currentId = scope.current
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
      const request = originalDraft.pending || { content: draftContent({ ...originalDraft, input: originalDraft.input.trim() }), clientRequestId: crypto.randomUUID(),
        expectedConversationSeq: c.lastSeq,
        skillMentions }
      updateDraft({ pending: request }, false)
      const receipt = await api(`/conversations/${currentId}/messages`, 'POST', request)
      updateDraft(emptyDraft(), false)
      // The accepted receipt gives the real message ID. Render both sides of the turn
      // immediately while the persisted messages and job snapshot are being fetched.
      if (receipt.messageId) {
        const accepted = { id: receipt.messageId, conversationId: currentId, seq: receipt.conversationSeq,
          role: 'USER', content: request.content, skillMentions: request.skillMentions,
          replyJobId: receipt.replyJobId, status: receipt.status || 'QUEUED' }
        setMessages(current => current.some(m => m.id === accepted.id) ? current : [...current, accepted])
        const queued = { id: receipt.replyJobId, status: receipt.status || 'QUEUED',
          lastEventSeq: 0, activities: [], steps: [], sources: [] }
        replyJobCache.current[receipt.replyJobId] = latestReplyJob(replyJobCache.current[receipt.replyJobId], queued)
        setReplyJobs(current => ({ ...current, [receipt.replyJobId]: replyJobCache.current[receipt.replyJobId] }))
      }
      setReplyJobId(receipt.replyJobId)
      setConversation(current => ({ ...(current || c), activeReplyJobId: receipt.replyJobId, lastSeq: receipt.conversationSeq }))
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
      try { await api(`/conversation-reply-jobs/${conversation?.activeReplyJobId || replyJobId}/cancel`, 'POST') }
      catch (e) { setCancelRequested(false); throw e }
    })
  }
  async function retry(message) {
    await action(async () => {
      const previous = draftRef.current.pendingRetry
      const request = previous?.sourceJobId === message.replyJobId ? previous
        : { sourceJobId: message.replyJobId, clientRequestId: crypto.randomUUID() }
      updateDraft({ pendingRetry: request }, false)
      const receipt = await api(`/conversations/${scope.current}/messages/${message.id}/retry`, 'POST',
        { clientRequestId: request.clientRequestId })
      updateDraft({ pendingRetry: null }, false)
      setReplyJobId(receipt.replyJobId)
      options.current.onActivityChange?.()
    })
  }
  return { id, conversation, messages, replyJobs, draft, unavailableReason, capabilities,
    loading, busy, error: error || live.error, taskActive, cancelRequested,
    connection: live.connection, updateDraft, send, stop, retry }
}
