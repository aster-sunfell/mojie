export async function mockWorkspace(page, { history = true,
  analysis = '已核对人物设定和前文章节。林舟的行动与已知经历相符，暂未发现明显矛盾。', saveFailure = false } = {}) {
  const chapters = [
    { id: 'c', title: '第一章 · 雨夜', chapterOrder: 1, version: 3, content: ('林舟推开窗，看见雨落在街道上。\n\n').repeat(40) },
    { id: 'c2', title: '第二章 · 故人', chapterOrder: 2, version: 1, content: '次日，林舟与故人在桥边重逢。' },
  ]
  const conversations = history ? [{ id: 'd', title: '雨夜章节讨论', lastSeq: 2, version: 1 }] : []
  const replyJobs = history ? [{ id: 'old', status: 'SUCCEEDED', targetChapterId: 'c', taskType: 'CHAPTER_REVIEW', baseVersion: 3,
    instruction: '检查人物设定与前文是否矛盾。', analysis, lastEventSeq: 1, activities: [], proposals: [] }] : []
  const messages = history ? { d: [{ id: 'u-old', role: 'USER', content: replyJobs[0].instruction, seq: 1, replyJobId: 'old', status: 'SUCCEEDED' },
    { id: 'a-old', role: 'ASSISTANT', content: analysis, seq: 2, replyJobId: 'old', status: 'SUCCEEDED' }] } : {}
  const writes = [], saves = [], cancelled = [], creates = []
  if (history) await page.addInitScript(() => { if (!localStorage.getItem('mojie:mock:conversation:p')) localStorage.setItem('mojie:mock:conversation:p', 'd') })
  await page.route('**/api/v1/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname.replace('/api/v1', '')
    const data = value => route.fulfill({ json: { data: value } })
    if (path === '/auth/me') return data({ id: 'mock', username: '作者' })
    if (path === '/system/maintenance') return data({ active: false })
    if (path === '/projects/p') return data({ id: 'p', title: '林舟演示' })
    if (path === '/projects/p/edit-proposals/summary') {
      const conversationCounts = {}
      let pendingCount = 0, conflictedCount = 0
      for (const item of conversations) {
        const pending = item.pendingProposalCount ?? 0, conflicted = item.conflictedProposalCount ?? 0
        pendingCount += pending
        conflictedCount += conflicted
        if (pending + conflicted) conversationCounts[item.id] = pending + conflicted
      }
      return data({ pendingCount, conflictedCount, conversationCounts })
    }
    if (path === '/projects/p/chapters') return data({ items: chapters, nextCursor: null })
    if (path === '/system/capabilities') return data({ agentConfigured: true, modelMetadataAvailable: true })
    if (path === '/skills/references') return data({ items: [], nextCursor: null })
    const chapter = chapters.find(item => path === `/chapters/${item.id}` || path === `/chapters/${item.id}/content`)
    if (chapter) {
      if (request.method() === 'PUT') {
        const body = request.postDataJSON(); saves.push(body)
        if (saveFailure) return route.fulfill({ status: 409, json: { code: 'VERSION_CONFLICT' } })
        chapter.content = body.content; chapter.version++
      }
      return data(chapter)
    }
    if (path === '/projects/p/conversations') {
      if (request.method() === 'POST') {
        const id = `d${conversations.length + 1}`, c = { id, title: '新对话', lastSeq: 0, version: 1 }
        conversations.push(c); messages[id] = []; creates.push(id); return data(c)
      }
      return data({ items: conversations, nextCursor: null })
    }
    const c = conversations.find(c => path.startsWith(`/conversations/${c.id}`))
    if (c) {
      if (path === `/conversations/${c.id}`) {
        if (request.method() === 'PATCH') { Object.assign(c, request.postDataJSON()); c.version++ }
        return data(c)
      }
      if (path.endsWith('/messages')) {
        if (request.method() === 'POST') {
          const body = request.postDataJSON(); writes.push(body)
          const job = { id: `active-${writes.length}`, status: 'RUNNING',
            instruction: body.content, lastEventSeq: 1, activities: [], proposals: [] }
          replyJobs.push(job); c.activeReplyJobId = job.id
          messages[c.id].push({ id: `u-${job.id}`, role: 'USER', content: body.content, seq: ++c.lastSeq, replyJobId: job.id, status: 'RUNNING' })
          return data({ messageId: `u-${job.id}`, replyJobId: job.id, conversationSeq: c.lastSeq })
        }
        return data({ items: messages[c.id], nextCursor: null })
      }
    }
    if (path === '/conversation-reply-jobs') return data({ items: replyJobs, nextCursor: null })
    if (path.endsWith('/events')) return route.abort()
    if (path.endsWith('/resources')) return data({ skills: [] })
    const job = replyJobs.find(item => path === `/conversation-reply-jobs/${item.id}` || path === `/conversation-reply-jobs/${item.id}/cancel`)
    if (job) {
      if (path.endsWith('/cancel')) { cancelled.push(job.id); job.cancelRequested = true }
      return data(job)
    }
    return route.fulfill({ status: 404, json: { message: `Unexpected request ${path}` } })
  })
  return { writes, saves, cancelled, creates, chapters, conversations, replyJobs, messages }
}

export async function showAssistant(page) {
  const menu = page.getByRole('button', { name: '作品导航', exact: true })
  if (await menu.isVisible()) await menu.click()
  const button = page.getByRole('button', { name: '写作助手', exact: true })
  if (await button.getAttribute('aria-expanded') !== 'true') await button.click()
  return page.getByRole('complementary', { name: '对话导航' })
}

export async function openChat(page, title = '雨夜章节讨论') {
  if (title) {
    const tab = page.getByRole('tab', { name: title, exact: true })
    if (await tab.count()) return tab.click()
  }
  const sidebar = await showAssistant(page)
  await sidebar.getByRole('button', { name: title ? '打开对话：' + title : '新对话', exact: true }).click()
}
