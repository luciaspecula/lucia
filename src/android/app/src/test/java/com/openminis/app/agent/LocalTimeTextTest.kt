package com.openminis.app.agent

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** Время суток в системном промпте: чтобы «вечер» не наступал в девять утра. */
class LocalTimeTextTest {

    @Test
    fun `parts of day follow the local hour`() {
        assertEquals("night", LocalTimeText.partOfDay(3))
        assertEquals("morning", LocalTimeText.partOfDay(5))
        assertEquals("morning", LocalTimeText.partOfDay(11))
        assertEquals("afternoon", LocalTimeText.partOfDay(12))
        assertEquals("afternoon", LocalTimeText.partOfDay(16))
        assertEquals("evening", LocalTimeText.partOfDay(17))
        assertEquals("evening", LocalTimeText.partOfDay(22))
        assertEquals("night", LocalTimeText.partOfDay(23))
    }

    @Test
    fun `the line carries hh mm and the part of day`() {
        assertEquals("- Current time: 09:14 local (morning)", LocalTimeText.line(LocalTime.of(9, 14)))
        assertEquals("- Current time: 22:05 local (evening)", LocalTimeText.line(LocalTime.of(22, 5)))
    }
}
