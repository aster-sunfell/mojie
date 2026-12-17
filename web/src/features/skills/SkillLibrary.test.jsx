// @vitest-environment jsdom
import React, { useState } from 'react'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, expect, test, vi } from 'vitest'
import { SkillLibrary } from './SkillLibrary.jsx'

const reply = data => ({ ok: true, status: 200, json: async () => ({ data }) })
const body = '---\nname: 人物检查\ndescription: 检查人物一致性\n---\n先读取人物设定。'

function setup() {
  const files = [{ id: 'body', relativePath: 'SKILL.md', mime: 'text/markdown', sizeBytes: 100 },
    { id: 'data', relativePath: 'references/map.png', mime: 'image/png', sizeBytes: 512 }]
  const version = { id: 'v', metadata: { name: '人物检查', description: '检查人物一致性' }, createdAt: '2026-10-19',
    compatibility: { warnings: ['本项目不执行脚本，文件仅保留供预览和导出。'], scripts: ['scripts/check.py'] } }
  const old = { ...version, id: 'old', createdAt: '2026-10-12' }
  const skill = { id: 's', name: '人物检查', enabled: false, currentVersionId: 'v', version: 1 }
  const onDirtyChange = vi.fn(), onChange = vi.fn()
  let saved, removed = false
  vi.stubGlobal('fetch', vi.fn(async (url, options = {}) => {
    if (url === '/api/v1/skills/import') return reply({ id: 'upload', skillId: 's', status: 'READY' })
    if (url === '/api/v1/skills/capabilities') return reply({ maxRawUploadBytes: 20971520, maxFiles: 500 })
    if (url.startsWith('/api/v1/skills?')) return reply({ items: removed ? [] : [{ skill: { ...skill }, files,
      currentVersion: { ...version, id: skill.currentVersionId } }], nextCursor: null })
    if (url.endsWith('/files/body')) return { ok: true, arrayBuffer: async () =>
      new TextEncoder().encode(url.includes('/old/') ? '历史指导' : saved || body).buffer }
    if (url.endsWith('/versions?limit=50')) return reply({ items: [version], nextCursor: 'second' })
    if (url.endsWith('/versions?limit=50&cursor=second')) return reply({ items: [old], nextCursor: null })
    if (url.endsWith('/versions/old')) return reply({ version: old, files })
    if (url.endsWith('/versions') && options.method === 'POST') {
      saved = JSON.parse(options.body).files['SKILL.md']
      skill.currentVersionId = 'new'
      return reply({ status: 'READY', versionId: 'new' })
    }
    if (url === '/api/v1/skills/s' && options.method === 'PATCH') {
      Object.assign(skill, JSON.parse(options.body))
      return reply(skill)
    }
    if (url === '/api/v1/skills/s?expectedVersion=1' && options.method === 'DELETE') {
      removed = true
      return reply(skill)
    }
    throw new Error(`Unexpected request ${url} ${options.method}`)
  }))
  function Library() {
    const [id, setId] = useState(null), [busy, setBusy] = useState(false)
    return <SkillLibrary skillId={id} onOpen={setId} onBack={() => setId(null)} busy={busy}
      onBusyChange={setBusy} onDirtyChange={onDirtyChange} onChange={onChange} />
  }
  render(<Library />)
  return { onDirtyChange, onChange }
}

afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.unstubAllGlobals() })
const click = async name => fireEvent.click(await screen.findByRole('button', { name }))

test('import shows package limitations without requiring another confirmation', async () => {
  setup()
  const confirm = vi.spyOn(window, 'confirm')
  await click('导入 Skill')
  await screen.findByText(/20 MiB/)
  fireEvent.change(screen.getByLabelText('导入 Markdown / ZIP'), { target: { files: [new File([body], 'notes.md')] } })
  const limitation = await screen.findByRole('note', { name: '此 Skill 的能力限制' })
  expect(limitation.textContent).toContain('scripts/check.py')
  expect(limitation.textContent).toContain('不执行脚本')
  expect(fetch.mock.calls.find(([url]) => url.endsWith('/import'))[1].body.get('paths')).toBe('SKILL.md')
  expect(confirm).not.toHaveBeenCalled()
  expect(screen.getByRole('switch').disabled).toBe(false)
})

test('cancelling a tab change keeps the draft and saving creates a new version', async () => {
  const { onDirtyChange, onChange } = setup()
  await click(/人物检查/)
  await click('编辑指导')
  const editor = screen.getByLabelText('Skill 文件内容')
  expect(editor.value).toBe(body)
  fireEvent.change(editor, { target: { value: body + '\n核对前文。' } })
  expect(onDirtyChange).toHaveBeenLastCalledWith(true)
  vi.spyOn(window, 'confirm').mockReturnValue(false)
  await click('文件')
  expect(editor.value).toContain('核对前文。')
  await click('保存为新版本')
  await screen.findByText(/核对前文。/)
  expect(JSON.parse(fetch.mock.calls.find(([url]) => url.endsWith('/versions'))[1].body))
    .toEqual({ baseVersionId: 'v', files: { 'SKILL.md': body + '\n核对前文。' } })
  expect(onDirtyChange).toHaveBeenLastCalledWith(false)
  expect(onChange).toHaveBeenCalledOnce()
})

test('history can load an older page, preview its files and restore the selected version', async () => {
  setup()
  await click(/人物检查/)
  await click('版本历史')
  await click('更多版本')
  await click(/历史版本/)
  await screen.findByText('历史指导')
  await click('文件')
  await click(/map.png/)
  expect(screen.getByRole('link', { name: '下载文件' }).getAttribute('href')).toMatch(/old\/files\/data$/)
  expect(screen.getByRole('link', { name: '导出完整 ZIP' }).getAttribute('href')).toMatch(/old\/export$/)
  await click('设为当前版本')
  await waitFor(() => expect(screen.queryByText('设为当前版本')).toBeNull())
  expect(JSON.parse(fetch.mock.calls.find(([,options]) => options?.method === 'PATCH')[1].body))
    .toEqual({ expectedVersion: 1, currentVersionId: 'old' })
})

test('removing a Skill requires confirmation and returns to the empty library', async () => {
  setup()
  await click(/人物检查/)
  await click('更多操作')
  await click('删除 Skill')
  expect(fetch.mock.calls.some(([,options]) => options?.method === 'DELETE')).toBe(false)
  await click('确认删除')
  await screen.findByText('还没有 Skill')
})

test('a late version preview cannot replace a draft after leaving version history', async () => {
  setup()
  await click(/人物检查/)
  await click('版本历史')
  await click('更多版本')
  const pending = Promise.withResolvers()
  fetch.mockImplementationOnce(() => pending.promise)
  await click(/历史版本/)
  await click('指导')
  await click('编辑指导')
  fireEvent.change(screen.getByLabelText('Skill 文件内容'), { target: { value: '还在编辑' } })
  await act(async () => pending.resolve(reply({ version: { id: 'old', metadata: {}, createdAt: '2026-10-12' }, files: [] })))
  expect(screen.getByLabelText('Skill 文件内容').value).toBe('还在编辑')
})
