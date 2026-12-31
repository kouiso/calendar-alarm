package jp.calendaralarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.Inflater
import javax.xml.parsers.DocumentBuilderFactory

/**
 * ランチャーアイコンと通知の小さいアイコンの置き方の固定 (#209)。
 * 素の JUnit。File("src/main/res/…") を読む（StringParityTest と同じ）。
 * javax.imageio は Android の試験の classpath に無いので、PNG は自分で読む
 */
class LauncherIconTest {
    private val resDir = File("src/main/res")

    private fun parse(file: File) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    /** 8ビット RGB または RGBA・インターレースなしの PNG を読む。rsvg-convert の出力はこの形（不透明な絵は RGB になる） */
    private class Png(val width: Int, val height: Int, val channels: Int, val pixels: ByteArray) {
        fun rgbAt(x: Int, y: Int): Int {
            val i = (y * width + x) * channels
            return ((pixels[i].toInt() and 0xFF) shl 16) or
                ((pixels[i + 1].toInt() and 0xFF) shl 8) or
                (pixels[i + 2].toInt() and 0xFF)
        }
    }

    private fun readPng(file: File): Png {
        val data = file.readBytes()
        assertTrue("PNG ではない: $file", data[0] == 0x89.toByte() && data[1] == 0x50.toByte())
        var pos = 8
        var width = 0
        var height = 0
        var colorType = 0
        val idat = mutableListOf<ByteArray>()
        while (pos < data.size) {
            val len = (data[pos].toInt() and 0xFF shl 24) or (data[pos + 1].toInt() and 0xFF shl 16) or
                (data[pos + 2].toInt() and 0xFF shl 8) or (data[pos + 3].toInt() and 0xFF)
            val kind = String(data, pos + 4, 4)
            if (kind == "IHDR") {
                width = (data[pos + 8].toInt() and 0xFF shl 24) or (data[pos + 9].toInt() and 0xFF shl 16) or
                    (data[pos + 10].toInt() and 0xFF shl 8) or (data[pos + 11].toInt() and 0xFF)
                height = (data[pos + 12].toInt() and 0xFF shl 24) or (data[pos + 13].toInt() and 0xFF shl 16) or
                    (data[pos + 14].toInt() and 0xFF shl 8) or (data[pos + 15].toInt() and 0xFF)
                colorType = data[pos + 8 + 9].toInt()
            } else if (kind == "IDAT") {
                idat += data.copyOfRange(pos + 8, pos + 8 + len)
            }
            pos += 12 + len
        }
        assertTrue("RGB (2) か RGBA (6) の PNG を読む前提: $file (型 $colorType)", colorType == 2 || colorType == 6)
        val inflater = Inflater()
        inflater.setInput(idat.fold(ByteArray(0)) { a, b -> a + b })
        val channels = if (colorType == 6) 4 else 3
        val stride = width * channels
        val raw = ByteArray((stride + 1) * height)
        inflater.inflate(raw)
        inflater.end()
        val pixels = ByteArray(stride * height)
        var prev = ByteArray(stride)
        for (y in 0 until height) {
            val rowOff = y * (stride + 1)
            val filter = raw[rowOff].toInt()
            val line = raw.copyOfRange(rowOff + 1, rowOff + 1 + stride)
            when (filter) {
                1 -> for (i in channels until stride) line[i] = (line[i].toInt() + line[i - channels].toInt()).toByte()
                2 -> for (i in 0 until stride) line[i] = (line[i].toInt() + prev[i].toInt()).toByte()
                3 -> for (i in 0 until stride) {
                    val left = if (i >= channels) line[i - channels].toInt() and 0xFF else 0
                    line[i] = (line[i].toInt() + (left + (prev[i].toInt() and 0xFF)) / 2).toByte()
                }
                4 -> for (i in 0 until stride) {
                    val left = if (i >= channels) line[i - channels].toInt() and 0xFF else 0
                    val up = prev[i].toInt() and 0xFF
                    val upLeft = if (i >= channels) prev[i - channels].toInt() and 0xFF else 0
                    val p = left + up - upLeft
                    val pa = kotlin.math.abs(p - left)
                    val pb = kotlin.math.abs(p - up)
                    val pc = kotlin.math.abs(p - upLeft)
                    val pred = if (pa <= pb && pa <= pc) left else if (pb <= pc) up else upLeft
                    line[i] = (line[i].toInt() + pred).toByte()
                }
            }
            System.arraycopy(line, 0, pixels, y * stride, stride)
            prev = line
        }
        return Png(width, height, channels, pixels)
    }

    @Test
    fun `アダプティブアイコンは背景・前景・単色の3層を持つ`() {
        // テーマ付きアイコン（Android 13+）は単色の層を使う。無いと新しい印がテーマに乗らない
        for (name in listOf("ic_launcher.xml", "ic_launcher_round.xml")) {
            val doc = parse(File(resDir, "mipmap-anydpi-v26/$name"))
            for (layer in listOf("background", "foreground", "monochrome")) {
                assertEquals(
                    "$name に $layer が1つ要る",
                    1,
                    doc.getElementsByTagName(layer).length,
                )
            }
        }
    }

    @Test
    fun `背景色は板の暗い地`() {
        val text = File(resDir, "values/ic_launcher_background.xml").readText()
        assertTrue(
            "ic_launcher_background は板の暗い地 #12151C",
            text.contains("#12151C"),
        )
    }

    @Test
    fun `PNG は密度ごとの大きさで10枚ある`() {
        val expected = mapOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)
        for ((dens, px) in expected) {
            for (name in listOf("ic_launcher.png", "ic_launcher_round.png")) {
                val file = File(resDir, "mipmap-$dens/$name")
                assertTrue("$file が無い", file.exists())
                val png = readPng(file)
                assertEquals("$file の幅", px, png.width)
                assertEquals("$file の高さ", px, png.height)
            }
        }
    }

    @Test
    fun `PNG の角の色は板の暗い地で、古い青ではない`() {
        val png = readPng(File(resDir, "mipmap-xxxhdpi/ic_launcher.png"))
        assertEquals(0x12151C, png.rgbAt(4, 4))
    }
}
