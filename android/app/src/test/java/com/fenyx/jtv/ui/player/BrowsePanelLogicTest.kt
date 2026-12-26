package com.fenyx.jtv.ui.player

import com.fenyx.jtv.data.EpgProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsePanelLogicTest {

    @Test
    fun columns_leftStepsScheduleThenChannelsThenCategories() {
        // Schedule: Left stays in Schedule when past current, else goes to Channels.
        assertEquals(BrowseCol.Schedule, panelColumnAfter(BrowseCol.Schedule, PanelKey.Left, canStepLeftInSchedule = true))
        assertEquals(BrowseCol.Channels, panelColumnAfter(BrowseCol.Schedule, PanelKey.Left, canStepLeftInSchedule = false))
        assertEquals(BrowseCol.Schedule, panelColumnAfter(BrowseCol.Schedule, PanelKey.Right))
        assertEquals(BrowseCol.Schedule, panelColumnAfter(BrowseCol.Schedule, PanelKey.Ok))

        // Channels: Left opens Categories, Right enters Schedule.
        assertEquals(BrowseCol.Categories, panelColumnAfter(BrowseCol.Channels, PanelKey.Left))
        assertEquals(BrowseCol.Schedule, panelColumnAfter(BrowseCol.Channels, PanelKey.Right))
        assertEquals(BrowseCol.Channels, panelColumnAfter(BrowseCol.Channels, PanelKey.Ok))

        // Categories: Right / OK return to Channels; Left stays in Categories.
        assertEquals(BrowseCol.Channels, panelColumnAfter(BrowseCol.Categories, PanelKey.Right))
        assertEquals(BrowseCol.Channels, panelColumnAfter(BrowseCol.Categories, PanelKey.Ok))
        assertEquals(BrowseCol.Categories, panelColumnAfter(BrowseCol.Categories, PanelKey.Left))
    }

    @Test
    fun schedule_windowStartRoundsDownToHalfHour() {
        val base = 1_700_000_000_000L - (1_700_000_000_000L % SCHEDULE_HALF_HOUR_MS)
        assertEquals(base, scheduleWindowStart(base))
        assertEquals(base, scheduleWindowStart(base + 19 * 60_000L))
        assertEquals(base + SCHEDULE_HALF_HOUR_MS, scheduleWindowStart(base + SCHEDULE_HALF_HOUR_MS + 1))
    }

    @Test
    fun schedule_buildSlotsClipsAndFillsGaps() {
        val t0 = 0L
        val m = 60_000L
        val viewStart = t0
        val viewEnd = t0 + SCHEDULE_WINDOW_MS

        val empty = buildScheduleSlots(emptyList(), viewStart, viewEnd)
        assertEquals(1, empty.size)
        assertNull(empty[0].program)
        assertEquals(viewStart, empty[0].startMs)
        assertEquals(viewEnd, empty[0].stopMs)

        val p1 = EpgProgram("Show 1", "", t0 - 15 * m, t0 + 45 * m)
        val p2 = EpgProgram("Show 2", "", t0 + 60 * m, t0 + 150 * m)
        val slots = buildScheduleSlots(listOf(p2, p1), viewStart, viewEnd)
        assertEquals(3, slots.size)
        assertEquals("Show 1", slots[0].program?.title)
        assertEquals(t0, slots[0].startMs)
        assertEquals(t0 + 45 * m, slots[0].stopMs)
        assertNull(slots[1].program)
        assertEquals(t0 + 45 * m, slots[1].startMs)
        assertEquals(t0 + 60 * m, slots[1].stopMs)
        assertEquals("Show 2", slots[2].program?.title)
        assertEquals(t0 + 60 * m, slots[2].startMs)
        assertEquals(viewEnd, slots[2].stopMs)
    }

    @Test
    fun schedule_canStepLeftOnlyWhenPastCurrentWindowOrProgramme() {
        val m = 60_000L
        val baseStart = 1_000 * SCHEDULE_HALF_HOUR_MS
        val now = baseStart + 19 * m
        val pPast = EpgProgram("Past", "", baseStart, baseStart + 15 * m)
        val pLive = EpgProgram("Live", "", baseStart + 15 * m, baseStart + 75 * m)
        val pNext = EpgProgram("Next", "", baseStart + 75 * m, baseStart + 120 * m)
        val slots = buildScheduleSlots(listOf(pPast, pLive, pNext), baseStart, baseStart + SCHEDULE_WINDOW_MS)

        assertEquals(1, currentSlotIndex(slots, now))
        // On live programme in base window -> Left goes to Channels.
        assertFalse(canStepLeftInSchedule(slots, selectedSlotIdx = 1, nowMs = now, viewStart = baseStart, baseViewStart = baseStart))
        // On future programme -> Left steps back to live programme.
        assertTrue(canStepLeftInSchedule(slots, selectedSlotIdx = 2, nowMs = now, viewStart = baseStart, baseViewStart = baseStart))
        // Shifted window -> Left steps back toward current window.
        assertTrue(canStepLeftInSchedule(slots, selectedSlotIdx = 0, nowMs = now, viewStart = baseStart + SCHEDULE_HALF_HOUR_MS, baseViewStart = baseStart))
    }

    @Test
    fun schedule_shiftWindowForKeepsTargetVisible() {
        val base = 1_000 * SCHEDULE_HALF_HOUR_MS
        val max = base + 10 * SCHEDULE_HALF_HOUR_MS
        // Inside comfortable range: unchanged.
        assertEquals(base, shiftWindowFor(base, base + SCHEDULE_HALF_HOUR_MS, base, max))
        // Near or past right margin: shifts forward.
        assertEquals(base + SCHEDULE_HALF_HOUR_MS, shiftWindowFor(base, base + 3 * SCHEDULE_HALF_HOUR_MS, base, max))
        // Before window start: shifts backward, clamped at minStart.
        assertEquals(base, shiftWindowFor(base + 2 * SCHEDULE_HALF_HOUR_MS, base, base, max))
    }

    @Test
    fun step_movesOneAndWrapsAtEnds() {
        assertEquals(3, stepIndex(2, 1, 10))
        assertEquals(1, stepIndex(2, -1, 10))
        assertEquals(9, stepIndex(0, -1, 10))
        assertEquals(0, stepIndex(9, 1, 10))
        assertEquals(0, stepIndex(0, 1, 1))
        assertEquals(0, stepIndex(5, 1, 0))
    }

    @Test
    fun step_heldKeyAcceleratesButStopsOnTheEndBeforeWrapping() {
        assertEquals(1, holdStep(0))
        assertEquals(2, holdStep(6))
        assertEquals(4, holdStep(16))
        assertEquals(14, stepIndex(10, 1, 100, repeat = 16))
        assertEquals(99, stepIndex(97, 1, 100, repeat = 16)) // overshoot stops on the last row
        assertEquals(0, stepIndex(99, 1, 100, repeat = 16))  // then wraps
        assertEquals(0, stepIndex(2, -1, 100, repeat = 16))
    }

    @Test
    fun scroll_openPutsTheItemOneRowBelowTheTop() {
        assertEquals(41, scrollTarget(42, 0, 4, open = true))
        assertEquals(0, scrollTarget(0, 0, 4, open = true))
        assertEquals(0, scrollTarget(0, -1, -1, open = false)) // nothing laid out yet
    }

    @Test
    fun scroll_stepOnlyScrollsWhenOffScreen() {
        assertNull(scrollTarget(3, 0, 4, open = false))
        assertEquals(5, scrollTarget(5, 6, 10, open = false))   // above: item becomes the first row
        assertEquals(7, scrollTarget(11, 6, 10, open = false))  // below: just far enough
        assertEquals(0, scrollTarget(0, 90, 94, open = false))  // wrapped to the top
        assertEquals(95, scrollTarget(99, 0, 4, open = false)) // wrapped to the bottom
    }
}
