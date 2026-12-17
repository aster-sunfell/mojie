import React, { useEffect, useState } from 'react'
import { api } from '../../shared/api/client.js'
import { Dialog } from '../../shared/ui/Dialog.jsx'
import { Icon } from '../../shared/ui/Icon.jsx'

export function SkillImport({ updating, busy, error, onUpload, onCancel }) {
  const [limits, setLimits] = useState(null)
  useEffect(() => {
    let active = true
    api('/skills/capabilities').then(value => { if (active) setLimits(value) }).catch(() => {})
    return () => { active = false }
  }, [])

  function choose(event) {
    const files = Array.from(event.target.files)
    event.target.value = ''
    if (files.length) onUpload(files)
  }

  return <Dialog title={updating ? '上传新版' : '导入 Skill'} className="skillImport" showClose busy={busy} onCancel={onCancel}>
    <p>{updating ? '上传后将使用新版本，历史版本仍可查看。' : '导入后可先预览。启用后，所有作品共用。'}</p>
    <label className="skillPicker">
      <span><Icon name="file" size={22} /></span>
      <span>选择文件<small>Markdown（.md）或 ZIP 压缩包</small></span>
      <Icon name="chevronRight" size={18} />
      <input aria-label="导入 Markdown / ZIP" type="file" accept=".md,.zip" disabled={busy} onChange={choose} />
    </label>
    <label className="skillPicker">
      <span><Icon name="folder" size={22} /></span>
      <span>选择文件夹<small>包含 SKILL.md 和相关参考资料</small></span>
      <Icon name="chevronRight" size={18} />
      <input aria-label="导入目录" type="file" webkitdirectory="" multiple disabled={busy} onChange={choose} />
    </label>
    <p className="skillLimits">
      {limits && <>单次上传不超过 {limits.maxRawUploadBytes / 1048576} MiB，最多 {limits.maxFiles} 个文件。<br /></>}
      墨界只读取指导和参考文本，不执行脚本。
    </p>
    {busy && <p role="status">正在校验并保存…</p>}
    {error && <p className="error" role="alert">{error}</p>}
  </Dialog>
}
