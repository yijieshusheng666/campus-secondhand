import test from 'node:test'
import assert from 'node:assert/strict'
import { maskedStudentId, adminUserListRow, pendingVerificationDetail, verificationLabel, verificationState, canWithdrawVerification, validEvidenceReference, validRealName, verificationHistoryEntry } from '../src/utils/verificationPolicy.js'

test('admin summary discards raw name, secrets and unmasked student ID defensively', () => {
  const row = adminUserListRow({ id: 3, username: '测试同学', stuid: '202600123456',
    realName: '真实姓名', evidenceReference:'私人资料', password:'bad', role:'user', verificationStatus:'PENDING' })
  assert.equal(row.stuid, '20***56')
  assert.equal(row.realName, undefined)
  assert.equal(row.evidenceReference, undefined)
  assert.equal(row.password, undefined)
  assert.equal(maskedStudentId('42'), '****')
})
test('single pending detail must match selected identity and explicit pending state', () => {
  const source = { id: 3, stuid:'202600123456',realName:'测试姓名',verificationStatus:'PENDING',extra:'secret' }
  assert.equal(pendingVerificationDetail(source, 4), null)
  assert.equal(pendingVerificationDetail({ ...source, verificationStatus:'APPROVED' }, 3), null)
  assert.deepEqual(pendingVerificationDetail(source,3), {
    id:3, stuid:'202600123456', realName:'测试姓名', verificationStatus:'PENDING' })
})
test('unknown and inconsistent state never claim human approval', () => {
  assert.equal(verificationState(null),'UNKNOWN')
  assert.equal(verificationLabel({ verificationStatus:'APPROVED', verified:false }), '核验状态暂不可用')
  assert.equal(verificationLabel({ verificationStatus:'PENDING', verified:false }), '待人工核验')
  assert.equal(verificationLabel({ verificationStatus:'NONE',verified:false }), '未实名')
})
test('withdrawal allowed only for existing identity review state', () => {
  for (const state of ['PENDING','APPROVED','REJECTED']) assert.equal(canWithdrawVerification(state),true)
  for (const state of ['NONE','UNKNOWN','UNVERIFIED']) assert.equal(canWithdrawVerification(state),false)
})
test('reference field accepts bounded identifiers, rejects free-form private material and links', () => {
  assert.equal(validEvidenceReference('校方-2026-003'),true)
  assert.equal(validEvidenceReference('SCH/2026:42'),true)
  for (const invalid of ['', '   ', '原始材料 内容', 'https://example.test/sensitive-doc', '13800138000', '123456789012345678', 'X'.repeat(121)]) {
    assert.equal(validEvidenceReference(invalid),false,invalid)
  }
})

test('retained history is independent of current review state and scoped to selected user', () => {
  const source = { id: 1, userId: 3, reviewerId: 2, approved: true,
    evidenceReference: 'SCH-2026-017', realName: '不要披露', stuid: '202600123456',
    reviewedAt: '2026-12-30T12:00:00', evidenceRedactedAt: null }
  assert.equal(verificationHistoryEntry(source, 4), null)
  assert.equal(verificationHistoryEntry(null, 3), null)
  const result = verificationHistoryEntry(source, 3)
  assert.equal(result.evidenceReference, 'SCH-2026-017')
  for (const privateField of ['realName','stuid','userId']) assert.equal(result[privateField], undefined)
  assert.equal(verificationHistoryEntry({ ...source, approved: 'true' }, 3), null)
  const malformed = verificationHistoryEntry({ ...source, evidenceReference: '原始材料 私密文本' }, 3)
  assert.equal(malformed.evidenceReference, null)
  assert.equal(malformed.evidenceHidden, true)
  const redacted = verificationHistoryEntry({ ...source, evidenceRedactedAt: '2026-12-31T12:00:00' }, 3)
  assert.equal(redacted.evidenceReference, null)
  assert.equal(redacted.evidenceHidden, false)
})

test('real names use Han code points with only internal nonrepeating middle-dot separators', () => {
  for (const value of ['李四','𠮷野','阿·甲','阿・甲','甲'.repeat(10),'　甲乙　']) assert.equal(validRealName(value), true, value)
  for (const value of ['', '··','・・','·甲','甲·','甲··乙','甲・·乙','甲','甲'.repeat(11),'甲 乙','Test甲','😀甲',42]) assert.equal(validRealName(value), false, String(value))
})
test('review identifier accepts Unicode maximum but rejects URLs and private-number shapes', () => {
  for (const value of ['X','SCH/2026:42','校方-2026-03','𠮷'.repeat(120),'A'.repeat(120),' SCH-1 ']) assert.equal(validEvidenceReference(value), true)
  for (const value of ['', '...', 'https://example.invalid/test','www.example.invalid','//example.invalid',
    'tel:00000000000','A'.repeat(121),'𠮷'.repeat(121),'00000000000','０００００００００００','000-0000-0000',
    '000000000000000','00000000000000000X','原始 资料','REF\n','REF\u0000','\ud800',42]) assert.equal(validEvidenceReference(value), false)
})
test('backend hidden marker never exposes conflicting legacy evidence even if a stale DTO includes it', () => {
  const row={id:1,userId:2,reviewerId:3,approved:true,evidenceReference:'SCH-1',evidenceHidden:true}
  const hidden=verificationHistoryEntry(row,2)
  assert.equal(hidden.evidenceReference,null)
  assert.equal(hidden.evidenceHidden,true)
  assert.equal(verificationHistoryEntry({...row,evidenceRedactedAt:'2026-12-30'},2).evidenceHidden,false)
})
