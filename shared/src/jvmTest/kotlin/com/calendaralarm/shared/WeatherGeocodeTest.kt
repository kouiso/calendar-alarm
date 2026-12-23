package com.calendaralarm.shared

import com.calendaralarm.shared.weather.WeatherApi
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** NOTE: 応答は 2026-12-23 に Open-Meteo が実際に返した当たり・0件に合わせた偽物 */
class WeatherGeocodeTest {
    private val asked = mutableListOf<String>()

    private fun api(vararg found: Pair<String, String>): WeatherApi {
        val hits = found.toMap()
        val engine = MockEngine { request ->
            val name = request.url.parameters["name"].orEmpty()
            asked += name
            val body = hits[name]
                ?.let { """{"results":[{"name":"$it","latitude":35.0,"longitude":139.0}]}""" }
                ?: """{"generationtime_ms":0.1}"""
            respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return WeatherApi(
            HttpClient(engine) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } },
        )
    }

    @Test
    fun 東京は0件なら東京都で探し直す() = runBlocking {
        assertEquals("東京都", api("東京都" to "東京都").geocode("東京")?.name)
        assertEquals(listOf("東京", "東京都"), asked)
    }

    @Test
    fun 大阪と京都は0件なら市を付けて探し直す() = runBlocking {
        val api = api("大阪市" to "大阪市", "京都市" to "京都市")
        assertEquals("大阪市", api.geocode("大阪")?.name)
        assertEquals("京都市", api.geocode("京都")?.name)
    }

    @Test
    fun 前後に空白があっても探し直せる() = runBlocking {
        assertEquals("大阪市", api("大阪市" to "大阪市").geocode("大阪 ")?.name)
    }

    @Test
    fun 今見つかる場所は1回の検索のまま変わらない() = runBlocking {
        val api = api("渋谷" to "渋谷", "名古屋" to "名古屋市", "東京都" to "東京都", "名古屋市" to "別の地点")
        assertEquals("渋谷", api.geocode("渋谷")?.name)
        assertEquals("名古屋市", api.geocode("名古屋")?.name)
        assertEquals("東京都", api.geocode("東京都")?.name)
        assertEquals(listOf("渋谷", "名古屋", "東京都"), asked)
    }

    /** WHY: 「大学」に「都」を付けるとメキシコの「大学都市」が当たる。「都」は東京だけに付ける */
    @Test
    fun 地名でない言葉に都は付けない() = runBlocking {
        assertNull(api("大学都" to "大学都市").geocode("大学"))
        assertEquals(listOf("大学", "大学市"), asked)
    }

    @Test
    fun 探し直しても0件なら地点なし() = runBlocking {
        assertNull(api().geocode("会議室"))
        assertNull(api().geocode("  "))
        assertEquals(listOf("会議室", "会議室市"), asked)
    }

    @Test
    fun 通信の失敗は0件と扱わず探し直さない() {
        var calls = 0
        val engine = MockEngine { calls++; throw IllegalStateException("offline") }
        assertFailsWith<IllegalStateException> { runBlocking { WeatherApi(HttpClient(engine)).geocode("東京") } }
        assertEquals(1, calls)
    }

    /** WHY: エラーの JSON にも results が無く、status を見ないと0件に読めて混んでいる所へもう1回送る */
    @Test
    fun HTTPのエラー応答は0件と扱わず探し直さない() {
        var calls = 0
        val engine = MockEngine {
            calls++
            respond(
                """{"error":true,"reason":"limit exceeded"}""",
                HttpStatusCode.TooManyRequests,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        }
        val client = HttpClient(engine) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
        assertNull(runBlocking { WeatherApi(client).geocode("東京") })
        assertEquals(1, calls)
    }
}
