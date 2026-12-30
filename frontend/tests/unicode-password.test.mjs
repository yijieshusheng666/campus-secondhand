import test from 'node:test'
import assert from 'node:assert/strict'
import { validStrongPassword } from '../src/utils/sessionPolicy.js'

test('Unicode letters and decimal digits use the same strong-password policy as the server', () => {
  for (const password of [
    '汉字学生测试密码甲乙丙1',
    'LongPassword１２',
    '𐐀Abcdefghi12',
    'Abcdefghij1😀',
    '汉'.repeat(23) + 'a12', // exactly 72 UTF-8 bytes
    'Aa1' + 'x'.repeat(61),  // exactly 64 UTF-16 units
    '𐐀'.repeat(5) + '1x' // 12 UTF-16 units, supplementary letters
  ]) assert.equal(validStrongPassword(password), true, 'Unicode/length valid password')
  for (const password of [
    'Admin12345678', 'TEST12345678',
    'Abcdefghijk²', // a number, but not a decimal digit
    '😀'.repeat(6) + '123', // emoji are not letters
    '汉'.repeat(24) + '1', // 73 bytes
    'Aa1' + 'x'.repeat(62),
    'Abcdefghi1😀' + '\uD800', // malformed surrogate, not a valid UTF-8 secret
    'Short123'
  ]) assert.equal(validStrongPassword(password), false, 'unsafe/invalid password')
})
