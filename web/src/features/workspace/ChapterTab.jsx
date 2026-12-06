import React, { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { ChapterEditor } from '../editor/ChapterEditor.jsx'
import { useProposalReview } from '../proposals/useProposalReview.js'

export function ChapterTab({ projectId, id, active, reviewRun, onChapter, onStatusChange, onReviewInfo, onDirty, guards }) {
  const [chapter, setChapter] = useState(null), [draft, setDraft] = useState('')
  const [saveStatus, setSaveStatus] = useState('已保存'), [error, setError] = useState('')
  const [showHistory, setShowHistory] = useState(false)
  const chapterRef = useRef(null), draftRef = useRef(''), saveInFlight = useRef(null)
  const reviewDirtyRef = useRef(false), saveRequest = useRef(null), pane = useRef(null)
  const changeDraft = useCallback(value => {
    draftRef.current = value; setDraft(value); setSaveStatus('未保存')
  }, [])
  const review = useProposalReview({ chapterId: id, run: reviewRun, draftRef,
    onSave: () => saveRequest.current(), onStatusChange, onDraftChange: changeDraft,
    onDirtyChange: value => { reviewDirtyRef.current = value } })
  const total = review.items.length
  const remaining = review.items.filter(item => item.status === 'PENDING').length
  useEffect(() => {
    if (review.proposal) onReviewInfo(review.id, total, remaining)
  }, [review.id, review.proposal, total, remaining, onReviewInfo])
  const dirty = !!chapter && (draft !== chapter.content || review.dirty)
  useLayoutEffect(() => { onDirty(id, dirty || review.hasPendingEdits) }, [id, dirty, review.hasPendingEdits, onDirty])
  useEffect(() => {
    let alive = true
    api(`/chapters/${id}`).then(value => {
      if (!alive) return
      if (value.projectId && value.projectId !== projectId) throw new Error('这个章节不属于当前作品。')
      chapterRef.current = value; draftRef.current = value.content
      setChapter(value); setDraft(value.content); onChapter(value)
    }).catch(e => { if (alive) setError(readableError(e)) })
    return () => { alive = false }
  }, [id, projectId, onChapter])
  const save = useCallback(() => {
    const currentChapter = chapterRef.current
    if (!currentChapter) return Promise.resolve(false)
    const chapterId = currentChapter.id
    const submitted = draftRef.current
    const proposalReviews = review.snapshot()
    const previous = saveInFlight.current
    setSaveStatus('保存中')
    const pending = (async () => {
      // Each request keeps its own draft and decisions, then uses the version
      // returned by the preceding save. A failed save stops the queued writes.
      if (previous && !(await previous)) return false
      if (chapterRef.current?.id !== chapterId) return false
      try {
        const decisions = review.pendingReviews(proposalReviews)
        const value = await api(`/chapters/${chapterId}/content`, 'PUT', { content: submitted, expectedVersion: chapterRef.current.version,
          ...(decisions.length ? { proposalReviews: decisions } : {}) })
        if (chapterRef.current?.id !== chapterId) return false
        chapterRef.current = value; setChapter(value)
        onChapter(value)
        review.commit(decisions, value.version)
        const unchanged = draftRef.current === submitted && !reviewDirtyRef.current
        if (unchanged) { draftRef.current = value.content; setDraft(value.content) }
        setSaveStatus(saveInFlight.current !== pending ? '保存中' : unchanged ? '已保存' : '未保存')
        setError('')
        return true
      } catch (e) {
        if (chapterRef.current?.id === chapterId) {
          setSaveStatus(e.code === 'VERSION_CONFLICT' ? '版本冲突' : '保存失败')
          setError(readableError(e))
        }
        return false
      }
    })()
    saveInFlight.current = pending
    pending.finally(() => { if (saveInFlight.current === pending) saveInFlight.current = null })
    return pending
  }, [onChapter, review.snapshot, review.pendingReviews, review.commit])
  saveRequest.current = save
  async function prepareLeave() {
    // An already confirmed suggestion needs no second confirmation while saving.
    while (saveInFlight.current) await saveInFlight.current
    if ((chapterRef.current && draftRef.current !== chapterRef.current.content) || reviewDirtyRef.current || review.hasPendingEdits) {
      const decision = window.prompt(review.hasPendingEdits
        ? '还有未应用的建议调整。输入“保存”保存正文后离开（未应用的建议调整会丢弃）、“放弃”直接离开，或“取消”继续编辑。'
        : '正文未保存。输入“保存”后离开、“放弃”直接离开，或“取消”继续编辑。', '取消')
      if (decision === '保存') return await save()
        && draftRef.current === chapterRef.current?.content && !reviewDirtyRef.current
      if (decision !== '放弃') return false
    }
    return true
  }

  useLayoutEffect(() => {
    guards.current.set(id, prepareLeave)
    return () => { guards.current.delete(id) }
  })
  useEffect(() => {
    if (!active) return
    function key(event) {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 's') {
        event.preventDefault(); saveRequest.current()
      }
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [active])
  useEffect(() => {
    if (!active || !review.proposal || review.loading) return
    const frame = requestAnimationFrame(() => pane.current?.querySelector('.inlineChange')?.scrollIntoView?.({ block: 'start' }))
    return () => cancelAnimationFrame(frame)
  }, [active, reviewRun, review.id, review.loading])
  return <div className="chapterPane" ref={pane}>
    {error && !chapter ? <p role="alert" className="error">{error}</p> :
      <ChapterEditor chapter={chapter} draft={draft} saveStatus={saveStatus} dirty={dirty} accepting={false}
        error={error} showHistory={showHistory} onHistoryChange={setShowHistory} onSave={save} review={review} onDraftChange={changeDraft} />}
  </div>
}
