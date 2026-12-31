package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.SnoozePresetChoices
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SnoozePresetChoicesTest {
    private val six = listOf(1, 5, 10, 15, 20, 30)

    @Test
    fun 選んでいない分数は足して小さい順に並べ_選んでいる分数は外す() {
        assertEquals(listOf(5, 10, 20, 30), SnoozePresetChoices.toggled(listOf(5, 10, 30), 20))
        assertEquals(listOf(5, 30), SnoozePresetChoices.toggled(listOf(5, 10, 30), 10))
        assertEquals(emptyList(), SnoozePresetChoices.toggled(listOf(5), 5))
    }

    @Test
    fun 六つ選んでいる時は足せないが_外す事はできる() {
        assertTrue(SnoozePresetChoices.canAdd(six - 30))
        assertFalse(SnoozePresetChoices.canAdd(six))
        assertEquals(six, SnoozePresetChoices.toggled(six, 45))
        assertEquals(six - 1, SnoozePresetChoices.toggled(six, 1))
    }

    @Test
    fun 上限より多い保存値からは外す事だけできる() {
        val eight = SnoozePresetChoices.all - 90
        assertEquals(eight, SnoozePresetChoices.toggled(SnoozePresetChoices.all, 90))
        assertEquals(eight, SnoozePresetChoices.toggled(eight, 90))
        assertTrue(SnoozePresetChoices.isOverLimit(eight))
        assertFalse(SnoozePresetChoices.isOverLimit(six))
    }

    @Test
    fun 鳴動画面には小さい方から六つだけ並べ_空なら空のまま() {
        assertEquals(six, SnoozePresetChoices.onRingingScreen(SnoozePresetChoices.all))
        assertEquals(listOf(20, 90), SnoozePresetChoices.onRingingScreen(listOf(20, 90)))
        assertEquals(emptyList(), SnoozePresetChoices.onRingingScreen(emptyList()))
    }

    @Test
    fun 既定は全部鳴動画面に出る() {
        assertEquals(SnoozePresetChoices.defaults, SnoozePresetChoices.onRingingScreen(SnoozePresetChoices.defaults))
        assertTrue(SnoozePresetChoices.all.containsAll(SnoozePresetChoices.defaults))
    }
}
