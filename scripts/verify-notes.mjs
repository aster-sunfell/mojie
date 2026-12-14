// See ../THIRD_PARTY_NOTICES.md for MIT attribution.
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, globSync, readdirSync, readFileSync } from 'node:fs'
import { dirname, relative, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const repo = resolve(import.meta.dirname, '..')
export const notes = resolve(repo, '.agents/notes')
export const manifestPath = resolve(notes, 'archived/manifest.json')
export const digest = content => 'sha256:' + createHash('sha256').update(content).digest('hex')
const classes = new Set(['feature', 'bug-fix', 'simplification', 'architecture', 'process', 'testing'])
const sections = {
  proposed: ['问题', '提案', '备选方案', '验收标准', '风险'],
  implemented: ['问题', '决策', '备选方案', '影响'],
  rejected: ['问题', '提案', '备选方案'],
}
const states = [...Object.keys(sections), 'archived']
const entries = dir => readdirSync(dir, { withFileTypes: true })
const read = path => readFileSync(path, 'utf8')

function check(ok, file, reason) {
  if (!ok) throw new Error(relative(repo, file) + ' — ' + reason)
}

function validDate(date) {
  const time = Date.parse(date)
  return Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === date
}

function parseManifest(text) {
  const value = JSON.parse(text)
  check(value?.version === 1 && Object.keys(value).length === 2 && value.files &&
    typeof value.files === 'object' && !Array.isArray(value.files), manifestPath, '封存清单格式错误')
  return value.files
}

function checkSeals(actual) {
  const files = parseManifest(read(manifestPath))
  const base = process.env.NOTES_ARCHIVE_BASE_REF || 'HEAD'
  const path = '.agents/notes/archived/manifest.json'
  const git = (...args) => execFileSync('git', args, { cwd: repo, encoding: 'utf8' })
  if (git('ls-tree', '--name-only', base, '--', path).trim()) {
    const previous = parseManifest(git('show', base + ':' + path))
    for (const [key, hash] of Object.entries(previous)) {
      check(files[key] === hash, manifestPath, '禁止修改或删除已有封存记录 ' + key)
    }
  }
  for (const key of new Set([...Object.keys(files), ...Object.keys(actual)])) {
    check(files[key] === actual[key], manifestPath, '封存文件与清单不符 ' + key)
  }
  return files
}

// Ignore fenced examples when checking headings and inline links.
const prose = body => body.replace(/^(\x60{3,}|~{3,}).*?\n[^]*?^\1[ \t]*$/gm, '')
function checkLinks(file, body, move) {
  const text = prose(body).replace(/\x60[^\x60\n]*\x60/g, '')
  for (const [, href] of text.matchAll(/\]\(<?([^<>\s)]+)>?(?:\s+"[^"]*")?\)/g)) {
    if (/^[a-z]+:/i.test(href)) continue
    const target = decodeURIComponent(href.split(/[?#]/)[0])
    if (!target) continue
    const path = resolve(dirname(file), target)
    check(path !== move?.from || file === move.from, file, '封存前请先更新入链 ' + href)
    check(!relative(repo, path).startsWith('..') && (path === move?.to || existsSync(path)), file, '失效链接 ' + href)
  }
}

function checkNote(file, state, body) {
  const text = prose(body)
  const [title, blank, status, gap] = text.split('\n')
  check(/^# \S/.test(title) && blank === '' && gap === '', file, '标题、状态行之间及之后需要空行')
  const valid = state === 'rejected' ? /^Status: rejected — \S/.test(status) : status === 'Status: ' + state
  check(valid && text.match(/^Status:/gm)?.length === 1 && !/^Archived:/m.test(text), file, '状态与目录不符')
  const parts = text.split(/^## /m).slice(1)
  const headings = parts.map(part => part.split('\n')[0].trim())
  check(headings[0] === '问题', file, '第一节应为「问题」')
  for (const name of sections[state]) {
    const i = headings.indexOf(name)
    check(i >= 0 && parts[i].split('\n').slice(1).join('').trim(), file, '缺少内容「' + name + '」')
  }
  if (state === 'implemented') {
    check(!headings.some(h => ['提案', '计划', '迁移计划', '验收标准'].includes(h)), file, '已实施笔记仍含提案标题')
  }
}

// During archival, check the future link destinations before writing either file.
export function verify(move) {
  const archived = {}
  let active = 0
  for (const entry of entries(notes)) {
    check(entry.isDirectory() ? states.includes(entry.name) :
      entry.isFile() && ['AGENTS.md', 'README.md'].includes(entry.name), notes, '未知条目 ' + entry.name)
  }
  for (const state of states) {
    const dir = resolve(notes, state)
    for (const kind of entries(dir)) {
      if (kind.isFile() && (kind.name === 'AGENTS.md' || (state === 'archived' && kind.name === 'manifest.json'))) continue
      check(kind.isDirectory() && classes.has(kind.name), dir, '未知分类 ' + kind.name)
      for (const entry of entries(resolve(dir, kind.name))) {
        const file = resolve(dir, kind.name, entry.name)
        const date = /^(\d{4}-\d{2}-\d{2})-[a-z0-9]+(?:-[a-z0-9]+)*\.md$/.exec(entry.name)?.[1]
        check(entry.isFile() && date && validDate(date), file, '应使用 YYYY-MM-DD-topic.md')
        const bytes = readFileSync(file)
        const body = bytes.toString('utf8')
        if (state === 'archived') {
          const sealed = /^# .+\n\nStatus: implemented\nArchived: (\d{4}-\d{2}-\d{2})\n\n/.exec(body)?.[1]
          check(sealed && validDate(sealed) && sealed >= date, file, '封存日期或状态不正确')
          archived[kind.name + '/' + entry.name] = digest(bytes)
        } else {
          checkNote(file, state, body)
          checkLinks(file, body, move)
          active++
        }
      }
    }
  }
  const files = checkSeals(archived)
  const docs = ['docs/**/*.md', 'evals/evidence/**/*.md', '*.md', '*/README.md', '.agents/notes/*.md', '.agents/notes/*/AGENTS.md']
  for (const path of globSync(docs, { cwd: repo })) {
    const file = resolve(repo, path)
    checkLinks(file, read(file), move)
  }
  if (!move) console.log('笔记校验通过，活跃 ' + active + ' 篇，封存 ' + Object.keys(files).length + ' 篇。')
  return files
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    verify()
  } catch (error) {
    console.error(error.message)
    process.exitCode = 1
  }
}
