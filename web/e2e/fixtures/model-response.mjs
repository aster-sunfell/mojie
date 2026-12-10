export async function sendMessage(reply, body, message, instruction = '') {
  if (reply.destroyed) return
  if (!body.stream) {
    reply.writeHead(200, { 'content-type': 'application/json', connection: 'close' }).end(JSON.stringify(message))
    return
  }
  reply.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache', connection: 'close' })
  const event = value => {
    if (!reply.destroyed) reply.write(`event: ${value.type}\ndata: ${JSON.stringify(value)}\n\n`)
  }
  event({ type: 'message_start', message: { ...message, content: [], stop_reason: null, stop_sequence: null,
    usage: { ...message.usage, output_tokens: 0 } } })
  for (const [index, block] of message.content.entries()) {
    if (block.type === 'text') {
      event({ type: 'content_block_start', index, content_block: { type: 'text', text: '' } })
      const middle = Math.ceil(block.text.length / 2)
      for (const [part, text] of [block.text.slice(0, middle), block.text.slice(middle)].entries()) {
        if (part && instruction.includes('E2E_STREAM')) await new Promise(resolve => setTimeout(resolve, 2500))
        if (part && instruction.includes('E2E_STREAM_FAIL')) { reply.end(); return }
        event({ type: 'content_block_delta', index, delta: { type: 'text_delta', text } })
      }
    } else if (block.type === 'tool_use') {
      event({ type: 'content_block_start', index, content_block: { ...block, input: {} } })
      event({ type: 'content_block_delta', index, delta: { type: 'input_json_delta', partial_json: JSON.stringify(block.input) } })
    } else event({ type: 'content_block_start', index, content_block: block })
    event({ type: 'content_block_stop', index })
  }
  event({ type: 'message_delta', delta: { stop_reason: message.stop_reason, stop_sequence: null }, usage: message.usage })
  event({ type: 'message_stop' })
  if (!reply.destroyed) reply.end()
}
