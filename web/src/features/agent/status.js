export function statusName(status) {
  return ({ QUEUED: '排队中', RETRY_WAIT: '等待重试', RUNNING: '运行中', SUCCEEDED: '已完成', FAILED: '失败', CANCELLED: '已停止' })[status] || status
}

export const active = status => status === 'RETRY_WAIT' || status === 'QUEUED' || status === 'RUNNING'
