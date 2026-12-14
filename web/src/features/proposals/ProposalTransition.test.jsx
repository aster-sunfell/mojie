// @vitest-environment jsdom
import React from 'react'
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import { Proposal } from './Proposal.jsx'

const base = '前文。\n旧文。\n尾声。'
const start = base.indexOf('旧文')
const item = { id: 0, start, end: start + 2, before: '旧文', after: '新文', lineNumber: 2,
  contextBefore: base.slice(0, start), contextAfter: base.slice(start + 2) }
function props({ status = 'PENDING', unsaved = false, failed = false, draft, notice = '', ...overrides } = {}) {
  return { draft: draft ?? (status === 'APPLIED' ? base.replace('旧文', '新文') : base), busy: false,
    onDraftChange: vi.fn(), review: { proposal: { id: 'q', baseContent: base, status },
      items: [{ ...item, status, unsaved, savedVersion: unsaved ? null : 2 }],
      saveFailed: failed, saving: unsaved && !failed, notice, loading: false,
      apply: vi.fn(), ignore: vi.fn(), retrySave: vi.fn(), ...overrides } }
}
const row = () => document.querySelector('[data-change-id="0"]')
afterEach(() => { cleanup(); vi.useRealTimers(); vi.restoreAllMocks() })

test('a committed save keeps a focused draft editable and exposes the saved version', () => {
  const view = render(<Proposal {...props()} />)
  expect(row().querySelector('.diffBefore mark').textContent).toBe('旧')
  expect(row().querySelector('.diffAfter mark').textContent).toBe('新')
  view.rerender(<Proposal {...props({ status: 'APPLIED', unsaved: true })} />)
  const input = screen.getByRole('textbox', { name: '修改 1 后的正文' })
  act(() => input.focus())
  input.setSelectionRange(1, 1)
  const saved = props({ status: 'APPLIED' })
  view.rerender(<Proposal {...saved} />)
  expect(screen.getByRole('button', { name: /已应用并保存 · 版本 2/ }).getAttribute('aria-expanded')).toBe('true')
  expect(document.activeElement).toBe(input)
  expect(input.selectionStart).toBe(1)
  fireEvent.change(input, { target: { value: '新文。继续输入。' } })
  expect(saved.onDraftChange).toHaveBeenCalledWith('前文。\n新文。继续输入。\n尾声。')
})

test('failed applications retain the comparison and retry action regardless of elapsed time', () => {
  vi.useFakeTimers()
  const failed = props({ status: 'APPLIED', unsaved: true, failed: true })
  render(<Proposal {...failed} />)
  act(() => { vi.advanceTimersByTime(5000) })
  expect(within(row()).getByText('保存失败')).toBeTruthy()
  expect(document.querySelector('.diffBefore')).not.toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '重试保存修改' }))
  expect(failed.review.retrySave).toHaveBeenCalledTimes(1)
  expect(screen.queryByRole('button', { name: /查看修改记录/ })).toBeNull()
})

test('ignoring a change collapses to the original text without a green highlight', () => {
  vi.useFakeTimers()
  const view = render(<Proposal {...props()} />)
  view.rerender(<Proposal {...props({ status: 'IGNORED', notice: '1 处已忽略。' })} />)
  const summary = screen.getByRole('button', { name: /已忽略 · 版本 2/ })
  expect(summary.getAttribute('aria-expanded')).toBe('false')
  fireEvent.click(summary)
  expect(screen.getByRole('textbox', { name: '修改 1 当前正文' }).value).toBe('旧文。')
  expect(document.querySelector('.changeHeader')).toBeNull()
})

test('reopened saved proposals collapse and retain both the saved record and current draft', () => {
  const saved = props({ status: 'APPLIED', draft: base.replace('旧文', '新文和后续编辑') })
  render(<Proposal {...saved} />)
  expect(document.querySelector('.diffBefore')).toBeNull()
  const opener = screen.getByRole('button', { name: '查看修改记录（1）' })
  opener.focus(); fireEvent.click(opener)
  const dialog = within(screen.getByRole('dialog', { name: '修改记录' }))
  expect(dialog.getByLabelText('记录 1 原文').textContent).toBe('旧文。')
  expect(dialog.getByLabelText('记录 1 建议').textContent).toBe('新文。')
  expect(dialog.queryByRole('textbox')).toBeNull()
  fireEvent.click(dialog.getByRole('button', { name: '关闭' }))
  expect(document.activeElement).toBe(opener)
  fireEvent.click(screen.getByRole('button', { name: /已应用并保存 · 版本/ }))
  expect(screen.getByRole('textbox', { name: '修改 1 后的正文' }).value).toBe('新文和后续编辑。')
})

test('applying a change announces success while the review toolbar closes', () => {
  vi.useFakeTimers()
  const view = render(<Proposal {...props()} />)
  view.rerender(<Proposal {...props({ status: 'APPLIED', notice: '1 处已应用并保存。' })} />)
  expect(document.querySelector('.diffBefore')).toBeNull()
  expect(document.querySelector('.appliedHighlight')).toBeNull()
  expect(screen.getByRole('status').textContent).toBe('1 处已应用并保存。')
  expect(document.querySelector('.reviewToolbarClosing')).not.toBeNull()
  act(() => { vi.advanceTimersByTime(200) })
  expect(document.querySelector('.reviewToolbar')).toBeNull()
})

test('deleting the whole chapter leaves an editable empty document and a readable deletion record', () => {
  const deleted = props({ status: 'APPLIED', draft: '' })
  deleted.review.proposal.baseContent = '删除全文。'
  deleted.review.items = [{ id: 0, start: 0, end: 5, before: '删除全文。', after: '',
    contextBefore: '', contextAfter: '', lineNumber: 1, status: 'APPLIED', savedVersion: 2 }]
  render(<Proposal {...deleted} />)
  fireEvent.click(screen.getByRole('button', { name: /已应用并保存 · 版本/ }))
  const input = screen.getByRole('textbox', { name: '修改 1 后的正文' })
  expect(input.value).toBe('')
  fireEvent.change(input, { target: { value: '重新写作。' } })
  expect(deleted.onDraftChange).toHaveBeenCalledWith('重新写作。')
  fireEvent.click(screen.getByRole('button', { name: '查看修改记录（1）' }))
  expect(within(screen.getByRole('dialog')).getByLabelText('记录 1 建议').textContent).toBe('（删除此处文字）')
})
