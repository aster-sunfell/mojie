import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { ConfirmDialog } from '../../shared/ui/ConfirmDialog.jsx'
import { Dialog } from '../../shared/ui/Dialog.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { Markdown } from '../../shared/ui/Markdown.jsx'
import { SkillSwitch, SkillTabs } from './SkillControls.jsx'
import { waitForSkillUpload } from './skills.api.js'

const tabs = ['指导', '文件', '版本历史']
const timestamp = value => new Date(value).toLocaleString('zh-CN')
const discard = () => window.confirm('Skill 编辑尚未保存，放弃修改？')

export function SkillDetail({ item, busy, action, onToggle, onDirtyChange, onUpload, onDeleted }) {
  const { skill, currentVersion } = item
  const [tab, setTab] = useState(0), [historical, setHistorical] = useState(null)
  const [file, setFile] = useState(null), [dirty, setDirty] = useState(false)
  const [dialog, setDialog] = useState('')
  const title = useRef(null)
  const version = historical?.version || currentVersion
  const files = historical?.files || item.files || []
  const base = `/skills/${skill.id}`
  const versionPath = `${base}/versions/${version?.id}`
  const available = version && version.status !== 'UNAVAILABLE'
  const selected = tab === 0 ? files.find(f => f.relativePath === 'SKILL.md') : file
  const compatibility = version?.compatibility

  useLayoutEffect(() => { title.current.focus({ preventScroll: true }) }, [])
  useLayoutEffect(() => {
    onDirtyChange(dirty)
    return () => onDirtyChange(false)
  }, [dirty, onDirtyChange])

  function changeView(nextTab, nextFile = null) {
    if (dirty && !discard()) return false
    setDirty(false)
    setFile(nextFile)
    setTab(nextTab)
    return true
  }
  function viewVersion(value) {
    if (changeView(0)) setHistorical(value)
  }
  function remove() {
    setDialog('')
    action(async () => {
      await api(`${base}?expectedVersion=${skill.version}`, 'DELETE')
      onDeleted()
    })
  }

  return <section className="skillDetail" aria-label={`${skill.name} 详情`}>
    <div className="skillHeading">
      <h2 ref={title} tabIndex={-1}>{skill.name}</h2>
      <SkillSwitch item={item} busy={busy || dirty} onToggle={onToggle} />
    </div>
    <p className="skillIntro">{version?.metadata.description}</p>
    {historical && <div className="skillVersionNote">
      正在查看历史版本 · {timestamp(version.createdAt)}
      <button className="link" disabled={busy} onClick={() => viewVersion(null)}>查看当前版本</button>
      <button className="secondary" disabled={busy || dirty} onClick={() => action(() =>
        api(base, 'PATCH', { expectedVersion: skill.version, currentVersionId: version.id }))}>设为当前版本</button>
    </div>}
    {compatibility?.warnings?.length > 0 && <div className="skillCompatibility" role="note" aria-label="此 Skill 的能力限制">
      <p>请检查指导中依赖以下能力的步骤。</p>
      <ul>{compatibility.warnings.map(warning => <li key={warning}>{warning}</li>)}</ul>
      {compatibility.scripts?.length > 0 && <p>脚本文件：{compatibility.scripts.join('、')}</p>}
    </div>}
    <SkillTabs name="Skill 详情" labels={tabs} selected={tab} busy={busy} onSelect={next => {
      if (next !== tab || file) changeView(next)
    }} />
    {tab === 2 ? <SkillHistory skill={skill} busy={busy} onSelect={viewVersion} />
      : !available ? <p role="alert">此版本不可用。可查看历史版本或上传新版。</p>
      : selected ? <SkillFile key={versionPath + selected.id + tab} file={selected} versionPath={versionPath}
          busy={busy} onDirty={setDirty} onBack={tab === 1 ? () => changeView(1) : null}
          onSave={text => action(async () => {
            const result = await api(`${base}/versions`, 'POST', { baseVersionId: version.id, files: { [selected.relativePath]: text } })
            await waitForSkillUpload(result)
          })} />
      : tab === 1 ? files.map(entry => <button key={entry.id} className="skillEntry" disabled={busy}
          onClick={() => changeView(1, entry)}>
          <Icon name="file" /><span>{entry.relativePath}</span><small>{entry.sizeBytes.toLocaleString()} B</small><Icon name="chevronRight" />
        </button>) : <p role="alert">未找到 SKILL.md。</p>}
    <div className="skillActions">
      {tab === 1 && available && <a href={`/api/v1${versionPath}/export`} download>导出完整 ZIP</a>}
      {tab === 2 && <button className="secondary" disabled={busy} onClick={onUpload}>上传新版</button>}
      <button className="secondary" disabled={busy || dirty} onClick={() => setDialog('more')}>更多操作</button>
    </div>
    {dialog === 'more' && <Dialog title="更多操作" showClose onCancel={() => setDialog('')}>
      <div className="skillActions">
        <button className="secondary" onClick={() => { setDialog(''); onUpload() }}>上传新版</button>
        {available && <a href={`/api/v1${versionPath}/export`} download>导出完整 ZIP</a>}
        <button className="link danger" onClick={() => setDialog('remove')}>删除 Skill</button>
      </div>
    </Dialog>}
    {dialog === 'remove' && <ConfirmDialog title="删除 Skill" confirmLabel="确认删除" onCancel={() => setDialog('')} onConfirm={remove}>
      <p>从所有作品共用的 Skill 库移除「{skill.name}」？历史版本和使用记录会保留。</p>
    </ConfirmDialog>}
  </section>
}

