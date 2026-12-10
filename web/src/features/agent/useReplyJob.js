import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'

const eventTypes = ['reply_job.queued', 'reply_attempt.started', 'reply_job.retry_wait', 'model.started', 'model.finished', 'tool.started', 'tool.finished', 'reply_job.succeeded', 'reply_job.failed', 'reply_job.cancelled', 'context.compacted', 'skill.loaded', 'script.started', 'script.finished', 'artifact.created']
const terminal = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED'])

export function useReplyJob(replyJobId, onChange) {
  const [job, setReplyJob] = useState(null)
  const [connection, setConnection] = useState('idle')
  const [error, setError] = useState('')
  const seq = useRef(0)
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
    const snapshot = await api(`/conversation-reply-jobs/${replyJobId}`)
    if (!mounted.current || selectedReplyJobId.current !== replyJobId) return null
    if (snapshot.lastEventSeq < seq.current) return null
    if (snapshotRef.current && terminal.has(snapshotRef.current.status) && !terminal.has(snapshot.status)) return null
    snapshotRef.current = snapshot
    setReplyJob(snapshot)
    seq.current = Math.max(seq.current, snapshot.lastEventSeq)
    onChangeRef.current?.(snapshot)
    return snapshot
  }, [replyJobId])

  useEffect(() => {
    setReplyJob(null); setError(''); seq.current = 0; snapshotRef.current = null
    if (!replyJobId) { setConnection('idle'); return }
    let disposed = false
    let source
    let fallback
    let retryTimer
    ;(async () => {
      try {
        const snapshot = await api(`/conversation-reply-jobs/${replyJobId}`)
        if (disposed) return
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
          if (data.schemaVersion !== 2 || data.replyJobId !== replyJobId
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
        const textDelta = event => {
          if (disposed) return
          try {
            const eventData = nextEvent(event)
            if (!eventData) return
            const delta = eventData.payload
            if (!Number.isInteger(delta?.callIndex)
              || delta.callIndex < 1 || typeof delta.text !== 'string') throw new Error('Invalid text event')
            const current = snapshotRef.current
            if (!current || terminal.has(current.status)) return
            const output = current.output
            if (output && output.modelCallIndex > delta.callIndex) return
            seq.current = eventData.seq
            const next = { ...current, lastEventSeq: eventData.seq,
              output: { modelCallIndex: delta.callIndex,
                text: (output?.modelCallIndex === delta.callIndex ? output.text : '') + delta.text,
                status: 'STARTED', finishReason: null, lastEventSeq: eventData.seq } }
            snapshotRef.current = next
            setReplyJob(next); onChangeRef.current?.(next)
          } catch { setConnection('reconnecting'); refresh().catch(() => {}) }
        }
        source.addEventListener('model.text.delta', textDelta)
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
