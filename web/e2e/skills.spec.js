import { expect, test } from '@playwright/test'
import { mockWorkspace, openChat } from './fixtures/workspace.mjs'

async function mockSkills(page, { unsupported = false } = {}) {
  const items = [
    { skill: { id: 'character', name: '人物检查', enabled: true, version: 1, currentVersionId: 'v-character' }, currentVersion: { id: 'v-character', status: 'READY', metadata: { description: '检查人物行为与设定是否一致' } } },
    { skill: { id: 'outline', name: '大纲整理', enabled: false, version: 1, currentVersionId: 'v-outline' }, currentVersion: { id: 'v-outline', status: 'READY', metadata: { description: '梳理故事结构与章节节奏' } } },
  ]
  const body = item => `---\nname: ${item.skill.name}\ndescription: ${item.currentVersion.metadata.description}\n---\n\n按需检查，不读取无关章节。`
  await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { data: { id: 'mock', username: '作者' } } }))
  await page.route('**/api/v1/skills**', async route => {
    const request = route.request(), path = new URL(request.url()).pathname.replace('/api/v1', '')
    const data = value => route.fulfill({ json: { data: value } })
    if (path === '/skills/capabilities') return data({ maxRawUploadBytes: 10485760, maxFiles: 500, mode: 'CONTEXT_ONLY', scriptExecution: false })
    if (path === '/skills/references') return data({ items: items.filter(item => item.skill.enabled)
      .map(({ skill, currentVersion }) => ({ id: skill.id, name: skill.name, description: currentVersion.metadata.description })) })
    if (path === '/skills') return data({ items: items.map(item => ({
      ...item, files: [{ id: 'body', relativePath: 'SKILL.md', mime: 'text/markdown', sizeBytes: 200 }],
      currentVersion: { ...item.currentVersion, compatibility: unsupported
        ? { warnings: ['本项目不执行脚本。'], scripts: ['scripts/check.py'] } : null },
    })), nextCursor: null })
    if (path === '/skills/import') {
      const imported = { skill: { id: 'imported', name: '表达润色', enabled: false, version: 1, currentVersionId: 'v-imported' }, currentVersion: { id: 'v-imported', status: 'READY', metadata: { description: '调整文字表达' } } }
      items.push(imported)
      return data({ id: 'upload', skillId: 'imported', versionId: 'v-imported', status: 'READY' })
    }
    const item = items.find(item => path.startsWith(`/skills/${item.skill.id}`))
    if (!item) return route.fulfill({ status: 404, json: { code: 'RESOURCE_NOT_FOUND' } })
    if (path.endsWith('/files/body')) return route.fulfill({ contentType: 'text/markdown', body: body(item) })
    if (path.endsWith('/versions')) return data({ items: [{ ...item.currentVersion, createdAt: '2026-10-12T00:00:00Z' }], nextCursor: null })
    if (request.method() === 'PATCH') { Object.assign(item.skill, request.postDataJSON()); item.skill.version++; return data(item.skill) }
    return data(item)
  })
  return items
}

for (const mobile of [false, true]) {
  test(`settings manages Skills and changes are visible to a restored conversation on ${mobile ? 'mobile' : 'desktop'}`, async ({ page }) => {
    if (mobile) await page.setViewportSize({ width: 390, height: 844 })
    await mockWorkspace(page, { history: false })
    await mockSkills(page)
    await page.goto('/projects/p/chapters/c')
    const editor = page.getByRole('textbox', { name: '章节正文', exact: true }), input = page.getByRole('textbox', { name: '对话消息' })
    await expect(editor).toBeVisible()
    await openChat(page, null)
    await input.fill('未发送的消息')
    const writing = page.url()
    await page.goto('/settings')
    const settings = page.getByRole('main', { name: '设置', exact: true })
    if (mobile) await settings.getByRole('link', { name: 'Skill', exact: true }).click()
    const title = settings.getByRole('heading', { level: 1, name: mobile ? 'Skill' : '设置', exact: true })
    await expect(title).toBeVisible()
    const backBox = await settings.locator('header').getByRole('link').boundingBox()
    const titleBox = await title.boundingBox()
    expect(backBox.x + backBox.width).toBeLessThanOrEqual(titleBox.x)
    if (mobile) await expect(settings.getByRole('heading', { name: 'Skill', exact: true })).toHaveCount(1)
    else await expect(settings.locator('header .brand')).toHaveText('墨界 Mojie')
    await expect(settings.getByRole('button', { name: /人物检查/ })).toBeVisible()
    await settings.getByRole('button', { name: /人物检查/ }).click()
    await expect(settings.getByText('按需检查，不读取无关章节。')).toBeVisible()
    await expect(settings.getByRole('checkbox')).toHaveCount(0)
    expect(await settings.evaluate(element => element.scrollWidth <= element.clientWidth + 1)).toBe(true)
    await page.screenshot({ path: `test-results/skill-settings-${mobile ? 'mobile' : 'desktop'}.png` })
    const toggle = settings.getByRole('switch', { name: '启用 人物检查' })
    await expect(toggle).toBeChecked()
    await toggle.click()
    await expect(toggle).not.toBeChecked()
    await page.goto(writing)
    await expect(input).toHaveValue('未发送的消息')
    await page.getByRole('button', { name: '引用 Skill', exact: true }).click()
    await expect(page.getByRole('dialog', { name: '引用 Skill' }).getByRole('button', { name: '引用 人物检查' })).toHaveCount(0)
    await page.keyboard.press('Escape')
    await expect(page.getByRole('dialog')).toHaveCount(0)
  })
}

