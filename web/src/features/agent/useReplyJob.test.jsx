// @vitest-environment jsdom
import React from 'react'
import { act, renderHook, waitFor } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import { useReplyJob } from './useReplyJob.js'

class FakeEventSource extends EventTarget {
  static current
  constructor(url) { super(); this.url = url; this.closed = false; FakeEventSource.current = this }
  close() { this.closed = true }
  emit(type, payload) {
    const event = new Event(type)
    Object.defineProperty(event, 'data', { value: JSON.stringify({ schemaVersion: 3, ...payload }) })
    this.dispatchEvent(event)
  }
}
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); FakeEventSource.current = null })

test('replay ignores duplicate events and stale detail snapshots', async () => {
  globalThis.EventSource = FakeEventSource
  const snapshots = [
    { id: 'job-1', status: 'RUNNING', lastEventSeq: 2 },
    { id: 'job-1', status: 'RUNNING', lastEventSeq: 2 },
    { id: 'job-1', status: 'SUCCEEDED', lastEventSeq: 3 }
  ]
  globalThis.fetch = vi.fn(async () => ({ ok: true, status: 200, json: async () => ({ data: snapshots.shift() }) }))
  const onChange = vi.fn()
  const { result, unmount } = renderHook(() => useReplyJob('job-1', onChange))
  await waitFor(() => expect(result.current.job?.lastEventSeq).toBe(2))
  expect(FakeEventSource.current.url).toContain('afterSeq=2')
  await act(async () => { FakeEventSource.current.emit('activity.updated', { replyJobId: 'job-1', seq: 3 }) })
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2))
  expect(result.current.job.lastEventSeq).toBe(2)
  expect(onChange).toHaveBeenCalledTimes(1)
  act(() => FakeEventSource.current.emit('activity.updated', { replyJobId: 'job-1', seq: 3 }))
  expect(fetch).toHaveBeenCalledTimes(2)
  await act(async () => { await result.current.refresh() })
  expect(result.current.job.status).toBe('SUCCEEDED')
  expect(onChange).toHaveBeenCalledTimes(2)
  unmount()
  expect(FakeEventSource.current.closed).toBe(true)
})

test('polling recovers a terminal task while the event stream is disconnected', async () => {
  globalThis.EventSource = FakeEventSource
  const snapshots = [
    { id: 'job-2', status: 'RUNNING', lastEventSeq: 2 },
    { id: 'job-2', status: 'SUCCEEDED', lastEventSeq: 3 }
  ]
  globalThis.fetch = vi.fn(async () => ({ ok: true, status: 200, json: async () => ({ data: snapshots.shift() }) }))
  const { result, unmount } = renderHook(() => useReplyJob('job-2'))
  await waitFor(() => expect(result.current.job?.status).toBe('RUNNING'))
  vi.useFakeTimers()
  act(() => FakeEventSource.current.onerror())
  expect(result.current.connection).toBe('reconnecting')
  await act(async () => { await vi.advanceTimersByTimeAsync(11_999) })
  expect(fetch).toHaveBeenCalledTimes(1)
  await act(async () => { await vi.advanceTimersByTimeAsync(1) })
  expect(result.current.job.status).toBe('SUCCEEDED')
  expect(result.current.connection).toBe('closed')
  expect(FakeEventSource.current.closed).toBe(true)
  await act(async () => { await vi.advanceTimersByTimeAsync(10_000) })
  expect(fetch).toHaveBeenCalledTimes(2)
  unmount()
})

test('late detail refresh for a previously selected task cannot replace the current task', async () => {
  let finishOldRefresh
  const oldRefresh = new Promise(resolve => { finishOldRefresh = resolve })
  let firstOldRead = true
  globalThis.fetch = vi.fn(url => {
    if (url === '/api/v1/conversation-reply-jobs/job-1') {
      if (firstOldRead) {
        firstOldRead = false
        return Promise.resolve({ ok: true, status: 200, json: async () => ({ data: { id: 'job-1', status: 'SUCCEEDED', lastEventSeq: 1 } }) })
      }
      return oldRefresh
    }
    if (url === '/api/v1/conversation-reply-jobs/job-2')
      return Promise.resolve({ ok: true, status: 200, json: async () => ({ data: { id: 'job-2', status: 'SUCCEEDED', lastEventSeq: 1 } }) })
    throw new Error(`Unexpected request ${url}`)
  })
  const onChange = vi.fn()
  const { result, rerender } = renderHook(({ id }) => useReplyJob(id, onChange), { initialProps: { id: 'job-1' } })
  await waitFor(() => expect(result.current.job?.id).toBe('job-1'))
  let pending
  act(() => { pending = result.current.refresh() })
  rerender({ id: 'job-2' })
  await waitFor(() => expect(result.current.job?.id).toBe('job-2'))
  await act(async () => {
    finishOldRefresh({ ok: true, status: 200, json: async () => ({ data: { id: 'job-1', status: 'FAILED', lastEventSeq: 2 } }) })
    await pending
  })
  expect(result.current.job.id).toBe('job-2')
  expect(onChange.mock.calls.map(([snapshot]) => snapshot.id)).toEqual(['job-1', 'job-2'])
})

