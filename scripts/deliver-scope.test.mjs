import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'

const script = path.resolve(import.meta.dirname, 'deliver-scope.sh')

/** 1つのファイルを変えた（movedFrom があれば、そこから移した）commit を作り、配る OS を返す */
function scopeOf(file, movedFrom) {
  const cwd = mkdtempSync(path.join(tmpdir(), 'scope-'))
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.com', ...args], { cwd, encoding: 'utf8' }).trim()
  try {
    git('init', '-q')
    if (movedFrom) {
      mkdirSync(path.dirname(path.join(cwd, movedFrom)), { recursive: true })
      writeFileSync(path.join(cwd, movedFrom), 'x')
      git('add', '-A')
    }
    git('commit', '-q', '--allow-empty', '-m', 'base')
    const before = git('rev-parse', 'HEAD')
    mkdirSync(path.dirname(path.join(cwd, file)), { recursive: true })
    if (movedFrom) rmSync(path.join(cwd, movedFrom))
    writeFileSync(path.join(cwd, file), 'x')
    git('add', '-A')
    git('commit', '-q', '-m', 'change')
    return execFileSync('bash', [script, '', before, 'HEAD'], { cwd, encoding: 'utf8' }).trim()
  } finally {
    rmSync(cwd, { recursive: true, force: true })
  }
}

test('片方にしか入らない変更は、その OS だけ配る', () => {
  assert.equal(scopeOf('androidApp/src/main/kotlin/ui/Home.kt'), 'platforms=android')
  assert.equal(scopeOf('iosApp/iosApp/Store.swift'), 'platforms=ios')
})

test('共有のコードと Gradle の変更は両方配る', () => {
  assert.equal(scopeOf('shared/src/commonMain/kotlin/A.kt'), 'platforms=android ios')
  assert.equal(scopeOf('gradle/libs.versions.toml'), 'platforms=android ios')
})

test('文書とテストだけの変更は配らない', () => {
  assert.equal(scopeOf('doc/a.md'), 'platforms=')
  assert.equal(scopeOf('iosApp/logic-test/main.swift'), 'platforms=')
  assert.equal(scopeOf('iosApp/unit-test/StoreTests.swift'), 'platforms=')
  assert.equal(scopeOf('shared/src/commonTest/kotlin/ATest.kt'), 'platforms=')
})

test('アプリのコードを外へ移した変更も配る', () => {
  assert.equal(scopeOf('androidApp/src/test/A.kt', 'androidApp/src/main/A.kt'), 'platforms=android')
})

test('日本語の名前のファイルも見分ける', () => {
  assert.equal(scopeOf('iosApp/iosApp/予定.swift'), 'platforms=ios')
})

test('前の commit が辿れない時は両方配る', () => {
  const out = execFileSync('bash', [script, '', '0'.repeat(40), 'HEAD'], { cwd: import.meta.dirname, encoding: 'utf8' })
  assert.equal(out.trim(), 'platforms=android ios')
})
