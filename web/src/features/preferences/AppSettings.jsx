import React, { useContext, useState } from 'react'
import { Dialog } from '../../shared/ui/Dialog.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { SkillLibrary } from '../skills/SkillLibrary.jsx'
import { AccountContext } from '../account/AccountBoundary.jsx'
import { ProviderSettings } from './ProviderSettings.jsx'
import './preferences.css'

export function AppSettings({ onClose, onSkillsChange }) {
  const [busy, setBusy] = useState(false), [dirty, setDirty] = useState(false)
  const [section, setSection] = useState('Skill'), [error, setError] = useState('')
  const account = useContext(AccountContext)
  function select(next) {
    if (next === section || busy || dirty && !window.confirm('放弃未保存的修改？')) return
    setDirty(false); setError(''); setSection(next)
  }
  function close() {
    if (busy || dirty && !window.confirm('编辑尚未保存，放弃修改并关闭设置？')) return
    onClose()
  }
  function navigationButton(name, icon) {
    return <button type="button" disabled={busy} aria-current={section === name ? 'page' : undefined}
      onClick={() => select(name)}><Icon name={icon} />{name}</button>
  }
  async function logout() {
    setBusy(true); setError('')
    try { await account.logout() }
    catch (e) { setError(e.message) }
    finally { setBusy(false) }
  }
  return <Dialog title="设置" size="wide" className="appSettingsDialog" busy={busy}
    showClose closeLabel="关闭设置" onCancel={close}>
    <div className="appSettingsLayout">
      <nav className="appSettingsNavigation" aria-label="设置分类">
        {navigationButton('Skill', 'skill')}
        {navigationButton('模型供应商', 'server')}
        {account && <><hr />{navigationButton('我的账户', 'user')}</>}
      </nav>
      <section className="appSettingsContent" aria-label={section + ' 设置'}>
        {section === 'Skill' && <SkillLibrary onChange={onSkillsChange} onBusyChange={setBusy} onDirtyChange={setDirty} />}
        {section === '模型供应商' && <ProviderSettings onBusyChange={setBusy} onDirtyChange={setDirty} />}
        {section === '我的账户' && account && <div className="accountSettings">
          <h3>我的账户</h3>
          <dl>
            <dt>用户名</dt><dd>{account.user.username}</dd>
            <dt>创建时间</dt><dd>{account.user.createdAt
              ? <time dateTime={account.user.createdAt}>{new Date(account.user.createdAt).toLocaleDateString('zh-CN', { dateStyle: 'long' })}</time>
              : '未提供'}</dd>
          </dl>
          {error && <p role="alert" className="error">{error}</p>}
          <button className="accountLogout" type="button" disabled={busy} onClick={logout}>{busy ? '正在退出…' : '退出登录'}</button>
        </div>}
      </section>
    </div>
  </Dialog>
}
