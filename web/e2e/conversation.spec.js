import { openChat, showAssistant } from './fixtures/workspace.mjs'
import { test, expect } from '@playwright/test'
import { readFileSync } from 'node:fs'

test('persistent conversations isolate history and manage complete Skills', async ({ page, request }) => {
  const project = (await (await request.post('http://127.0.0.1:18080/api/v1/projects', { data: { title: `对话测试-${Date.now()}` } })).json()).data
  await page.goto(`/projects/${project.id}`)
  await page.getByRole('textbox', { name: '对话消息' }).fill('记住林舟怕火')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.conversationMessages:visible')).toContainText('林舟怕火，因此避开火光。')
  const first = await page.evaluate(async id => { const { data } = await (await fetch('/api/v1/auth/me')).json(); return localStorage.getItem(`mojie:${data.id}:conversation:${id}`) }, project.id)
  await page.getByRole('textbox', { name: '对话消息' }).fill('他为什么避开火光？')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toHaveCount(2)
  await expect(page.locator('.workTabPanel:visible .assistantAnswer').last()).toContainText('林舟怕火')
  await openChat(page, null)
  await expect(page.getByRole('textbox', { name: '对话消息' })).toHaveValue('')
  await page.getByRole('textbox', { name: '对话消息' }).fill('讨论大纲')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.conversationMessages:visible')).toContainText('可以一起讨论大纲。')
  const second = await page.evaluate(async id => { const { data } = await (await fetch('/api/v1/auth/me')).json(); return localStorage.getItem(`mojie:${data.id}:conversation:${id}`) }, project.id)
  expect(second).not.toBe(first)
  await expect.poll(async () => (await (await request.get(`/api/v1/conversations/${first}`)).json()).data)
    .toMatchObject({ title: '记住林舟怕火', titleSource: 'AI', titleJobStatus: 'SUCCEEDED' })
  const history = (await (await request.get(`http://127.0.0.1:18080/api/v1/projects/${project.id}/conversations`)).json()).data
  expect(history.items.map(item => item.id)).toEqual([second, first])
  expect(history.items.every(item => !Object.hasOwn(item, 'status'))).toBe(true)
  const dialog = await showAssistant(page)
  await expect(dialog.getByRole('tab')).toHaveCount(0)
  await dialog.locator(`[data-conversation-id="${first}"]`).click()
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toHaveCount(2)
  await page.reload()
  expect(await page.evaluate(async id => { const { data } = await (await fetch('/api/v1/auth/me')).json(); return localStorage.getItem(`mojie:${data.id}:conversation:${id}`) }, project.id)).toBe(first)
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toHaveCount(2)
  const writing = page.url()
  await page.goto('/settings')
  const settings = page.getByRole('main', { name: '设置', exact: true })
  await settings.getByRole('button', { name: '导入 Skill', exact: true }).click()
  const unique = `character-${Date.now()}`
  await settings.getByLabel('导入 Markdown / ZIP', { exact: true }).setInputFiles({ name: 'SKILL.md', mimeType: 'text/markdown', buffer: Buffer.from(`---\nname: ${unique}\ndescription: 人物检查\n---\n检查人物与章节。\n`) })
  await expect(settings.locator('.skillDetail')).toContainText(unique)
  await expect(settings.locator('.skillDetail')).toContainText('检查人物与章节。')
  const toggle = settings.getByRole('switch', { name: `启用 ${unique}` })
  await expect(toggle).not.toBeChecked()
  await settings.getByRole('button', { name: '编辑指导' }).click()
  const editor = settings.getByLabel('Skill 文件内容')
  await editor.fill((await editor.inputValue()).replace('检查人物与章节。', '先核对人物，再检查章节。'))
  await settings.getByRole('button', { name: '保存为新版本' }).click()
  await expect(settings.getByText('先核对人物，再检查章节。')).toBeVisible()
  await settings.getByRole('button', { name: '版本历史' }).click()
  await settings.getByRole('button', { name: /历史版本/ }).click()
  await expect(settings.getByText('检查人物与章节。')).toBeVisible()
  await settings.getByRole('button', { name: '设为当前版本' }).click()
  await expect(settings.getByRole('button', { name: '设为当前版本' })).toHaveCount(0)
  await expect(settings.getByText('检查人物与章节。')).toBeVisible()
  await toggle.click()
  await expect(toggle).toBeChecked()
  const catalog = (await (await request.get('/api/v1/skills/references')).json()).data.items
  const reference = catalog.find(skill => skill.name === unique)
  expect(Object.keys(reference).sort()).toEqual(['description', 'id', 'name'])
  await page.goto(writing)
  await page.getByRole('textbox', { name: '对话消息' }).fill('检查人物')
  await page.getByRole('button', { name: '引用 Skill', exact: true }).click()
  await page.getByRole('button', { name: `引用 ${unique}`, exact: true }).click()
  await expect(page.getByRole('textbox', { name: '对话消息' })).toHaveValue(`检查人物 $${unique} `)
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toHaveCount(3)
  const messages = (await (await request.get(`http://127.0.0.1:18080/api/v1/conversations/${first}/messages`)).json()).data.items
  const mentioned = messages.find(message => message.content.includes(`$${unique}`))
  expect(mentioned.skillMentions).toHaveLength(1)
  const resources = (await (await request.get(`http://127.0.0.1:18080/api/v1/conversation-reply-jobs/${mentioned.replyJobId}/resources`)).json()).data
  expect(resources.skills).toContain(unique)
  await page.getByRole('textbox', { name: '对话消息' }).fill('继续讨论')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toHaveCount(4)
  const nextMessages = (await (await request.get(`http://127.0.0.1:18080/api/v1/conversations/${first}/messages`)).json()).data.items
  expect(nextMessages.find(message => message.content === '继续讨论').skillMentions).toEqual([])
})


