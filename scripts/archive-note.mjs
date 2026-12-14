// See ../THIRD_PARTY_NOTICES.md for MIT attribution.
import { mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync } from 'node:fs'
import { dirname, relative, resolve } from 'node:path'
import { digest, manifestPath, notes, verify } from './verify-notes.mjs'

function archive(input) {
  const file = resolve(input)
  const key = relative(resolve(notes, 'implemented'), file).replaceAll('\\', '/')
  if (!/^[a-z-]+\/\d{4}-\d{2}-\d{2}-[\w-]+\.md$/.test(key)) {
    throw new Error('只能封存 implemented 下的决策笔记')
  }
  const target = resolve(notes, 'archived', key)
  const files = verify({ from: file, to: target })
  const date = new Date().toLocaleDateString('sv-SE')
  if (date < key.split('/')[1].slice(0, 10)) throw new Error('封存日期早于笔记日期')
  const body = readFileSync(file, 'utf8').replace('\nStatus: implemented\n', '\nStatus: implemented\nArchived: ' + date + '\n')
  files[key] = digest(body)
  mkdirSync(dirname(target), { recursive: true })
  writeFileSync(target, body, { flag: 'wx' })
  const tmp = manifestPath + '.' + process.pid
  try {
    writeFileSync(tmp, JSON.stringify({ version: 1, files }, null, 2) + '\n', { flag: 'wx' })
    renameSync(tmp, manifestPath)
  } catch (error) {
    unlinkSync(target)
    throw error
  }
  unlinkSync(file)
  console.log('已封存 ' + key)
  verify()
}

try {
  if (process.argv.length !== 3) throw new Error('用法 node scripts/archive-note.mjs <已实施笔记路径>')
  archive(process.argv[2])
} catch (error) {
  console.error(error.message)
  process.exitCode = 1
}
