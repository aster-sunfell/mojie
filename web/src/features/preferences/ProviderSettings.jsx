import React, { useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'
import { Icon } from '../../shared/ui/Icon.jsx'

const blank = { name: '', baseUrl: '', apiPath: '/v1/chat/completions', modelId: '', contextTokens: '', apiKey: '' }

export function ProviderSettings({ onBusyChange, onDirtyChange }) {
  const [data, setData] = useState(null), [draft, setDraft] = useState(null)
  const [busy, setBusy] = useState(false), [error, setError] = useState(''), [notice, setNotice] = useState('')
  const pending = useRef(false)
  useEffect(() => {
    let active = true
    api('/providers').then(value => { if (active) setData(value) }).catch(e => { if (active) setError(e.message) })
    return () => { active = false }
  }, [])
  async function action(work, message, close = false) {
    if (pending.current) return
    pending.current = true
    setBusy(true); onBusyChange(true); setNotice(''); setError('')
    try {
      await work()
      if (close) { setDraft(null); onDirtyChange(false) }
      setData(await api('/providers'))
      window.dispatchEvent(new Event('mojie:providers'))
      setNotice(message)
    } catch (e) { setError(e.message) }
    finally { pending.current = false; setBusy(false); onBusyChange(false) }
  }
  function edit(item) {
    setDraft(item ? { ...item, contextTokens: item.contextTokens ?? '', apiKey: '' } : { ...blank })
    onDirtyChange(false); setError(''); setNotice('')
  }
  function field(name) {
    return { value: draft[name], onChange: e => { setDraft({ ...draft, [name]: e.target.value }); onDirtyChange(true) } }
  }
  function save(event) {
    event.preventDefault()
    const { name, baseUrl, apiPath, modelId, contextTokens, apiKey, revision } = draft
    const path = draft.id ? `/providers/${draft.id}` : '/providers'
    action(() => api(path, draft.id ? 'PUT' : 'POST', { name, baseUrl, apiPath, modelId, apiKey, revision,
      contextTokens: contextTokens === '' ? null : Number(contextTokens) }), '已保存', true)
  }
  const hasProviders = data?.items.length > 0
  const addButton = <button type="button" className="providerAdd" disabled={busy} onClick={() => edit()}>
    <Icon name="plus" size={16} />添加供应商
  </button>
  return <section className="providerSettings">
    <header className="providerSettingsHeader">
      <h2 className="appSettingsSectionTitle">模型供应商</h2>
      {!draft && hasProviders && addButton}
    </header>
    {error && <p role="alert" className="error">{error}</p>}
    {notice && <p role="status">{notice}</p>}
    {draft && <form onSubmit={save}><fieldset disabled={busy}>
      <label>名称<input required maxLength={100} {...field('name')} /></label>
      <label>服务地址<select required {...field('baseUrl')}><option value="">选择服务地址</option>
        {data.origins.map(url => <option key={url}>{url}</option>)}</select></label>
      <label>接口协议<select {...field('apiPath')}><option value="/v1/chat/completions">OpenAI Chat Completions</option>
        <option value="/v1/messages">Anthropic Messages</option></select></label>
      <label>模型 ID<input required maxLength={256} {...field('modelId')} /></label>
      <label>API Key<input type="password" autoComplete="new-password" required={!draft.id || data.items.find(p => p.id === draft.id)?.baseUrl !== draft.baseUrl}
        placeholder={draft.id ? '留空保留当前密钥，更换地址需重新输入' : ''} {...field('apiKey')} /></label>
      <label>上下文窗口（可选）<input type="number" min="1" max="2147483647" placeholder="默认从模型元数据读取" {...field('contextTokens')} /></label>
      <div className="row"><button>保存</button><button type="button" className="link" onClick={() => { setDraft(null); onDirtyChange(false) }}>取消</button></div>
    </fieldset></form>}
    {!draft && data && !hasProviders && <div className="providerEmpty">
      <span className="providerEmptyIcon"><Icon name="server" size={22} /></span>
      <div>
        <h3>还没有模型供应商</h3>
        <p>首个供应商会自动设为默认，供新任务使用。</p>
        {addButton}
      </div>
    </div>}
    {!draft && hasProviders && <ul className="providerList">{data.items.map(item =>
      <li key={item.id}>
        <div className="providerIdentity">
          <div className="providerName"><strong>{item.name}</strong>{item.isDefault && <span>默认</span>}</div>
          <p>{item.modelId}</p>
          <small>{item.baseUrl}</small>
          <small>密钥已配置 · {new Date(item.updatedAt).toLocaleString()} 更新</small>
        </div>
        <div className="providerActions"><button className="link" disabled={busy} onClick={() => edit(item)}>编辑</button>
          <button className="link" disabled={busy} onClick={() => action(() => api(`/providers/${item.id}/test`,'POST'), '模型已响应')}>测试连接</button>
          {!item.isDefault && <button className="link" disabled={busy} onClick={() => action(() => api(`/providers/${item.id}/default`,'POST'), '默认模型已更新')}>设为默认</button>}
          <button className="link" disabled={busy} onClick={() => { if (window.confirm(`删除供应商“${item.name}”？`)) action(() => api(`/providers/${item.id}`,'DELETE'), '已删除') }}>删除</button></div>
      </li>
    )}</ul>}
    {(!data && !error || busy) && <p role="status">正在处理…</p>}
  </section>
}
