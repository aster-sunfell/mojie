// @vitest-environment jsdom
import React from 'react'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, test } from 'vitest'
import { ConversationActivity } from './ConversationActivity.jsx'

afterEach(cleanup)

test('streamed text is visible while running and is replaced by committed commentary without duplication', () => {
  const job = { id: 'job', status: 'RUNNING', activities: [],
    replyDraft: { id: 'block-1', text: '我会先查阅作品信息。' } }
  const { rerender } = render(<ConversationActivity job={job} />)
  expect(screen.getByText('我会先查阅作品信息。')).toBeTruthy()
  expect(screen.getByText('生成中')).toBeTruthy()
  rerender(<ConversationActivity job={{ ...job, replyDraft: job.replyDraft,
    activities: [{ kind: 'commentary', id: 'block-1', text: job.replyDraft.text }] }} />)
  expect(screen.getAllByText('我会先查阅作品信息。')).toHaveLength(1)
  expect(screen.queryByText('生成中')).toBeNull()
})

test('unfinished drafts remain marked after failure and disappear when the final answer succeeds', () => {
  const job = { id: 'job', status: 'FAILED', activities: [],
    replyDraft: { id: 'block-2', text: '尚未完成的分析' } }
  const { rerender } = render(<ConversationActivity job={job} />)
  expect(screen.getByText('尚未完成的分析')).toBeTruthy()
  expect(screen.getByText('未完成的回复')).toBeTruthy()
  rerender(<ConversationActivity job={{ ...job, status: 'SUCCEEDED', answer: '正式回答' }} />)
  expect(screen.queryByText('尚未完成的分析')).toBeNull()
  expect(screen.queryByText('未完成的回复')).toBeNull()
  expect(screen.queryByRole('button')).toBeNull()
})

test.each([
  [500, '用时不足 1秒'],
  [60000, '用时 1分钟'],
  [67000, '用时 1分7秒'],
  [null, '处理过程'],
  [-1, '处理过程'],
])('displays the duration supplied by the server (%s)', (processDurationMs, label) => {
  const job = { status: 'SUCCEEDED', processDurationMs,
    finishedAt: '2026-10-12T03:03:00Z',
    activities: [{ kind: 'commentary', id: 'block-1', text: '我先查阅前文。' }] }
  render(<ConversationActivity job={job} />)
  expect(screen.getByRole('button').textContent).toBe(label)
})

test('single reads are static and multiple settings disclose only their names', () => {
  const activities = [
    { id: 'a', kind: 'readChapter', status: 'SUCCEEDED', text: '已阅读《深水》' },
    { id: 'b', kind: 'readSettings', status: 'SUCCEEDED', text: '已查阅 2 条设定', details: ['林舟', '河岸'] },
  ]
  render(<ConversationActivity job={{ status: 'RUNNING', activities }} />)
  expect(screen.getByText('已阅读《深水》').closest('details')).toBeNull()
  const detail = screen.getByText('已查阅 2 条设定').closest('details')
  expect(detail.open).toBe(false)
  expect([...detail.querySelectorAll('li')].map(item => item.textContent)).toEqual(['林舟', '河岸'])
})
