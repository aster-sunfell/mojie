import React from 'react'
import { RouteLink } from './RouteLink.jsx'
import { Icon } from './Icon.jsx'

export function BackLink({ children, ...props }) {
  return <RouteLink {...props} className="backLink">
    <Icon name="chevronLeft" size={16} />{children}
  </RouteLink>
}
