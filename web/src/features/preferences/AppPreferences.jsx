import React, { useContext, useLayoutEffect, useRef, useState } from 'react'
import { useMediaQuery } from '../../shared/useMediaQuery.js'
import { Icon } from '../../shared/ui/Icon.jsx'
import { BackLink } from '../../shared/ui/BackLink.jsx'
import { RouteLink } from '../../shared/ui/RouteLink.jsx'
import { SkillLibrary } from '../skills/SkillLibrary.jsx'
import { AccountContext } from '../account/AccountBoundary.jsx'
import { ProviderSettings } from './ProviderSettings.jsx'
import './preferences.css'

const sections = [
  { path: '/settings/skills', name: 'Skill', icon: 'skill' },
  { path: '/settings/providers', name: '模型供应商', icon: 'server' },
  { path: '/settings/account', name: '我的账户', icon: 'user' },
]

export default function AppPreferences({ path, previousPath, navigate, leaveGuard, returnPath, onReturn, onSkillsChange }) {
  const [busy, setBusy] = useState(false), [dirty, setDirty] = useState(false), [error, setError] = useState('')
  const account = useContext(AccountContext)
  const mobile = useMediaQuery('(max-width: 640px)')
  const heading = useRef(null)
  const pathname = path.split(/[?#]/)[0].replace(/\/$/, '')
  const section = sections.find(item => item.path === pathname)
  const mobileDetail = mobile && !!section
  const skillId = section?.path === '/settings/skills' && new URL(path, window.location.origin).searchParams.get('skill')
  const mobileSkill = mobile && !!skillId
  const scroll = useRef(null), listScroll = useRef(0)

  useLayoutEffect(() => {
    if (section?.path === '/settings/skills') scroll.current.scrollTop = skillId ? 0 : listScroll.current
  }, [section, skillId])

  function backToLibrary() {
    if (previousPath === '/settings/skills') window.history.back()
    else navigate('/settings/skills', { replace: true })
  }

  useLayoutEffect(() => {
    if (!section && (!mobile || pathname !== '/settings')) {
      navigate(mobile ? '/settings' : '/settings/skills', { replace: true })
    }
  }, [section, mobile, pathname, navigate])

  useLayoutEffect(() => {
    heading.current?.focus({ preventScroll: true })
    const previousTitle = document.title
    document.title = section ? `${section.name} · 设置 · 墨界` : '设置 · 墨界'
    return () => { document.title = previousTitle }
  }, [section])

  useLayoutEffect(() => {
    leaveGuard.current = () => !busy && (!dirty || window.confirm('放弃未保存的修改？'))
    function beforeUnload(event) { event.preventDefault(); event.returnValue = '' }
    if (dirty || busy) window.addEventListener('beforeunload', beforeUnload)
    return () => {
      leaveGuard.current = null
      window.removeEventListener('beforeunload', beforeUnload)
    }
  }, [busy, dirty, leaveGuard])

  async function logout() {
    setBusy(true); setError('')
    try { await account.logout() }
    catch (e) { setError(e.message) }
    finally { setBusy(false) }
  }
  function goBack() {
    if (mobileSkill) backToLibrary()
    else if (!mobileDetail) onReturn()
    else if (previousPath === '/settings') window.history.back()
    else navigate('/settings', { replace: true })
  }
  const destination = returnPath?.startsWith('/projects/') ? '写作' : '作品列表'
  const backLabel = mobileSkill ? 'Skill' : mobileDetail ? '设置' : destination
  return <main className="appSettingsPage" aria-label="设置" ref={scroll}
    onScroll={event => { if (!skillId) listScroll.current = event.currentTarget.scrollTop }}>
    <div className="appSettingsShell">
      <header className="appSettingsHeader">
        <BackLink href={mobileSkill ? '/settings/skills' : mobileDetail ? '/settings' : returnPath || '/'}
          onNavigate={goBack} disabled={busy}>
          {!mobile && returnPath ? '返回' : ''}{backLabel}
        </BackLink>
        <span className="appSettingsDivider" aria-hidden="true">|</span>
        <h1 ref={heading} tabIndex={-1}>{mobileSkill ? '详情' : mobileDetail ? section.name : '设置'}</h1>
        {!mobile && <span className="brand">墨界 <small>Mojie</small></span>}
      </header>
      <div className="appSettingsLayout">
        {!mobileDetail && <nav className="appSettingsNavigation" aria-label="设置分类">
          {sections.map(item => <RouteLink key={item.path} href={item.path}
            onNavigate={skillId && item === section ? backToLibrary : navigate}
            aria-current={item === section ? 'page' : undefined} disabled={busy}>
            <Icon name={item.icon} />{item.name}
          </RouteLink>)}
        </nav>}
        {section && <section className="appSettingsContent" aria-label={section.name}>
          {section.path === '/settings/skills' && <SkillLibrary skillId={skillId} mobile={mobile}
            onOpen={id => navigate('/settings/skills?skill=' + encodeURIComponent(id))} onBack={backToLibrary}
            busy={busy} onBusyChange={setBusy} onDirtyChange={setDirty} onChange={onSkillsChange} />}
          {section.path === '/settings/providers' && <ProviderSettings onBusyChange={setBusy} onDirtyChange={setDirty} />}
          {section.path === '/settings/account' && account && <div className="accountSettings">
            <h2 className="appSettingsSectionTitle">我的账户</h2>
            <dl>
              <dt>用户名</dt><dd>{account.user.username}</dd>
              <dt>创建时间</dt><dd>{account.user.createdAt
                ? <time dateTime={account.user.createdAt}>{new Date(account.user.createdAt).toLocaleDateString('zh-CN', { dateStyle: 'long' })}</time>
                : '未提供'}</dd>
            </dl>
            {error && <p role="alert" className="error">{error}</p>}
            <button className="accountLogout" type="button" disabled={busy} onClick={logout}>{busy ? '正在退出…' : '退出登录'}</button>
          </div>}
        </section>}
      </div>
    </div>
  </main>
}
