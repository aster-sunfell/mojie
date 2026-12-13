import { showAssistant } from './fixtures/workspace.mjs'
import { expect, test } from '@playwright/test'
import { randomUUID } from 'node:crypto'

const api = '/api/v1'
let projectId
test.afterEach(async ({ request }) => {
  if (!projectId) return
  const result = await request.get(`${api}/projects/${projectId}/edit-proposals?limit=50`)
  if (result.ok()) for (const item of (await result.json()).data.items)
    await request.post(`${api}/edit-proposals/${item.id}/reject`)
  expect((await request.delete(`${api}/projects/${projectId}`)).status()).toBe(204)
  projectId = null
})

test('suggestions from separate old conversations are discoverable, reviewable and removed from counts after saving', async ({ page, request }) => {
  projectId = (await (await request.post(`${api}/projects`, { data: { title: '待处理建议真实接口验收' } })).json()).data.id
  const chapter = (await (await request.post(`${api}/projects/${projectId}/chapters`, { data: { title: '第二章 · 旧桥' } })).json()).data
  await request.put(`${api}/chapters/${chapter.id}/content`, { data: { content: '林舟游到了对岸。但人物设定说他不会游泳。', expectedVersion: 1 } })
  const conversationIds = []
  for (let i = 0; i < 2; i++) {
    const conversation = (await (await request.post(`${api}/projects/${projectId}/conversations`, { data: {} })).json()).data
    conversationIds.push(conversation.id)
    const response = await request.post(`${api}/conversations/${conversation.id}/messages`, { data: {
      content: `E2E_SEARCH_EDIT 第 ${i + 1} 次检查设定并提交候选稿。`, clientRequestId: randomUUID(),
      expectedConversationSeq: 0,
    } })
    expect(response.status()).toBe(202)
    const job = (await response.json()).data
    await expect.poll(async () => (await (await request.get(`${api}/conversation-reply-jobs/${job.replyJobId}`)).json()).data.status).toBe('SUCCEEDED')
  }
  await page.goto('/')
  const card = page.getByRole('article', { name: '作品：待处理建议真实接口验收', exact: true })
  await card.getByRole('button', { name: /打开作品/ }).click()
  const history = await showAssistant(page)
  const rows = conversationIds.map(id => history.locator(`[data-conversation-id="${id}"]`))
  for (const row of rows) await expect(row.locator('.conversationProposalBadge')).toHaveText('1')
  for (const [index, row] of rows.entries()) {
    await row.click()
    await page.getByRole('region', { name: '本对话待审阅修改' }).getByRole('button', { name: '审阅', exact: true }).click()
    await page.getByRole('button', { name: index === 0 ? '忽略' : '应用', exact: true }).click()
    await showAssistant(page)
    await expect(row).toBeVisible()
    await expect(row.locator('.conversationProposalBadge')).toHaveCount(0)
    if (index === 0) await expect(rows[1].locator('.conversationProposalBadge')).toHaveText('1')
  }
  await page.reload()
  await showAssistant(page)
  await expect(history.locator('[data-conversation-id]')).toHaveCount(2)
  await expect(history.locator('.conversationProposalBadge')).toHaveCount(0)
})

test('deleting a conversation discards its pending proposals and preserves accepted chapters', async ({ page, request }) => {
  projectId = (await (await request.post(api + '/projects', { data: { title: '删除对话验收' } })).json()).data.id
  const createChat = async () => (await (await request.post(`${api}/projects/${projectId}/conversations`, { data: {} })).json()).data
  const other = await createChat(), chat = await createChat()
  const url = `${api}/conversations/${chat.id}`
  const sent = await request.post(url + '/messages', { data: { clientRequestId: randomUUID(), expectedConversationSeq: 0,
    content: 'E2E_CREATE_DRAFTS 创建三份设定和一份章节草稿。' } })
  expect(sent.status()).toBe(202)
  const jobUrl = `${api}/conversation-reply-jobs/${(await sent.json()).data.replyJobId}`
  await expect.poll(async () => (await (await request.get(jobUrl)).json()).data.status).toBe('SUCCEEDED')
  const { proposals } = (await (await request.get(jobUrl)).json()).data
  const created = proposals.find(p => p.targetType === 'CHAPTER')
  expect((await request.post(`${api}/edit-proposals/${created.proposalId}/accept`)).ok()).toBe(true)
  expect((await request.delete(url + '?expectedVersion=1')).status()).toBe(409)

  await page.goto(`/projects/${projectId}/conversations/${chat.id}`)
  const history = await showAssistant(page)
  const row = history.locator(`[data-conversation-id="${chat.id}"]`)
  await expect(row.locator('.conversationProposalBadge')).toHaveText('3')
  const openDelete = async row => {
    await row.hover()
    await row.locator('..').getByRole('button', { name: /更多操作/ }).click()
    await history.getByRole('button', { name: '删除对话' }).click()
    return page.getByRole('dialog', { name: '删除对话' })
  }
  const dialog = await openDelete(row)
  await expect(dialog).toContainText('3 份待处理建议')
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(row).toBeVisible()
  await (await openDelete(row)).getByRole('button', { name: '确认删除' }).click()
  await expect(page).toHaveURL(new RegExp('/conversations/' + other.id + '$'))
  await expect(row).toHaveCount(0)
  expect((await request.get(url)).status()).toBe(404)
  expect((await request.get(url + '/messages')).status()).toBe(404)
  for (const p of proposals) {
    const detail = (await (await request.get(`${api}/edit-proposals/${p.proposalId}`)).json()).data
    expect(detail.status).toBe(p.proposalId === created.proposalId ? 'APPLIED' : 'REJECTED')
  }
  const chapters = (await (await request.get(`${api}/projects/${projectId}/chapters`)).json()).data.items
  expect(chapters.some(c => c.title === '出关')).toBe(true)
  await (await openDelete(history.locator(`[data-conversation-id="${other.id}"]`))).getByRole('button', { name: '确认删除' }).click()
  await expect(page).toHaveURL(/\?draft=1$/)
  await page.reload()
  await expect(page.getByRole('tab', { name: '新对话', selected: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '想聊聊作品的哪一部分？' })).toBeVisible()
})
