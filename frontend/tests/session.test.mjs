import test from 'node:test'
import assert from 'node:assert/strict'

const values = new Map([['token','legacy'], ['user','{"id":666,"role":"admin"}'], ['addressList','private'], ['chatHistory:1','private']])
globalThis.localStorage = {
  get length() { return values.size }, key: i => [...values.keys()][i],
  getItem:key => values.get(key) ?? null, setItem:(key,value)=>values.set(key,value), removeItem:key=>values.delete(key)
}
const session = await import('../src/session.js')
const { streamResponse } = await import('../src/api.js')
const user = id => ({ id, role:'user', username:'同学' + id })
const json = (body, status=200) => new Response(JSON.stringify(body), { status, headers:{'Content-Type':'application/json'} })

test('legacy browser identity and sensitive transcripts/addresses are removed', () => {
  assert.equal(session.currentUser.value, null)
  for (const key of ['token','user','addressList','chatHistory:1']) assert.equal(values.has(key), false)
})
test('session revalidation cannot restore earlier account after switch', async () => {
  let finish
  globalThis.fetch = () => new Promise(resolve => { finish = resolve })
  const work = session.refreshSession({ force:true })
  session.setUser(user(2), 'do-not-persist')
  finish(json({ success:true, user:user(1) }))
  await work
  assert.equal(session.currentUser.value.id,2)
  assert.equal(values.has('token'),false)
  assert.equal(values.has('user'),false)
  session.patchUser({role:'admin',id:9,username:'新昵称'})
  assert.equal(session.currentUser.value.id,2)
  assert.equal(session.currentUser.value.role,'user')
  assert.equal(session.currentUser.value.username,'新昵称')
})
test('logout uses guarded same-origin POST and removes live user', async () => {
  globalThis.fetch = (url, config) => {
    assert.equal(url,'/api/auth/logout')
    assert.equal(config.method,'POST')
    assert.equal(config.credentials,'same-origin')
    assert.equal(config.headers['X-CSRF-Guard'],'1')
    return Promise.resolve(json({success:true}))
  }
  await session.logoutSession()
  assert.equal(session.currentUser.value,null)
})
test('failed server validation removes sensitive profile rather than trusting cache', async () => {
  session.setUser(user(4))
  globalThis.fetch=()=>Promise.resolve(json({success:false},401))
  const current=await session.refreshSession({force:true})
  assert.equal(current,null)
})
test('SSE POST shares auth header policy and handles 401, 429, wrong type', async () => {
  session.setUser(user(5))
  globalThis.fetch=(url,config)=>{
    assert.equal(url,'/api/ai/chat/stream')
    assert.equal(config.credentials,'same-origin')
    assert.equal(config.headers['X-CSRF-Guard'],'1')
    assert.equal(config.headers.Authorization,undefined)
    return Promise.resolve(json({message:'limited'},429))
  }
  await assert.rejects(streamResponse('/ai/chat/stream',{question:'test'}), e=>e.status===429)
  assert.equal(session.currentUser.value.id,5)
  globalThis.fetch=()=>Promise.resolve(json({},401))
  await assert.rejects(streamResponse('/ai/chat/stream',{}),e=>e.status===401)
  assert.equal(session.currentUser.value,null)
  globalThis.fetch=()=>Promise.resolve(json({}))
  await assert.rejects(streamResponse('/ai/chat/stream',{}),/有效的流式响应/)
})
