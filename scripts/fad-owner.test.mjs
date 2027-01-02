import assert from 'node:assert/strict'
import test from 'node:test'

import { fetchTesters, OWNER_SHA256, pickOwner, sha256 } from './fad-owner.mjs'

const tester = (email) => ({ name: `projects/1/testers/${email}` })
const hash = sha256('owner@example.com')

test('ハッシュの合う1人だけを選び、ほかの人は選ばない', () => {
  const list = [tester('100%someone@example.com'), tester('Owner@Example.com')]
  assert.equal(pickOwner(list, hash), 'Owner@Example.com')
  assert.throws(() => pickOwner([tester('someone@example.com')], hash), /1 人の中に持ち主が居ない/)
  assert.throws(() => pickOwner([], hash), /0 人の中に/)
})

test('宛先は持ち主1人のハッシュに固定されている', () => {
  // 宛先を変えるには、この値を変える PR が要る
  assert.equal(OWNER_SHA256, 'a0b21ea3a8b178b252e57ae5ddfdd978211fba7d4ff439b6b4dbbffb55c61be4')
})

test('一覧は次のページまで読み、失敗した時は本文を出さずに止まる', async () => {
  const pages = { '': { testers: [tester('a@example.com')], nextPageToken: 'p2' }, p2: { testers: [tester('b@example.com')] } }
  const ok = async (url) => ({ ok: true, json: async () => pages[url.searchParams.get('pageToken') ?? ''] })
  assert.equal((await fetchTesters('1', 't', ok)).length, 2)
  const ng = async () => ({ ok: false, status: 403, text: async () => 'owner@example.com' })
  await assert.rejects(fetchTesters('1', 't', ng), (e) => /HTTP 403/.test(e.message) && !e.message.includes('@'))
})

test('JSON でない 200 は、本文を引かない決まった文で止まる', async () => {
  const html = async () => ({ ok: true, status: 200, json: async () => JSON.parse('a@ex.com') })
  await assert.rejects(fetchTesters('1', 't', html), { message: 'テスターの一覧が JSON でない（HTTP 200）' })
})
