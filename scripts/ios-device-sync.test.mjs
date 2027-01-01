import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { chmodSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

import { sha256 } from './fad-owner.mjs'

const dir = fileURLToPath(new URL('../.github/workflows/', import.meta.url))
const load = (file) =>
  JSON.parse(execFileSync('ruby', ['-ryaml', '-rjson', '-e', 'puts JSON.generate(YAML.load_file(ARGV[0]))', path.join(dir, file)], { encoding: 'utf8' }))
const { jobs } = load('ios-device-sync.yml')

const FAKE = 'nobody@example.com'
const OWNER = /a0b21ea3[0-9a-f]{56}/g

/** workflow の run を、偽の道具だけを PATH の先頭に置いた空のフォルダで流す */
function run(scripts, { stubs, email = '' }) {
  const cwd = mkdtempSync(path.join(tmpdir(), 'ios-device-sync-'))
  try {
    for (const [name, body] of Object.entries(stubs)) {
      writeFileSync(path.join(cwd, name), `#!/bin/sh\n${body}\n`)
      chmodSync(path.join(cwd, name), 0o755)
    }
    writeFileSync(path.join(cwd, 'event.json'), JSON.stringify({ inputs: { tester_email: email } }))
    const env = { ...process.env, PATH: `${cwd}:${process.env.PATH}`, GITHUB_EVENT_PATH: path.join(cwd, 'event.json'), FAD_ACCESS_TOKEN: 't', FAD_PROJECT_NUMBER: '1', FAD_GROUP: 'g', TEAM_ID: 'T' }
    let out = ''
    for (const script of scripts) {
      const r = spawnSync('bash', ['-e', '-c', script], { cwd, env, encoding: 'utf8' })
      out += r.stdout + r.stderr
      if (r.status !== 0) return { status: r.status, out }
    }
    return { status: 0, out }
  } finally {
    rmSync(cwd, { recursive: true, force: true })
  }
}

// 持ち主のアドレスは持たないので、照合の値だけを架空のアドレスのものに差し替える
const invite = jobs['register-tester'].steps.filter((s) => s.run).map((s) => s.run.replace(OWNER, sha256(FAKE)))
const curlOk = { curl: "printf '{}\\n200'" }
// ::add-mask:: の行は runner が隠すので、漏れに数えない
const shown = (out, value) => out.split('\n').filter((l) => l.includes(value) && !l.startsWith('::add-mask::'))

test('アドレスの入力をどの workflow の式にも書かない', () => {
  const bad = /tester_email|toJSON\(\s*(inputs|github\.event)\s*\)/i
  const walk = (node, key) => {
    if (typeof node === 'string') {
      const expressions = key === 'if' ? [node] : (node.match(/\$\{\{[\s\S]*?\}\}/g) ?? [])
      for (const e of expressions) assert.doesNotMatch(e, bad)
    } else if (node && typeof node === 'object') {
      for (const [k, v] of Object.entries(node)) walk(v, k)
    }
  }
  for (const file of readdirSync(dir).filter((f) => /\.ya?ml$/.test(f))) walk(load(file))
  assert.match(jobs['register-tester'].if, /inputs\.invite/)
  assert.match(readFileSync(path.join(dir, 'ios-device-sync.yml'), 'utf8'), /invite:\n(.*\n){3} +type: boolean/)
})

test('招待は最初に伏せてから通る', () => {
  const r = run(invite, { stubs: curlOk, email: FAKE })
  assert.equal(r.status, 0, r.out)
  assert.ok(r.out.startsWith(`::add-mask::${FAKE}\n`))
  assert.match(r.out, /batchJoin: ok/)
  assert.deepEqual(shown(r.out, FAKE), [])
})

test('空・形の違う・持ち主でないアドレスは、値を出さずに API の前で止まる', () => {
  const stubs = { curl: 'echo CURL_CALLED; exit 1' }
  for (const email of ['', 'leak-marker', `${FAKE}\nleak-marker`, 'someone-else@example.com']) {
    const r = run(invite, { stubs, email })
    assert.equal(r.status, 1)
    assert.doesNotMatch(r.out, /CURL_CALLED/)
    if (email) assert.deepEqual(shown(r.out, email.split('\n').at(-1)), [])
  }
})

test('端末の登録は成否と件数と終了コードだけを出す', () => {
  const register = jobs['sync-devices'].steps.find((s) => s.run?.includes('fastlane run register_devices')).run
  const curl = `echo '{"testerUdids":[{"udid":"FAKE-UDID-0001","name":"FAKE-DEVICE"}]}'`
  for (const code of [0, 7]) {
    const fastlane = `echo 'FAKE-DEVICE FAKE-UDID-0001'; echo 'FAKE-DEVICE FAKE-UDID-0001' >&2; exit ${code}`
    const r = run([register], { stubs: { curl, fastlane } })
    assert.equal(r.status, code, r.out)
    assert.match(r.out, new RegExp(`register_devices ${code ? '失敗' : '成功'} devices=1 exit=${code}`))
    assert.doesNotMatch(r.out, /FAKE-/)
  }
})
