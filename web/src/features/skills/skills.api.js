import { api } from '../../shared/api/client.js'

export async function loadSkillList() {
  const items = []
  let cursor
  do {
    const page = await api(`/skills?limit=50${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ''}`)
    items.push(...page.items)
    cursor = page.nextCursor
  } while (cursor)
  return items
}

export async function waitForSkillUpload(result) {
  while (!['READY', 'FAILED'].includes(result.status)) {
    await new Promise(resolve => setTimeout(resolve, 500))
    result = await api(`/skill-uploads/${result.id}`)
  }
  if (result.status === 'FAILED') throw new Error(result.errorDetail || result.errorCode)
  return result
}

export async function uploadSkill(files, skillId) {
  const form = new FormData()
  for (const file of files) {
    form.append('files', file)
    form.append('paths', file.webkitRelativePath || (files.length === 1 && /\.md$/i.test(file.name) ? 'SKILL.md' : file.name))
  }
  const response = await fetch(`/api/v1/skills${skillId ? `/${skillId}/versions` : '/import'}`, {
    method: 'POST', headers: { 'X-Mojie-Request': '1' }, body: form,
  })
  const value = await response.json()
  if (!response.ok) throw Object.assign(new Error(value.message || '上传失败'), { code: value.code })
  return waitForSkillUpload(value.data)
}
