import React from 'react'
import { Icon } from '../../shared/ui/Icon.jsx'
import { ScrollArea } from '../../shared/ui/ScrollArea.jsx'
import { types as settingTypes } from '../settings/SettingList.jsx'

// Failed calls can contain arguments that did not pass tool validation.
const text = value => typeof value === 'string' ? value : ''

function queryConditions(args) {
  const type = text(args.type)
  return [
    args.scope === 'ALL_CHAPTERS' && '范围：全部章节',
    type && `类型：${settingTypes[type] || type}`,
    Number.isInteger(args.limit) && `最多 ${args.limit} 条`,
    args.cursor && '继续读取下一页',
  ].filter(Boolean).join(' · ')
}

function describeTool(step, chapterNames, skills) {
  const args = step.args || {}, data = step.result?.data || {}
  const chapter = text(data.title) || chapterNames[text(args.chapterId)]
  const title = text(args.proposedTitle)
  const skill = skills?.find(item => item.skillId === args.skillId)?.metadata?.name
  switch (step.toolName) {
    case 'read_project': return { icon: 'book', label: '查阅作品信息' }
    case 'read_chapter': return { icon: 'book', label: chapter ? `阅读《${chapter}》` : '阅读章节' }
    case 'list_chapters':
    case 'list_settings':
      return { icon: 'list', label: step.toolName === 'list_chapters' ? '查看章节目录' : '查看设定目录',
        conditions: queryConditions(args) }
    case 'search_chapters':
    case 'search_settings': {
      const action = step.toolName === 'search_chapters' ? '搜索章节' : '搜索设定'
      const keyword = text(args.keyword)
      return { icon: 'search', label: keyword ? `${action}：“${keyword}”` : action, conditions: queryConditions(args) }
    }
    case 'read_settings': {
      const titles = Array.isArray(data.settings) ? data.settings.map(item => text(item?.title)).filter(Boolean) : []
      const count = Array.isArray(args.settingIds) ? args.settingIds.length : titles.length
      if (count > 1) return { icon: 'book', label: `查阅 ${count} 条设定`, conditions: titles.join('、') }
      return { icon: 'book', label: titles.length ? `查阅设定：${titles[0]}` : '查阅设定' }
    }
    case 'propose_chapter_edit':
    case 'propose_setting_edit': {
      const isChapter = step.toolName === 'propose_chapter_edit'
      const kind = isChapter ? '章节' : '设定'
      const target = (isChapter && chapter) || title
      let label = target ? `整理《${target}》的修改建议` : `整理${kind}修改建议`
      if (args.operation === 'CREATE') label = `整理新建${kind}建议：${title || kind}`
      const conditions = [
        isChapter && chapter && title && title !== chapter && `建议标题：${title}`,
        text(args.proposedType) && `类型：${settingTypes[args.proposedType] || args.proposedType}`,
        Number.isInteger(args.expectedVersion) && `基于版本 ${args.expectedVersion}`,
      ].filter(Boolean).join(' · ')
      return { icon: 'edit', label, conditions, reason: text(args.reason), draft: text(args.proposedContent) }
    }
    case 'read_skill': return { icon: 'skill', label: skill ? `加载“${skill}”指导` : '加载 Skill 指导' }
    case 'read_skill_file':
    case 'run_skill_script': {
      const action = step.toolName === 'read_skill_file' ? '查阅 Skill 文件' : '运行 Skill 脚本'
      const path = text(args.relativePath)
      const conditions = [skill, Number.isInteger(args.offset) && `跳过 ${args.offset} 字`,
        Number.isInteger(args.limit) && `最多 ${args.limit} 字`].filter(Boolean).join(' · ')
      return { icon: 'skill', label: path ? `${action}：${path}` : action, conditions }
    }
    default: return { icon: 'server', label: step.toolName ? `使用工具 ${step.toolName}` : '使用工具' }
  }
}

export function ToolActivity({ step, chapterNames, skills }) {
  const { icon, label, conditions, reason, draft } = describeTool(step, chapterNames, skills)
  const running = step.status === 'STARTED'
  const succeeded = step.status === 'SUCCEEDED'
  const state = running ? '正在' : succeeded ? '已' : step.status === 'ABORTED' ? '已停止：' : '未完成：'
  return <details className={`conversationToolActivity ${running ? 'running' : succeeded ? 'completed' : 'interrupted'}`}>
    <summary><Icon name={icon} size={15} />
      <span role={running ? 'status' : undefined}>{state}{label}</span>
      <span className="activityToggle"><Icon name="chevronDown" size={13} /></span>
    </summary>
    <ScrollArea className="activityToolDetail" orientation="vertical" role="region" tabIndex={0} aria-label={`${label}详情`}>
      {conditions && <p>{conditions}</p>}
      {reason && <p className="activityProse"><strong>修改原因</strong>{reason}</p>}
      {draft && <details className="activityDisclosure"><summary>查看建议稿</summary><p className="activityProse">{draft}</p></details>}
      {step.errorCode && <p>错误代码：{step.errorCode}</p>}
      {step.summary && <p>{step.summary}</p>}
      {step.result != null && <div><strong>返回结果</strong><pre>{JSON.stringify(step.result, null, 2)}</pre></div>}
      {running && step.result == null && <p>等待工具返回结果…</p>}
    </ScrollArea>
  </details>
}