function SkillFile({ file, versionPath, busy, onSave, onBack, onDirty }) {
  const url = `/api/v1${versionPath}/files/${file.id}`
  const binary = !file.mime.startsWith('text/') && file.mime !== 'application/json'
  const [content, setContent] = useState(null), [error, setError] = useState('')
  const [text, setText] = useState(null)
  const path = file.relativePath
  useEffect(() => {
    if (binary) return
    const controller = new AbortController()
    fetch(url, { signal: controller.signal }).then(async response => {
      if (!response.ok) throw new Error('文件不可用')
      return new TextDecoder('utf-8', { fatal: true }).decode(await response.arrayBuffer())
    }).then(setContent).catch(e => { if (!controller.signal.aborted) setError(readableError(e)) })
    return () => controller.abort()
  }, [url, binary])

  return <>
    {onBack && <div className="skillFileName">
      <button className="link" disabled={busy} onClick={onBack}><Icon name="chevronLeft" />返回文件</button>{path}
    </div>}
    {binary ? <a href={url} download>下载文件</a>
      : error ? <p role="alert" className="error">{error}</p>
      : content === null ? <p role="status">正在读取文件…</p>
      : text !== null ? <>
        <textarea aria-label="Skill 文件内容" className="skillTextEditor" autoFocus disabled={busy} value={text}
          onChange={e => { setText(e.target.value); onDirty(e.target.value !== content) }} />
        <div className="skillEditActions">
          <button disabled={busy || text === content} onClick={() => onSave(text)}>保存为新版本</button>
          <button className="secondary" disabled={busy} onClick={() => {
            if (text === content || discard()) { setText(null); onDirty(false) }
          }}>取消编辑</button>
        </div>
      </> : <>
        {path.endsWith('.md') ? <Markdown className="skillMarkdown"
          content={path === 'SKILL.md' ? content.replace(/^---\r?\n[\s\S]*?\r?\n---(?:\r?\n|$)/, '') : content} /> : <pre>{content}</pre>}
        <button className="secondary skillEdit" disabled={busy} onClick={() => setText(content)}>
          <Icon name="edit" size={16} />{onBack ? '编辑文件' : '编辑指导'}
        </button>
      </>}
  </>
}

function SkillHistory({ skill, busy, onSelect }) {
  const [versions, setVersions] = useState([]), [cursor, setCursor] = useState('')
  const [loading, setLoading] = useState(false), [error, setError] = useState('')
  const base = `/skills/${skill.id}/versions`
  const active = useRef(false)
  useEffect(() => {
    active.current = true
    setLoading(true)
    api(base + '?limit=50').then(page => {
      if (active.current) { setVersions(page.items); setCursor(page.nextCursor) }
    }).catch(e => { if (active.current) setError(readableError(e)) })
      .finally(() => { if (active.current) setLoading(false) })
    return () => { active.current = false }
  }, [base])

  async function load(version) {
    setLoading(true); setError('')
    try {
      if (version) {
        const value = version.id === skill.currentVersionId ? null : await api(`${base}/${version.id}`)
        if (active.current) onSelect(value)
      } else {
        const page = await api(`${base}?limit=50&cursor=${encodeURIComponent(cursor)}`)
        if (!active.current) return
        setVersions(previous => [...previous, ...page.items]); setCursor(page.nextCursor)
      }
    } catch (e) { if (active.current) setError(readableError(e)) }
    finally { if (active.current) setLoading(false) }
  }

  return <>
    {error && <p className="error" role="alert">{error}</p>}
    {loading && <p role="status">正在读取版本…</p>}
    {versions.map(v => <button className="skillEntry" key={v.id} disabled={busy || loading || v.status === 'UNAVAILABLE'}
      onClick={() => load(v)}>
      <Icon name="history" /><span>{timestamp(v.createdAt)}</span>
      <small>{v.status === 'UNAVAILABLE' ? '不可用' : skill.currentVersionId === v.id ? '当前版本' : '历史版本'}</small>
      <Icon name="chevronRight" />
    </button>)}
    {cursor && <button className="link" disabled={busy || loading} onClick={() => load()}>更多版本</button>}
  </>
}
