import { expect, test } from '@playwright/test'
import { mockWorkspace, showAssistant } from './fixtures/workspace.mjs'

for (const width of [1280, 390]) {
  test(`pending counts lead to the source conversation at ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 844 })
    const state = await mockWorkspace(page)
    Object.assign(state.conversations[0], {
      title: '很早的情节检查', pendingProposalCount: 2, conflictedProposalCount: 1, updatedAt: '2026-01-03T00:00:00Z',
    })
    state.conversations.push({ id: 'empty', title: '日常讨论', updatedAt: state.conversations[0].updatedAt })
    const aggregateRequests = []
    page.on('request', request => {
      if (request.url().includes('/projects/p/edit-proposals')) aggregateRequests.push(request.url())
    })
    await page.goto('/projects/p?proposals=pending')
    const history = await showAssistant(page)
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
    await expect(page.locator('.assistantAnswer')).toContainText(state.replyJobs[0].analysis)
    expect(aggregateRequests).toEqual([])
  })
}
