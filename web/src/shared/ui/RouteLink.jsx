import React from 'react'

export function RouteLink({ href, onNavigate, disabled = false, ...props }) {
  function follow(event) {
    if (disabled) { event.preventDefault(); return }
    if (event.button !== 0 || event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return
    event.preventDefault()
    onNavigate(href)
  }
  return <a {...props} href={href} aria-disabled={disabled || undefined} onClick={follow} />
}