test('dollar completion sends stable references and the next task has no sticky Skill choice', async ({ page }) => {
  const state = await mockWorkspace(page, { history: false })
  await mockSkills(page)
  await page.goto('/projects/p/chapters/c')
  await openChat(page, null)
  const input = page.getByRole('textbox', { name: '对话消息' })
  await input.fill('使用 $人物')
  await expect(page.getByRole('listbox', { name: 'Skill 引用建议' })).toBeVisible()
  await input.press('Enter')
  await expect(input).toHaveValue('使用 $人物检查 ')
  expect(state.writes).toHaveLength(0)
  await input.press('End')
  await input.press('Enter')
  await expect.poll(() => state.writes.length).toBe(1)
  expect(state.writes[0].skillMentions).toEqual([{ skillId: 'character', name: '人物检查' }])
  await expect(input).toHaveValue('')
  // Finish the fixture's asynchronous task before submitting the next message.
  const conversation = state.conversations[0], job = state.replyJobs[0]
  job.status = 'SUCCEEDED'; conversation.activeReplyJobId = null
  state.messages[conversation.id].push({ id: 'answer', role: 'ASSISTANT', content: '已检查', seq: ++conversation.lastSeq, replyJobId: job.id, status: 'SUCCEEDED' })
  await input.fill('讨论故事节奏')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect.poll(() => state.writes.length).toBe(2)
  expect(state.writes[1].skillMentions).toEqual([])
})

test('home settings imports a Skill and exposes it for management', async ({ page }) => {
  await page.route('**/api/v1/system/maintenance', route => route.fulfill({ json: { data: { active: false } } }))
  await page.route('**/api/v1/projects?**', route => route.fulfill({ json: { data: { items: [], nextCursor: null } } }))
  await mockSkills(page)
  await page.goto('/')
  await page.getByRole('link', { name: '设置', exact: true }).click()
  const settings = page.getByRole('main', { name: '设置', exact: true })
  await expect(settings.getByRole('link', { name: '返回作品列表', exact: true })).toHaveAttribute('href', '/')
  await settings.getByRole('button', { name: '导入 Skill' }).click()
  await settings.getByLabel('导入 Markdown / ZIP', { exact: true }).setInputFiles({ name: 'SKILL.md', mimeType: 'text/markdown', buffer: Buffer.from('---\nname: 表达润色\ndescription: 调整文字表达\n---\n润色文字。') })
  await expect(settings.getByRole('heading', { name: '表达润色', exact: true })).toBeVisible()
  const toggle = settings.getByRole('switch', { name: '启用 表达润色' })
  await expect(toggle).not.toBeChecked()
  await toggle.click()
  await expect(toggle).toBeChecked()
  await settings.getByRole('link', { name: '返回 Skill 列表' }).click()
  await settings.getByRole('searchbox', { name: '搜索 Skill' }).fill('表达')
  await expect(settings.getByRole('switch')).toHaveCount(1)
})

