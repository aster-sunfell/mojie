import { expect, test } from '@playwright/test'
import { mockWorkspace, openChat, showAssistant } from './fixtures/workspace.mjs'

for (const mobile of [false, true]) {
  test(`assistant process survives refresh and completes in place on ${mobile ? 'mobile' : 'desktop'}`, async ({ page }) => {
    if (mobile) await page.setViewportSize({ width: 390, height: 844 })
    const state = await mockWorkspace(page, { history: false })
    await page.goto('/projects/p/chapters/c')
    await openChat(page, null)
    await page.getByRole('textbox', { name: '对话消息' }).fill('检查林舟的人物动机')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    const assistant = page.locator('.conversationMessage.assistant')
    await expect(assistant).toBeVisible()
    const job = state.replyJobs[0], conversation = state.conversations[0]
    job.activities = [
      { id: 'reading', kind: 'commentary', text: '我先阅读本章，再核对人物设定，重点检查林舟的动机是否一致。' },
      { id: 'chapter', kind: 'readChapter', status: 'SUCCEEDED', text: '已阅读《第一章 · 雨夜》' },
      { id: 'checking', kind: 'commentary', text: '已读完本章，接下来查阅人物设定。' },
      { id: 'settings', kind: 'readSettings', status: 'STARTED', text: '正在查阅设定' },
    ]
    job.lastEventSeq = 2
    const progressText = assistant.getByText(job.activities[0].text, { exact: true })
    await expect(progressText).toBeVisible()
    await expect(assistant).toContainText('正在查阅设定')
    await expect(page.locator('.conversationMessage.user')).not.toContainText('查阅设定')
    await expect(page.getByText('执行详情', { exact: true })).toHaveCount(0)
    await page.reload()
    await expect(progressText).toBeVisible()
    await expect(assistant).toContainText('正在查阅设定')
    await assistant.evaluate(element => { element.dataset.testIdentity = 'original-assistant' })
    const firstTool = assistant.locator('.conversationToolActivity').first()
    await expect(firstTool).toHaveText('已阅读《第一章 · 雨夜》')
    await expect(firstTool.locator('summary')).toHaveCount(0)
    Object.assign(job.activities[3], { status: 'SUCCEEDED', text: '已查阅 2 条设定', details: ['林舟', '河岸'] })
    job.processDurationMs = 47000
    job.finishedAt = '2026-10-12T03:01:20Z'
    job.status = 'SUCCEEDED'; job.analysis = '林舟的动机与设定一致，可以补充一处行动前的犹豫，使转折更自然。'; job.lastEventSeq = 3
    conversation.activeReplyJobId = null
    state.messages[conversation.id][0].status = 'SUCCEEDED'
    state.messages[conversation.id].push({ id: 'answer', role: 'ASSISTANT', content: job.analysis, replyJobId: job.id, status: 'SUCCEEDED', seq: ++conversation.lastSeq })
    const answer = assistant.getByText(job.analysis, { exact: true })
    await expect(answer).toBeVisible()
    await expect(assistant).toHaveCount(1)
    await expect(assistant).toHaveAttribute('data-test-identity', 'original-assistant')
    await expect(page.getByText(job.analysis, { exact: true })).toHaveCount(1)
    await expect(progressText).toBeHidden()
    await expect(firstTool).toBeHidden()
    await expect(assistant.locator('.assistantProgress')).toHaveCount(0)
    const processToggle = assistant.getByRole('button', { name: '用时 47秒，处理过程' })
    await expect(processToggle).toHaveText('用时 47秒')
    await processToggle.click()
    await expect(progressText).toBeVisible()
    const settings = assistant.locator('summary').filter({ hasText: '已查阅 2 条设定' })
    const row = await settings.boundingBox()
    await settings.click({ position: { x: row.width - 32, y: row.height / 2 } })
    await expect(assistant.getByText('河岸', { exact: true })).toBeVisible()
    await processToggle.click()
    await expect(progressText).toBeHidden()
    await expect(answer).toBeVisible()
    await page.locator('.conversationMessages').evaluate(element => { element.scrollTop = 0 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(mobile ? 390 : 1280)
    await page.screenshot({ path: `test-results/conversation-completed-${mobile ? 'mobile' : 'desktop'}.png` })
    await processToggle.click()
    await page.reload()
    await expect(answer).toBeVisible()
    await expect(processToggle).toHaveAttribute('aria-expanded', 'false')
    await expect(progressText).toBeHidden()
  })
}

test('compact composer references a Skill in its message', async ({ page }) => {
  await mockWorkspace(page, { history: false })
  await page.route('**/api/v1/skills/references', route => route.fulfill({ json: {
    data: { items: [{ id: 's1', name: '人物检查', description: '核对人物设定' }] },
  } }))
  await page.goto('/projects/p/chapters/c')
  await openChat(page, null)
  const skill = page.getByRole('button', { name: '引用 Skill', exact: true })
  await expect(skill).toBeVisible()
  await expect(page.locator('.assistantExamples')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '展开消息' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '新对话', exact: true })).toHaveCount(1)
  const reference = page.locator('.assistantChapterReference')
  await expect(reference).toHaveCount(0)
  expect((await page.locator('.conversationComposer').boundingBox()).height).toBeLessThan(130)
  expect((await page.locator('.conversationMessages').boundingBox()).height).toBeGreaterThan(400)
  await skill.hover()
  await expect(page.getByRole('tooltip')).toHaveText('引用 Skill')
  await page.screenshot({ path: 'test-results/conversation-compact.png' })
  await skill.click()
  await page.getByRole('button', { name: '引用 人物检查', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '对话消息' })).toHaveValue('$人物检查 ')
  await expect(page.getByRole('button', { name: '移除 Skill 引用：人物检查' })).toBeVisible()
  await skill.hover()
  await expect(page.getByRole('tooltip')).toHaveText('引用 Skill')
  await page.mouse.move(1, 1)
  const input = page.getByRole('textbox', { name: '对话消息' })
  await input.fill('继续分析人物')
  await expect(page.locator('.assistantHelp')).toContainText('6/8000')
  await page.getByRole('region', { name: '写作助手', exact: true }).getByRole('heading').click()
  await expect(page.locator('.assistantHelp')).not.toContainText('/8000')
})

