// Firebase App Distribution（FAD）の宛先に使う、持ち主本人のメールアドレスを Firebase から引く。
//
// WHY: このリポジトリは公開なので、アドレスをコードに書かない。写しを変数にも持たず、Firebase に
// 登録済みのテスターの中から、下のハッシュと合う1人だけを選ぶ。ほかの人がプロジェクトに足されても、
// ハッシュが合わないので届かない。宛先を変えるには、この行を変える PR が要る。
//
// usage（FAD_ACCESS_TOKEN に Google の access token）: node scripts/fad-owner.mjs <Firebase のプロジェクト番号>
// 出力はアドレスそのもの。呼ぶ側は、使う前に ::add-mask:: でログから隠す。
import { createHash } from 'node:crypto'
import process from 'node:process'
import { pathToFileURL } from 'node:url'

/** 持ち主のアドレス（小文字）の sha256 */
export const OWNER_SHA256 = 'a0b21ea3a8b178b252e57ae5ddfdd978211fba7d4ff439b6b4dbbffb55c61be4'

export const sha256 = (text) => createHash('sha256').update(text.trim().toLowerCase()).digest('hex')

/** テスター一覧（name は projects/<番号>/testers/<アドレス>）から、ハッシュの合う1人を選ぶ */
export function pickOwner(testers, ownerHash = OWNER_SHA256) {
  const owner = testers.map((t) => t.name.split('/').at(-1)).find((email) => sha256(email) === ownerHash)
  if (!owner) throw new Error(`テスター ${testers.length} 人の中に持ち主が居ない。Firebase のテスターに持ち主を登録する`)
  return owner
}

export async function fetchTesters(project, token, fetchImpl = fetch) {
  const testers = []
  let pageToken = ''
  do {
    const url = new URL(`https://firebaseappdistribution.googleapis.com/v1/projects/${project}/testers`)
    url.searchParams.set('pageSize', '1000')
    if (pageToken) url.searchParams.set('pageToken', pageToken)
    const res = await fetchImpl(url, { headers: { Authorization: `Bearer ${token}` } })
    // 応答の本文はアドレスを含み得るので、番号だけを出す
    if (!res.ok) throw new Error(`テスターの一覧を読めない（HTTP ${res.status}）`)
    // JSON の解析の誤りは本文の先頭を引くので、元の誤りは引き継がない
    const page = await res.json().catch(() => {
      throw new Error(`テスターの一覧が JSON でない（HTTP ${res.status}）`)
    })
    testers.push(...(page.testers ?? []))
    pageToken = page.nextPageToken ?? ''
  } while (pageToken)
  return testers
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  try {
    const project = process.argv[2] ?? ''
    const token = process.env.FAD_ACCESS_TOKEN
    if (!/^\d+$/.test(project)) throw new Error('usage: fad-owner.mjs <Firebase のプロジェクト番号>')
    if (!token) throw new Error('FAD_ACCESS_TOKEN が無い')
    console.log(pickOwner(await fetchTesters(project, token)))
  } catch (error) {
    console.error(`::error::${error.message}`)
    process.exit(1)
  }
}
