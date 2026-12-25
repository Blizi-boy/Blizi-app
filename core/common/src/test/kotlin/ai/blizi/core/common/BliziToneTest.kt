package ai.blizi.core.common

import org.junit.Assert.assertEquals
import org.junit.Test

class BliziToneTest {
    @Test
    fun `greeting boundaries follow local time of day`() {
        assertEquals("Good evening", BliziTone.greetingForHour(0))
        assertEquals("Good evening", BliziTone.greetingForHour(4))
        assertEquals("Good morning", BliziTone.greetingForHour(5))
        assertEquals("Good morning", BliziTone.greetingForHour(11))
        assertEquals("Good afternoon", BliziTone.greetingForHour(12))
        assertEquals("Good afternoon", BliziTone.greetingForHour(16))
        assertEquals("Good evening", BliziTone.greetingForHour(17))
        assertEquals("Good evening", BliziTone.greetingForHour(23))
    }

    @Test
    fun `part of day matches greeting boundaries`() {
        assertEquals("evening", BliziTone.partOfDay(4))
        assertEquals("morning", BliziTone.partOfDay(5))
        assertEquals("morning", BliziTone.partOfDay(11))
        assertEquals("afternoon", BliziTone.partOfDay(12))
        assertEquals("afternoon", BliziTone.partOfDay(16))
        assertEquals("evening", BliziTone.partOfDay(17))
    }
}