for (const mobile of [false, true]) {
  test(`history dialog manages individual rows and contains long titles on ${mobile ? 'mobile' : 'desktop'}`, async ({ page }) => {
    if (mobile) await page.setViewportSize({ width: 390, height: 844 })
    const state = await mockWorkspace(page)
    state.chapters[0].title = '第一章 · 雨夜与故人重逢以及许多尚未揭开的旧事'
    const other = { id: 'other', title: '人物动机与章节细节的讨论'.repeat(5), version: 1, lastSeq: 0, updatedAt: '2026-10-12T03:00:00Z' }
    state.conversations.push(other)
    for (let i = 0; i < 34; i++) state.conversations.push({ id: `history-${i}`, title: `之前的讨论 ${i + 1}`, version: 1, lastSeq: 0, updatedAt: '2026-10-11T03:00:00Z' })
    const input = page.getByRole('textbox', { name: '对话消息' })
    await page.goto('/projects/p/chapters/c')
    await openChat(page)
    await input.fill('当前对话的草稿')
    const dialog = await showAssistant(page)
    await expect(dialog).toBeVisible()
    await expect(dialog.locator('.toolRow')).toHaveCount(36)
    await expect(dialog.locator('.toolItem[aria-current=true]')).toContainText('雨夜章节讨论')
    expect(await dialog.evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(mobile ? 390 : 1280)
    expect(await dialog.locator('.toolRows').evaluate(element => element.scrollHeight > element.clientHeight)).toBe(true)
    await page.screenshot({ path: `test-results/conversation-history-${mobile ? 'mobile' : 'desktop'}.png` })
    await dialog.getByRole('button', { name: `更多操作：${other.title}`, exact: true }).click()
    await dialog.getByRole('button', { name: '重命名', exact: true }).click()
    await dialog.getByRole('textbox', { name: '对话标题' }).fill('人物讨论')
    await dialog.getByRole('button', { name: '保存', exact: true }).click()
    await expect(dialog.getByRole('button', { name: '打开对话：人物讨论', exact: true })).toBeVisible()
    await expect(input).toHaveValue('当前对话的草稿')
    await expect(dialog.getByRole('tab')).toHaveCount(0)
    await expect(dialog.getByLabel('对话列表')).toBeVisible()
    await expect(dialog.locator('.toolRow')).toHaveCount(36)
    await dialog.getByRole('searchbox').press('Escape')
    await expect(dialog).toHaveCount(0)
    await expect(page.getByRole('button', { name: '写作助手', exact: true })).toBeFocused()
    await expect(input).toHaveValue('当前对话的草稿')
  })
}

for (const touch of [false, true]) {
  test.describe(`message excerpts on ${touch ? 'touch' : 'desktop'}`, () => {
    test.use({ hasTouch: touch, viewport: { width: touch ? 390 : 1280, height: 844 } })

    test('adds the selected passage to the current draft and sends the full quote', async ({ page }) => {
      const first = '遇到深水会避免下水。'
      const second = '前文也交代过这一点。'.repeat(12)
      const state = await mockWorkspace(page, { analysis: first + '\n\n' + second })
      await page.goto('/projects/p/conversations/d')
      const input = page.getByRole('textbox', { name: '对话消息' })
      const answer = page.locator('.assistantAnswer')
      const action = page.getByRole('button', { name: '添加到对话' })
      const previews = page.getByRole('group', { name: '消息中的引用' })
      await input.fill('这条设定出自哪一章？')
      await answer.locator('p').first().click()
      await expect(action).toHaveCount(0)
      if (!touch) {
        const line = await answer.locator('p').first().boundingBox()
        await page.mouse.move(line.x + 1, line.y + line.height / 2)
        await page.mouse.down()
        await page.mouse.move(line.x + 100, line.y + line.height / 2, { steps: 6 })
        await expect(action).toHaveCount(0)
        await page.mouse.up()
        await expect(action).toBeVisible()
        await expect(action).toHaveCSS('position', 'fixed')
      }

      // A range crossing messages should remain available for normal browser copying.
      await page.locator('.userContent').evaluate(start => {
        const end = document.querySelector('.assistantAnswer p')
        getSelection().setBaseAndExtent(start.firstChild, 0, end.firstChild, 2)
      })
      await expect(action).toHaveCount(0)
      const selectAnswer = () => answer.evaluate(body => {
        const lines = body.querySelectorAll('p')
        getSelection().setBaseAndExtent(lines[0].firstChild, 0, lines[1].firstChild, lines[1].firstChild.length)
        return getSelection().toString()
      })
      const text = await selectAnswer()
      expect(text).toContain(second)
      await expect(action).toBeVisible()
      if (touch) {
        expect((await action.boundingBox()).y + (await action.boundingBox()).height)
          .toBeLessThan((await page.locator('.conversationComposer').boundingBox()).y)
        await action.tap()
      } else await action.click()
      await expect(input).toBeFocused()
      await expect(previews).toContainText(second)
      await expect(previews.locator('p')).toHaveCSS('-webkit-line-clamp', '2')
      await expect(input).toHaveValue('这条设定出自哪一章？')
      expect(state.writes).toHaveLength(0)

      await page.reload()
      await expect(previews).toContainText(first)
      await previews.getByRole('button', { name: /移除引用/ }).click()
      await expect(previews).toHaveCount(0)
      await expect(input).toHaveValue('这条设定出自哪一章？')
      await selectAnswer()
      await action.click()
      await page.getByRole('button', { name: '发送', exact: true }).click()
      await expect.poll(() => state.writes.length).toBe(1)
      expect(state.writes[0].content).toBe('引用 · 写作助手\n> ' + text.replaceAll('\n', '\n> ') + '\n\n这条设定出自哪一章？')
      await expect(previews).toHaveCount(0)
    })
  })
}

test('each message reveals only its own timestamp on hover and the title follows rename', async ({ page }) => {
  const state = await mockWorkspace(page)
  state.messages.d[0].createdAt = '2026-10-19T10:01:00Z'
  state.messages.d[1].createdAt = '2026-10-19T10:04:00Z'
  await page.goto('/projects/p/conversations/d')
  const panel = page.getByRole('region', { name: '写作助手', exact: true })
  const heading = panel.getByRole('heading')
  await expect(heading).toHaveText('雨夜章节讨论')
  const user = panel.getByRole('article', { name: '你的消息' })
  const assistant = panel.getByRole('article', { name: '助手回复' })
  for (const message of [user, assistant]) await expect(message.locator('time')).toHaveCSS('opacity', '0')
  const before = await assistant.boundingBox()
  await user.hover()
  await expect(user.locator('time')).toHaveCSS('opacity', '1')
  await expect(assistant.locator('time')).toHaveCSS('opacity', '0')
  await assistant.hover()
  await expect(user.locator('time')).toHaveCSS('opacity', '0')
  await expect(assistant.locator('time')).toHaveCSS('opacity', '1')
  expect(await assistant.boundingBox()).toEqual(before)
  const history = await showAssistant(page)
  await expect(history.locator('time')).toHaveCount(0)
  const row = history.getByRole('button', { name: '打开对话：雨夜章节讨论' })
  const more = history.getByRole('button', { name: '更多操作：雨夜章节讨论' })
  await heading.hover()
  await expect(more).toHaveCSS('opacity', '0')
  await row.hover()
  await expect(more).toHaveCSS('opacity', '1')
  await more.click()
  await history.getByRole('button', { name: '重命名', exact: true }).click()
  await history.getByRole('textbox', { name: '对话标题' }).fill('新的讨论')
  await history.getByRole('button', { name: '保存', exact: true }).click()
  await expect(heading).toHaveText('新的讨论')
  await expect(page.getByRole('tab', { name: '新的讨论' })).toBeVisible()
})

test.describe('touch message timestamps', () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 844 } })

  test('tapping a message reveals its time and row actions are visible on touch', async ({ page }) => {
    const state = await mockWorkspace(page)
    state.messages.d.forEach(message => { message.createdAt = '2026-10-19T10:01:00Z' })
    await page.goto('/projects/p/conversations/d')
    const user = page.getByRole('article', { name: '你的消息' })
    const assistant = page.getByRole('article', { name: '助手回复' })
    await expect(user.locator('time')).toHaveCSS('opacity', '0')
    await user.tap()
    await expect(user.locator('time')).toHaveCSS('opacity', '1')
    await assistant.tap()
    await expect(user.locator('time')).toHaveCSS('opacity', '0')
    await expect(assistant.locator('time')).toHaveCSS('opacity', '1')
    const history = await showAssistant(page)
    const more = history.getByRole('button', { name: /更多操作/ })
    await expect(more).toHaveCSS('opacity', '1')
    await more.tap()
    await expect(history.getByRole('button', { name: '删除对话' })).toBeVisible()
  })
})
