import React, { createContext, useEffect, useState } from 'react'
import { api } from '../../shared/api/client.js'
import './account.css'

export const AccountContext = createContext(null)

export function AccountBoundary({ children }) {
  const [user, setUser] = useState(null), [checking, setChecking] = useState(true)
  const [busy, setBusy] = useState(false), [error, setError] = useState('')
  useEffect(() => {
    let active = true
    const expired = () => { setUser(null); setChecking(false) }
    const changed = event => { if (event.key === 'mojie:session-change') window.location.reload() }
    window.addEventListener('mojie:unauthenticated', expired)
    window.addEventListener('storage', changed)
    api('/auth/me').then(value => { if (active) setUser(value) })
      .catch(e => { if (active && e.status !== 401) setError(e.message) })
      .finally(() => { if (active) setChecking(false) })
    return () => {
      active = false
      window.removeEventListener('mojie:unauthenticated', expired)
      window.removeEventListener('storage', changed)
    }
  }, [])

  async function login(event) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    setBusy(true); setError('')
    try {
      const account = await api('/auth/login', 'POST', Object.fromEntries(fields))
      localStorage.setItem('mojie:session-change', crypto.randomUUID())
      setUser(account)
    } catch (e) { setError(e.message) }
    finally { setBusy(false) }
  }
  async function logout() {
    await api('/auth/logout', 'POST')
    localStorage.setItem('mojie:session-change', crypto.randomUUID())
    window.history.replaceState({}, '', '/')
    setUser(null)
  }

  if (checking) return <p className="loginStatus" role="status">正在读取账号…</p>
  if (user) return <AccountContext.Provider value={{ user, logout }} key={user.id}>{children}</AccountContext.Provider>
  return <main className="accountLogin"><form onSubmit={login}>
    <h1>登录墨界</h1>
    <label>用户名<input name="username" autoComplete="username" required maxLength={100} /></label>
    <label>密码<input name="password" type="password" autoComplete="current-password" required maxLength={1024} /></label>
    {error && <p className="error" role="alert">{error}</p>}
    <button disabled={busy}>{busy ? '正在登录…' : '登录'}</button>
  </form></main>
}
