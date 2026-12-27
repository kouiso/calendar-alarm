// iOS の出典表示 (#448) と設定の行の名前 (#482) の鍵が Localizable.xcstrings に日英そろっていることを固定する。
// Android は StringParityTest が見るが iOS には無かったのでここで見る。Gradle 不要: node --test で動く
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { join, dirname } from "node:path";

const root = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
const xcstrings = JSON.parse(
  readFileSync(join(root, "iosApp", "iosApp", "Localizable.xcstrings"), "utf8"),
);

test("出典の鍵に英語の訳がある (#448)", () => {
  const key = "天気のデータ: Open-Meteo.com";
  const entry = xcstrings.strings[key];
  assert.ok(entry, `xcstrings に鍵が無い: ${key}`);
  const en = entry.localizations?.en?.stringUnit;
  assert.equal(en?.state, "translated", "en の state が translated ではない");
  assert.ok(en.value?.includes("Open-Meteo"), "en の訳に提供元の名前が無い");
});

test("設定の行の名前と説明は、画面の文字と同じ鍵で英語の訳がある (#482)", () => {
  // NOTE: 「鳴らす時刻」の欄 (#207) と、入口の先の画面 (#211) は別のファイルにある
  const swift = ["SettingsView.swift", "SettingsSections.swift", "RingTimeSection.swift"]
    .map((name) => readFileSync(join(root, "iosApp", "iosApp", name), "utf8"))
    .join("\n");
  const keys = [
    "テーマ",
    "背景画像",
    "鳴動ログ",
    "予定の開始",
    "「○分前」の通知",
    "全画面で鳴らす",
    "通知だけ出す（全画面にはしない）",
    "何もしない",
    "カレンダーごとに変える",
    "予定ごとに変える",
    "どの返事の招待を鳴らすか",
    "いくつでも選べます",
    "何分前に鳴らすか",
    "終日の予定を鳴らす時刻",
    "このアプリで足す時刻",
    "予定ごとに1つ",
    "カレンダーの通知どおり",
    "いつものスヌーズ",
    "鳴動画面で選べるスヌーズ",
    "1つも選んでいない時は、鳴動画面に「スヌーズ時間を選ぶ」を出しません。",
    "天気を出す",
    "天気の地点",
    "ヘッダー",
    "予定の画面の上に、今日の天気を出します",
    "鳴動画面",
    "アラームが鳴っている画面に、天気を出します",
  ];
  // WHY: 同じ名前が2か所にある行は、有無だけを見ると片方が消えても気づけない
  const places = { "予定の開始": 2, "「○分前」の通知": 2, "何分前に鳴らすか": 2 };
  const missing = keys.filter((key) => swift.split(`"${key}"`).length - 1 < (places[key] ?? 1));
  assert.deepEqual(missing, [], "設定の画面に足りない名前");
  const untranslated = keys.filter((key) => {
    const en = xcstrings.strings[key]?.localizations?.en?.stringUnit;
    return en?.state !== "translated" || !en.value;
  });
  assert.deepEqual(untranslated, [], "英語の訳が無い名前");
});

test("カレンダーの操作は印だけにせず、言葉と英語の訳がある (#218)", () => {
  const swift = readFileSync(join(root, "iosApp", "iosApp", "SettingsView.swift"), "utf8");
  const keys = [
    "今すぐ取り込み直す",
    "取り込み直しています…",
    "取り込み直しました（%@）",
    "取り込み直せませんでした。もう一度押してください。",
    "取り込みについて",
    "iPhone に登録したアカウントのカレンダーを全部読みます。予定の変更は、アプリを開いた時と開いている間に取り込みます。使っていない間は、iPhone が許した時に裏で取り込みます。すぐ反映したい時は「今すぐ取り込み直す」を押してください。iCloud や Microsoft（Outlook・Exchange）のアカウントは、iPhone の「設定」のカレンダーのアカウントから足します。",
    "見本の予定を入れる（開発用）",
  ];
  // NOTE: 差し込みのある文は、Swift では %@ の所に式が入るので手前だけを見る
  assert.deepEqual(keys.filter((key) => !swift.includes(`"${key.split("%@")[0]}`)), [], "SettingsView.swift に無い言葉");
  const untranslated = keys.filter((key) => {
    const en = xcstrings.strings[key]?.localizations?.en?.stringUnit;
    return en?.state !== "translated" || !en.value || key.includes("%@") !== en.value.includes("%@");
  });
  assert.deepEqual(untranslated, [], "英語の訳が無い言葉");
  // WHY: iPhone のアプリからはアカウントを足せない。押してもこのアプリの設定が開くだけの入口を戻さない
  assert.ok(!swift.includes("person.badge.plus"), "アカウントを足す印が残っている");
});
