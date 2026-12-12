import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Icon } from '../../shared/ui/Icon.jsx'

function selectedPassage(area) {
  const selection = window.getSelection()
  if (!selection?.rangeCount || selection.isCollapsed) return null
  const range = selection.getRangeAt(0)
  const node = range.commonAncestorContainer
  const element = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement
  const body = element?.closest('.userContent, .conversationMarkdown')
  if (!body || !area.contains(body)) return null
  const text = selection.toString()
  if (!text.trim()) return null

  // Anchor at the moving end, including when dragging backwards across several lines.
  const end = document.createRange()
  end.setStart(selection.focusNode, selection.focusOffset)
  end.collapse(true)
  const anchor = end.getClientRects()[0] || range.getBoundingClientRect()
  const bounds = area.getBoundingClientRect()
  if (anchor.bottom <= bounds.top || anchor.top >= bounds.bottom) return null
  return { quote: { author: body.matches('.userContent') ? '你' : '写作助手', text }, anchor, bounds }
}

export function ConversationQuoteAction({ messagesArea, onAdd }) {
  const [passage, setPassage] = useState(null)
  const button = useRef(null)
  useEffect(() => {
    const area = messagesArea.current
    let dragging = false
    function read() {
      if (!dragging) setPassage(selectedPassage(area))
    }
    function start(event) {
      if (button.current?.contains(event.target)) return
      dragging = area.contains(event.target)
      setPassage(null)
    }
    function finish() {
      if (!dragging) return
      dragging = false
      read()
    }
    function dismiss(event) {
      if (event.key === 'Escape') setPassage(null)
    }
    document.addEventListener('selectionchange', read)
    document.addEventListener('pointerdown', start)
    document.addEventListener('pointerup', finish)
    document.addEventListener('pointercancel', finish)
    document.addEventListener('keydown', dismiss)
    area.addEventListener('scroll', read, true)
    const observer = globalThis.ResizeObserver && new ResizeObserver(read)
    observer?.observe(area)
    return () => {
      document.removeEventListener('selectionchange', read)
      document.removeEventListener('pointerdown', start)
      document.removeEventListener('pointerup', finish)
      document.removeEventListener('pointercancel', finish)
      document.removeEventListener('keydown', dismiss)
      area.removeEventListener('scroll', read, true)
      observer?.disconnect()
    }
  }, [messagesArea])
  useLayoutEffect(() => {
    if (!passage) return
    const { anchor, bounds } = passage
    const el = button.current
    const gap = 8
    const centeredLeft = Math.min(anchor.left - el.offsetWidth / 2, bounds.right - gap - el.offsetWidth)
    const left = Math.max(bounds.left + gap, centeredLeft - 16)
    const above = anchor.top - gap - el.offsetHeight
    el.style.setProperty('--quote-left', left + 'px')
    el.style.setProperty('--quote-top', (above >= bounds.top ? above : anchor.bottom + gap) + 'px')
  }, [passage])
  if (!passage) return null
  return <button type="button" className="conversationQuoteAction" ref={button}
    onPointerDown={event => event.preventDefault()} onClick={() => {
      window.getSelection()?.removeAllRanges()
      onAdd(passage.quote)
      setPassage(null)
    }}><Icon name="plus" size={15} />添加到对话</button>
}
