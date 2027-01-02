import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { createHmac } from 'node:crypto'
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'

import { sha256 } from './fad-owner.mjs'

const dir = fileURLToPath(new URL('../.github/workflows/', import.meta.url))
const load = (file) =>
  JSON.parse(execFileSync('ruby', ['-ryaml', '-rjson', '-e', 'puts JSON.generate(YAML.load_file(ARGV[0]))', path.join(dir, file)], { encoding: 'utf8' }))
const workflows = readdirSync(dir)
  .filter((f) => /\.ya?ml$/.test(f))
  .map(load)
const sync = load('ios-device-sync.yml')
const syncSteps = sync.jobs['sync-devices'].steps
const stepsOf = (wf) => Object.values(wf.jobs ?? {}).flatMap((j) => j.steps ?? [])

const FAKE = 'nobody@example.com'

/** workflow の run を、偽の道具を PATH の先頭に置いた空のフォルダで流す */
function run(scripts, { stubs = {}, files = {}, env: extra = {}, read = [] }) {
  const cwd = realpathSync(mkdtempSync(path.join(tmpdir(), 'ios-device-sync-')))
  try {
    for (const [name, body] of Object.entries(stubs)) {
      writeFileSync(path.join(cwd, name), `#!/bin/sh\n${body}\n`)
      chmodSync(path.join(cwd, name), 0o755)
    }
    for (const [name, body] of Object.entries(files)) {
      mkdirSync(path.dirname(path.join(cwd, name)), { recursive: true })
      writeFileSync(path.join(cwd, name), body)
    }
    const env = {
      ...process.env,
      PATH: `${cwd}:${process.env.PATH}`,
      GITHUB_OUTPUT: path.join(cwd, 'output'),
      GITHUB_STEP_SUMMARY: '/dev/null',
      FAD_ACCESS_TOKEN: 't',
      FAD_PROJECT_NUMBER: '1',
      FAD_GROUP: 'g',
      FAD_APP: '1:000:ios:x',
      TEAM_ID: 'T',
      ...(files['fetch.mjs'] ? { NODE_OPTIONS: `--import=${pathToFileURL(path.join(cwd, 'fetch.mjs'))}` } : {}),
      ...extra,
    }
    let out = ''
    let status = 0
    for (const script of scripts) {
      const r = spawnSync('bash', ['-e', '-c', script], { cwd, env, encoding: 'utf8' })
      out += r.stdout + r.stderr
      status = r.status
      if (status !== 0) break
    }
    const got = read.map((f) => (existsSync(path.join(cwd, f)) ? readFileSync(path.join(cwd, f), 'utf8') : null))
    return { status, out, got }
  } finally {
    rmSync(cwd, { recursive: true, force: true })
  }
}

const invite = sync.jobs['register-tester'].steps.filter((s) => s.run).map((s) => s.run)
// 持ち主のアドレスは持たないので、写しの照合の値だけを架空のアドレスのものに差し替える
const fadOwner = readFileSync(new URL('./fad-owner.mjs', import.meta.url), 'utf8').replace(/a0b21ea3[0-9a-f]{56}/g, sha256(FAKE))
const firebase = (email) => ({
  'scripts/fad-owner.mjs': fadOwner,
  'fetch.mjs': `globalThis.fetch = async () => Response.json({ testers: [{ name: 'projects/1/testers/${email}' }] })\n`,
})
// ::add-mask:: の行は runner が隠すので、漏れに数えない
const shown = (out, value) => out.split('\n').filter((l) => l.includes(value) && !l.startsWith('::add-mask::'))

test('アドレスや文脈の全体を、どの workflow の式にも書かない', () => {
  const bad = /tester_email|toJSON\(\s*(inputs|github(\.event)?)\s*\)/i
  const walk = (node, key) => {
    if (typeof node === 'string') {
      const expressions = key === 'if' ? [node] : (node.match(/\$\{\{[\s\S]*?\}\}/g) ?? [])
      for (const e of expressions) assert.doesNotMatch(e, bad)
    } else if (node && typeof node === 'object') {
      for (const [k, v] of Object.entries(node)) walk(v, k)
    }
  }
  for (const wf of workflows) walk(wf)
  // YAML 1.1 では on: が true という鍵になる
  const { inputs } = sync.true.workflow_dispatch
  assert.equal(inputs.invite.type, 'boolean')
  assert.deepEqual(Object.keys(inputs).sort(), ['invite', 'rebuild'])
  assert.match(sync.jobs['register-tester'].if, /inputs\.invite/)
})

test('招待は持ち主を引いて、最初に伏せる', () => {
  const r = run(invite, { stubs: { curl: "printf '{}\\n200'" }, files: firebase(FAKE) })
  assert.equal(r.status, 0, r.out)
  assert.ok(r.out.startsWith(`::add-mask::${FAKE}\n`), r.out)
  assert.match(r.out, /batchJoin: ok/)
  assert.deepEqual(shown(r.out, FAKE), [])
})

test('持ち主が一覧に居なければ、API の前で止まる', () => {
  const r = run(invite, { stubs: { curl: 'echo CURL_CALLED >&2; exit 1' }, files: firebase('someone-else@example.com') })
  assert.equal(r.status, 1)
  assert.doesNotMatch(r.out, /CURL_CALLED|someone-else/)
})

