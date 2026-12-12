export function conversationTitle(item) {
  const title = item.title?.trim()
  if (title && !(title === '新对话' && item.lastSeq > 0 && item.titleSource === 'TEMPORARY')) return title
  return item.lastSeq === 0 ? '新对话' : '历史对话'
}
