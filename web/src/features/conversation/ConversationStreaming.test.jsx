// @vitest-environment jsdom
import React from 'react'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, test } from 'vitest'
import { ConversationActivity } from './ConversationActivity.jsx'

afterEach(cleanup)

test('streamed text is visible while running and is replaced by committed commentary without duplication', () => {
  const job = { id: 'job', status: 'RUNNING', steps: [], activities: [],
    output: { modelCallIndex: 1, text: '我会先查阅作品信息。', status: 'STARTED' } }
  const { rerender } = render(<ConversationActivity job={job} chapterNames={{}} />)
  expect(screen.getByText('我会先查阅作品信息。')).toBeTruthy()
  expect(screen.getByText('生成中')).toBeTruthy()
  rerender(<ConversationActivity job={{ ...job, output: { ...job.output, status: 'SUCCEEDED', finishReason: 'TOOL_CALLS' },
    activities: [{ id: 'commentary', modelCallIndex: 1, text: job.output.text }] }} chapterNames={{}} />)
  expect(screen.getAllByText('我会先查阅作品信息。')).toHaveLength(1)
  expect(screen.queryByText('生成中')).toBeNull()
})

test('unfinished drafts remain marked after failure and disappear when the final answer succeeds', () => {
  const job = { id: 'job', status: 'FAILED', activities: [], steps: [],
    output: { modelCallIndex: 2, text: '尚未完成的分析', status: 'FAILED' } }
  const { rerender } = render(<ConversationActivity job={job} chapterNames={{}} />)
  expect(screen.getByText('尚未完成的分析')).toBeTruthy()
  expect(screen.getByText('未完成的回复')).toBeTruthy()
  rerender(<ConversationActivity job={{ ...job, status: 'SUCCEEDED', analysis: '正式回答' }} chapterNames={{}} />)
  expect(screen.queryByText('尚未完成的分析')).toBeNull()
  expect(screen.queryByText('未完成的回复')).toBeNull()
  expect(screen.queryByRole('button')).toBeNull()
})

test.each([
  ['2026-10-12T03:00:00.500Z', '用时不足 1秒'],
  ['2026-10-12T03:01:00Z', '用时 1分钟'],
  ['2026-10-12T03:01:07Z', '用时 1分7秒'],
  [null, '处理过程'],
  ['2026-10-12T02:59:00Z', '处理过程'],
])('process timing stops when the final answer starts at %s', (finalAnswerStartedAt, label) => {
  const job = { status: 'SUCCEEDED', startedAt: '2026-10-12T03:00:00Z', finalAnswerStartedAt,
    finishedAt: '2026-10-12T03:03:00Z',
    activities: [{ id: 'commentary', modelCallIndex: 1, text: '我先查阅前文。' }] }
  render(<ConversationActivity job={job} chapterNames={{}} />)
  expect(screen.getByRole('button').textContent).toBe(label)
})

test('tool inputs show search conditions, setting names and a readable proposal draft', () => {
  const steps = [
    { toolName: 'search_chapters', args: { keyword: '深水', scope: 'ALL_CHAPTERS', limit: 3 } },
    { toolName: 'read_settings', args: { settingIds: ['s1', 's2'] },
      result: { data: { settings: [{ title: '林舟' }, { title: '河岸' }] } } },
    { toolName: 'propose_chapter_edit', args: { chapterId: 'c', expectedVersion: 2,
      reason: '让渡河方式符合设定。', proposedContent: '林舟站在岸边。\n渡船来了。' } },
    { toolName: 'search_settings', status: 'FAILED', args: { keyword: { invalid: true } }, errorCode: 'VALIDATION_ERROR' },
  ].map((step, i) => ({ status: 'SUCCEEDED', toolExecutionId: String(i), modelCallIndex: i + 1, ...step }))
  render(<ConversationActivity job={{ status: 'RUNNING', steps }} chapterNames={{ c: '深水' }} />)
  expect(screen.getByText('范围：全部章节 · 最多 3 条')).toBeTruthy()
  expect(screen.getByText('已查阅 2 条设定')).toBeTruthy()
  expect(screen.getByText('林舟、河岸')).toBeTruthy()
  expect(screen.getByText('让渡河方式符合设定。')).toBeTruthy()
  const draft = screen.getByText('查看建议稿').parentElement
  expect(draft.open).toBe(false)
  expect(draft.querySelector('p').textContent).toBe(steps[2].args.proposedContent)
  const failure = screen.getByText('错误代码：VALIDATION_ERROR').closest('.activityToolDetail')
  expect(failure.querySelector('pre')).toBeNull()
})
