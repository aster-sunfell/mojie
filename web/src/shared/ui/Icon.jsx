import React from 'react'

const paths = {
  settings: <>
    <path d="M10.2 4.6 10.6 2.1 13.4 2.1 13.8 4.6
      15.9 5.5 18 4 20 6 18.5 8.1
      19.4 10.2 21.9 10.6 21.9 13.4 19.4 13.8
      18.5 15.9 20 18 18 20 15.9 18.5
      13.8 19.4 13.4 21.9 10.6 21.9 10.2 19.4
      8.1 18.5 6 20 4 18 5.5 15.9
      4.6 13.8 2.1 13.4 2.1 10.6 4.6 10.2
      5.5 8.1 4 6 6 4 8.1 5.5Z" />
    <circle cx="12" cy="12" r="3" />
  </>,
  search: <><circle cx="10.5" cy="10.5" r="6.5" /><path d="m16 16 4 4" /></>,
  plus: <path d="M12 5v14M5 12h14" />,
  check: <path d="m5 12 4 4L19 6" />,
  close: <path d="m6 6 12 12M6 18 18 6" />,
  send: <path d="M12 19V5m-6 6 6-6 6 6" />,
  stop: <rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor" stroke="none" />,
  loading: <path d="M20 12a8 8 0 1 1-8-8" />,
  refresh: <><path d="M20 7v5h-5M4 17v-5h5" /><path d="M6.1 7a7 7 0 0 1 11.6-2L20 8M4 16l2.3 3A7 7 0 0 0 18 17" /></>,
  menu: <path d="M4 6h16M4 12h16M4 18h16" />,
  chapters: <path d="M11 5h9M11 12h9M11 19h9M4 4l2-1v5M4 8h4M4 16a2 2 0 1 1 3 2l-3 3h4" />,
  list: <><path d="M9 6h11M9 12h11M9 18h11" /><path d="M4 6h1M4 12h1M4 18h1" /></>,
  columns: <><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M12 4v16" /></>,
  server: <><rect x="3" y="3" width="18" height="7" rx="2" /><rect x="3" y="14" width="18" height="7" rx="2" /><path d="M7 6.5h1m-1 11h1" /></>,
  user: <><circle cx="12" cy="8" r="4" /><path d="M4 21v-2a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v2" /></>,
  book: <><path d="M12 5c-3-2-6-2-9-1v15c3-1 6-1 9 1 3-2 6-2 9-1V4c-3-1-6-1-9 1Z" /><path d="M12 5v15" /></>,
  message: <path d="M21 11.5a8.5 8.5 0 0 1-8.5 8.5H4l-1 1v-9.5A8.5 8.5 0 0 1 11.5 3h1a8.5 8.5 0 0 1 8.5 8.5Z" />,
  history: <><path d="M3 11a9 9 0 1 1 2.6 7M3 4v7h7" /><path d="M12 7v5l3 2" /></>,
  skill: <path d="M9 3h3a2.5 2.5 0 1 0 5 0h3a1 1 0 0 1 1 1v5a2.5 2.5 0 1 0 0 5v6a1 1 0 0 1-1 1h-6a2.5 2.5 0 1 0-5 0H4a1 1 0 0 1-1-1v-6a2.5 2.5 0 1 0 0-5V4a1 1 0 0 1 1-1h5Z" />,
  arrowLeft: <path d="M20 12H4m6-6-6 6 6 6" />,
  file: <path d="M5 3h9l5 5v13H5zM14 3v6h5M9 13h6M9 17h4" />,
  folder: <path d="M2 6q0-2 2-2h5l3 3h8q2 0 2 2v9q0 2-2 2H4q-2 0-2-2z" />,
  chevronRight: <path d="m9 6 6 6-6 6" />,
  chevronLeft: <path d="m15 6-6 6 6 6" />,
  chevronUp: <path d="m6 15 6-6 6 6" />,
  chevronDown: <path d="m6 9 6 6 6-6" />,
  expand: <path d="M8 3H3v5M16 3h5v5M21 16v5h-5M8 21H3v-5" />,
  collapse: <path d="M3 8h5V3M21 8h-5V3M16 21v-5h5M8 21v-5H3" />,
  more: <><circle cx="5" cy="12" r="1" /><circle cx="12" cy="12" r="1" /><circle cx="19" cy="12" r="1" /></>,
  edit: <><path d="m15 4 5 5M4 20l4-1L20 7a2.8 2.8 0 0 0-4-4L4 15l-1 6ZM13 21h8" /></>,
  trash: <><path d="M3 6h18M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2" /><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6M10 11v6M14 11v6" /></>,
}

export function Icon({ name, size = 18 }) {
  return <svg viewBox="0 0 24 24" width={size} height={size} fill="none"
    stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"
    aria-hidden="true">{paths[name]}</svg>
}