test('text deltas extend a recovered draft without querying details or duplicating replayed text', async () => {
  globalThis.EventSource = FakeEventSource
  const initial = { id: 'stream', status: 'RUNNING', lastEventSeq: 4,
    answer: null, replyDraft: { id: 'block-1', text: '已经生成' } }
  let snapshot = initial
  globalThis.fetch = vi.fn(async () => ({ ok: true, status: 200, json: async () => ({ data: snapshot }) }))
  const onChange = vi.fn()
  const { result, unmount } = renderHook(() => useReplyJob('stream', onChange))
  await waitFor(() => expect(result.current.job?.replyDraft.text).toBe('已经生成'))
  expect(FakeEventSource.current.url).toContain('afterSeq=4')
  act(() => FakeEventSource.current.emit('text.delta', { schemaVersion: 1, replyJobId: 'stream', seq: 6, payload: { id: 'block-1', text: '旧协议' } }))
  expect(result.current.job.replyDraft.text).toBe('已经生成')
  const delta = { replyJobId: 'stream', seq: 5, payload: { id: 'block-1', text: '的正文😀' } }
  act(() => FakeEventSource.current.emit('text.delta', delta))
  expect(result.current.job.replyDraft.text).toBe('已经生成的正文😀')
  expect(fetch).toHaveBeenCalledTimes(1)
  act(() => {
    FakeEventSource.current.emit('text.delta', delta)
    FakeEventSource.current.emit('text.delta', { ...delta, replyJobId: 'other', seq: 6 })
  })
  expect(result.current.job.replyDraft.text).toBe('已经生成的正文😀')
  await act(async () => { await result.current.refresh() })
  expect(result.current.job.replyDraft.text).toBe('已经生成的正文😀') // Old snapshot cannot erase new text.
  snapshot = { ...initial, lastEventSeq: 7, replyDraft: { id: 'block-2', text: '最终' } }
  await act(async () => { await result.current.refresh() })
  act(() => FakeEventSource.current.emit('text.delta', { replyJobId: 'stream', seq: 8, payload: { id: 'block-2', text: '回答' } }))
  expect(result.current.job.replyDraft.text).toBe('最终回答')
  snapshot = { ...snapshot, status: 'SUCCEEDED', lastEventSeq: 9, answer: '最终回答', replyDraft: null }
  await act(async () => { FakeEventSource.current.emit('reply.finished', { replyJobId: 'stream', seq: 9 }) })
  await waitFor(() => expect(result.current.job).toMatchObject({ status: 'SUCCEEDED', answer: '最终回答', replyDraft: null }))
  expect(FakeEventSource.current.closed).toBe(true)
  unmount()
})

test('a new model call uses a separate draft and stale fragments cannot replace it', async () => {
  globalThis.EventSource = FakeEventSource
  globalThis.fetch = vi.fn(async () => ({ ok: true, status: 200, json: async () => ({ data:
    { id: 'stream-2', status: 'RUNNING', lastEventSeq: 2, replyDraft: { id: 'block-1', text: '先查阅' } } }) }))
  const { result, unmount } = renderHook(() => useReplyJob('stream-2'))
  await waitFor(() => expect(result.current.job?.id).toBe('stream-2'))
  act(() => FakeEventSource.current.emit('text.delta', { replyJobId: 'stream-2', seq: 5, payload: { id: 'block-2', text: '根据查阅结果' } }))
  expect(result.current.job.replyDraft.text).toBe('根据查阅结果')
  act(() => FakeEventSource.current.emit('text.delta', { replyJobId: 'stream-2', seq: 6, payload: { id: 'block-1', text: '旧调用' } }))
  expect(result.current.job.replyDraft.text).toBe('根据查阅结果')
  expect(fetch).toHaveBeenCalledTimes(1)
  unmount()
})

test('an in-flight activity snapshot arrives after a newer text fragment', async () => {
  globalThis.EventSource = FakeEventSource
  const initial = { id: 'job', status: 'RUNNING', lastEventSeq: 1, activities: [] }
  let finish
  const pending = new Promise(resolve => { finish = resolve })
  const response = data => ({ ok: true, status: 200, json: async () => ({ data }) })
  globalThis.fetch = vi.fn().mockResolvedValueOnce(response(initial)).mockReturnValueOnce(pending)
  const { result, unmount } = renderHook(() => useReplyJob('job'))
  await waitFor(() => expect(result.current.job?.id).toBe('job'))
  act(() => {
    FakeEventSource.current.emit('activity.updated', { replyJobId: 'job', seq: 2 })
    FakeEventSource.current.emit('text.delta', { replyJobId: 'job', seq: 3, payload: { id: 'answer', text: '结果' } })
  })
  const activities = [{ id: 'read', kind: 'readChapter', text: '已阅读《深水》', status: 'SUCCEEDED' }]
  await act(async () => finish(response({ ...initial, lastEventSeq: 2, activities })))
  expect(result.current.job).toMatchObject({ lastEventSeq: 3, activities, replyDraft: { id: 'answer', text: '结果' } })
  unmount()
})
