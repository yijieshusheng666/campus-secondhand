import test from 'node:test'
import assert from 'node:assert/strict'
import { createAiHealthClient, retryAfterMs } from '../src/utils/aiHealth.js'
import { normalizeKnowledgeSources, completeKnowledgeSources } from '../src/utils/knowledgeSources.js'

const health = (status=200, data={ready:true,available:true,embedding:{mode:'tfidf'}}, retry=null) =>
  ({ok:status === 200,status,headers:{get:()=>retry},json:async()=>data})

test('health cache shares an in-flight request and opening panel repeatedly does not probe upstream again', async () => {
  let now=0, calls=0, resolve
  const client=createAiHealthClient(() => {calls++;return new Promise(r=>{resolve=r})},()=>now)
  const first=client.check(), second=client.check()
  assert.equal(calls,1)
  resolve(health())
  assert.deepEqual(await first,{state:'ready',mode:'tfidf',reason:''})
  assert.equal(await second,await first)
  now=29999
  assert.equal((await client.check()).state,'ready')
  assert.equal(calls,1)
  now=30000
  const expired=client.check()
  assert.equal(calls,2)
  resolve(health())
  assert.equal((await expired).state,'ready')
})

test('429 honors Retry-After and remains unknown/limited rather than reporting service offline', async () => {
  let now=0,calls=0
  const client=createAiHealthClient(async()=> ++calls === 1 ? health(429,{},'75') : health(),()=>now)
  assert.equal((await client.check()).state,'limited')
  now=74999
  assert.equal((await client.check()).state,'limited')
  assert.equal(calls,1)
  now=75000
  assert.equal((await client.check()).state,'ready')
  assert.equal(calls,2)
  assert.equal(retryAfterMs(null,now),60000)
  assert.equal(retryAfterMs('Thu, 01 Jan 1970 00:02:00 GMT',now),45000)
})

test('failed readiness and network status recover with bounded retries', async () => {
  let now=0,calls=0
  const client=createAiHealthClient(async()=> {
    if (++calls === 1) throw new Error('offline')
    if(calls===2) return health(200,{ready:false,available:false})
    return health()
  },()=>now)
  assert.equal((await client.check()).state,'unknown')
  assert.equal((await client.check()).state,'unknown')
  now=10000
  assert.equal((await client.check()).state,'unavailable')
  now=20000
  assert.equal((await client.check()).state,'ready')
  assert.equal(calls,3)
})

const src={type:'knowledge',id:'FAQ_1',title:'示例',snippet:'<script>evil</script>',source:'资料',url:'javascript:alert(1)'}
test('knowledge source metadata only accepts bounded known public fields and deduplicates',()=>{
  assert.deepEqual(normalizeKnowledgeSources([
    null, {}, src, {...src}, {...src,id:'../admin'}, {...src,id:'PRIVATE',type:'personal'}, {...src,id:'EMPTY',title:''}
  ]), [{id:'FAQ_1',title:'示例',source:'资料',snippet:'<script>evil</script>',updated:''}])
})

test('knowledge citations are only for completed public answers; explicit terminal metadata is authoritative',()=>{
  const good={complete:true,ok:true,mode:'extractive',payload:{sources:[src]}}
  assert.equal(completeKnowledgeSources(good,[]).length,1)
  assert.deepEqual(completeKnowledgeSources({...good,payload:{sources:[]}},[src]),[])
  for(const bad of [{...good,personal:true},{...good,mode:'personal'},{...good,complete:false},
    {...good,ok:false},{...good,payload:{sources:[src],refused:true}}]) {
    assert.deepEqual(completeKnowledgeSources(bad,[src]),[])
  }
  assert.deepEqual(completeKnowledgeSources(good,[src],{personal:true}),[])
  assert.deepEqual(completeKnowledgeSources(good,[src],{refused:true}),[])
  assert.equal(completeKnowledgeSources({...good,payload:{}},[src]).length,1)
})
