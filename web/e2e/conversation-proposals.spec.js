import { expect, test } from '@playwright/test'
import { mockWorkspace, showAssistant } from './fixtures/workspace.mjs'

for (const width of [1280, 390]) {
  test(`navigation icons stay centered with and without a wide badge at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 844 })
    const state = await mockWorkspace(page)
    state.conversations[0].pendingProposalCount = 120
    await page.goto('/projects/p/chapters/c')
    if (width <= 640) await page.getByRole('button', { name: '作品导航' }).click()
    const rail = page.locator('.workRail')
    const assistant = rail.getByRole('button', { name: '写作助手' })
    const badge = assistant.locator('.conversationProposalBadge')
    await expect(badge).toHaveText('99+')
    const offsets = () => rail.locator('.railItem svg').evaluateAll(icons => icons.map(icon => {
      const button = icon.closest('button').getBoundingClientRect()
      const rect = icon.getBoundingClientRect()
      return rect.x + rect.width / 2 - (button.x + button.width / 2)
    }))
    expect(await offsets()).toEqual([0, 0, 0])
    await assistant.click()
    await expect(badge).toHaveCount(0)
    await expect.poll(offsets).toEqual([0, 0, 0])
  })

  test(`pending counts lead to the source conversation at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 844 })
    const state = await mockWorkspace(page)
    Object.assign(state.conversations[0], {
      title: '很早的情节检查', pendingProposalCount: 2, conflictedProposalCount: 1, updatedAt: '2026-01-03T00:00:00Z',
    })
    state.conversations.push({ id: 'empty', title: '日常讨论', updatedAt: state.conversations[0].updatedAt })
    state.conversations.push({ id: 'other', title: '设定检查', pendingProposalCount: 1 })
    const aggregateRequests = []
    page.on('request', request => {
      if (new URL(request.url()).pathname.endsWith('/projects/p/edit-proposals')) aggregateRequests.push(request.url())
    })
    await page.goto('/projects/p?proposals=pending')
    const rail = page.getByRole('button', { name: width <= 640 ? '作品导航' : '写作助手', exact: true })
    const badge = '.conversationProposalBadge'
    async function checkPending(count, options) {
      if (width > 640) return expect(rail.locator(badge)).toHaveText(String(count), options)
      await expect(rail.locator('.menuPendingDot')).toBeVisible()
      await expect(rail.locator(badge)).toHaveCount(0)
      await expect(rail).toHaveAccessibleDescription(`本作品有 ${count} 份待处理建议`, options)
    }
    await checkPending(4)
    await rail.hover()
    await expect(page.getByRole('tooltip')).toHaveText('本作品有 4 份待处理建议')
    const history = await showAssistant(page)
    await expect(rail.locator(badge)).toHaveCount(0)
    await expect(history.getByRole('button', { name: /待处理建议/ })).toHaveCount(0)
    await expect(page.getByRole('region', { name: '待处理建议' })).toHaveCount(0)
    const archive = page.getByRole('button', { name: '打开对话：很早的情节检查' })
    const empty = page.getByRole('button', { name: '打开对话：日常讨论' })
    await expect(archive).toHaveAccessibleDescription('3 份待处理建议，其中 1 份需核对')
    await expect(archive.locator('.conversationProposalBadge')).toHaveText('3')
    await expect(empty.locator('.conversationProposalBadge')).toHaveCount(0)
    const [withBadge, withoutBadge] = await page.locator('.toolItem').evaluateAll(rows => rows.map(row => ({
      titleX: row.querySelector('.conversationRowTitle').getBoundingClientRect().left,
      timestamps: row.querySelectorAll('time').length,
      height: row.getBoundingClientRect().height,
    })))
    expect(withBadge).toEqual(withoutBadge)
    await archive.click()
    await expect(page).toHaveURL(/conversations\/d$/)
    await expect(page.locator('.assistantAnswer')).toContainText(state.replyJobs[0].answer)
    const tab = page.getByRole('tab', { name: '很早的情节检查', exact: true })
    if (width > 960) {
      await expect(tab.locator(badge)).toHaveCount(0)
      await history.getByRole('searchbox').fill('日常讨论')
      await expect(archive).toBeHidden()
      await rail.click()
    }
    await checkPending(4)
    if (width <= 640) {
      const bar = page.locator('.workTabBar')
      const title = bar.getByRole('heading', { name: '很早的情节检查' })
      await expect(title).toBeVisible()
      await expect(bar.getByRole('tab')).toHaveCount(0)
      await expect(bar.locator(badge)).toHaveCount(0)
      await expect(page.getByRole('tabpanel', { name: '很早的情节检查' })).toBeVisible()
      const text = await title.locator('.workTabTitle').boundingBox()
      expect(text.x + text.width / 2).toBeCloseTo(width / 2)
      await page.getByRole('button', { name: '管理标签' }).click()
    }
    await expect(tab).toHaveAttribute('aria-selected', 'true')
    await expect(tab.locator(badge)).toHaveCount(0)
    await expect(tab).not.toHaveAccessibleDescription(/待处理建议/)
    await page.mouse.move(0, 0)
    await tab.focus()
    await expect(page.getByRole('tooltip')).toHaveText('很早的情节检查')
    await showAssistant(page)
    await history.getByRole('button', { name: '新对话', exact: true }).click()
    if (width <= 640) await page.getByRole('button', { name: '管理标签' }).click()
    await expect(tab).toHaveAttribute('aria-selected', 'false')
    await expect(tab.locator(badge)).toHaveCount(0)
    await expect(tab).not.toHaveAccessibleDescription(/待处理建议/)
    Object.assign(state.conversations[0], { pendingProposalCount: 0, conflictedProposalCount: 0 })
    if (await rail.getAttribute('aria-expanded') === 'true') await rail.click()
    await checkPending(1, { timeout: 8000 })
    expect(aggregateRequests).toEqual([])
  })
}
