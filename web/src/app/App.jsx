import React, { lazy, Suspense, useLayoutEffect, useRef, useState } from 'react'
import { isPreferencesPath, useNavigation } from './useNavigation.js'
import { ProjectHome } from '../features/projects/ProjectHome.jsx'

function lazyPage(load) {
  return lazy(() => load().catch(() => ({ default: PageLoadError })))
}

function PageLoadError({ onReturn, navigate }) {
  return <main role="alert">
    <p>页面加载失败。请先返回并保存草稿，再刷新页面。</p>
    <button type="button" onClick={onReturn || (() => navigate('/'))}>返回</button>
  </main>
}

const Workspace = lazyPage(() => import('../features/workspace/Workspace.jsx'))
const AppPreferences = lazyPage(() => import('../features/preferences/AppPreferences.jsx'))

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
        ? <Suspense fallback={<p role="status">正在加载工作台…</p>}>
          <Workspace key={projectId} projectId={projectId} path={originView} leaveGuard={leaveGuard} navigate={navigate}
            preferencesOpen={preferencesOpen} skillRevision={skillRevision} />
        </Suspense>
        : <ProjectHome open={id => navigate(`/projects/${id}`)} onSettings={navigate} />}
    </div>}
    {preferencesOpen && <Suspense fallback={<p role="status">正在加载设置…</p>}>
      <AppPreferences key={path.split(/[?#]/)[0]} path={path} previousPath={previousPath} navigate={navigate} leaveGuard={leaveGuard}
        returnPath={settingsFrom?.path} onReturn={returnFromPreferences} onSkillsChange={() => setSkillRevision(value => value + 1)} />
    </Suspense>}
  </>
}
