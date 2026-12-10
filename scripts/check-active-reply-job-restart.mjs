#!/usr/bin/env node

// Run against a disposable local Mojie database. This test kills only the Java process it starts.
import { checkFixture } from './reply-job-check-fixture.mjs'
import { sendMessage } from '../web/e2e/fixtures/model-response.mjs'
import { spawn } from 'node:child_process'
import { randomUUID } from 'node:crypto'
import http from 'node:http'
import net from 'node:net'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const jar = process.env.MOJIE_EXEC_JAR || path.join(root, 'backend/target/mojie-agent-core-0.1.0-SNAPSHOT-exec.jar')
const java = process.env.MOJIE_JAVA_BIN || 'java'
const dbUrl = process.env.MOJIE_TEST_JDBC_URL
if (!dbUrl) throw new Error('Set MOJIE_TEST_JDBC_URL to a dedicated disposable PostgreSQL database')
const dbUser = process.env.MOJIE_TEST_DB_USER || 'mojie'
const dbPassword = process.env.MOJIE_TEST_DB_PASSWORD || 'mojie_dev_only'
const baseContent = '林舟潜入深水。'
const proposedContent = '林舟借助绳索穿过深水。'
let backend
let projectId
let proposalId
const fixture = checkFixture(jar, java)
let cookie
let apiBase
let modelRequests = 0
let blockedRequest = false
let recentLog = ''

function response(res, body, content, stopReason) {
  const payload = {
    id: 'msg_restart_' + modelRequests, type: 'message', role: 'assistant', model: 'claude-test',
    content, stop_reason: stopReason, stop_sequence: null,
    usage: { input_tokens: 100, output_tokens: 50 },
  }
  return sendMessage(res, body, payload)
}

const fakeModel = http.createServer(async (req, res) => {
  if (req.method !== 'POST' || req.url !== '/v1/messages') {
    res.writeHead(404).end()
    return
  }
  let raw = ''
  for await (const chunk of req) raw += chunk
  const body = JSON.parse(raw)
  if (JSON.stringify(body.system).includes('Generate a short plain-text conversation title'))
    return response(res, body, [{ type: 'text', text: '重启测试' }], 'end_turn')
  modelRequests++
  const initial = JSON.stringify(body.messages[0]?.content || '')
  if (initial.includes('重启中断测试')) {
    if (blockedRequest) return response(res, body, [{ type: 'text', text: '恢复完成。' }], 'end_turn')
    blockedRequest = true
    // Leave the HTTP request open until its owning Java process is killed.
    return
  }
  const chapterId = initial.match(/[0-9a-f-]{36}/)?.[0]
  if (!chapterId) { res.writeHead(400).end(); return }
  if (body.messages.length === 1)
    return response(res, body, [{ type: 'tool_use', id: 'read-target', name: 'read_chapter', input: { chapterId } }], 'tool_use')
  if (body.messages.length === 3) {
    const read = JSON.parse(body.messages.at(-1).content[0].content)
    return response(res, body, [{ type: 'tool_use', id: 'candidate', name: 'propose_chapter_edit',
      input: { operation: 'UPDATE', chapterId, expectedVersion: read.data.version, proposedContent, reason: '补充过河方式。' } }], 'tool_use')
  }
  return response(res, body, [{ type: 'text', text: '已完整阅读目标章，建议补充过河方式。' }], 'end_turn')
})

function listen(server) {
  return new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(0, '127.0.0.1', () => resolve(server.address().port))
  })
}

async function freePort() {
  const server = net.createServer()
  const port = await listen(server)
  await new Promise(resolve => server.close(resolve))
  return port
}

