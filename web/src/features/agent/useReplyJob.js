import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'

const eventTypes = ['reply.updated', 'activity.updated', 'reply.finished']
const terminal = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED'])

export function loadReplyJob(id) {
  return api(`/conversation-reply-jobs/${id}`)
}

export function useReplyJob(replyJobId, onChange) {
  const [job, setReplyJob] = useState(null)
  const [connection, setConnection] = useState('idle')
  const [error, setError] = useState('')
  const seq = useRef(0)
  const lastSnapshotSeq = useRef(0)
  const selectedReplyJobId = useRef(replyJobId)
  const mounted = useRef(true)
  const snapshotRef = useRef(null), onChangeRef = useRef(onChange)
  onChangeRef.current = onChange
  selectedReplyJobId.current = replyJobId
  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  }, [])
  const refresh = useCallback(async () => {
    if (!replyJobId) return null
    let snapshot = await loadReplyJob(replyJobId)
    if (!mounted.current || selectedReplyJobId.current !== replyJobId) return null
    const current = snapshotRef.current
    if (current && terminal.has(current.status) && !terminal.has(snapshot.status)) return null
    const snapshotSeq = snapshot.lastEventSeq
    if (snapshotSeq < seq.current) {
      // A text delta may arrive while this snapshot's activity update is in flight.
      if (snapshotSeq <= lastSnapshotSeq.current || current?.lastEventSeq !== seq.current
        || terminal.has(snapshot.status) || !current.replyDraft) return null
      snapshot = { ...snapshot, replyDraft: current.replyDraft, lastEventSeq: seq.current }
    }
    lastSnapshotSeq.current = snapshotSeq
    snapshotRef.current = snapshot
    setReplyJob(snapshot)
    seq.current = Math.max(seq.current, snapshot.lastEventSeq)
    onChangeRef.current?.(snapshot)
    return snapshot
  }, [replyJobId])

  useEffect(() => {
    setReplyJob(null); setError(''); seq.current = 0; lastSnapshotSeq.current = 0; snapshotRef.current = null
    if (!replyJobId) { setConnection('idle'); return }
    let disposed = false
    let source
    let fallback
    let retryTimer
    ;(async () => {
      try {
        const snapshot = await loadReplyJob(replyJobId)
        if (disposed) return
        lastSnapshotSeq.current = snapshot.lastEventSeq
        snapshotRef.current = snapshot
        setReplyJob(snapshot); seq.current = snapshot.lastEventSeq; onChangeRef.current?.(snapshot)
        if (terminal.has(snapshot.status)) { setConnection('closed'); return }
        source = new EventSource(`/api/v1/conversation-reply-jobs/${replyJobId}/events?afterSeq=${snapshot.lastEventSeq}`)
        source.onopen = () => {
          if (!disposed) {
            window.clearTimeout(retryTimer); retryTimer = null
            window.clearInterval(fallback); fallback = null
            setConnection('connected'); setError('')
          }
        }
        const nextEvent = event => {
          const data = JSON.parse(event.data)
          if (data.schemaVersion !== 3 || data.replyJobId !== replyJobId
            || !Number.isSafeInteger(data.seq) || data.seq <= seq.current) return null
          return data
        }
        const handle = event => {
          if (disposed) return
          try {
            const data = nextEvent(event)
            if (!data) return
            seq.current = data.seq
            refresh().then(current => {
              if (current && terminal.has(current.status)) { source?.close(); setConnection('closed') }
            }).catch(() => setConnection('reconnecting'))
          } catch { setConnection('reconnecting') }
        }
        const previousBlocks = new Set()
        const textDelta = event => {
          if (disposed) return
          try {
            const eventData = nextEvent(event)
            if (!eventData) return
            const delta = eventData.payload
            if (typeof delta?.id !== 'string' || !delta.id || typeof delta.text !== 'string') throw new Error('Invalid text event')
            const current = snapshotRef.current
            if (!current || terminal.has(current.status)) return
            const replyDraft = current.replyDraft
            if (previousBlocks.has(delta.id) || current.activities?.some(item => item.id === delta.id)) return
            if (replyDraft && replyDraft.id !== delta.id) previousBlocks.add(replyDraft.id)
            seq.current = eventData.seq
            const next = { ...current, lastEventSeq: eventData.seq,
              replyDraft: { id: delta.id,
                text: (replyDraft?.id === delta.id ? replyDraft.text : '') + delta.text } }
            snapshotRef.current = next
            setReplyJob(next); onChangeRef.current?.(next)
          } catch { setConnection('reconnecting'); refresh().catch(() => {}) }
        }
        source.addEventListener('text.delta', textDelta)
        for (const type of eventTypes) source.addEventListener(type, handle)
        source.onerror = () => {
          if (disposed) return
          setConnection('reconnecting')
          if (!retryTimer) retryTimer = window.setTimeout(() => {
            if (disposed) return
            fallback = window.setInterval(() => refresh().then(current => {
              if (current && terminal.has(current.status)) {
                source?.close(); window.clearInterval(fallback); setConnection('closed')
              }
            }).catch(() => {}), 2000)
          }, 10000)
        }
      } catch (failure) { if (!disposed) { setError(failure.message); setConnection('error') } }
    })()
    return () => {
      disposed = true; source?.close()
      window.clearInterval(fallback); window.clearTimeout(retryTimer)
    }
  }, [replyJobId, refresh])
  return { job, connection, error, refresh }
}
