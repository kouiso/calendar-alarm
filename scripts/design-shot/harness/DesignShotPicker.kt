package jp.calendaralarm.app.designshot

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * 音のファイルを選ぶ画面の代わり (#416)。続けて読む許可を付けずに答えを返す。
 *
 * WHY: 標準の選ぶ画面 (DocumentsUI) は必ず許可を付けるので、読めない時の画面を出せない。
 * 普段は優先度の高い標準の画面が開く。run.sh が標準の画面を止めている間だけ、こちらが開く。
 */
class DesignShotPicker : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK, Intent().setData(Uri.parse("content://media/external/audio/media/1")))
        finish()
    }
}
