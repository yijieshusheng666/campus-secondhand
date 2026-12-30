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


test('transport outage clears private state, bounded forced retries recover same cookie without logout', async () => {
  const realNow = Date.now
  let now = realNow()
  Date.now = () => now
  let calls = 0
  try {
    session.setUser(user(60))
    globalThis.fetch = async () => {
      calls++
      throw new TypeError('simulated failed fetch')
    }
    assert.equal(await session.refreshSession({ force: true }), null)
    assert.equal(session.sessionStatus.value, 'unavailable')
    assert.equal(session.currentUser.value, null)
    assert.equal(session.sessionRetryReady.value, false)
    // Real browser trace previously showed 1926 requests in 10 s. Route/focus
    // force and normal sessionReady calls must all respect the same backoff.
    await Promise.all(Array.from({ length: 1926 }, (_, i) => session.refreshSession({ force: i % 2 === 0 })))
    assert.equal(calls, 1)
    now += 1999
    await session.refreshSession({ force: true })
    assert.equal(calls, 1)

    now += 1
    globalThis.fetch = async () => {
      calls++
      return json({ success: false }, 503)
    }
    await session.refreshSession({ force: true })
    assert.equal(calls, 2)
    assert.equal(session.sessionStatus.value, 'unavailable')
    now += 3999
    await session.sessionReady()
    assert.equal(calls, 2)
    now += 1
    globalThis.fetch = async () => {
      calls++
      return json({ success: true, user: user(60) })
    }
    assert.equal((await session.refreshSession({ force: true })).id, 60)
    assert.equal(calls, 3)
    assert.equal(session.sessionStatus.value, 'authenticated')
    assert.equal(session.sessionRetryReady.value, true)
  } finally {
    Date.now = realNow
    session.clearSession()
  }
})

test('only authoritative 401 is anonymous; malformed success and 503 are unavailable', async () => {
  session.setUser(user(61))
  globalThis.fetch = async () => json({ success: true, user: { id: 'invalid', role: 'admin' } })
  await session.refreshSession({ force: true })
  assert.equal(session.sessionStatus.value, 'unavailable')
  assert.equal(session.currentUser.value, null)
  session.setUser(user(61))
  globalThis.fetch = async () => json({ success: false }, 503)
  await session.refreshSession({ force: true })
  assert.equal(session.sessionStatus.value, 'unavailable')
  session.setUser(user(61))
  globalThis.fetch = async () => json({ success: false }, 401)
  await session.refreshSession({ force: true })
  assert.equal(session.sessionStatus.value, 'anonymous')
  assert.equal(session.currentUser.value, null)
})

test('one flight for concurrent refreshes; invalidation aborts and fences an earlier response', async () => {
  let finishOld, finishNew, oldSignal
  let calls = 0
  session.setUser(user(62))
  globalThis.fetch = (_url, cfg) => {
    calls++
    return new Promise(resolve => {
      if (calls === 1) {
        finishOld = resolve
        oldSignal = cfg.signal
      } else finishNew = resolve
    })
  }
  const old = session.refreshSession({ force: true })
  const peers = Array.from({ length: 40 }, () => session.refreshSession({ force: true }))
  assert.equal(calls, 1)
  const newer = session.refreshSession({ invalidate: true, force: true })
  assert.equal(calls, 2)
  assert.equal(oldSignal.aborted, true)
  assert.equal(session.currentUser.value, null)
  assert.equal(session.sessionStatus.value, 'unknown')
  finishOld(json({ success: true, user: user(62) }))
  await Promise.all([old, ...peers])
  assert.equal(session.currentUser.value, null)
  assert.equal(session.sessionChecking.value, true)
  finishNew(json({ success: true, user: user(63) }))
  await newer
  assert.equal(session.currentUser.value.id, 63)
  assert.equal(session.sessionChecking.value, false)
  assert.equal(session.sessionStatus.value, 'authenticated')
  session.clearSession()
})

test('server-side role/password status transition fences previously privileged requests', async () => {
  session.setUser({ ...user(64), role: 'admin' })
  const prior = session.sessionGeneration()
  globalThis.fetch = async () => json({ success: true, user: { ...user(64), role: 'user', mustChangePassword: true } })
  await session.refreshSession({ force: true })
  assert.equal(session.currentUser.value.role, 'user')
  assert.equal(session.currentUser.value.mustChangePassword, true)
  assert.ok(session.sessionGeneration() > prior)
  session.clearSession()
})