for (const mobile of [false, true]) {
  const size = mobile ? 'mobile' : 'desktop'
  test(`empty Skill library keeps filters and offers a single import on ${size}`, async ({ page }) => {
    if (mobile) await page.setViewportSize({ width: 390, height: 844 })
    await mockWorkspace(page)
    const items = await mockSkills(page)
    items.length = 0
    await page.goto('/settings/skills')
    const filters = page.getByRole('group', { name: 'Skill 状态' })
    await expect(filters.getByRole('button')).toHaveText(['全部0', '已启用0', '已停用0'])
    await expect(page.getByRole('searchbox')).toHaveCount(0)
    await expect(page.getByText(/导入限制|如何创建 Skill/)).toHaveCount(0)
    await page.screenshot({ path: `test-results/skill-empty-${size}.png` })
    await filters.getByRole('button', { name: /已停用/ }).click()
    await expect(page.getByText('还没有已停用的 Skill')).toBeVisible()
    const add = page.getByRole('button', { name: '导入 Skill', exact: true })
    await add.click()
    const dialog = page.getByRole('dialog', { name: '导入 Skill' })
    await expect(dialog).toContainText('10 MiB')
    await expect(dialog).toContainText('500 个文件')
    await page.screenshot({ path: `test-results/skill-import-${size}.png` })
    await page.keyboard.press('Escape')
    await expect(add).toBeFocused()
  })

  test(`inline Skill details restore filters and guard edits on ${size}`, async ({ page }) => {
    if (mobile) await page.setViewportSize({ width: 390, height: 844 })
    await mockWorkspace(page)
    await mockSkills(page, { unsupported: true })
    await page.goto('/settings/skills')
    const search = page.getByRole('searchbox', { name: '搜索 Skill' })
    await expect(search).toBeVisible()
    await page.screenshot({ path: `test-results/skill-list-${size}.png` })
    const toggle = page.getByRole('switch', { name: '启用 大纲整理' })
    await toggle.click()
    await expect(toggle).toBeChecked()
    const filter = page.getByRole('button', { name: /已启用 2/ })
    await filter.click()
    await search.fill('设定')
    const opener = page.getByRole('button', { name: /人物检查/ })
    await opener.click()
    await expect(page).toHaveURL(/settings\/skills\?skill=character$/)
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await expect(page.getByRole('note')).toContainText('scripts/check.py')
    await expect(search).toHaveCount(0)
    if (!mobile) await expect(page.getByRole('navigation', { name: '设置分类' })).toBeVisible()
    await page.getByRole('button', { name: '文件', exact: true }).click()
    await expect(page.getByRole('link', { name: '导出完整 ZIP' })).toHaveAttribute('href', /v-character\/export$/)
    await page.getByRole('button', { name: /SKILL.md/ }).click()
    await expect(page.getByRole('button', { name: '编辑文件' })).toBeVisible()
    await page.getByRole('button', { name: '版本历史' }).click()
    await page.getByRole('button', { name: /当前版本/ }).click()
    await page.getByRole('button', { name: '编辑指导' }).click()
    const editor = page.getByLabel('Skill 文件内容')
    await editor.fill('尚未保存的 Skill 编辑')
    page.once('dialog', dialog => dialog.dismiss())
    await page.goBack()
    await expect(page).toHaveURL(/skill=character$/)
    await expect(editor).toHaveValue('尚未保存的 Skill 编辑')
    page.once('dialog', dialog => dialog.accept())
    await page.getByRole('link', { name: mobile ? 'Skill' : '返回 Skill 列表', exact: true }).click()
    await expect(search).toHaveValue('设定')
    await expect(filter).toHaveAttribute('aria-pressed', 'true')
    await expect(opener).toBeFocused()
    await page.goForward()
    await expect(page.getByText('按需检查，不读取无关章节。')).toBeVisible()
    await page.reload()
    await expect(page.getByText('按需检查，不读取无关章节。')).toBeVisible()
  })
}

test('returning from a Skill restores a long list at the same position', async ({ page }) => {
  await mockWorkspace(page)
  const items = await mockSkills(page)
  for (let i = 0; i < 20; i++) items.unshift({
    skill: { id: 'test-' + i, name: '测试 ' + i, enabled: false },
    currentVersion: { metadata: { description: '写作方法' } },
  })
  await page.goto('/settings/skills')
  const settings = page.getByRole('main', { name: '设置' })
  const open = page.getByRole('button', { name: /人物检查/ })
  await open.scrollIntoViewIfNeeded()
  const scroll = () => settings.evaluate(el => el.scrollTop)
  const offset = await scroll()
  expect(offset).toBeGreaterThan(0)
  await open.click()
  await expect(page.getByRole('button', { name: '编辑指导' })).toBeVisible()
  expect(await scroll()).toBe(0)
  await page.goBack()
  await expect(open).toBeFocused()
  await expect.poll(scroll).toBe(offset)
})