test('招待の API が失敗した時は、本文を出さない', () => {
  const r = run(invite, { stubs: { curl: "printf 'FAKE-BODY\\n400'" }, files: firebase(FAKE) })
  assert.equal(r.status, 1)
  assert.match(r.out, /FAD API error \(400\)/)
  assert.doesNotMatch(r.out, /FAKE-BODY/)
})

const register = syncSteps.find((s) => s.run?.includes('fastlane run register_devices')).run
const udids = (name) => `echo '{"testerUdids":[{"udid":"FAKE-UDID-0001","name":${JSON.stringify(name)}}]}'`

test('端末の登録は成否と件数と終了コードだけを出す', () => {
  for (const code of [0, 7]) {
    const fastlane = `echo 'FAKE-DEVICE FAKE-UDID-0001'; echo 'FAKE-DEVICE FAKE-UDID-0001' >&2; exit ${code}`
    const r = run([register], { stubs: { curl: udids('FAKE-DEVICE'), fastlane } })
    assert.equal(r.status, code, r.out)
    assert.match(r.out, new RegExp(`register_devices ${code ? '失敗' : '成功'} devices=1 exit=${code}`))
    assert.doesNotMatch(r.out, /FAKE-/)
  }
})

test('端末の一覧を読めない時は、値を出さずに失敗する', () => {
  // jq は型の誤りの文に入力の値を引く
  for (const curl of [udids({ value: 'FAKE-DEVICE' }), 'exit 22']) {
    const r = run([register], { stubs: { curl, fastlane: 'echo FASTLANE_CALLED >&2' } })
    assert.equal(r.status, 1, r.out)
    assert.match(r.out, /FAD の端末の一覧を読めない/)
    assert.doesNotMatch(r.out, /FAKE-|FASTLANE_CALLED/)
  }
})

test('cache に渡すのは鍵付きのハッシュだけ', () => {
  const list = 'Device ID\tDevice Name\nFAKE-UDID-0001\tFAKE-DEVICE\n'
  const count = syncSteps.find((s) => s.id === 'devices').run
  const go = (key) =>
    run([count], { files: { '.device-sync/fad_devices.txt': list }, env: { ASC_KEY_P8: key }, read: ['.device-sync/devices.hmac', 'output'] })
  const expected = createHmac('sha256', 'k1').update(`fad-devices-v2\n${list}`).digest('hex')
  const first = go('k1')
  assert.equal(first.status, 0, first.out)
  assert.deepEqual(first.got, [`${expected}\n`, `count=1\ndigest=${expected}\n`])
  assert.notEqual(go('k2').got[0], first.got[0])
  const noKey = go('')
  assert.notEqual(noKey.status, 0)
  assert.equal(noKey.got[0], null)
  assert.doesNotMatch(first.out + noKey.out, /FAKE-/)

  const caches = syncSteps.filter((s) => s.uses?.startsWith('actions/cache'))
  assert.equal(caches.length, 2)
  // 前の形の cache は鍵も path も違うので読まない（最初の1回だけ配り直す）
  for (const s of caches) {
    assert.deepEqual(s.with, { path: '.device-sync/devices.hmac', key: 'fad-devices-v2-${{ steps.devices.outputs.digest }}' })
  }
})

test('配る先が決まっている IPA と端末の一覧を、成果物にしない', () => {
  const uploads = workflows.flatMap(stepsOf).filter((s) => s.uses?.startsWith('actions/upload-artifact'))
  assert.ok(uploads.length > 0)
  for (const p of uploads.flatMap((s) => s.with.path.split('\n').filter(Boolean))) {
    if (p !== 'build/ios/calendar-alarm-appstore.ipa') assert.doesNotMatch(p, /\.ipa|\.xcarchive|device-sync|^build(\/ios)?(\/\*.*|\/)?$/)
  }
})

test('配布の手順は、使う前に宛先を伏せる', () => {
  const steps = stepsOf(load('deliver.yml')).filter((s) => s.run?.includes('appdistribution:distribute'))
  assert.equal(steps.length, 2)
  for (const s of steps) {
    const r = run([s.run], { stubs: { node: `echo ${FAKE}`, npx: 'echo NPX_CALLED' } })
    assert.equal(r.status, 0, r.out)
    assert.equal(r.out, `::add-mask::${FAKE}\nNPX_CALLED\n`)
  }
})

for (const [job, name] of [
  ['android', 'Android'],
  ['ios', 'iOS'],
]) {
  test(`${name} の配布の手順は、リンクを伏せて、終了コードとエラーの文は残す`, () => {
    const step = load('deliver.yml').jobs[job].steps.find((s) => s.run?.includes('appdistribution:distribute'))
    for (const code of [0, 7]) {
      const npx = [
        "echo 'Download (link expires in 1 hour): https://example.com/fake-out?sig=FAKE-SIG'",
        "echo 'Error: fake failure http://example.com/fake-err?sig=FAKE-SIG' >&2",
        `exit ${code}`,
      ].join('\n')
      const r = run([step.run], { stubs: { node: `echo ${FAKE}`, npx } })
      assert.equal(r.status, code, r.out)
      assert.doesNotMatch(r.out, /example\.com\/fake|FAKE-SIG/)
      assert.match(r.out, /^Download \(link expires in 1 hour\): \(省略\)$/m)
      assert.match(r.out, /^Error: fake failure \(省略\)$/m)
    }
  })
}
