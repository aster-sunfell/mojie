import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { api, readableError } from '../../shared/api/client.js'
import { BackLink } from '../../shared/ui/BackLink.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'
import { loadSkillList, uploadSkill } from './skills.api.js'
import { SkillTabs, SkillSwitch } from './SkillControls.jsx'
import { SkillDetail } from './SkillDetail.jsx'
import { SkillImport } from './SkillImport.jsx'
import emptyLibrary from './empty-library.svg'
import './skills.css'

const filters = ['全部', '已启用', '已停用']

export function SkillLibrary({ skillId, mobile, onOpen, onBack, busy, onBusyChange, onDirtyChange, onChange }) {
  const [items, setItems] = useState(null)
  const [keyword, setKeyword] = useState(''), [filter, setFilter] = useState(0)
  const [importing, setImporting] = useState(false), [error, setError] = useState('')
  const [destination, setDestination] = useState(null)
  const list = useRef(null), previousId = useRef(null)
  const selected = items?.find(item => item.skill.id === skillId)

  useEffect(() => {
    let active = true
    loadSkillList().then(all => { if (active) setItems(all) })
      .catch(e => { if (active) setError(readableError(e)) })
    return () => { active = false }
  }, [])

  useLayoutEffect(() => {
    if (previousId.current && !skillId && list.current) {
      const opener = [...list.current.querySelectorAll('[data-skill]')].find(el => el.dataset.skill === previousId.current)
      const target = opener || list.current.querySelector('[aria-pressed="true"]')
      target?.focus({ preventScroll: true })
    }
    previousId.current = skillId
    setImporting(false)
  }, [skillId])

  // Navigate only after the settings guard has observed the completed write.
  useEffect(() => {
    if (busy || destination === null) return
    setDestination(null)
    if (error) return
    if (destination) onOpen(destination)
    else onBack()
  }, [busy, error, destination, onOpen, onBack])

  async function action(work) {
    if (busy) return
    setError('')
    onBusyChange(true)
    try {
      await work()
      onChange?.()
      setItems(await loadSkillList())
    } catch (e) { setError(readableError(e)) }
    finally { onBusyChange(false) }
  }

  function toggle({ skill }) {
    return action(() => api(`/skills/${skill.id}`, 'PATCH', { expectedVersion: skill.version, enabled: !skill.enabled }))
  }

  function upload(files) {
    action(async () => {
      const result = await uploadSkill(files, skillId)
      setImporting(false)
      if (!skillId) {
        if (!items.length) setFilter(0)
        setDestination(result.skillId)
      }
    })
  }

  const enabled = items?.filter(item => item.skill.enabled).length
  const shown = items?.filter(({ skill, currentVersion }) => (!filter || skill.enabled === (filter === 1))
    && `${skill.name} ${currentVersion?.metadata.description || ''}`.toLocaleLowerCase().includes(keyword.trim().toLocaleLowerCase()))
  const add = <button className="skillAdd" disabled={busy} onClick={() => { setError(''); setImporting(true) }}>
    <Icon name="plus" size={18} />导入 Skill
  </button>

  return <div className="skillLibrary" aria-busy={busy}>
    {skillId && !mobile && <BackLink href="/settings/skills" disabled={busy} onNavigate={onBack}>返回 Skill 列表</BackLink>}
    {!importing && error && <div role="alert" className="error">{error}
      <button className="link" disabled={busy} onClick={async () => {
        try { setItems(await loadSkillList()); setError('') } catch (e) { setError(readableError(e)) }
      }}>重新加载</button>
    </div>}
    {!items && !error && <p role="status">正在加载 Skill…</p>}
    {items && !skillId && <div ref={list}>
      <div className="skillHeading"><h2 className="appSettingsSectionTitle">Skill</h2>{items.length > 0 && add}</div>
      <p className="skillIntro">启用后，助手会按需使用。对话中输入 <kbd>$</kbd> 可指定 Skill。</p>
      <div className="skillFilters">
        <SkillTabs name="Skill 状态" labels={filters} counts={[items.length, enabled, items.length - enabled]}
          selected={filter} onSelect={setFilter} />
        {items.length > 0 && <label className="skillSearch"><Icon name="search" size={17} />
          <input type="search" aria-label="搜索 Skill" placeholder="搜索名称或用途" value={keyword} onChange={e => setKeyword(e.target.value)} />
        </label>}
      </div>
      {!items.length ? <div className="skillEmpty">
        <img src={emptyLibrary} alt="" />
        <h3>{filter ? `还没有${filters[filter]}的 Skill` : '还没有 Skill'}</h3>
        <p>导入写作方法或参考资料，供你的所有作品使用。</p>
        {add}
      </div> : !shown.length ? <div className="skillNoResults">
        <p>没有匹配的 Skill</p><button className="link" onClick={() => { setKeyword(''); setFilter(0) }}>清除筛选</button>
      </div> : shown.map(item => <div className="skillRow" key={item.skill.id}>
        <button className="skillOpen" data-skill={item.skill.id} disabled={busy} onClick={() => onOpen(item.skill.id)}>
          <strong>{item.skill.name}</strong>
          <span>{item.currentVersion?.metadata.description}</span>
          {item.currentVersion?.status === 'UNAVAILABLE' && <small>包不可用</small>}
          <Icon name="chevronRight" size={18} />
        </button>
        <SkillSwitch item={item} busy={busy} onToggle={toggle} />
      </div>)}
    </div>}
    {items && skillId && (selected
      ? <SkillDetail key={skillId + ':' + selected.skill.currentVersionId} item={selected} busy={busy} action={action}
          onToggle={toggle} onDirtyChange={onDirtyChange} onUpload={() => { setError(''); setImporting(true) }}
          onDeleted={() => setDestination('')} />
      : <p role="status">此 Skill 已移除或不可用。</p>)}
    {importing && <SkillImport updating={!!skillId} busy={busy} error={error} onUpload={upload}
      onCancel={() => { setImporting(false); setError('') }} />}
  </div>
}
