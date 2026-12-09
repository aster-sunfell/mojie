import React, { useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { RouteLink } from '../../shared/ui/RouteLink.jsx'

export function ComposerModel({ capabilities, navigate, visible }) {
  const [open, setOpen] = useState(false), [provider, setProvider] = useState(null)
  const root = useRef(null), trigger = useRef(null)
  useEffect(() => { if (!visible) setOpen(false) }, [visible])
  useEffect(() => {
    if (!open) return
    let alive = true
    setProvider(null)
    api('/providers').then(data => {
      if (alive) setProvider(data.items.find(item => item.isDefault)?.name || '默认供应商')
    }).catch(() => { if (alive) setProvider('供应商信息暂不可用') })
    const outside = event => { if (!root.current?.contains(event.target)) setOpen(false) }
    document.addEventListener('pointerdown', outside)
    return () => { alive = false; document.removeEventListener('pointerdown', outside) }
  }, [open, capabilities])
  if (capabilities?.agentConfigured === false) return <RouteLink className="composerModelButton" href="/settings/providers" onNavigate={navigate}>
    <Icon name="server" size={15} />配置模型供应商</RouteLink>
  const model = capabilities?.modelId || '默认模型'
  return <div ref={root} className="composerModel" onBlur={event => {
    if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false)
  }} onKeyDown={event => {
    if (event.key === 'Escape' && open) { setOpen(false); trigger.current.focus(); event.stopPropagation() }
  }}>
    <button ref={trigger} type="button" className="composerModelButton" aria-expanded={open} onClick={() => setOpen(!open)}>
      <Icon name="server" size={15} /><span>{model}</span><Icon name="chevronDown" size={13} />
    </button>
    {open && <div className="composerModelMenu"><small>{provider || '正在读取供应商…'}</small><strong>{model}</strong>
      <RouteLink href="/settings/providers" onNavigate={path => { setOpen(false); navigate(path) }}>管理模型供应商</RouteLink>
    </div>}
  </div>
}
