import React, { useLayoutEffect, useRef, useState } from 'react'
import { isPreferencesPath, useNavigation } from './useNavigation.js'
import { ProjectHome } from '../features/projects/ProjectHome.jsx'
import { Workspace } from '../features/workspace/Workspace.jsx'
import { AppPreferences } from '../features/preferences/AppPreferences.jsx'

export default function App() {
  const { path, index, settingsFrom, previousPath, navigate, leaveGuard } = useNavigation()
  const [skillRevision, setSkillRevision] = useState(0)
  const preferencesOpen = isPreferencesPath(path)
  const lastView = useRef(null), returnPoint = useRef(null)
  const originView = preferencesOpen ? (settingsFrom && lastView.current === settingsFrom.index ? settingsFrom.path : null) : path
  const parts = originView?.split(/[?#]/)[0].split('/') || []
  const projectId = parts[1] === 'projects' ? parts[2] : null

  useLayoutEffect(() => {
    if (preferencesOpen) {
      returnPoint.current = settingsFrom
    } else {
      lastView.current = index
      if (returnPoint.current?.index === index) {
        document.querySelector('.appSettingsButton')?.focus({ preventScroll: true })
        document.documentElement.scrollTop = returnPoint.current.scrollY
      }
      returnPoint.current = null
    }
  }, [index, preferencesOpen, settingsFrom])

  function returnFromPreferences() {
    if (settingsFrom) window.history.go(settingsFrom.index - index)
    else navigate('/', { replace: true })
  }
  return <>
    {originView && <div hidden={preferencesOpen}>
      {projectId
        ? <Workspace key={projectId} projectId={projectId} path={originView} leaveGuard={leaveGuard} navigate={navigate}
          preferencesOpen={preferencesOpen} skillRevision={skillRevision} />
        : <ProjectHome open={id => navigate(`/projects/${id}`)} onSettings={navigate} />}
    </div>}
    {preferencesOpen && <AppPreferences key={path.split(/[?#]/)[0]} path={path} previousPath={previousPath} navigate={navigate} leaveGuard={leaveGuard}
      returnPath={settingsFrom?.path} onReturn={returnFromPreferences} onSkillsChange={() => setSkillRevision(value => value + 1)} />}
  </>
}
