// iOS の出典表示 (#448) の鍵が Localizable.xcstrings に日英そろっていることを固定する。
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