test('Skill analysis preserves the chapter until a follow-up edit is accepted', async ({ page, request }) => {
  const api = 'http://127.0.0.1:18080/api/v1'
  const project = (await (await request.post(`${api}/projects`, { data: { title: '上下文 Skill 验证' } })).json()).data
  const chapter = (await (await request.post(`${api}/projects/${project.id}/chapters`, { data: { title: '人物行为' } })).json()).data
  const searchChapters = async keyword => (await (await request.get(`${api}/projects/${project.id}/chapters?keyword=${encodeURIComponent(keyword)}`)).json()).data.items
  expect((await searchChapters('行为')).map(c => c.id)).toEqual([chapter.id])
  expect(await searchChapters('不存在')).toEqual([])
  const setting = (await (await request.post(`${api}/projects/${project.id}/settings`, { data: { type: 'CHARACTER', title: '林舟', content: '林舟不会游泳。' } })).json()).data
  const content = '雨停了。林舟游到了对岸。'
  await request.put(`${api}/chapters/${chapter.id}/content`, { data: { content, expectedVersion: chapter.version } })
  const name = `context-${Date.now()}`
  const guide = readFileSync(new URL('../../docs/user/skills.md', import.meta.url), 'utf8')
  const template = guide.match(/```markdown\n([\s\S]*?)\n```/)[1].replace('name: 人物一致性审稿', `name: ${name}`)
  const form = new FormData()
  for (const [path, text] of [['SKILL.md', template], ['scripts/check.py', "raise Exception('must never run')"], ['references/r.md', '人物行为检查清单']]) {
    form.append('files', new Blob([text], { type: 'text/plain' }), path.split('/').at(-1))
    form.append('paths', path)
  }
  const imported = (await (await request.post(`${api}/skills/import`, { multipart: form })).json()).data
  expect(imported.status).toBe('READY')
  const detail = (await (await request.get(`${api}/skills/${imported.skillId}`)).json()).data
  expect(detail.currentVersion.compatibility).toMatchObject({ mode: 'CONTEXT_ONLY', scriptExecution: false, scripts: ['scripts/check.py'] })
  expect(detail.currentVersion.compatibility.warnings).toHaveLength(1)
  await request.patch(`${api}/skills/${detail.skill.id}`, { data: { expectedVersion: detail.skill.version, enabled: true } })
  await page.goto(`/projects/${project.id}/chapters/${chapter.id}`)
  await openChat(page, null)
  await page.getByRole('textbox', { name: '对话消息' }).fill(`E2E_SKILL_CONTEXT TARGET=${chapter.id} SETTING=${setting.id} 使用 $${name} 分析这一章，不要修改。`)
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.workTabPanel:visible .assistantAnswer')).toContainText('已核对目标章完整正文')
  const replyJobs = (await (await request.get(`${api}/conversation-reply-jobs?projectId=${project.id}`)).json()).data.items
  expect(replyJobs[0].status).toBe('SUCCEEDED')
  const job = (await (await request.get(`${api}/conversation-reply-jobs/${replyJobs[0].id}`)).json()).data
  expect(job.activities.filter(item => item.kind !== 'commentary').map(item => item.kind)).toEqual(['skill', 'readSettings', 'readChapter'])
  const resources = (await (await request.get(`${api}/conversation-reply-jobs/${job.id}/resources`)).json()).data
  expect(resources.skills).toContain(name)
  const conversationId = page.url().split('/').at(-1)
  const context = await request.get(`${api}/projects/${project.id}/context-usage?conversationId=${conversationId}`)
  expect(context.status()).toBe(200)
  const { data: preview } = await context.json()
  for (const key of ['system', 'skills', 'tools', 'resources', 'user', 'assistant'])
    expect(preview.groups[key]).toBeGreaterThan(0)
  expect(preview.usage).toBeUndefined()
  expect(preview.inputLimit).toBeGreaterThan(0)
  expect(JSON.stringify(preview)).not.toContain(name)
  expect(JSON.stringify(preview)).not.toContain(content)
  await page.getByRole('button', { name: '上下文用量', exact: true }).click()
  const meter = page.getByRole('dialog', { name: '上下文用量' })
  await expect(meter.getByText('作品资料').locator('..')).toContainText(preview.groups.resources.toLocaleString('zh-CN'))
  await expect(meter.locator('details')).toHaveCount(0)
  await page.keyboard.press('Escape')
  expect((await (await request.get(`${api}/chapters/${chapter.id}`)).json()).data.content).toBe(content)

  await page.getByRole('textbox', { name: '对话消息' }).fill(`E2E_EDIT TARGET=${chapter.id} 根据刚才的检查，把游泳改为过桥，保留其他原文。`)
  const sent = page.waitForResponse(response => response.request().method() === 'POST'
    && response.url().endsWith(`/conversations/${conversationId}/messages`))
  await page.getByRole('button', { name: '发送', exact: true }).click()
  const { replyJobId } = (await (await sent).json()).data
  const editUrl = `${api}/conversation-reply-jobs/${replyJobId}`
  await expect.poll(async () => (await (await request.get(editUrl)).json()).data.status).toBe('SUCCEEDED')
  const { proposals } = (await (await request.get(editUrl)).json()).data
  expect(proposals).toHaveLength(1)
  expect(proposals[0]).toMatchObject({ targetChapterId: chapter.id, proposalStatus: 'PENDING' })
  expect((await (await request.get(`${api}/chapters/${chapter.id}`)).json()).data.content).toBe(content)
  expect((await request.post(`${api}/edit-proposals/${proposals[0].proposalId}/accept`)).ok()).toBe(true)
  expect((await (await request.get(`${api}/chapters/${chapter.id}`)).json()).data.content).toBe('雨停了。林舟沿桥走到了对岸。')
  expect((await request.delete(`${api}/projects/${project.id}`)).status()).toBe(204)
})
