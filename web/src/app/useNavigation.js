import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'

function currentPath() {
  return window.location.pathname + window.location.search + window.location.hash
}

export function isPreferencesPath(path) {
  return /^\/settings(?:[/?#]|$)/.test(path)
}

function readLocation() {
  const state = window.history.state
  return { path: currentPath(), index: state?.index ?? 0, settingsFrom: state?.settingsFrom, previousPath: state?.previousPath }
}

export function useNavigation() {
  const [location, setLocation] = useState(readLocation)
  const current = useRef(location)
  const leaveGuard = useRef(null)

  useLayoutEffect(() => {
    if (window.history.state?.index == null) {
      window.history.replaceState({ ...window.history.state, index: 0 }, '')
    }
  }, [])

  const commit = useCallback(next => {
    current.current = next
    setLocation(next)
  }, [])

  useEffect(() => {
    function onPopState() {
      const next = readLocation(), previous = current.current
      if (previous.index === next.index && previous.path === next.path) return
      if (leaveGuard.current && !leaveGuard.current(next.path)) {
        // Undo the traversal without adding an entry or remounting the edited form.
        window.history.go(previous.index - next.index)
        return
      }
      commit(next)
    }
    window.addEventListener('popstate', onPopState)
    return () => window.removeEventListener('popstate', onPopState)
  }, [commit])

  const navigate = useCallback((path, { replace = false } = {}) => {
    if (currentPath() === path || (leaveGuard.current && !leaveGuard.current(path))) return
    const previous = current.current
    const state = { index: previous.index + (replace ? 0 : 1), previousPath: replace ? previous.previousPath : currentPath() }
    if (isPreferencesPath(path)) {
      state.settingsFrom = isPreferencesPath(previous.path) ? previous.settingsFrom
        : { path: currentPath(), index: previous.index, scrollY: window.scrollY }
    }
    window.history[replace ? 'replaceState' : 'pushState'](state, '', path)
    commit(readLocation())
  }, [commit])

  return { ...location, navigate, leaveGuard }
}