function launch(port, modelPort) {
  const child = spawn(java, ['-jar', jar], {
    cwd: root,
    env: {
      ...process.env, ...fixture.environment(modelPort),
      MOJIE_PORT: String(port), MOJIE_BIND_HOST: '127.0.0.1',
      MOJIE_DB_URL: dbUrl, MOJIE_DB_USER: dbUser, MOJIE_DB_PASSWORD: dbPassword,
      MOJIE_MODEL_ID: 'claude-test', MOJIE_MODEL_CONTEXT_TOKENS: '200000',
      ANTHROPIC_API_KEY: 'local-restart-test',
      MOJIE_ANTHROPIC_BASE_URL: `http://127.0.0.1:${modelPort}`,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  })
  for (const stream of [child.stdout, child.stderr])
    stream.on('data', chunk => { recentLog = (recentLog + chunk.toString()).slice(-2000) })
  return child
}

async function killStartedProcess() {
  if (!backend || backend.exitCode !== null || backend.signalCode !== null) return
  const exited = new Promise(resolve => backend.once('exit', resolve))
  backend.kill('SIGKILL')
  await exited
}

async function waitFor(check, label, timeoutMs = 20000) {
  const until = Date.now() + timeoutMs
  let lastError
  while (Date.now() < until) {
    try {
      if (await check()) return
    } catch (error) { lastError = error }
    if (backend && (backend.exitCode !== null || backend.signalCode !== null))
      throw new Error(`Java process exited before ${label}: ${recentLog}`)
    await new Promise(resolve => setTimeout(resolve, 100))
  }
  throw new Error(`Timed out waiting for ${label}: ${lastError?.message || recentLog}`)
}

async function api(pathname, method = 'GET', body) {
  const reply = await fetch(apiBase + pathname, {
    method, signal: AbortSignal.timeout(5000),
    headers: { ...(cookie && { Cookie: cookie }), 'X-Mojie-Request': '1', ...(body !== undefined && { 'content-type': 'application/json' }) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (reply.status === 204) return null
  const value = await reply.json()
  if (!reply.ok) throw new Error(`${method} ${pathname}: ${reply.status} ${value.code || value.message || ''}`)
  return value.data
}

try {
  const modelPort = await listen(fakeModel)
  const apiPort = await freePort()
  apiBase = `http://127.0.0.1:${apiPort}/api/v1`
  backend = launch(apiPort, modelPort)
  await waitFor(async () => (await api('/health')).status === 'UP', 'first startup')
  cookie = fixture.login(apiBase, modelPort)

  projectId = (await api('/projects', 'POST', { title: 'M4 进程重启专用' })).id
  const chapterId = (await api(`/projects/${projectId}/chapters`, 'POST', { title: '深水' })).id
  const saved = await api(`/chapters/${chapterId}/content`, 'PUT',
    { content: baseContent, expectedVersion: 1 })
  const replyJobAConversation = await api(`/projects/${projectId}/conversations`, 'POST')
  const replyJobA = (await api(`/conversations/${replyJobAConversation.id}/messages`, 'POST', {
    expectedConversationSeq: 0, content: `持久成功测试：阅读目标章并提出整章建议。 ${chapterId}`, clientRequestId: randomUUID(),
  })).replyJobId
  let completed
  await waitFor(async () => {
    completed = await api(`/conversation-reply-jobs/${replyJobA}`)
    return completed.status === 'SUCCEEDED'
  }, 'successful job')
  proposalId = completed.proposalId
  if (!proposalId || (await api(`/edit-proposals/${proposalId}`)).status !== 'PENDING')
    throw new Error('The successful job did not publish a pending proposal')

  const replyJobBConversation = await api(`/projects/${projectId}/conversations`, 'POST')
  const replyJobB = (await api(`/conversations/${replyJobBConversation.id}/messages`, 'POST', {
    expectedConversationSeq: 0, content: `重启中断测试：等待模型返回。 ${chapterId}`, clientRequestId: randomUUID(),
  })).replyJobId
  await waitFor(async () => blockedRequest
    && (await api(`/conversation-reply-jobs/${replyJobB}`)).status === 'RUNNING', 'blocked active job')
  await killStartedProcess()
  backend = launch(apiPort, modelPort)
  await waitFor(async () => (await api('/health')).status === 'UP', 'restart')

  const previous = await api(`/conversation-reply-jobs/${replyJobA}`)
  let recovered
  await waitFor(async () => {
    recovered = await api(`/conversation-reply-jobs/${replyJobB}`)
    return recovered.status === 'SUCCEEDED'
  }, 'lease expiry and resumed reply', 85000)
  const messages = await api(`/conversations/${replyJobBConversation.id}/messages`)
  if (messages.items.filter(m => m.role === 'ASSISTANT' && m.replyJobId === replyJobB).length !== 1)
    throw new Error('The recovered job must publish exactly one reply')
  const proposal = await api(`/edit-proposals/${proposalId}`)
  const chapter = await api(`/chapters/${chapterId}`)
  if (previous.status !== 'SUCCEEDED' || previous.proposalId !== proposalId
      || proposal.status !== 'PENDING' || recovered.proposalId
      || chapter.content !== baseContent || chapter.version !== saved.version)
    throw new Error('Restart recovery changed a completed job or failed to settle the active job')
  const eventReply = await fetch(apiBase + `/conversation-reply-jobs/${replyJobB}/events?afterSeq=0`,
    { headers: { Cookie: cookie }, signal: AbortSignal.timeout(10000) })
  if (!eventReply.ok) throw new Error('Restart event replay failed')
  const events = (await eventReply.text()).split(/\r?\n/)
    .filter(line => line.startsWith('data:'))
    .map(line => JSON.parse(line.slice(5)))
  const starts = events.filter(event => event.type === 'reply_attempt.started')
  if (events.some((event, index) => event.schemaVersion !== 2 || event.replyJobId !== replyJobB
      || event.seq !== index + 1) || starts.length !== 2
      || starts.some(event => !event.payload.attemptId)
      || starts[0].payload.attemptId === starts[1].payload.attemptId
      || !events.some(event => event.type === 'reply_job.retry_wait' && event.payload.errorCode === 'LEASE_EXPIRED')
      || events.at(-1)?.type !== 'reply_job.succeeded' || modelRequests !== 5)
    throw new Error('Expected one reply job with an interrupted attempt and a distinct successful attempt')

  console.log(JSON.stringify({
    successfulReplyJob: previous.status, retainedProposal: proposal.status,
    recoveredReplyJob: recovered.status, chapterVersion: chapter.version, modelRequests,
  }, null, 2))
  await api(`/edit-proposals/${proposalId}/reject`, 'POST')
  await api(`/projects/${projectId}`, 'DELETE')
  projectId = undefined
} finally {
  await killStartedProcess()
  await new Promise(resolve => fakeModel.close(resolve))
  fixture.close()
  if (projectId) console.error(`Test project retained for inspection: ${projectId}`)
}
