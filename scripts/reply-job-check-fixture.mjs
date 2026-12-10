import { spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'

export function checkFixture(jar, java) {
  const dir = mkdtempSync(path.join(tmpdir(), 'mojie-reply-check-'))
  const key = path.join(dir, 'provider.keys')
  writeFileSync(key, '1=' + randomBytes(32).toString('base64'), { mode: 0o600 })
  return {
    environment(port) {
      return { MOJIE_PROVIDER_KEY_FILE: key, MOJIE_PROVIDER_ALLOWED_ORIGINS: `http://127.0.0.1:${port}`,
        MOJIE_SESSION_SECURE: 'false', MOJIE_DATA_DIR: dir }
    },
    login(base, port) {
      const state = path.join(dir, 'session.json')
      const result = spawnSync(java, ['-Dloader.main=com.mojie.support.BrowserTestAccount',
        '-Dloader.path=' + path.join(path.dirname(jar), 'test-classes'), '-cp', jar,
        'org.springframework.boot.loader.launch.PropertiesLauncher', state, base, `http://127.0.0.1:${port}`],
      { stdio: 'inherit' })
      if (result.status !== 0) throw new Error('Test account setup failed')
      const [cookie] = JSON.parse(readFileSync(state, 'utf8')).cookies
      return `${cookie.name}=${cookie.value}`
    },
    close() { rmSync(dir, { recursive: true, force: true }) },
  }
}
