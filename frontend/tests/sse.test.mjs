import test from 'node:test'
import assert from 'node:assert/strict'
import { createSseParser, readSse } from '../src/utils/sse.js'

function bytes(text, width = 1) {
  const data = new TextEncoder().encode(text)
  let i = 0
  return new ReadableStream({ pull(c) {
    if (i < data.length) { c.enqueue(data.slice(i, i+width)); i+=width }
    else c.close()
  } })
}
test('SSE supports CRLF across chunks and multiline data / UTF-8', async () => {
  const received=[]
  const text=': heartbeat\r\n\r\nevent: meta\r\ndata: {"personal":true}\r\n\r\ndata: {"event":"delta",\r\ndata: "text":"你好"}\r\n\r\ndata: {"event":"done","answer":"你好","mode":"personal"}\r\n\r\n'
  const result=await readSse(bytes(text), p=>received.push(p))
  assert.deepEqual(received.map(p=>p.event),['meta','delta','done'])
  assert.equal(result.ok,true);assert.equal(result.personal,true);assert.equal(result.answer,'你好')
})
test('CR-only separators support named error event without JSON event field', async () => {
  const result=await readSse(bytes('event: error\rdata: {"mode":"unavailable","message":"服务不可用"}\r\r',5),()=>{})
  assert.equal(result.ok,false); assert.equal(result.error.event,'error')
})
test('incomplete response or unframed done never counts as success', async () => {
  let result=await readSse(bytes('data: {"event":"delta","text":"片段"}\n\n'),()=>{})
  assert.equal(result.ok,false);assert.equal(result.truncated,true)
  result=await readSse(bytes('data: {"event":"done","answer":"未完成"}\n'),()=>{})
  assert.equal(result.truncated,true)
})
test('malformed JSON and oversize frames are rejected rather than silently ignored', async () => {
  await assert.rejects(readSse(bytes('data: {oops}\n\n'),()=>{}), /格式/)
  assert.throws(()=>createSseParser(()=>{},12).feed('data: 12345678901234567890'),/过大/)
})
test('model error can replace prior text but requires explicit terminal done', async () => {
  const text='data: {"event":"delta","text":"片段"}\n\ndata: {"event":"error","text":"个人数据不可用","personal":true}\n\ndata: {"event":"done","mode":"personal_unavailable","answer":"个人数据不可用"}\n\n'
  const result=await readSse(bytes(text, 11),()=>{})
  assert.equal(result.ok,false);assert.equal(result.complete,true); assert.equal(result.personal,true)
  assert.equal(result.answer,'个人数据不可用')
})
