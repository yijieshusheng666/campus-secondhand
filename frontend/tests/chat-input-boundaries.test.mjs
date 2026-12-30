import test from 'node:test'
import assert from 'node:assert/strict'
import { MAX_CHAT_CODEPOINTS, codePointLength, chatQuestionError, chatHistoryContent } from '../src/utils/chatInput.js'

test('question boundary is Unicode scalar count, not UTF16 length', () => {
  assert.equal(MAX_CHAT_CODEPOINTS, 500)
  assert.equal(codePointLength('🧪'.repeat(500)), 500)
  assert.equal(chatQuestionError(' 🧪'.trim() + '🧪'.repeat(499)), '')
  assert.match(chatQuestionError('界'.repeat(501)), /最多 500 字/)
  assert.match(chatQuestionError('🧪'.repeat(501)), /最多 500 字/)
  assert.match(chatQuestionError('有效\0无效'), /无效字符/)
})
test('long completed response is bounded for next turn without splitting pairs', () => {
  const answer = '🧪'.repeat(520) + '后文'
  const bounded = chatHistoryContent(answer)
  assert.equal(codePointLength(bounded), 500)
  assert.equal(bounded, '🧪'.repeat(500))
  assert.equal(chatHistoryContent('有效\0文本'), '有效文本')
  assert.equal(answer.length, 1042)
})
