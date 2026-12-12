import React, { useEffect, useRef, useState } from 'react'
import { BackLink } from '../../shared/ui/BackLink.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Tooltip } from '../../shared/ui/Tooltip.jsx'
import { ProposalCountIcon } from '../proposals/ProposalCountIcon.jsx'
import { ChapterSidebar } from './ChapterSidebar.jsx'
import { ConversationHistory } from '../conversation/ConversationHistory.jsx'
import { SettingList } from '../settings/SettingList.jsx'

const sections = [['chapters', '章节目录', 'chapters'], ['assistant', '写作助手', 'message'], ['settings', '作品设定', 'book']]
const clamp = width => Math.min(360, Math.max(180, width))

export function useWorkspaceNavigation(key, overlay, compact, mobile, current, disabled) {
  const [preference, setPreference] = useState(() => localStorage.getItem(key + ':section'))
  const [floating, setFloating] = useState(null)
  const [width, setWidth] = useState(() => clamp(Number(localStorage.getItem(key + ':width')) || 260))
  const tool = overlay ? floating : preference === 'closed' ? null : preference || (compact ? null : 'chapters')
  const last = useRef(localStorage.getItem(key + ':last') || 'chapters')
  const gesture = useRef(null)
  function select(name) {
    if (overlay) setFloating(name)
    else {
      if (name) { last.current = name; localStorage.setItem(key + ':last', name) }
      setPreference(name || 'closed')
      localStorage.setItem(key + ':section', name || 'closed')
    }
  }
  function resize(value) {
    setWidth(clamp(value))
    localStorage.setItem(key + ':width', clamp(value))
  }
  useEffect(() => { setFloating(null) }, [overlay, mobile, disabled])
  useEffect(() => {
    if (disabled) return
    function shortcut(e) {
      if (e.defaultPrevented || e.isComposing || document.querySelector('[aria-modal="true"]:not(.workspaceNav),dialog[open]')) return
      if (e.key === 'Escape' && tool && overlay) {
        e.preventDefault()
        setFloating(null)
      } else if ((e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === 'b'
        && !e.target.closest?.('input, textarea, [contenteditable=true]')) {
        e.preventDefault()
        select(tool ? null : mobile ? current : last.current)
      }
    }
    window.addEventListener('keydown', shortcut)
    return () => window.removeEventListener('keydown', shortcut)
  })
  const drawerOpen = mobile && !!tool
  useEffect(() => {
    if (!drawerOpen) return
    document.querySelector('.workRail [aria-expanded=true]')?.focus({ preventScroll: true })
    return () => document.getElementById('workspace-menu')?.focus({ preventScroll: true })
  }, [drawerOpen])
  const swipe = mobile ? {
    onTouchStart(e) {
      gesture.current = e.touches.length === 1 && !e.target.closest('input,textarea,[role=dialog]:not(.workspaceNav)') ? e.touches[0] : null
    },
    onTouchEnd(e) {
      const from = gesture.current, to = e.changedTouches[0]
      gesture.current = null
      if (!from || !to || Math.abs(to.clientY - from.clientY) > 45) return
      if (tool && to.clientX - from.clientX < -70) select(null)
      else if (!tool && from.clientX < 24 && to.clientX - from.clientX > 70) select(current)
    },
  } : {}
  return { tool, select, width, resize, swipe, closeOverlay: () => setFloating(null) }
}

export function WorkspaceNavigation({ nav, mobile, overlay, count, project, onLeave, onSettings, chapters, history, settings }) {
  const { tool, select, width, resize } = nav
  const { onAdd, ...settingList } = settings
  const [visited, setVisited] = useState([])
  useEffect(() => {
    if (tool && !visited.includes(tool)) setVisited(previous => [...previous, tool])
  }, [tool, visited])
  const mounted = id => tool === id || visited.includes(id)
  function close() {
    select(null)
    if (!mobile) document.getElementById('work-tool-' + tool)?.focus()
  }
  function keys(e) {
    if (e.defaultPrevented || e.target.closest('[role=dialog]:not(.workspaceNav)')) return
    if (e.key === 'Escape' && tool) { e.preventDefault(); close() }
    if (mobile && e.key === 'Tab') {
      const buttons = [...e.currentTarget.querySelectorAll('button:enabled,a[href],input,select')].filter(el => el.offsetWidth)
      const first = buttons[0], last = buttons.at(-1)
      if (e.shiftKey && e.target === first || !e.shiftKey && e.target === last) {
        e.preventDefault(); (e.shiftKey ? last : first)?.focus()
      }
    }
  }
  return <>
    {overlay && tool && <div className="navigationShade" onClick={close} />}
    <div className="workspaceNav" id="workspace-navigation" role={mobile && tool ? 'dialog' : undefined}
      aria-modal={mobile && tool || undefined} aria-label={mobile ? '作品导航' : undefined} inert={mobile && !tool} onKeyDown={keys}>
      <nav className="workRail" aria-label="作品工具">
        <Tooltip label="返回作品列表"><BackLink href="/" aria-label="返回作品列表" onNavigate={onLeave} /></Tooltip>
        {sections.map(([id, label, icon]) => {
          const pending = id === 'assistant' && tool !== id ? count : 0
          const description = pending ? `本作品有 ${pending} 份待处理建议` : undefined
          return <Tooltip key={id} className="railItem" label={description || label}>
            <button id={'work-tool-' + id} className="railButton" aria-label={label} aria-description={description}
              aria-expanded={tool === id} aria-controls={'panel-nav-' + id} onClick={() => select(tool === id ? null : id)}>
              {id === 'assistant' ? <ProposalCountIcon count={pending} size={20} /> : <Icon name={icon} size={20} />}
            </button>
          </Tooltip>
        })}
        <Tooltip label="应用设置" className="railSettings"><button className="railButton appSettingsButton" aria-label="应用设置"
          onClick={onSettings}><Icon name="settings" size={20} /></button></Tooltip>
      </nav>
      <div className="workToolSlot" inert={!tool} aria-hidden={!tool}>
        <div className="workToolPanel">
          <header className="workspaceTitle"><h1 title={project?.title}>{project?.title || '加载中…'}</h1>
            {mobile && <button className="assistantIconButton" aria-label="关闭作品导航" onClick={close}><Icon name="close" /></button>}
          </header>
          <nav id="panel-nav-chapters" hidden={tool !== 'chapters'} aria-label="章节导航">
            <ChapterSidebar {...chapters} onLeave={onLeave} />
          </nav>
          <aside id="panel-nav-assistant" hidden={tool !== 'assistant'} aria-label="对话导航">
            {mounted('assistant') && <ConversationHistory {...history} visible={tool === 'assistant'} />}
          </aside>
          <aside id="panel-nav-settings" hidden={tool !== 'settings'} aria-label="作品设定导航">
            <header className="toolPanelHeading"><h2>作品设定</h2>
              <button className="assistantIconButton" aria-label="新增设定" onClick={onAdd} disabled={settings.disabled}><Icon name="plus" /></button>
            </header>
            {mounted('settings') && <SettingList {...settingList} />}
          </aside>
          {!overlay && <div className="navResize" role="separator" aria-label="侧栏宽度" aria-orientation="vertical" tabIndex={0}
            aria-valuenow={width} aria-valuemin={180} aria-valuemax={360}
            onKeyDown={e => {
              if (!['ArrowLeft', 'ArrowRight'].includes(e.key)) return
              e.preventDefault(); resize(width + (e.key === 'ArrowLeft' ? -10 : 10))
            }}
            onPointerDown={e => { e.currentTarget.setPointerCapture(e.pointerId) }}
            onPointerMove={e => {
              if (e.currentTarget.hasPointerCapture(e.pointerId)) resize(e.clientX - e.currentTarget.parentElement.getBoundingClientRect().left)
            }} onDoubleClick={() => resize(260)} />}
        </div>
      </div>
    </div>
  </>
}
