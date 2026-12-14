import React, { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { activeSkillQuery, mentionsFromText, removeSkillMention, skillToken } from '../skills/mentions.js'
import { draftContent, useConversation } from './useConversation.js'
import { cp } from '../../shared/utils/text.js'
import { ConversationQuoteAction } from './ConversationQuoteAction.jsx'
import { conversationTitle } from './conversationTitle.js'
import { ConversationTurn } from './ConversationTurn.jsx'
import { ConversationSkills } from './ConversationSkills.jsx'
import { ComposerModel } from './ComposerModel.jsx'
import { ContextMeter } from './ContextMeter.jsx'
import { ConversationProposals, proposalsForReplyJob } from './ConversationProposals.jsx'
import './conversation.css'

export function ConversationPanel({ projectId, capabilities, chapters, initialId, draftKey, storageKey, mountKey, onCreated, onInfo, navigate,
  projectBusy, reviewInfo, proposalStatuses, onOpenProposal, onActivityChange, skillRevision, visible }) {
  const chat = useConversation({ projectId, capabilities, initialId, draftKey, storageKey, projectBusy, onActivityChange, onCreated })
  const [skillPicker, setSkillPicker] = useState(false)
  const status = chat.replyJobActive ? chat.cancelRequested ? '正在停止…' : chat.connection === 'reconnecting' ? '连接中断，正在重连并查询状态…' : '正在处理…'
    : ''
  const reportedTitle = useRef(null)
  useEffect(() => {
    const title = chat.conversation && conversationTitle(chat.conversation)
    onInfo(mountKey, title === reportedTitle.current ? null : title, chat.busy, false, status)
    reportedTitle.current = title
  }, [mountKey, chat.conversation, chat.busy, status, onInfo])
  const [skills, setSkills] = useState([]), [skillError, setSkillError] = useState('')
  const [unseen, setUnseen] = useState(false)
  const [inputFocused, setInputFocused] = useState(false)
  const ready = !chat.loading && (!chat.id || Boolean(chat.conversation))
  const showWelcome = ready && !chat.replyJobActive && chat.messages.length === 0
  const messagesArea = useRef(null), textarea = useRef(null), composing = useRef(false)
  const atBottom = useRef(true), lastMessage = useRef(null), readingPositions = useRef({}), restoreReading = useRef(true)
  const chapterNames = Object.fromEntries(chapters.map(c => [c.id, c.title]))
  const suggestionId = useId()
  const skillRequest = useRef(0)
  const loadSkills = useCallback(async () => {
    const request = ++skillRequest.current
    try {
      const { items } = await api('/skills/references')
      if (request === skillRequest.current) { setSkills(items); setSkillError('') }
    } catch (e) { if (request === skillRequest.current) setSkillError(readableError(e)) }
  }, [])
  useEffect(() => { loadSkills(); return () => { skillRequest.current++ } }, [loadSkills, skillRevision])
  const [skillQuery, setSkillQuery] = useState(null), [suggestionIndex, setSuggestionIndex] = useState(0)
  useEffect(() => { setSkillQuery(null); setSkillPicker(false) }, [chat.id])
  const mentions = mentionsFromText(chat.draft.input, skills, chat.draft.mentions)
  const suggestions = skills.filter(item => `${item.name} ${item.description || ''}`.toLocaleLowerCase().includes((skillQuery?.query || '').toLocaleLowerCase()))
  function updateInput(value, cursor) {
    chat.updateDraft({ input: value, mentions: mentionsFromText(value, skills, chat.draft.mentions) })
    setSkillQuery(activeSkillQuery(value, cursor)); setSuggestionIndex(0)
  }
  function referenceSkill(item) {
    const input = textarea.current, value = chat.draft.input
    const query = skillQuery || activeSkillQuery(value, input.selectionStart)
    const start = query?.start ?? input.selectionStart, end = query?.end ?? input.selectionEnd
    const token = skillToken(item.name)
    const prefix = start > 0 && !/\s$/.test(value.slice(0, start)) ? ' ' : ''
    const inserted = `${prefix}${token} `
    const next = value.slice(0, start) + inserted + value.slice(end)
    chat.updateDraft({ input: next, mentions: mentionsFromText(next, skills, [...mentions, { skillId: item.id, name: item.name }]) })
    setSkillPicker(false); setSkillQuery(null)
    requestAnimationFrame(() => { input.focus(); input.setSelectionRange(start + inserted.length, start + inserted.length) })
  }
  const fitInput = useCallback(() => {
    const element = textarea.current
    element.style.height = 'auto'
    element.style.height = `${Math.min(120, Math.max(24, element.scrollHeight))}px`
  }, [])
  useLayoutEffect(() => {
    if (visible) fitInput()
  }, [chat.draft.input, showWelcome, visible, fitInput])
  useEffect(() => {
    if (!visible || !globalThis.ResizeObserver) return
    let width = textarea.current.clientWidth, frame
    const observer = new ResizeObserver(([entry]) => {
      if (width === entry.target.clientWidth) return
      width = entry.target.clientWidth
      cancelAnimationFrame(frame)
      frame = requestAnimationFrame(fitInput)
    })
    observer.observe(textarea.current)
    return () => { observer.disconnect(); cancelAnimationFrame(frame) }
  }, [visible, fitInput])
  const scrollToBottom = useCallback(() => {
    const area = messagesArea.current
    if (area) area.scrollTop = area.scrollHeight
    atBottom.current = true; setUnseen(false)
  }, [])
  useLayoutEffect(() => {
    if (!visible) { restoreReading.current = true; return }
    if (!chat.loading && restoreReading.current) {
      const saved = readingPositions.current[chat.id]
      atBottom.current = saved?.bottom ?? true
      if (atBottom.current) scrollToBottom()
      else if (messagesArea.current) messagesArea.current.scrollTop = saved.top
      restoreReading.current = false
    }
    const key = chat.messages.at(-1)?.id
    if (key && lastMessage.current !== key) {
      if (atBottom.current) scrollToBottom()
      else setUnseen(true)
    }
    lastMessage.current = key
  }, [chat.messages, chat.loading, chat.id, visible, scrollToBottom])
  useEffect(() => {
    if (!visible || !globalThis.ResizeObserver) return
    const observer = new ResizeObserver(() => { if (atBottom.current) scrollToBottom() })
    observer.observe(messagesArea.current.firstElementChild)
    return () => observer.disconnect()
  }, [visible, scrollToBottom])
  useEffect(() => { lastMessage.current = null; setUnseen(false) }, [chat.id])
  const content = draftContent(chat.draft)
  const inputLength = cp(content)
  const canSend = ready && !chat.busy && !chat.replyJobActive && !chat.unavailableReason && !projectBusy
    && Boolean(content.trim()) && inputLength <= 8000
  function send(event) {
    event.preventDefault()
    if (!canSend) return
    atBottom.current = true
    setSkillQuery(null); chat.send(mentions)
  }
  const lastUser = chat.messages.filter(m => m.role === 'USER').at(-1)
  const replies = new Map(chat.messages.filter(m => m.role === 'ASSISTANT' && m.replyJobId).map(m => [m.replyJobId, m]))
  const userReplyJobs = new Set(chat.messages.filter(m => m.role === 'USER' && m.replyJobId).map(m => m.replyJobId))
  const turns = chat.messages.filter(m => m.role === 'USER' || !userReplyJobs.has(m.replyJobId))
  const proposals = turns.flatMap((turn, index) => proposalsForReplyJob(chat.replyJobs[turn.replyJobId]).map(proposal => ({
    ...proposal, createdAt: turn.createdAt, turnNumber: index + 1,
  })))
  const skillLabel = '引用 Skill'
  const sendLabel = chat.busy ? '正在提交' : chat.replyJobActive ? chat.cancelRequested ? '正在停止' : '停止' : '发送'
  const help = (capabilities?.agentConfigured !== false && chat.unavailableReason)
    || (projectBusy && !chat.replyJobActive && '作品有任务正在执行，结束后可发送。')
    || (inputFocused && !chat.unavailableReason && 'Enter 发送 · Shift+Enter 换行')
  return <section className={showWelcome ? 'conversationPanel isEmpty' : 'conversationPanel'} aria-label="写作助手" hidden={!visible}>
    {showWelcome && <h2 className="assistantInner assistantWelcome">想聊聊作品的哪一部分？</h2>}
    <ScrollArea ref={messagesArea} className="conversationMessages" hidden={showWelcome}
      onScroll={event => {
        if (!visible) return
        const area = event.currentTarget
        atBottom.current = area.scrollHeight - area.scrollTop - area.clientHeight < 48
        readingPositions.current[chat.id] = { top: area.scrollTop, bottom: atBottom.current }
        if (atBottom.current) setUnseen(false)
      }}>
      <div className="assistantInner messageList">
        {chat.loading && <p className="muted">正在恢复对话…</p>}
        {turns.map(m => <ConversationTurn key={m.id} message={m} reply={m.role === 'USER' ? replies.get(m.replyJobId) : null} job={chat.replyJobs[m.replyJobId]}
          connection={chat.connection}
          cancelRequested={chat.cancelRequested && chat.conversation?.activeReplyJobId === m.replyJobId}
          onRetry={chat.retry} canRetry={lastUser?.id === m.id && !chat.replyJobActive && !chat.busy && !projectBusy} />)}
      </div>
      {unseen && <button className="newReplyButton" onClick={scrollToBottom}>查看新回复 ↓</button>}
    </ScrollArea>
    <form onSubmit={send} className="assistantInner conversationComposer" aria-label="写作助手输入区">
      {visible && !chat.busy && <ConversationQuoteAction key={'quote-' + chat.id} messagesArea={messagesArea} onAdd={quote => {
        chat.updateDraft({ quotes: [...chat.draft.quotes, { ...quote, id: crypto.randomUUID() }] })
        textarea.current.focus({ preventScroll: true })
      }} />}
      {proposals.length > 0 && <ConversationProposals key={'proposals-' + chat.id} proposals={proposals} chapterNames={chapterNames}
        reviewInfo={reviewInfo} statuses={proposalStatuses} onOpen={onOpenProposal} />}
      <div className="assistantInputBox">
        {chat.draft.quotes.length > 0 && <div className="conversationQuotes" role="group" aria-label="消息中的引用">
          {chat.draft.quotes.map(quote => <blockquote key={quote.id}>
            <div><strong>引用 · {quote.author}</strong>
              <button type="button" className="assistantIconButton" aria-label={`移除引用：${quote.text.slice(0, 30)}`}
                disabled={chat.busy} onClick={() => {
                  chat.updateDraft({ quotes: chat.draft.quotes.filter(item => item.id !== quote.id) })
                  textarea.current.focus()
                }}><Icon name="close" size={13} /></button></div>
            <p>{quote.text}</p>
          </blockquote>)}
        </div>}
        <textarea ref={textarea} aria-label="对话消息" rows={1} placeholder={showWelcome ? '例如，帮我看看第二章的过渡是否自然' : '告诉助手你想做什么…'}
          value={chat.draft.input} disabled={chat.busy}
          onFocus={() => setInputFocused(true)} onBlur={() => setInputFocused(false)}
          onChange={event => updateInput(event.target.value, event.target.selectionStart)}
          onSelect={event => { if (!composing.current) setSkillQuery(activeSkillQuery(event.target.value, event.target.selectionStart)) }}
          onCompositionStart={() => { composing.current = true }} onCompositionEnd={event => { composing.current = false; setSkillQuery(activeSkillQuery(event.target.value, event.target.selectionStart)) }}
          aria-expanded={Boolean(skillQuery)} aria-controls={skillQuery ? suggestionId : undefined}
          aria-activedescendant={skillQuery && suggestions.length ? `${suggestionId}-${Math.min(suggestionIndex, suggestions.length - 1)}` : undefined}
          onKeyDown={event => {
            if (skillQuery && !composing.current && !event.nativeEvent.isComposing) {
              if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); setSkillQuery(null); return }
              if (suggestions.length && ['ArrowDown', 'ArrowUp', 'Enter'].includes(event.key) && !event.shiftKey) {
                event.preventDefault()
                const index = Math.min(suggestionIndex, suggestions.length - 1)
                if (event.key === 'Enter') referenceSkill(suggestions[index])
                else setSuggestionIndex((index + (event.key === 'ArrowDown' ? 1 : -1) + suggestions.length) % suggestions.length)
                return
              }
            }
            if (event.key === 'Enter' && !event.shiftKey && !composing.current && !event.nativeEvent.isComposing && event.keyCode !== 229) send(event)
          }} />
        {skillQuery && !composing.current && <div id={suggestionId} className="skillSuggestions" role="listbox" aria-label="Skill 引用建议">
          {suggestions.map((item, index) => <button type="button" role="option" aria-selected={index === Math.min(suggestionIndex, suggestions.length - 1)}
            id={`${suggestionId}-${index}`} key={item.id} disabled={chat.busy} onMouseDown={event => event.preventDefault()} onClick={() => referenceSkill(item)}>
            <strong>{item.name}</strong><span>{item.description}</span>
          </button>)}
          {suggestions.length === 0 && <p>{skillError || '暂无匹配的 Skill，请在设置中添加并启用。'}</p>}
        </div>}
        {mentions.length > 0 && <div className="assistantSkillReferences" aria-label="消息中的 Skill 引用">{mentions.map(mention => <span key={mention.skillId}>{mention.name}
          <button type="button" aria-label={`移除 Skill 引用：${mention.name}`} disabled={chat.busy} onClick={() => {
            const value = removeSkillMention(chat.draft.input, mention.name)
            updateInput(value, value.length); setSkillQuery(null)
          }}><Icon name="close" size={12} /></button>
        </span>)}</div>}
        <div className="assistantInputTools"><div className="assistantContext">
          <ComposerModel capabilities={capabilities} navigate={navigate} visible={visible} />
          <Tooltip label={skillLabel}><button type="button" className="assistantIconButton assistantSkillButton" aria-label="引用 Skill"
            disabled={chat.busy} onClick={() => { setSkillQuery(null); setSkillPicker(true); loadSkills() }}>
            <Icon name="skill" />
          </button></Tooltip>
        </div>
          <ContextMeter projectId={projectId} chat={chat} capabilities={capabilities} visible={visible} skillRevision={skillRevision} mentions={mentions} />
          <Tooltip label={sendLabel}><button type={chat.replyJobActive ? 'button' : 'submit'} className="assistantSend" aria-label={sendLabel}
            disabled={chat.replyJobActive ? chat.cancelRequested || chat.busy : !canSend}
            onClick={chat.replyJobActive ? chat.stop : undefined}>
            <Icon name={chat.busy ? 'loading' : chat.replyJobActive ? 'stop' : 'send'} size={16} />
          </button></Tooltip>
        </div>
      </div>
      <div className="assistantHelp">
        <span>{help}</span>
        {(inputFocused || inputLength >= 6000) && <span className={inputLength > 8000 ? 'error' : ''}>{inputLength}/8000</span>}
      </div>
      {chat.error && <p className="error assistantError" role="alert">{chat.error}</p>}
    </form>
    {skillPicker && <ConversationSkills skills={skills} loadError={skillError} onReload={loadSkills} onClose={() => setSkillPicker(false)} onChoose={referenceSkill} />}
  </section>
}
