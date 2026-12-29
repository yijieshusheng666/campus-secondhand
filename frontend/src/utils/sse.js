// SSE framing follows the EventSource line protocol: support LF, CRLF and CR,
// including a CRLF split across byte chunks, and combine all data lines.
export function createSseParser(onEvent, maxEventBytes = 1024 * 1024) {
  let line = '', eventType = '', lines = [], size = 0, skipLF = false

  function dispatchLine(current) {
    if (current === '') {
      if (lines.length) {
        const text = lines.join('\n')
        let payload
        try { payload = JSON.parse(text) } catch { throw new Error('流式响应格式错误') }
        if (!payload || typeof payload !== 'object' || Array.isArray(payload)) throw new Error('流式事件格式错误')
        if (eventType && eventType !== 'message' && payload.event && eventType !== payload.event) {
          throw new Error('流式事件类型冲突')
        }
        onEvent({ ...payload, event: payload.event || eventType || 'message' })
      }
      eventType = ''
      lines = []
      size = 0
      return
    }
    if (current.startsWith(':')) return // heartbeat/comment
    const colon = current.indexOf(':')
    const name = colon < 0 ? current : current.slice(0, colon)
    let value = colon < 0 ? '' : current.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1)
    if (name === 'event') eventType = value
    if (name === 'data') {
      size += value.length + 1
      if (size > maxEventBytes) throw new Error('流式事件过大')
      lines.push(value)
    }
  }

  return {
    feed(chunk) {
      for (const char of chunk) {
        if (skipLF) {
          skipLF = false
          if (char === '\n') continue
        }
        if (char === '\r' || char === '\n') {
          dispatchLine(line)
          line = ''
          skipLF = char === '\r'
        } else {
          line += char
          if (line.length + size > maxEventBytes) throw new Error('流式事件过大')
        }
      }
    },
    // An unfinished SSE frame is not a complete event. It cannot count as done.
    finish() { return line === '' && lines.length === 0 }
  }
}

export async function readSse(body, onEvent, { maxChars = 4 * 1024 * 1024 } = {}) {
  const reader = body.getReader()
  const decoder = new TextDecoder('utf-8', { fatal: true })
  let doneEvent = null, terminalError = null, personal = false, total = 0, delta = ''
  const parser = createSseParser(payload => {
    if (doneEvent || terminalError) return
    if (payload.personal === true || payload.mode === 'personal_unavailable' || payload.mode === 'personal') personal = true
    switch (payload.event) {
      case 'meta':
      case 'log':
        onEvent(payload)
        break
      case 'delta':
        if (typeof payload.text !== 'string') throw new Error('无效的流式文本')
        delta += payload.text
        onEvent(payload)
        break
      case 'error':
        // Python may supply replacement text and then an explicit done. Other
        // failures (including Java transport failure) are terminal, never success.
        if (typeof payload.text === 'string' && payload.text.length) {
          delta = payload.text
          onEvent(payload)
        } else {
          terminalError = payload
          onEvent(payload)
        }
        break
      case 'done':
        if (typeof payload.answer !== 'string' && !delta && payload.mode !== 'refused') {
          throw new Error('流式响应缺少正文')
        }
        doneEvent = payload
        onEvent(payload)
        break
      default:
        // Unknown extensions do not change terminal status.
        break
    }
  })
  try {
    while (!doneEvent && !terminalError) {
      const { value, done } = await reader.read()
      if (done) break
      const decoded = decoder.decode(value, { stream: true })
      total += decoded.length
      if (total > maxChars) throw new Error('流式响应过大')
      parser.feed(decoded)
    }
    if (!doneEvent && !terminalError) parser.feed(decoder.decode())
    if (terminalError) return { ok: false, personal, error: terminalError }
    if (!doneEvent) return { ok: false, personal, truncated: true }
    const answer = typeof doneEvent.answer === 'string' ? doneEvent.answer : delta
    return { ok: !!answer && !['unavailable','personal_unavailable'].includes(doneEvent.mode),
      complete: true, personal, mode: doneEvent.mode, answer, payload: doneEvent }
  } finally {
    try { await reader.cancel() } catch { /* Stream already closed or aborted. */ }
    reader.releaseLock()
  }
}
