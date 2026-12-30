import test from 'node:test'
import assert from 'node:assert/strict'
import { readRecipientAvailability, isRecipientUnavailable } from '../src/utils/conversationPolicy.js'

test('recipient availability only accepts an explicit trusted boolean header', () => {
  assert.equal(readRecipientAvailability({'x-conversation-recipient-available': 'true'}), true)
  assert.equal(readRecipientAvailability({'x-conversation-recipient-available': 'false'}), false)
  assert.equal(readRecipientAvailability({get: () => 'false'}), false)
  for (const bad of [undefined, {}, {'x-conversation-recipient-available': 'unknown'},
    {'x-conversation-recipient-available': 'TRUE'}, {'x-conversation-recipient-available': true}]) {
    assert.equal(readRecipientAvailability(bad), null)
  }
})
test('validation, transport, and arbitrary errors do not disable a recipient', () => {
  assert.equal(isRecipientUnavailable(400,{code:'RECIPIENT_UNAVAILABLE'}),true)
  assert.equal(isRecipientUnavailable(403,{code:'RECIPIENT_UNAVAILABLE'}),true)
  for (const [status,data] of [[400,{}],[403,{code:'CSRF_REJECTED'}],[503,{code:'RECIPIENT_UNAVAILABLE'}],
    [400,{message:'接收人不可用'}],[undefined,{}]]) assert.equal(isRecipientUnavailable(status,data),false)
})
