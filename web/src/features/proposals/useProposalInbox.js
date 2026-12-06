import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../../shared/api/client.js'

export function useProposalInbox(projectId) {
  const [counts, setCounts] = useState(null)
  const request = useRef(0)
  const refresh = useCallback(async () => {
    const token = ++request.current
    try {
      const value = await api(`/projects/${projectId}/edit-proposals/summary`)
      if (token !== request.current) return
      setCounts(value)
    } catch { /* Keep the last known count until refresh succeeds. */ }
  }, [projectId])
  useEffect(() => {
    setCounts(null); refresh()
    const onVisible = () => { if (!document.hidden) refresh() }
    const timer = window.setInterval(onVisible, 10000)
    window.addEventListener('focus', onVisible)
    document.addEventListener('visibilitychange', onVisible)
    return () => {
      request.current++; window.clearInterval(timer)
      window.removeEventListener('focus', onVisible)
      document.removeEventListener('visibilitychange', onVisible)
    }
  }, [refresh])
  return { counts, refresh }
}
