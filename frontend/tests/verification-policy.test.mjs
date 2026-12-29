import test from 'node:test'
import assert from 'node:assert/strict'
import { maskedStudentId, adminUserListRow, pendingVerificationDetail, verificationLabel, verificationState, canWithdrawVerification, validEvidenceReference } from '../src/utils/verificationPolicy.js'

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
