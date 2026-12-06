import React, { useLayoutEffect, useRef, useState } from 'react'
import { isSettingsPath, useNavigation } from './useNavigation.js'
import { ProjectHome } from '../features/projects/ProjectHome.jsx'
import { Workspace } from '../features/workspace/Workspace.jsx'
import { AppSettings } from '../features/preferences/AppSettings.jsx'

export default function App() {
  const { path, index, settingsFrom, previousPath, navigate, leaveGuard } = useNavigation()
  const [skillRevision, setSkillRevision] = useState(0)
  const settingsOpen = isSettingsPath(path)
  const lastView = useRef(null), returnPoint = useRef(null)
  const originView = settingsOpen ? (settingsFrom && lastView.current === settingsFrom.index ? settingsFrom.path : null) : path
  const parts = originView?.split(/[?#]/)[0].split('/') || []
  const projectId = parts[1] === 'projects' ? parts[2] : null
  const chapterId = parts[3] === 'chapters' ? parts[4] : null

  useLayoutEffect(() => {
    if (settingsOpen) {
      returnPoint.current = settingsFrom
    } else {
      lastView.current = index
      if (returnPoint.current?.index === index) {
        document.querySelector('.appSettingsButton')?.focus({ preventScroll: true })
        document.documentElement.scrollTop = returnPoint.current.scrollY
      }
      returnPoint.current = null
    }
  }, [index, settingsOpen, settingsFrom])

  function returnFromSettings() {
    if (settingsFrom) window.history.go(settingsFrom.index - index)
    else navigate('/', { replace: true })
  }
  return <>
    {originView && <div hidden={settingsOpen}>
      {projectId
        ? <Workspace key={projectId} projectId={projectId} selectedChapterId={chapterId} navigate={navigate}
          onSettings={navigate} applicationSettingsOpen={settingsOpen} skillRevision={skillRevision} />
        : <ProjectHome open={(id, proposals) => navigate(`/projects/${id}${proposals ? '?proposals=pending' : ''}`)} onSettings={navigate} />}
    </div>}
    {settingsOpen && <AppSettings key={path.split(/[?#]/)[0]} path={path} previousPath={previousPath} navigate={navigate} leaveGuard={leaveGuard}
      returnPath={settingsFrom?.path} onReturn={returnFromSettings} onSkillsChange={() => setSkillRevision(value => value + 1)} />}
  </>
}
