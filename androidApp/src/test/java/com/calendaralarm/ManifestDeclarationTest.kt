package com.calendaralarm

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
