package jp.calendaralarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * manifest の宣言を XML として読んで固定する (#450)。
 * Robolectric は使わず素の JUnit で読む。審査に関わる宣言は
 * `doc/android-manifest-declaration.md` とこの試験が正本。
 */
class ManifestDeclarationTest {

    private val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))

    /** 権限名 -> (属性名 -> 値)。例 "android:maxSdkVersion" -> "32" */
    private fun usesPermissions(): Map<String, Map<String, String>> {
        val nodes = doc.getElementsByTagName("uses-permission")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { el ->
            val attrs = (0 until el.attributes.length).map { el.attributes.item(it) }
                .associate { it.nodeName to it.nodeValue }
            val name = attrs.getValue("android:name")
            name to attrs.filterKeys { it != "android:name" }
        }
    }

    /** サービスのクラス名 -> (属性名 -> 値) */
    private fun serviceAttributes(className: String): Map<String, String> {
        val nodes = doc.getElementsByTagName("service")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            if (el.getAttribute("android:name") == className) {
                return (0 until el.attributes.length).map { el.attributes.item(it) }
                    .associate { it.nodeName to it.nodeValue }
            }
        }
        return emptyMap()
    }

    @Test
    fun `印刷サービスは AI の鍵の有無の印で有効と無効が決まる`() {
        // #452 (子 C): 鍵の無いビルドでは印刷サービスを出さない。
        // enabled の実値はビルド時の bool で決まるので、manifest は印を指す形だけを固定する
        assertEquals(
            "@bool/mail_print_service_enabled",
            serviceAttributes(".ai.MailPrintService")["android:enabled"],
        )
    }

    @Test
    fun `鳴動サービスの型は systemExempted で、同じ型の権限を宣言している`() {
        // #455 (子 F): 公式資料で SCHEDULE_EXACT_ALARM・USE_EXACT_ALARM を持つアプリは
        // systemExempted の型を使えると確認した。mediaPlayback は利用者が始めた再生でなければならず、
        // 予約時刻に自動で始まる鳴動には当たらない
        assertEquals(
            "systemExempted",
            serviceAttributes(".engine.AlarmService")["android:foregroundServiceType"],
        )
        assertTrue(
            "FOREGROUND_SERVICE_SYSTEM_EXEMPTED の宣言が無い",
            usesPermissions().containsKey("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED"),
        )
        assertFalse(
            "FOREGROUND_SERVICE_MEDIA_PLAYBACK は宣言しない",
            usesPermissions().containsKey("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"),
        )
    }

    @Test
    fun `SCHEDULE_EXACT_ALARM は API 32 までに限る`() {
        val attrs = usesPermissions()["android.permission.SCHEDULE_EXACT_ALARM"]
        assertTrue("SCHEDULE_EXACT_ALARM の宣言が無い", attrs != null)
        assertEquals("32", attrs!!["android:maxSdkVersion"])
    }

    @Test
    fun `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS を宣言していない`() {
        // #212 子 B: 省電力の解除を直接頼む権限は規約違反の候補なので消した。
        // 導線は省電力の設定の一覧 (ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) を開く形に変わった
        assertFalse(
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS は宣言しない",
            usesPermissions().containsKey("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        )
    }

    @Test
    fun `USE_EXACT_ALARM は上限なしで宣言している`() {
        val attrs = usesPermissions()["android.permission.USE_EXACT_ALARM"]
        assertTrue("USE_EXACT_ALARM の宣言が無い", attrs != null)
        assertFalse(
            "USE_EXACT_ALARM に maxSdkVersion を付けない",
            attrs!!.containsKey("android:maxSdkVersion"),
        )
    }
}
