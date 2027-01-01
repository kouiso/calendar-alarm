// Firebase に登録したアプリの app id を、アプリの ID（package / bundle id）から引く。
//
// WHY: app id を workflow や secret に写して持つと、アプリの ID を変えた時に古いアプリへ配り続ける
// 事故が起きる。ID の正本をアプリの設定ファイルだけにして防ぐ。Firebase の認証切れもここで分かるので、
// 時間の掛かるビルドを始める前に止まる。
//
// usage（Google の認証は GOOGLE_APPLICATION_CREDENTIALS か firebase login）: node scripts/fad-app.mjs <firebase project> <android|ios> <アプリの ID>
import { spawnSync } from 'node:child_process'
import process from 'node:process'
import { pathToFileURL } from 'node:url'

/** `firebase apps:list --json` の出力から、ID が一致するアプリの app id を取る */
export function pickAppId(stdout, id) {
  let body
  try {
    body = JSON.parse(stdout)
  } catch {
    throw new Error('Firebase のアプリ一覧を読めない')
  }
  if (body.status !== 'success') throw new Error(`Firebase のアプリ一覧を取れない: ${body.error ?? '理由なし'}`)
  const app = body.result.find((a) => (a.packageName ?? a.bundleId) === id)
  if (!app) throw new Error(`Firebase に ${id} のアプリが無い。コンソールで登録する`)
  return app.appId
}

export function lookupAppId(project, os, id) {
  const { stdout } = spawnSync(
    'npx',
    ['-y', 'firebase-tools@14.16.0', 'apps:list', os.toUpperCase(), '--project', project, '--json'],
    { encoding: 'utf8' },
  )
  return pickAppId(stdout ?? '', id)
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  try {
    const [project, os, id] = process.argv.slice(2)
    if (!project || !id || !['android', 'ios'].includes(os)) throw new Error('usage: fad-app.mjs <project> <android|ios> <id>')
    console.log(lookupAppId(project, os, id))
  } catch (error) {
    console.error(`::error::${error.message}`)
    process.exit(1)
  }
}
