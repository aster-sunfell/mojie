import React from 'react'

export function SkillSwitch({ item, busy, onToggle }) {
  const { skill, currentVersion } = item
  return <button className="skillSwitch" role="switch" aria-label={`启用 ${skill.name}`} aria-checked={skill.enabled}
    disabled={busy || (!skill.enabled && currentVersion?.status === 'UNAVAILABLE')} onClick={() => onToggle(item)}>
    <span>{skill.enabled ? '已启用' : '已停用'}</span><i aria-hidden="true" />
  </button>
}

export function SkillTabs({ name, labels, counts, selected, onSelect, busy }) {
  return <div className="skillTabs" role="group" aria-label={name}>
    {labels.map((label, index) => <button key={label} aria-pressed={selected === index}
      disabled={busy} onClick={() => onSelect(index)}>
      {label}{counts && <small>{counts[index]}</small>}
    </button>)}
  </div>
}
