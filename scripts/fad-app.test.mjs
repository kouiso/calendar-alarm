import assert from 'node:assert/strict'
import test from 'node:test'

import { pickAppId } from './fad-app.mjs'

const list = (result) => JSON.stringify({ status: 'success', result })

test('ID が完全に一致するアプリだけを選ぶ', () => {
  const android = [
    { appId: 'old', packageName: 'com.example' },
    { appId: 'new', packageName: 'com.example.app' },
  ]
  assert.equal(pickAppId(list(android), 'com.example.app'), 'new')
  assert.equal(pickAppId(list([{ appId: 'ios', bundleId: 'com.example.app' }]), 'com.example.app'), 'ios')
  assert.throws(() => pickAppId(list([]), 'com.example.app'), /アプリが無い/)
})

test('認証切れや壊れた出力を、アプリ無しと取り違えない', () => {
  assert.throws(() => pickAppId(JSON.stringify({ status: 'error', error: '401' }), 'x'), /取れない: 401/)
  assert.throws(() => pickAppId('', 'x'), /読めない/)
})
